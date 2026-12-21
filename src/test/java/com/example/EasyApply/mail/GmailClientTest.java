package com.example.EasyApply.mail;

import com.example.EasyApply.mail.GmailSendException.Kind;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

class GmailClientTest {

    private final GmailClient client = new GmailClient(new ObjectMapper(), "https://gmail.googleapis.com");

    @Test
    void classifiesGmailErrorsSoTheSenderKnowsWhatToDo() {
        assertThat(kind(401, "authError", "Invalid Credentials")).isEqualTo(Kind.AUTH);
        assertThat(kind(429, "rateLimitExceeded", "Too many concurrent requests for user")).isEqualTo(Kind.RATE_LIMITED);
        assertThat(kind(403, "dailyLimitExceeded", "Daily Limit Exceeded")).isEqualTo(Kind.DAILY_LIMIT);
        assertThat(kind(429, "rateLimitExceeded", "User has exceeded the sending limit")).isEqualTo(Kind.DAILY_LIMIT);
        assertThat(kind(403, "accessNotConfigured", "Gmail API has not been used in project 123 before or it is disabled"))
                .isEqualTo(Kind.SERVICE_DISABLED);
        assertThat(kind(403, "insufficientPermissions", "Request had insufficient authentication scopes."))
                .isEqualTo(Kind.REAUTH_REQUIRED);
        assertThat(kind(400, "invalidArgument", "Invalid To header")).isEqualTo(Kind.RECIPIENT_REJECTED);
        assertThat(kind(503, "backendError", "Backend Error")).isEqualTo(Kind.TRANSIENT);
        assertThat(client.classify(502, "<html>Bad gateway</html>".getBytes(StandardCharsets.UTF_8)).getKind())
                .isEqualTo(Kind.TRANSIENT);
    }

    @Test
    void readsGooglesRetryTime() {
        GmailSendException e = client.classify(429, error(429, "rateLimitExceeded",
                "User-rate limit exceeded.  Retry after 2030-01-02T03:04:05.678Z"), null);
        assertThat(e.getRetryAfter()).isEqualTo(Instant.parse("2030-01-02T03:04:05.678Z"));

        Instant fromHeader = client.classify(429, error(429, "rateLimitExceeded", "slow down"), "120").getRetryAfter();
        assertThat(fromHeader).isBetween(Instant.now().plusSeconds(100), Instant.now().plusSeconds(130));

        assertThat(client.classify(429, error(429, "rateLimitExceeded", "slow down"), null).getRetryAfter()).isNull();
    }

    private Kind kind(int status, String reason, String message) {
        return client.classify(status, error(status, reason, message)).getKind();
    }

    private static byte[] error(int status, String reason, String message) {
        return ("{\"error\":{\"code\":" + status + ",\"message\":\"" + message + "\",\"errors\":[{\"reason\":\""
                + reason + "\",\"message\":\"" + message + "\"}]}}").getBytes(StandardCharsets.UTF_8);
    }
}
