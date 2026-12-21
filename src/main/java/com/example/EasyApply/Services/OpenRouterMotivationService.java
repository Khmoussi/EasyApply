package com.example.EasyApply.Services;

import com.example.EasyApply.Data.CustomizeMotivationRequest;
import com.example.EasyApply.common.ApiException;
import com.example.EasyApply.common.ErrorCodes;
import com.example.EasyApply.common.OutboundHttp;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestTemplate;

import java.time.Duration;

/** Rewrites cover letters with an LLM through OpenRouter. Upstream error details are logged, never returned. */
@Service
public class OpenRouterMotivationService {

    private static final Logger log = LoggerFactory.getLogger(OpenRouterMotivationService.class);
    private static final String CHAT_URL = "https://openrouter.ai/api/v1/chat/completions";
    public static final int MAX_LETTER_CHARS = 20_000;

    private final RestTemplate restTemplate = OutboundHttp.restTemplate(Duration.ofSeconds(10), Duration.ofSeconds(90));
    private final ObjectMapper objectMapper = new ObjectMapper();

    @Value("${easyapply.openrouter.api-key:}")
    private String apiKey;

    @Value("${easyapply.openrouter.model:openai/gpt-4o-mini}")
    private String model;

    @Value("${easyapply.openrouter.referer:http://localhost:4200}")
    private String referer;

    @Value("${easyapply.openrouter.app-title:EasyApply}")
    private String appTitle;

    public boolean isConfigured() {
        return apiKey != null && !apiKey.isBlank();
    }

    public String customize(CustomizeMotivationRequest request) {
        if (!isConfigured()) {
            throw ApiException.unavailable(ErrorCodes.AI_NOT_CONFIGURED, "AI rewriting isn't available right now.");
        }
        String draft = request.getLetter() != null ? request.getLetter().trim() : "";
        if (draft.isBlank()) {
            throw ApiException.badRequest(ErrorCodes.VALIDATION_FAILED, "Write a draft letter first.");
        }
        if (draft.length() > MAX_LETTER_CHARS) {
            throw ApiException.badRequest(ErrorCodes.VALIDATION_FAILED, "Your letter is too long to rewrite (max 20,000 characters).");
        }

        ObjectNode body = objectMapper.createObjectNode();
        body.put("model", model);
        body.put("temperature", 0.7);
        body.put("max_tokens", 1200);
        ArrayNode messages = body.putArray("messages");
        messages.addObject()
                .put("role", "system")
                .put("content", request.isJobMode() ? jobSystemPrompt() : companySystemPrompt());
        messages.addObject()
                .put("role", "user")
                .put("content", request.isJobMode() ? jobUserPrompt(request, draft) : companyUserPrompt(request, draft));

        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.setBearerAuth(apiKey.trim());
        headers.set("HTTP-Referer", referer);
        headers.set("X-Title", appTitle);

        try {
            String response = restTemplate.postForEntity(
                    CHAT_URL, new HttpEntity<>(objectMapper.writeValueAsString(body), headers), String.class).getBody();
            JsonNode content = objectMapper.readTree(response == null ? "{}" : response)
                    .path("choices").path(0).path("message").path("content");
            if (content.isMissingNode() || content.asText("").isBlank()) {
                log.warn("OpenRouter returned an empty completion");
                throw ApiException.upstream(ErrorCodes.AI_ERROR, "The AI returned an empty letter. Please try again.");
            }
            return stripCodeFences(content.asText().trim());
        } catch (HttpStatusCodeException e) {
            int status = e.getStatusCode().value();
            log.warn("OpenRouter request failed: HTTP {} {}", status, abbreviate(e.getResponseBodyAsString()));
            if (status == 401 || status == 403) {
                throw ApiException.unavailable(ErrorCodes.AI_NOT_CONFIGURED, "AI rewriting isn't available right now.");
            }
            if (status == 402 || status == 429) {
                throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, ErrorCodes.AI_ERROR,
                        "The AI is busy right now. Please try again in a minute.");
            }
            throw ApiException.upstream(ErrorCodes.AI_ERROR, "The AI couldn't rewrite your letter right now. Please try again.");
        } catch (ResourceAccessException e) {
            log.warn("OpenRouter unreachable: {}", e.getMessage());
            throw ApiException.upstream(ErrorCodes.AI_ERROR, "The AI took too long to answer. Please try again.");
        } catch (ApiException e) {
            throw e;
        } catch (Exception e) {
            log.warn("OpenRouter response could not be read: {}", e.getMessage());
            throw ApiException.upstream(ErrorCodes.AI_ERROR, "The AI couldn't rewrite your letter right now. Please try again.");
        }
    }

    private static String companySystemPrompt() {
        return """
                You rewrite job-application motivation / cover letters for bulk email outreach.
                The same letter is sent to many companies. Keywords define the domain/field; the company name is filled in per recipient later.
                Rules:
                - Write ONE general letter that fits any company in that domain — no company-specific claims, products, or named employers.
                - Frame interest around the domain/keywords (role, industry, or field), not a single employer.
                - Keep the placeholders {{company}} and {{name}} exactly as written. If the draft uses the older tokens companyName or [Your Name], write {{company}} and {{name}} instead.
                - Address the hiring team at {{company}} in a reusable way (e.g. "Dear hiring team at {{company}},").
                - Sign the letter with {{name}}.
                - Output only the letter body — no subject line, no markdown fences, no preamble, no commentary.
                - Prefer clear, sincere, concise professional prose (roughly 150–280 words unless the draft is shorter).
                - Write in the same language as the draft.
                - Preserve HTML if the draft uses HTML; otherwise use plain text with newlines.
                - Do not invent specific employers, metrics, or credentials that are not in the draft or notes.
                """;
    }

    private static String jobSystemPrompt() {
        return """
                You rewrite job-application motivation / cover letters for ONE specific job posting at ONE company.
                Each letter is unique to that role and employer — not a reusable multi-company template.
                Rules:
                - Write specifically for the given job title and company (use their real names in the letter).
                - If a job description is provided, mirror its priorities and language lightly — do not copy large passages.
                - Keep only the placeholder {{name}} for the applicant's name (write {{name}} if the draft uses [Your Name]). Do not invent other placeholders.
                - Do not invent metrics or credentials that are not in the draft, notes, or job description.
                - Address the hiring team at the named company (e.g. "Dear hiring team at Acme,").
                - Output only the letter body — no subject line, no markdown fences, no preamble, no commentary.
                - Prefer clear, sincere, concise professional prose (roughly 150–280 words unless the draft is shorter).
                - Write in the same language as the draft.
                - Preserve HTML if the draft uses HTML; otherwise use plain text with newlines.
                """;
    }

    private static String companyUserPrompt(CustomizeMotivationRequest request, String draft) {
        StringBuilder sb = new StringBuilder();
        sb.append("Rewrite this motivation letter so it can be sent to many companies in the same domain.\n");
        sb.append("Personalization is only via the {{company}} and {{name}} placeholders.\n\n");
        if (notBlank(request.getKeywords())) {
            sb.append("Domain (from campaign keywords): ").append(cap(request.getKeywords(), 500)).append('\n');
            sb.append("Tailor the letter to this domain/field in general terms.\n");
        }
        if (notBlank(request.getTone())) {
            sb.append("Desired tone: ").append(cap(request.getTone(), 100)).append('\n');
        }
        if (notBlank(request.getNotes())) {
            sb.append("Extra instructions: ").append(cap(request.getNotes(), 1000)).append('\n');
        }
        sb.append("\nDraft:\n").append(draft);
        return sb.toString();
    }

    private static String jobUserPrompt(CustomizeMotivationRequest request, String draft) {
        StringBuilder sb = new StringBuilder();
        sb.append("Rewrite this motivation letter for THIS specific job application only.\n");
        sb.append("Use the real job title and company name in the letter. Keep only {{name}} as a placeholder.\n\n");
        if (notBlank(request.getJobTitle())) {
            sb.append("Job title: ").append(cap(request.getJobTitle(), 300)).append('\n');
        } else if (notBlank(request.getKeywords())) {
            sb.append("Job title (from search keywords): ").append(cap(request.getKeywords(), 300)).append('\n');
        }
        if (notBlank(request.getCompanyName())) {
            sb.append("Company: ").append(cap(request.getCompanyName(), 300)).append('\n');
        }
        if (notBlank(request.getJobLocation())) {
            sb.append("Job location: ").append(cap(request.getJobLocation(), 300)).append('\n');
        }
        if (notBlank(request.getJobUrl())) {
            sb.append("Job URL: ").append(cap(request.getJobUrl(), 500)).append('\n');
        }
        if (notBlank(request.getJobDescription())) {
            sb.append("Job description excerpt (use for relevance only):\n")
                    .append(cap(request.getJobDescription(), 5000)).append("\n\n");
        }
        if (notBlank(request.getKeywords())) {
            sb.append("Search keywords: ").append(cap(request.getKeywords(), 500)).append('\n');
        }
        if (notBlank(request.getTone())) {
            sb.append("Desired tone: ").append(cap(request.getTone(), 100)).append('\n');
        }
        if (notBlank(request.getNotes())) {
            sb.append("Extra instructions: ").append(cap(request.getNotes(), 1000)).append('\n');
        }
        sb.append("\nDraft:\n").append(draft);
        return sb.toString();
    }

    private static boolean notBlank(String s) {
        return s != null && !s.isBlank();
    }

    private static String cap(String value, int max) {
        String trimmed = value.trim();
        return trimmed.length() <= max ? trimmed : trimmed.substring(0, max);
    }

    private static String abbreviate(String value) {
        if (value == null) {
            return "";
        }
        return value.length() <= 300 ? value : value.substring(0, 300) + "…";
    }

    static String stripCodeFences(String text) {
        String t = text.trim();
        if (t.startsWith("```")) {
            int firstNl = t.indexOf('\n');
            if (firstNl > 0) {
                t = t.substring(firstNl + 1);
            }
            if (t.endsWith("```")) {
                t = t.substring(0, t.length() - 3).trim();
            }
        }
        return t;
    }
}
