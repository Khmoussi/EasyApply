package com.example.EasyApply;

import com.example.EasyApply.auth.GmailCredentialService;
import com.example.EasyApply.auth.JpaOAuth2AuthorizedClientService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import jakarta.mail.Session;
import jakarta.mail.internet.MimeMessage;
import jakarta.mail.internet.MimeMultipart;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClient;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.core.OAuth2AccessToken;
import org.springframework.security.oauth2.core.OAuth2RefreshToken;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.oauth2Login;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * End-to-end API flows against a real Postgres (Flyway migrations included), a fake Gmail API and a local
 * company website. Skipped when Docker is not available.
 */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(properties = {
        "spring.security.oauth2.client.registration.google.client-id=test-client",
        "spring.security.oauth2.client.registration.google.client-secret=test-secret",
        "easyapply.security.token-encryption-key=integration-test-passphrase-0123456789",
        "easyapply.mail.send-delay-ms=0",
        "easyapply.mail.dispatch-initial-delay-ms=0",
        "easyapply.mail.dispatch-interval-ms=200",
        "easyapply.scraper.allow-private-networks=true",
        "easyapply.frontend-url=http://localhost:4200",
})
@AutoConfigureMockMvc
@DirtiesContext // close the app (and its background dispatcher) before the database container stops
class ApiIntegrationTest {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:15");

    static final FakeGoogle GOOGLE = FakeGoogle.start();
    static final HttpServer COMPANY_SITE = companySite();

    private static final byte[] PDF = "%PDF-1.4\n% test cv\n".getBytes(StandardCharsets.US_ASCII);

    @DynamicPropertySource
    static void endpoints(DynamicPropertyRegistry registry) {
        registry.add("easyapply.mail.gmail-api-base-url", GOOGLE::baseUrl);
        registry.add("easyapply.google.revoke-url", () -> GOOGLE.baseUrl() + "/revoke");
    }

    @AfterAll
    static void stopServers() {
        GOOGLE.server.stop(0);
        COMPANY_SITE.stop(0);
    }

    @Autowired
    MockMvc mvc;
    @Autowired
    ObjectMapper json;
    @Autowired
    JpaOAuth2AuthorizedClientService authorizedClients;
    @Autowired
    ClientRegistrationRepository registrations;
    @Autowired
    JdbcTemplate jdbc;

    @BeforeEach
    void resetFakes() {
        GOOGLE.sent.clear();
        GOOGLE.revoked.clear();
    }

    // ------------------------------------------------------------------ tests

    @Test
    void anonymousCallersGetJsonErrors() throws Exception {
        mvc.perform(get("/easyapply/auth/me"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.authenticated").value(false));
        mvc.perform(get("/easyapply/campaigns"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
        mvc.perform(get("/easyapply/billing/config"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.configured").value(false))
                .andExpect(jsonPath("$.plans.length()").value(3));
    }

    @Test
    void stateChangingRequestsNeedTheAjaxHeader() throws Exception {
        RequestPostProcessor alice = user("sub-csrf", "csrf@acme-test.dev");
        mvc.perform(post("/easyapply/campaigns").with(alice).contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("CSRF_CHECK_FAILED"));
        mvc.perform(ajax(post("/easyapply/campaigns")).with(alice).header("Origin", "https://evil.example")
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isForbidden());
    }

    @Test
    void meReportsTheGmailConnectionAndTheTrial() throws Exception {
        RequestPostProcessor bob = user("sub-me", "Bob@Acme-Test.dev");

        mvc.perform(get("/easyapply/auth/me").with(bob))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.authenticated").value(true))
                .andExpect(jsonPath("$.email").value("bob@acme-test.dev"))
                .andExpect(jsonPath("$.gmailConnected").value(false));

        connectGmail("sub-me");

        mvc.perform(get("/easyapply/auth/me").with(bob)).andExpect(jsonPath("$.gmailConnected").value(true));
        mvc.perform(get("/easyapply/billing/usage").with(bob))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.plan").value("TRIAL"))
                .andExpect(jsonPath("$.status").value("TRIALING"))
                .andExpect(jsonPath("$.sendsLimit").value(30))
                .andExpect(jsonPath("$.canUseProduct").value(true));
    }

    @Test
    void aCampaignIsSentInTheBackgroundThroughGmail() throws Exception {
        RequestPostProcessor alice = user("sub-send", "alice@acme-test.dev");
        connectGmail("sub-send");
        mvc.perform(ajax(multipart(org.springframework.http.HttpMethod.PUT, "/easyapply/profile/cv")
                        .file(new MockMultipartFile("file", "Alice CV.pdf", "application/pdf", PDF))).with(alice))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.filename").value("Alice CV.pdf"));

        JsonNode created = createCampaign(alice, Map.of(
                "mode", "JOBS",
                "subject", "Application: {{jobTitle}} at {{company}}",
                "body", "Hello {{company}},\n\nI would love to join as {{jobTitle}}.\n\n{{name}}",
                "senderName", "Alice Martin",
                "attachment", "SAVED_CV",
                "recipients", List.of(
                        Map.of("email", "Jobs Team <jobs@acme-robotics.fr>", "companyName", "Acme Robotics",
                                "jobTitle", "Backend Engineer"),
                        Map.of("email", "JOBS@acme-robotics.fr"),
                        Map.of("email", "hr@globex.io"))));
        assertThat(created.path("totalCount").asInt()).isEqualTo(2);

        JsonNode done = waitForCampaign(alice, created.path("id").asLong(), "COMPLETED");
        assertThat(done.path("campaign").path("sentCount").asInt()).isEqualTo(2);
        assertThat(done.path("recipients").findValuesAsText("status")).containsOnly("SENT");

        assertThat(GOOGLE.sent).hasSize(2);
        FakeGoogle.Received first = GOOGLE.sent.get(0);
        assertThat(first.authorization()).isEqualTo("Bearer access-sub-send");
        assertThat(first.message().getHeader("To", ",")).isEqualTo("jobs@acme-robotics.fr");
        assertThat(first.message().getSubject()).isEqualTo("Application: Backend Engineer at Acme Robotics");
        String firstText = textOf(first.message());
        assertThat(firstText).contains("Hello Acme Robotics,").contains("Alice Martin");
        assertThat(attachmentName(first.message())).isEqualTo("Alice CV.pdf");
        assertThat(GOOGLE.sent.get(1).message().getSubject()).isEqualTo("Application: open position at Globex");

        mvc.perform(get("/easyapply/billing/usage").with(alice)).andExpect(jsonPath("$.sendsUsed").value(2));
        mvc.perform(ajax(post("/easyapply/contacts/last-sent")).with(alice).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"emails\":[\"jobs@acme-robotics.fr\",\"nobody@else.io\"]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.lastSent['jobs@acme-robotics.fr']").exists())
                .andExpect(jsonPath("$.lastSent['nobody@else.io']").doesNotExist());
        mvc.perform(get("/easyapply/campaigns").with(alice))
                .andExpect(jsonPath("$.items[0].id").value(created.path("id").asLong()))
                .andExpect(jsonPath("$.totalItems").value(1));
    }

    @Test
    void gmailErrorsFailOneRecipientOrPauseTheCampaign() throws Exception {
        RequestPostProcessor carol = user("sub-errors", "carol@acme-test.dev");
        connectGmail("sub-errors");

        JsonNode rejected = createCampaign(carol, Map.of(
                "subject", "Hello {{company}}", "body", "Hi",
                "recipients", List.of(Map.of("email", "reject@acme-robotics.fr"), Map.of("email", "ok@acme-robotics.fr"))));
        JsonNode finished = waitForCampaign(carol, rejected.path("id").asLong(), "COMPLETED");
        assertThat(finished.path("campaign").path("sentCount").asInt()).isEqualTo(1);
        assertThat(finished.path("campaign").path("failedCount").asInt()).isEqualTo(1);
        assertThat(finished.path("recipients").get(0).path("status").asText()).isEqualTo("FAILED");
        assertThat(finished.path("recipients").get(0).path("error").asText()).contains("Invalid To header");

        Instant retryAt = Instant.now().plus(2, ChronoUnit.HOURS).truncatedTo(ChronoUnit.SECONDS);
        GOOGLE.retryAfter = retryAt;
        JsonNode limited = createCampaign(carol, Map.of(
                "subject", "Hello", "body", "Hi", "recipients", List.of(Map.of("email", "ratelimit@acme-robotics.fr"))));
        JsonNode paused = waitForCampaign(carol, limited.path("id").asLong(), "PAUSED");
        assertThat(paused.path("campaign").path("pauseReason").asText()).isEqualTo("RATE_LIMITED");
        assertThat(Instant.parse(paused.path("campaign").path("resumeAt").asText())).isEqualTo(retryAt);
        assertThat(paused.path("recipients").get(0).path("status").asText()).isEqualTo("PENDING");

        mvc.perform(get("/easyapply/billing/usage").with(carol)).andExpect(jsonPath("$.sendsUsed").value(1));

        mvc.perform(ajax(post("/easyapply/campaigns/" + limited.path("id").asLong() + "/cancel")).with(carol))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CANCELED"));
    }

    @Test
    void campaignsAreValidatedBeforeTheyAreQueued() throws Exception {
        RequestPostProcessor dave = user("sub-validate", "dave@acme-test.dev");
        Map<String, Object> valid = Map.of("subject", "Hi", "body", "Hello", "recipients", List.of(Map.of("email", "a@acme.io")));

        mvc.perform(ajax(post("/easyapply/campaigns")).with(dave).contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(valid)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("GMAIL_REAUTH_REQUIRED"));

        connectGmail("sub-validate");

        mvc.perform(ajax(post("/easyapply/campaigns")).with(dave).contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("subject", "Hi", "body", "Hello",
                                "recipients", List.of(Map.of("email", "nope"), Map.of("email", "ok@acme.io"))))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.invalidEmails[0]").value("nope"));

        mvc.perform(ajax(post("/easyapply/campaigns")).with(dave).contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("subject", "Hi {{firstName}}", "body", "Hello",
                                "recipients", List.of(Map.of("email", "ok@acme.io"))))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.unknownPlaceholders[0]").value("{{firstName}}"));

        List<Map<String, Object>> tooMany = new ArrayList<>();
        for (int i = 0; i < 31; i++) {
            tooMany.add(Map.of("email", "person" + i + "@acme.io"));
        }
        mvc.perform(ajax(post("/easyapply/campaigns")).with(dave).contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("subject", "Hi", "body", "Hello", "recipients", tooMany))))
                .andExpect(status().isPaymentRequired())
                .andExpect(jsonPath("$.code").value("QUOTA_EXCEEDED"))
                .andExpect(jsonPath("$.requested").value(31))
                .andExpect(jsonPath("$.remaining").value(30));
    }

    @Test
    void scrapingFindsTheContactEmailAndSavesItToTheLibrary() throws Exception {
        RequestPostProcessor erin = user("sub-scrape", "erin@acme-test.dev");
        String site = "http://127.0.0.1:" + COMPANY_SITE.getAddress().getPort();

        mvc.perform(ajax(post("/scrap/getEmails")).with(erin).contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "keywords", List.of("robotics"),
                                "companies", List.of(Map.of("name", "Acme Robotics", "website", site),
                                        Map.of("name", "Broken", "website", "not a url"))))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.results[0].status").value("FOUND"))
                .andExpect(jsonPath("$.results[0].email").value("careers@acme-robotics.fr"))
                .andExpect(jsonPath("$.results[1].status").value("INVALID_URL"))
                .andExpect(jsonPath("$.savedToLibrary").value(1));

        mvc.perform(get("/easyapply/contacts").with(erin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].email").value("careers@acme-robotics.fr"))
                .andExpect(jsonPath("$.items[0].companyName").value("Acme Robotics"));

        MvcResult csv = mvc.perform(get("/easyapply/contacts/export.csv").with(erin)).andExpect(status().isOk()).andReturn();
        assertThat(csv.getResponse().getContentAsString(StandardCharsets.UTF_8)).contains("careers@acme-robotics.fr");
    }

    @Test
    void usersCanExportAndDeleteTheirData() throws Exception {
        RequestPostProcessor frank = user("sub-delete", "frank@acme-test.dev");
        connectGmail("sub-delete");
        mvc.perform(ajax(multipart(org.springframework.http.HttpMethod.PUT, "/easyapply/profile/cv")
                        .file(new MockMultipartFile("file", "cv.pdf", "application/pdf", PDF))).with(frank))
                .andExpect(status().isOk());
        JsonNode campaign = createCampaign(frank, Map.of(
                "subject", "Hi", "body", "Hello", "recipients", List.of(Map.of("email", "jobs@initech.io"))));
        waitForCampaign(frank, campaign.path("id").asLong(), "COMPLETED");

        MvcResult export = mvc.perform(get("/easyapply/account/export").with(frank))
                .andExpect(status().isOk())
                .andReturn();
        assertThat(export.getResponse().getHeader(HttpHeaders.CONTENT_DISPOSITION)).startsWith("attachment");
        JsonNode data = json.readTree(export.getResponse().getContentAsByteArray());
        assertThat(data.path("account").path("email").asText()).isEqualTo("frank@acme-test.dev");
        assertThat(data.path("campaigns")).hasSize(1);
        assertThat(data.path("savedCv").path("filename").asText()).isEqualTo("cv.pdf");
        assertThat(data.toString()).doesNotContain("access-sub-delete").doesNotContain("refresh-sub-delete");

        mvc.perform(ajax(post("/easyapply/account/delete")).with(frank).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"confirmEmail\":\"someone-else@acme-test.dev\"}"))
                .andExpect(status().isBadRequest());

        Long userId = jdbc.queryForObject("select id from app_users where google_sub = 'sub-delete'", Long.class);
        mvc.perform(ajax(post("/easyapply/account/delete")).with(frank).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"confirmEmail\":\"Frank@acme-test.dev\"}"))
                .andExpect(status().isNoContent());

        assertThat(count("select count(*) from app_users where id = ?", userId)).isZero();
        assertThat(count("select count(*) from campaigns where user_id = ?", userId)).isZero();
        assertThat(count("select count(*) from user_documents where user_id = ?", userId)).isZero();
        assertThat(count("select count(*) from subscriptions where user_id = ?", userId)).isZero();
        assertThat(count("select count(*) from oauth_credentials where principal_name = ?", "sub-delete")).isZero();
        long deadline = System.currentTimeMillis() + 5000;
        while (GOOGLE.revoked.isEmpty() && System.currentTimeMillis() < deadline) {
            Thread.sleep(50);
        }
        assertThat(GOOGLE.revoked).containsExactly("token=refresh-sub-delete");
    }

    @Test
    void aNewGoogleAccountCannotTakeOverAnExistingEmail() throws Exception {
        mvc.perform(get("/easyapply/auth/me").with(user("sub-original", "shared@acme-test.dev")))
                .andExpect(jsonPath("$.authenticated").value(true));
        mvc.perform(get("/easyapply/campaigns").with(user("sub-impostor", "shared@acme-test.dev")))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ACCOUNT_CONFLICT"));
    }

    // ------------------------------------------------------------------ helpers

    private static RequestPostProcessor user(String sub, String email) {
        return oauth2Login().attributes(attributes -> {
            attributes.put("sub", sub);
            attributes.put("email", email);
            attributes.put("name", "Test " + sub);
            attributes.put("email_verified", true);
        });
    }

    private static MockHttpServletRequestBuilder ajax(MockHttpServletRequestBuilder request) {
        return request.header("X-Requested-With", "XMLHttpRequest");
    }

    private void connectGmail(String sub) {
        ClientRegistration google = registrations.findByRegistrationId(GmailCredentialService.REGISTRATION_ID);
        Instant now = Instant.now();
        OAuth2AccessToken access = new OAuth2AccessToken(OAuth2AccessToken.TokenType.BEARER, "access-" + sub,
                now, now.plusSeconds(3600), Set.of("openid", "email", "profile", GmailCredentialService.GMAIL_SEND_SCOPE));
        OAuth2RefreshToken refresh = new OAuth2RefreshToken("refresh-" + sub, now);
        authorizedClients.saveAuthorizedClient(new OAuth2AuthorizedClient(google, sub, access, refresh),
                new TestingAuthenticationToken(sub, null));
    }

    private JsonNode createCampaign(RequestPostProcessor user, Map<String, Object> body) throws Exception {
        MvcResult result = mvc.perform(ajax(post("/easyapply/campaigns")).with(user)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(body)))
                .andExpect(status().isCreated())
                .andReturn();
        return json.readTree(result.getResponse().getContentAsByteArray());
    }

    private JsonNode waitForCampaign(RequestPostProcessor user, long id, String... statuses) throws Exception {
        long deadline = System.currentTimeMillis() + 20_000;
        while (true) {
            MvcResult result = mvc.perform(get("/easyapply/campaigns/" + id).with(user)).andExpect(status().isOk()).andReturn();
            JsonNode detail = json.readTree(result.getResponse().getContentAsByteArray());
            String status = detail.path("campaign").path("status").asText();
            if (Arrays.asList(statuses).contains(status)) {
                return detail;
            }
            if (System.currentTimeMillis() > deadline) {
                throw new AssertionError("Campaign " + id + " is still " + status + ": " + detail);
            }
            Thread.sleep(100);
        }
    }

    private long count(String sql, Object arg) {
        Long n = jdbc.queryForObject(sql, Long.class, arg);
        return n == null ? 0 : n;
    }

    private static String textOf(MimeMessage message) throws Exception {
        MimeMultipart mixed = (MimeMultipart) message.getContent();
        MimeMultipart alternative = (MimeMultipart) mixed.getBodyPart(0).getContent();
        return alternative.getBodyPart(0).getContent().toString();
    }

    private static String attachmentName(MimeMessage message) throws Exception {
        MimeMultipart mixed = (MimeMultipart) message.getContent();
        return mixed.getBodyPart(1).getFileName();
    }

    /** A company website: the email is on the contact page linked from the homepage. */
    private static HttpServer companySite() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
            server.createContext("/", exchange -> {
                String path = exchange.getRequestURI().getPath();
                if (path.equals("/")) {
                    respond(exchange, 200, "text/html; charset=utf-8",
                            "<html><body><h1>Acme Robotics</h1><a href=\"/contact\">Contact us</a></body></html>");
                } else if (path.equals("/contact")) {
                    respond(exchange, 200, "text/html; charset=utf-8",
                            "<html><body><a href=\"mailto:careers@acme-robotics.fr\">Write to us</a></body></html>");
                } else {
                    respond(exchange, 404, "text/plain", "not found");
                }
            });
            server.start();
            return server;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static void respond(HttpExchange exchange, int status, String contentType, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", contentType);
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }

    /** Gmail's send endpoint and Google's token revocation endpoint. */
    static final class FakeGoogle {

        record Received(String authorization, MimeMessage message) {
        }

        final HttpServer server;
        final List<Received> sent = new CopyOnWriteArrayList<>();
        final List<String> revoked = new CopyOnWriteArrayList<>();
        volatile Instant retryAfter = Instant.now().plus(1, ChronoUnit.HOURS);

        private FakeGoogle(HttpServer server) {
            this.server = server;
        }

        static FakeGoogle start() {
            try {
                HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
                FakeGoogle fake = new FakeGoogle(server);
                server.createContext("/upload/gmail/v1/users/me/messages/send", fake::send);
                server.createContext("/revoke", fake::revoke);
                server.start();
                return fake;
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }

        String baseUrl() {
            return "http://127.0.0.1:" + server.getAddress().getPort();
        }

        private void send(HttpExchange exchange) throws IOException {
            byte[] body = exchange.getRequestBody().readAllBytes();
            try {
                MimeMessage message = new MimeMessage(Session.getInstance(new Properties()), new ByteArrayInputStream(body));
                String to = message.getHeader("To", ",");
                if (to.contains("reject")) {
                    respond(exchange, 400, "application/json",
                            "{\"error\":{\"code\":400,\"message\":\"Invalid To header\",\"errors\":[{\"reason\":\"invalidArgument\"}]}}");
                } else if (to.contains("ratelimit")) {
                    respond(exchange, 429, "application/json",
                            "{\"error\":{\"code\":429,\"message\":\"User-rate limit exceeded.  Retry after " + retryAfter
                                    + "\",\"errors\":[{\"reason\":\"rateLimitExceeded\"}]}}");
                } else {
                    sent.add(new Received(exchange.getRequestHeaders().getFirst("Authorization"), message));
                    respond(exchange, 200, "application/json", "{\"id\":\"msg-" + sent.size() + "\",\"threadId\":\"t\"}");
                }
            } catch (jakarta.mail.MessagingException e) {
                respond(exchange, 400, "application/json", "{\"error\":{\"code\":400,\"message\":\"bad message\"}}");
            }
        }

        private void revoke(HttpExchange exchange) throws IOException {
            revoked.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            respond(exchange, 200, "application/json", "{}");
        }
    }
}
