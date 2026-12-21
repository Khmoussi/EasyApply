package com.example.EasyApply.mail;

import com.example.EasyApply.common.OutboundHttp;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;

import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Sends a ready-made RFC 822 message through the Gmail API as the signed-in user
 * ({@code POST /upload/gmail/v1/users/me/messages/send}, up to 35 MB).
 */
@Component
public class GmailClient {

    private static final Logger log = LoggerFactory.getLogger(GmailClient.class);
    private static final MediaType RFC822 = MediaType.parseMediaType("message/rfc822");
    private static final Pattern RETRY_AFTER_IN_MESSAGE =
            Pattern.compile("(?i)retry after (\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}(?:\\.\\d{1,9})?Z)");

    private final RestClient rest;
    private final ObjectMapper objectMapper;
    private final String baseUrl;

    public GmailClient(
            ObjectMapper objectMapper,
            @Value("${easyapply.mail.gmail-api-base-url:https://gmail.googleapis.com}") String baseUrl
    ) {
        this.objectMapper = objectMapper;
        this.baseUrl = baseUrl.replaceAll("/+$", "");
        this.rest = OutboundHttp.restClient(Duration.ofSeconds(10), Duration.ofSeconds(60));
    }

    private record Outcome(String messageId, GmailSendException error) {
    }

    /** Returns the Gmail message id. */
    public String send(String accessToken, byte[] rfc822Message) throws GmailSendException {
        Outcome outcome;
        try {
            outcome = rest.post()
                    .uri(baseUrl + "/upload/gmail/v1/users/me/messages/send?uploadType=media")
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken)
                    .contentType(RFC822)
                    .body(rfc822Message)
                    .exchange((request, response) -> {
                        int status = response.getStatusCode().value();
                        byte[] body = response.getBody().readAllBytes();
                        if (status >= 200 && status < 300) {
                            String id = objectMapper.readTree(body).path("id").asText(null);
                            return new Outcome(id, null);
                        }
                        return new Outcome(null, classify(status, body, response.getHeaders().getFirst(HttpHeaders.RETRY_AFTER)));
                    });
        } catch (ResourceAccessException e) {
            throw new GmailSendException(GmailSendException.Kind.TRANSIENT, "Network error while contacting Gmail", e);
        }
        if (outcome == null) {
            throw new GmailSendException(GmailSendException.Kind.TRANSIENT, 0, "Empty response from Gmail");
        }
        if (outcome.error() != null) {
            throw outcome.error();
        }
        return outcome.messageId();
    }

    GmailSendException classify(int status, byte[] body) {
        return classify(status, body, null);
    }

    GmailSendException classify(int status, byte[] body, String retryAfterHeader) {
        String reason = "";
        String message = "";
        try {
            JsonNode error = objectMapper.readTree(body).path("error");
            message = error.path("message").asText("");
            JsonNode errors = error.path("errors");
            if (errors.isArray() && !errors.isEmpty()) {
                reason = errors.get(0).path("reason").asText("");
            }
        } catch (Exception ignored) {
            // non-JSON error body
        }
        String text = (reason + " " + message).toLowerCase(Locale.ROOT);
        String safeMessage = message.isBlank() ? "Gmail answered HTTP " + status : truncate(message, 300);
        log.debug("Gmail send failed: HTTP {} reason={} message={}", status, reason, message);

        GmailSendException.Kind kind;
        if (status == 401) {
            kind = GmailSendException.Kind.AUTH;
        } else if (text.contains("daily") || text.contains("sending limit") || text.contains("dailylimitexceeded")) {
            kind = GmailSendException.Kind.DAILY_LIMIT;
        } else if (status == 429 || text.contains("ratelimitexceeded") || text.contains("rate limit")
                || text.contains("too many")) {
            kind = GmailSendException.Kind.RATE_LIMITED;
        } else if (text.contains("accessnotconfigured") || text.contains("has not been used in project")
                || text.contains("is disabled") || text.contains("domainpolicy") || text.contains("disabled by")) {
            kind = GmailSendException.Kind.SERVICE_DISABLED;
            log.error("Gmail API unavailable for sending: {} {}", reason, message);
        } else if (status == 403) {
            kind = GmailSendException.Kind.REAUTH_REQUIRED;
        } else if (status >= 500) {
            kind = GmailSendException.Kind.TRANSIENT;
        } else {
            kind = GmailSendException.Kind.RECIPIENT_REJECTED;
        }
        return new GmailSendException(kind, status, safeMessage, retryAfter(message, retryAfterHeader));
    }

    /** "User-rate limit exceeded. Retry after 2026-01-01T10:00:00.000Z" or a Retry-After header (seconds or date). */
    static Instant retryAfter(String message, String header) {
        Matcher matcher = RETRY_AFTER_IN_MESSAGE.matcher(message == null ? "" : message);
        if (matcher.find()) {
            try {
                return Instant.parse(matcher.group(1));
            } catch (DateTimeParseException ignored) {
                // fall through to the header
            }
        }
        if (header != null && !header.isBlank()) {
            String value = header.trim();
            if (value.matches("\\d{1,7}")) {
                return Instant.now().plusSeconds(Long.parseLong(value));
            }
            try {
                return ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant();
            } catch (DateTimeParseException ignored) {
                // unknown format
            }
        }
        return null;
    }

    private static String truncate(String value, int max) {
        return value.length() <= max ? value : value.substring(0, max) + "…";
    }
}
