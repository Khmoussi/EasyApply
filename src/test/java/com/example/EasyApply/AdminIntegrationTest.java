package com.example.EasyApply;

import com.example.EasyApply.ApiIntegrationTest.FakeGoogle;
import com.example.EasyApply.Services.BillingService;
import com.example.EasyApply.auth.GmailCredentialService;
import com.example.EasyApply.auth.JpaOAuth2AuthorizedClientService;
import com.example.EasyApply.domain.Subscription;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.stripe.Stripe;
import com.stripe.net.Webhook;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClient;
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

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

import static com.example.EasyApply.ApiIntegrationTest.ajax;
import static com.example.EasyApply.ApiIntegrationTest.user;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** The admin area against a real Postgres, a fake Stripe API and a fake Gmail. Skipped when Docker is not available. */
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest(properties = {
        "spring.security.oauth2.client.registration.google.client-id=test-client",
        "spring.security.oauth2.client.registration.google.client-secret=test-secret",
        "easyapply.security.token-encryption-key=integration-test-passphrase-0123456789",
        "easyapply.admin.emails= Boss@Acme-Test.dev , second-admin@acme-test.dev",
        "easyapply.stripe.secret-key=sk_test_admin",
        "easyapply.stripe.webhook-secret=whsec_admin",
        "easyapply.stripe.price-starter=price_starter",
        "easyapply.stripe.price-pro=price_pro",
        "easyapply.mail.send-delay-ms=0",
        "easyapply.mail.dispatch-initial-delay-ms=0",
        "easyapply.mail.dispatch-interval-ms=200",
        "easyapply.frontend-url=http://localhost:4200",
})
@AutoConfigureMockMvc
@DirtiesContext
class AdminIntegrationTest {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:15");

    static final FakeGoogle GOOGLE = FakeGoogle.start();
    static final FakeStripe STRIPE = FakeStripe.start();

    @DynamicPropertySource
    static void endpoints(DynamicPropertyRegistry registry) {
        registry.add("easyapply.mail.gmail-api-base-url", GOOGLE::baseUrl);
        registry.add("easyapply.google.revoke-url", () -> GOOGLE.baseUrl() + "/revoke");
        Stripe.overrideApiBase(STRIPE.baseUrl());
    }

    @AfterAll
    static void stopServers() {
        Stripe.overrideApiBase(Stripe.LIVE_API_BASE);
        GOOGLE.server.stop(0);
        STRIPE.server.stop(0);
    }

    @Autowired
    MockMvc mvc;
    @Autowired
    ObjectMapper json;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    BillingService billingService;
    @Autowired
    JpaOAuth2AuthorizedClientService authorizedClients;
    @Autowired
    ClientRegistrationRepository registrations;

    private final RequestPostProcessor boss = user("sub-boss", "boss@acme-test.dev");

    @BeforeEach
    void emptyDatabase() throws Exception {
        jdbc.execute("truncate app_users, subscriptions, usage_counters, campaigns, campaign_recipients, admin_actions, "
                + "oauth_credentials, user_contacts restart identity cascade");
        STRIPE.reset();
        signIn(boss);
    }

    // ------------------------------------------------------------------ access

    @Test
    void onlyListedAccountsGetIn() throws Exception {
        long target = signUp("sub-target", "target@acme-test.dev");
        RequestPostProcessor visitor = user("sub-visitor", "visitor@acme-test.dev");

        mvc.perform(get("/easyapply/admin/overview")).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
        for (MockHttpServletRequestBuilder request : List.of(
                get("/easyapply/admin/overview"), get("/easyapply/admin/users"), get("/easyapply/admin/users/" + target),
                get("/easyapply/admin/campaigns"), get("/easyapply/admin/activity"), get("/easyapply/admin/nothing-here"),
                body(put("/easyapply/admin/users/" + target + "/plan"), Map.of("plan", "PRO")),
                ajax(delete("/easyapply/admin/users/" + target + "/plan")),
                body(post("/easyapply/admin/users/" + target + "/suspend"), Map.of("reason", "x")),
                body(post("/easyapply/admin/users/" + target + "/delete"), Map.of("confirmEmail", "target@acme-test.dev")))) {
            mvc.perform(request.with(visitor)).andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value("FORBIDDEN"));
        }
        assertThat(jdbc.queryForObject("select count(*) from admin_actions", Long.class)).isZero();
        assertThat(jdbc.queryForObject("select granted_plan from subscriptions where user_id = ?", String.class, target)).isNull();

        mvc.perform(get("/easyapply/auth/me").with(visitor)).andExpect(jsonPath("$.admin").doesNotExist());
        mvc.perform(get("/easyapply/auth/me").with(boss)).andExpect(jsonPath("$.admin").value(true));
        mvc.perform(get("/easyapply/admin/overview").with(boss)).andExpect(status().isOk());

        // Changes still need the header that other websites can't send.
        mvc.perform(delete("/easyapply/admin/users/" + target + "/plan").with(boss)).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("CSRF_CHECK_FAILED"));
    }

    // ------------------------------------------------------------------ plans

    @Test
    void proIsGivenForFreeAndTakenBack() throws Exception {
        RequestPostProcessor sofia = user("sub-sofia", "sofia@acme-test.dev");
        long id = signUp("sub-sofia", "sofia@acme-test.dev");
        JsonNode trial = usage(sofia);

        JsonNode given = json(body(put("/easyapply/admin/users/" + id + "/plan"),
                Map.of("plan", "PRO", "note", "  Beta tester  ")).with(boss), 200);
        assertThat(given.at("/user/plan").asText()).isEqualTo("PRO");
        assertThat(given.at("/user/access").asText()).isEqualTo("COMPLIMENTARY");
        assertThat(given.at("/user/accessEndsAt").isNull()).isTrue();
        assertThat(given.at("/user/usage/sendsLimit").asInt()).isEqualTo(1000);
        assertThat(given.at("/billing/grant/note").asText()).isEqualTo("Beta tester");
        assertThat(given.at("/billing/grant/by").asText()).isEqualTo("boss@acme-test.dev");
        assertThat(given.at("/billing/ownPlan").asText()).isEqualTo("TRIAL");
        assertThat(given.at("/history/0/action").asText()).isEqualTo("PLAN_GIVEN");

        JsonNode pro = usage(sofia);
        assertThat(pro.path("plan").asText()).isEqualTo("PRO");
        assertThat(pro.path("status").asText()).isEqualTo("ACTIVE");
        assertThat(pro.path("complimentary").asBoolean()).isTrue();
        assertThat(pro.path("companiesLimit").asInt()).isEqualTo(1000);
        assertThat(pro.path("trialDaysLeft").isNull()).isTrue();

        JsonNode removed = json(ajax(delete("/easyapply/admin/users/" + id + "/plan")).with(boss), 200);
        assertThat(removed.at("/user/access").asText()).isEqualTo("TRIAL");
        assertThat(removed.at("/history/0/action").asText()).isEqualTo("PLAN_REMOVED");
        assertThat(removed.at("/history/0/details/plan").asText()).isEqualTo("PRO");

        JsonNode back = usage(sofia);
        assertThat(back.path("plan").asText()).isEqualTo("TRIAL");
        assertThat(back.path("trialEndsAt")).isEqualTo(trial.path("trialEndsAt"));
        assertThat(back.path("complimentary").asBoolean()).isFalse();

        mvc.perform(ajax(delete("/easyapply/admin/users/" + id + "/plan")).with(boss)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ADMIN_CONFLICT"));
    }

    @Test
    void aFreePlanWithAnEndDateStopsByItself() throws Exception {
        RequestPostProcessor leo = user("sub-leo", "leo@acme-test.dev");
        long id = signUp("sub-leo", "leo@acme-test.dev");
        jdbc.update("update subscriptions set trial_ends_at = now() - interval '3 days' where user_id = ?", id);
        assertThat(usage(leo).path("canUseProduct").asBoolean()).isFalse();

        Instant until = Instant.now().plus(30, ChronoUnit.DAYS).truncatedTo(ChronoUnit.SECONDS);
        JsonNode given = json(body(put("/easyapply/admin/users/" + id + "/plan"),
                Map.of("plan", "STARTER", "expiresAt", until.toString())).with(boss), 200);
        assertThat(Instant.parse(given.at("/user/accessEndsAt").asText())).isEqualTo(until);
        JsonNode active = usage(leo);
        assertThat(active.path("canUseProduct").asBoolean()).isTrue();
        assertThat(active.path("plan").asText()).isEqualTo("STARTER");
        assertThat(Instant.parse(active.path("complimentaryUntil").asText())).isEqualTo(until);

        jdbc.update("update subscriptions set granted_until = now() - interval '1 minute' where user_id = ?", id);
        JsonNode over = usage(leo);
        assertThat(over.path("canUseProduct").asBoolean()).isFalse();
        assertThat(over.path("plan").asText()).isEqualTo("TRIAL");
        assertThat(over.path("status").asText()).isEqualTo("EXPIRED");
        assertThat(detail(id).at("/user/access").asText()).isEqualTo("TRIAL_ENDED");

        for (Map<String, Object> wrong : List.<Map<String, Object>>of(
                Map.of("plan", "PRO", "expiresAt", Instant.now().minusSeconds(5).toString()),
                Map.of("plan", "PRO", "expiresAt", Instant.now().plus(9999, ChronoUnit.DAYS).toString()),
                Map.of("plan", "TRIAL"), Map.of("plan", "GOLD"), Map.of("plan", ""),
                Map.of("plan", "PRO", "note", "x".repeat(301)))) {
            mvc.perform(body(put("/easyapply/admin/users/" + id + "/plan"), wrong).with(boss)).andExpect(status().isBadRequest());
        }
        mvc.perform(body(put("/easyapply/admin/users/999999/plan"), Map.of("plan", "PRO")).with(boss)).andExpect(status().isNotFound());
    }

    @Test
    void aPlanSetByHandInTheDatabaseCanBeRemovedToo() throws Exception {
        RequestPostProcessor mia = user("sub-mia", "mia@acme-test.dev");
        long id = signUp("sub-mia", "mia@acme-test.dev");
        jdbc.update("update subscriptions set plan = 'PRO', status = 'ACTIVE' where user_id = ?", id);

        JsonNode before = detail(id);
        assertThat(before.at("/user/access").asText()).isEqualTo("COMPLIMENTARY");
        assertThat(before.at("/billing/setByHand").asBoolean()).isTrue();
        assertThat(usage(mia).path("complimentary").asBoolean()).isTrue();

        JsonNode after = json(ajax(delete("/easyapply/admin/users/" + id + "/plan")).with(boss), 200);
        assertThat(after.at("/user/access").asText()).isEqualTo("TRIAL");
        assertThat(after.at("/history/0/details/plan").asText()).isEqualTo("PRO");
        assertThat(usage(mia).path("plan").asText()).isEqualTo("TRIAL");

        // Giving a smaller plan over one set by hand really is a downgrade.
        jdbc.update("update subscriptions set plan = 'PRO', status = 'ACTIVE' where user_id = ?", id);
        JsonNode starter = json(body(put("/easyapply/admin/users/" + id + "/plan"), Map.of("plan", "STARTER")).with(boss), 200);
        assertThat(starter.at("/user/plan").asText()).isEqualTo("STARTER");
        assertThat(usage(mia).path("sendsLimit").asInt()).isEqualTo(200);
    }

    @Test
    void stripeAndFreePlansNeverOverwriteEachOther() throws Exception {
        RequestPostProcessor nina = user("sub-nina", "nina@acme-test.dev");
        long id = signUp("sub-nina", "nina@acme-test.dev");
        STRIPE.put("sub_nina", id, "price_starter");
        webhook("customer.subscription.created", "sub_nina");
        assertThat(detail(id).at("/user/access").asText()).isEqualTo("PAID");
        assertThat(detail(id).at("/billing/priceUsd").asInt()).isEqualTo(29);

        mvc.perform(body(put("/easyapply/admin/users/" + id + "/plan"), Map.of("plan", "STARTER")).with(boss))
                .andExpect(status().isConflict());
        json(body(put("/easyapply/admin/users/" + id + "/plan"), Map.of("plan", "PRO")).with(boss), 200);

        webhook("invoice.paid", "sub_nina"); // the monthly renewal re-saves the subscription
        JsonNode detail = detail(id);
        assertThat(detail.at("/user/plan").asText()).isEqualTo("PRO");
        assertThat(detail.at("/user/access").asText()).isEqualTo("COMPLIMENTARY");
        assertThat(detail.at("/billing/ownPlan").asText()).isEqualTo("STARTER");
        assertThat(detail.at("/billing/paying").asBoolean()).isTrue();
        assertThat(usage(nina).path("plan").asText()).isEqualTo("PRO");

        JsonNode removed = json(ajax(delete("/easyapply/admin/users/" + id + "/plan")).with(boss), 200);
        assertThat(removed.at("/user/plan").asText()).isEqualTo("STARTER");
        assertThat(removed.at("/user/access").asText()).isEqualTo("PAID");
        assertThat(STRIPE.requests).noneMatch(r -> r.startsWith("POST") || r.startsWith("DELETE"));
        mvc.perform(ajax(delete("/easyapply/admin/users/" + id + "/plan")).with(boss)).andExpect(status().isConflict());
    }

    @Test
    void paidPlansEndThroughStripe() throws Exception {
        RequestPostProcessor omar = user("sub-omar", "omar@acme-test.dev");
        long id = signUp("sub-omar", "omar@acme-test.dev");
        mvc.perform(body(post("/easyapply/admin/users/" + id + "/subscription/cancel"), Map.of("when", "NOW")).with(boss))
                .andExpect(status().isConflict());

        STRIPE.put("sub_omar", id, "price_pro");
        webhook("customer.subscription.created", "sub_omar");

        JsonNode ending = json(body(post("/easyapply/admin/users/" + id + "/subscription/cancel"),
                Map.of("when", "PERIOD_END")).with(boss), 200);
        assertThat(STRIPE.requests).contains("POST /v1/subscriptions/sub_omar cancel_at_period_end=true");
        assertThat(ending.at("/user/access").asText()).isEqualTo("PAID");
        assertThat(ending.at("/billing/cancelAtPeriodEnd").asBoolean()).isTrue();
        assertThat(ending.at("/user/accessEndsAt").asText()).isEqualTo(FakeStripe.PERIOD_END.toString());
        assertThat(ending.at("/history/0/action").asText()).isEqualTo("SUBSCRIPTION_CANCEL_SCHEDULED");
        assertThat(ending.at("/billing/stripeUrl").asText()).isEqualTo("https://dashboard.stripe.com/test/customers/cus_sub_omar");
        assertThat(segments().path("leaving").asInt()).isEqualTo(1);

        JsonNode kept = json(ajax(post("/easyapply/admin/users/" + id + "/subscription/keep")).with(boss), 200);
        assertThat(kept.at("/billing/cancelAtPeriodEnd").asBoolean()).isFalse();
        assertThat(kept.at("/user/accessEndsAt").isNull()).isTrue();

        JsonNode ended = json(body(post("/easyapply/admin/users/" + id + "/subscription/cancel"), Map.of("when", "NOW")).with(boss), 200);
        assertThat(STRIPE.requests).contains("DELETE /v1/subscriptions/sub_omar");
        assertThat(ended.at("/user/access").asText()).isEqualTo("CANCELED");
        assertThat(usage(omar).path("canUseProduct").asBoolean()).isFalse();

        // After the paid plan, a free one works; Stripe's late events leave it alone.
        json(body(put("/easyapply/admin/users/" + id + "/plan"), Map.of("plan", "PRO")).with(boss), 200);
        webhook("customer.subscription.deleted", "sub_omar");
        assertThat(usage(omar).path("plan").asText()).isEqualTo("PRO");
        assertThat(usage(omar).path("canUseProduct").asBoolean()).isTrue();
    }

    @Test
    void aSubscriptionStripeNoLongerKnowsCanOnlyBeEndedNow() throws Exception {
        long id = signUp("sub-ghost", "ghost@acme-test.dev");
        jdbc.update("update subscriptions set plan = 'PRO', status = 'ACTIVE', stripe_subscription_id = 'sub_unknown', "
                + "stripe_customer_id = 'cus_unknown' where user_id = ?", id);

        mvc.perform(body(post("/easyapply/admin/users/" + id + "/subscription/cancel"), Map.of("when", "PERIOD_END")).with(boss))
                .andExpect(status().isConflict());
        assertThat(detail(id).at("/user/access").asText()).isEqualTo("PAID");

        json(body(post("/easyapply/admin/users/" + id + "/subscription/cancel"), Map.of("when", "NOW")).with(boss), 200);
        assertThat(detail(id).at("/user/access").asText()).isEqualTo("CANCELED");
    }

    @Test
    void trialsAreExtendedAndUsageStartsAgain() throws Exception {
        RequestPostProcessor rosa = user("sub-rosa", "rosa@acme-test.dev");
        long id = signUp("sub-rosa", "rosa@acme-test.dev");
        jdbc.update("update subscriptions set trial_ends_at = now() - interval '10 days' where user_id = ?", id);
        assertThat(usage(rosa).path("status").asText()).isEqualTo("EXPIRED");

        JsonNode extended = json(body(post("/easyapply/admin/users/" + id + "/trial"), Map.of("days", 7)).with(boss), 200);
        assertThat(extended.at("/user/access").asText()).isEqualTo("TRIAL");
        assertThat(usage(rosa).path("trialDaysLeft").asInt()).isEqualTo(7);
        json(body(post("/easyapply/admin/users/" + id + "/trial"), Map.of("days", 14)).with(boss), 200);
        assertThat(usage(rosa).path("trialDaysLeft").asInt()).isEqualTo(21);
        mvc.perform(body(post("/easyapply/admin/users/" + id + "/trial"), Map.of("days", 0)).with(boss)).andExpect(status().isBadRequest());

        mvc.perform(ajax(post("/easyapply/admin/users/" + id + "/usage/reset")).with(boss)).andExpect(status().isConflict());
        jdbc.update("update usage_counters set companies_used = 30, sends_used = 12, ai_used = 3 where user_id = ?", id);
        assertThat(detail(id).at("/user/usage/companiesUsed").asInt()).isEqualTo(30);
        JsonNode reset = json(ajax(post("/easyapply/admin/users/" + id + "/usage/reset")).with(boss), 200);
        assertThat(reset.at("/user/usage/companiesUsed").asInt()).isZero();
        assertThat(reset.at("/history/0/details/emails").asInt()).isEqualTo(12);
        assertThat(usage(rosa).path("companiesRemaining").asInt()).isEqualTo(30);
    }

    /** Every combination of trial, Stripe, hand-made and free plans: the SQL used for lists must agree with BillingService. */
    @Test
    void theListAgreesWithTheBillingRules() throws Exception {
        record Case(String plan, String status, String stripe, Integer trialDays, String granted, Integer grantDays) {
        }
        List<Case> cases = new ArrayList<>();
        for (String plan : List.of("TRIAL", "STARTER", "PRO")) {
            for (String status : List.of("TRIALING", "ACTIVE", "PAST_DUE", "CANCELED", "EXPIRED")) {
                for (String stripe : new String[]{null, "sub_x"}) {
                    for (Integer trialDays : new Integer[]{null, -2, 5}) {
                        cases.add(new Case(plan, status, stripe, trialDays, null, null));
                        for (String granted : List.of("STARTER", "PRO")) {
                            cases.add(new Case(plan, status, stripe, trialDays, granted, null));
                            cases.add(new Case(plan, status, stripe, trialDays, granted, -1));
                            cases.add(new Case(plan, status, stripe, trialDays, granted, 30));
                        }
                    }
                }
            }
        }
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        int n = 0;
        for (Case c : cases) {
            String key = "case" + n++;
            Long id = jdbc.queryForObject("insert into app_users (google_sub, email, name, created_at) values (?, ?, ?, ?) returning id",
                    Long.class, key, key + "@cases.dev", key, now);
            jdbc.update("""
                            insert into subscriptions (user_id, plan, status, stripe_subscription_id, trial_ends_at, updated_at, granted_plan, granted_until)
                            values (?, ?, ?, ?, ?, ?, ?, ?)
                            """, id, c.plan(), c.status(), c.stripe(), c.trialDays() == null ? null : now.plusDays(c.trialDays()), now,
                    c.granted(), c.grantDays() == null ? null : now.plusDays(c.grantDays()));
        }

        int checked = 0;
        for (int page = 0; checked < cases.size(); page++) {
            JsonNode items = json(get("/easyapply/admin/users?size=100&query=@cases.dev&page=" + page).with(boss), 200).at("/users/items");
            assertThat(items).isNotEmpty();
            for (JsonNode row : items) {
                Subscription sub = billingService.findByUserId(row.path("id").asLong());
                Case c = cases.get(Integer.parseInt(row.path("name").asText().substring(4)));
                boolean access = !Set.of("TRIAL_ENDED", "CANCELED").contains(row.path("access").asText());
                assertThat(row.path("plan").asText()).as("plan of %s", c).isEqualTo(billingService.effectivePlan(sub).name());
                assertThat(access).as("access of %s", c).isEqualTo(billingService.canUseProduct(sub));
                assertThat(row.path("complimentary").asBoolean()).as("free plan of %s", c).isEqualTo(billingService.isComplimentary(sub));
                checked++;
            }
        }
        assertThat(checked).isEqualTo(cases.size()).isEqualTo(630);
    }

    // ------------------------------------------------------------------ standing

    @Test
    void aSuspendedAccountIsLockedOutAndItsCampaignsStop() throws Exception {
        RequestPostProcessor spam = user("sub-spam", "spam@acme-test.dev");
        long id = signUp("sub-spam", "spam@acme-test.dev");
        connectGmail("sub-spam");
        GOOGLE.retryAfter = Instant.now().plus(2, ChronoUnit.HOURS);
        long campaign = json(body(post("/easyapply/campaigns"), Map.of("subject", "Hello", "body", "Hi",
                "recipients", List.of(Map.of("email", "ratelimit@initech.io")))).with(spam), 201).path("id").asLong();
        waitForStatus(campaign, "PAUSED"); // would resume by itself in two hours

        JsonNode suspended = json(body(post("/easyapply/admin/users/" + id + "/suspend"), Map.of("reason", "Mass mailing")).with(boss), 200);
        assertThat(suspended.at("/user/suspendedAt").isNull()).isFalse();
        assertThat(suspended.path("suspendedReason").asText()).isEqualTo("Mass mailing");
        assertThat(suspended.at("/campaigns/0/pauseReason").asText()).isEqualTo("ACCOUNT_SUSPENDED");
        assertThat(suspended.at("/campaigns/0/resumeAt").isNull()).isTrue();
        assertThat(segments().path("suspended").asInt()).isEqualTo(1);

        for (MockHttpServletRequestBuilder request : List.of(get("/easyapply/campaigns"), get("/easyapply/contacts"),
                ajax(post("/easyapply/campaigns/" + campaign + "/resume")), body(post("/easyapply/billing/checkout"), Map.of("plan", "PRO")))) {
            mvc.perform(request.with(spam)).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("ACCOUNT_SUSPENDED"));
        }
        mvc.perform(get("/easyapply/auth/me").with(spam)).andExpect(jsonPath("$.suspended").value(true));
        mvc.perform(get("/easyapply/billing/usage").with(spam)).andExpect(status().isOk());
        JsonNode export = json(get("/easyapply/account/export").with(spam), 200);
        assertThat(export.at("/account/suspendedReason").asText()).isEqualTo("Mass mailing");
        assertThat(export.at("/changesByOurTeam/0/action").asText()).isEqualTo("ACCOUNT_SUSPENDED");
        assertThat(export.toString()).doesNotContain("boss@acme-test.dev");
        // Queued by other means, it still isn't sent.
        jdbc.update("update campaigns set status = 'QUEUED' where id = ?", campaign);
        Thread.sleep(700);
        assertThat(jdbc.queryForObject("select status from campaigns where id = ?", String.class, campaign)).isEqualTo("QUEUED");

        mvc.perform(body(post("/easyapply/admin/users/" + id + "/suspend"), Map.of()).with(boss)).andExpect(status().isConflict());
        json(ajax(post("/easyapply/admin/users/" + id + "/restore")).with(boss), 200);
        mvc.perform(get("/easyapply/campaigns").with(spam)).andExpect(status().isOk());
        mvc.perform(get("/easyapply/auth/me").with(spam)).andExpect(jsonPath("$.suspended").doesNotExist());
    }

    @Test
    void adminsAreProtectedAndDeletingAnAccountErasesItFromTheLog() throws Exception {
        long second = signUp("sub-second", "second-admin@acme-test.dev");
        mvc.perform(body(post("/easyapply/admin/users/" + second + "/suspend"), Map.of()).with(boss)).andExpect(status().isConflict());
        mvc.perform(body(post("/easyapply/admin/users/" + second + "/delete"), Map.of("confirmEmail", "second-admin@acme-test.dev")).with(boss))
                .andExpect(status().isConflict());

        long id = signUp("sub-gone", "gone@acme-test.dev");
        STRIPE.put("sub_gone", id, "price_pro");
        webhook("customer.subscription.created", "sub_gone");
        json(ajax(body(post("/easyapply/admin/users/" + id + "/suspend"), Map.of("reason", "Asked by email"))).with(boss), 200);

        mvc.perform(body(post("/easyapply/admin/users/" + id + "/delete"), Map.of("confirmEmail", "someone@else.dev")).with(boss))
                .andExpect(status().isBadRequest());
        STRIPE.down = true;
        mvc.perform(body(post("/easyapply/admin/users/" + id + "/delete"), Map.of("confirmEmail", "gone@acme-test.dev")).with(boss))
                .andExpect(status().isBadGateway());
        assertThat(jdbc.queryForObject("select count(*) from app_users where id = ?", Long.class, id)).isEqualTo(1);

        STRIPE.down = false;
        mvc.perform(body(post("/easyapply/admin/users/" + id + "/delete"), Map.of("confirmEmail", "Gone@acme-test.dev")).with(boss))
                .andExpect(status().isNoContent());
        assertThat(STRIPE.requests).contains("DELETE /v1/subscriptions/sub_gone");
        assertThat(jdbc.queryForObject("select count(*) from app_users where id = ?", Long.class, id)).isZero();
        mvc.perform(get("/easyapply/admin/users/" + id).with(boss)).andExpect(status().isNotFound());

        JsonNode log = json(get("/easyapply/admin/activity?userId=" + id).with(boss), 200);
        assertThat(log.at("/items/0/action").asText()).isEqualTo("ACCOUNT_DELETED");
        assertThat(log.at("/items/1/action").asText()).isEqualTo("ACCOUNT_SUSPENDED");
        assertThat(log.toString()).doesNotContain("gone@acme-test.dev").doesNotContain("Asked by email");
    }

    // ------------------------------------------------------------------ lists

    @Test
    void peopleAreFoundFilteredAndSorted() throws Exception {
        long ann = signUp("sub-ann", "ann_lee@acme-test.dev");
        long bob = signUp("sub-bob", "bob@globex.io");
        jdbc.update("update app_users set name = '100% Ann' where id = ?", ann);
        jdbc.update("update app_users set name = 'Zed', last_seen_at = now() - interval '9 days' where id = ?", bob);
        jdbc.update("update subscriptions set stripe_customer_id = 'cus_ABC123' where user_id = ?", bob);

        assertThat(ids("query=ANN_")).containsExactly(ann);
        assertThat(ids("query=100%25")).containsExactly(ann);
        assertThat(ids("query=%25")).containsExactly(ann); // a plain character, not "match anything"
        assertThat(ids("query=cus_ABC123")).containsExactly(bob);
        assertThat(ids("query=%23" + bob)).containsExactly(bob);
        assertThat(ids("query=nobody-like-this")).isEmpty();
        assertThat(ids("sort=name")).startsWith(ann).endsWith(bob);
        assertThat(ids("sort=last-seen")).endsWith(bob);
        assertThat(ids("sort=newest")).startsWith(bob);
        assertThat(ids("sort=most-sent")).hasSize(3);
        assertThat(ids("page=1&size=2")).hasSize(1);
        assertThat(ids("page=9&size=2")).isEmpty();

        json(body(put("/easyapply/admin/users/" + bob + "/plan"),
                Map.of("plan", "PRO", "expiresAt", Instant.now().plus(3, ChronoUnit.DAYS).toString())).with(boss), 200);
        assertThat(ids("segment=complimentary")).containsExactly(bob);
        assertThat(ids("segment=complimentary-ending")).containsExactly(bob);
        assertThat(ids("plan=PRO")).containsExactly(bob);
        assertThat(ids("plan=TRIAL&segment=trial")).hasSize(2);
        JsonNode segments = segments();
        assertThat(segments.path("all").asInt()).isEqualTo(3);
        assertThat(segments.path("trial").asInt()).isEqualTo(2);
        assertThat(segments.path("paying").asInt()).isZero();

        mvc.perform(get("/easyapply/admin/users?segment=nope").with(boss)).andExpect(status().isBadRequest());
        mvc.perform(get("/easyapply/admin/users?sort=nope").with(boss)).andExpect(status().isBadRequest());
        mvc.perform(get("/easyapply/admin/users?plan=nope").with(boss)).andExpect(status().isBadRequest());
    }

    @Test
    void campaignsShowProgressButNeverWhatPeopleWriteOrToWhom() throws Exception {
        RequestPostProcessor eve = user("sub-eve", "eve@acme-test.dev");
        long id = signUp("sub-eve", "eve@acme-test.dev");
        connectGmail("sub-eve");
        long campaign = json(body(post("/easyapply/campaigns"), Map.of(
                "subject", "Secret subject", "body", "Secret letter", "senderName", "Eve",
                "recipients", List.of(Map.of("email", "secret@hooli.com", "companyName", "Hooli Secret"),
                        Map.of("email", "reject@hooli.com", "companyName", "Hooli Secret")))).with(eve), 201).path("id").asLong();
        waitForStatus(campaign, "COMPLETED");

        JsonNode page = json(get("/easyapply/admin/campaigns?segment=errors").with(boss), 200);
        JsonNode row = page.at("/campaigns/items/0");
        assertThat(row.path("sent").asInt()).isEqualTo(1);
        assertThat(row.path("failed").asInt()).isEqualTo(1);
        assertThat(row.path("lastError").asText()).startsWith("Invalid").doesNotContain("@");
        assertThat(row.at("/user/email").asText()).isEqualTo("eve@acme-test.dev");
        assertThat(page.at("/segments/finished").asInt()).isEqualTo(1);
        for (String path : List.of("/campaigns", "/campaigns?userId=" + id, "/users/" + id, "/users", "/overview", "/activity")) {
            assertThat(json(get("/easyapply/admin" + path).with(boss), 200).toString().toLowerCase())
                    .as(path).doesNotContain("secret").doesNotContain("hooli");
        }
        mvc.perform(ajax(post("/easyapply/admin/campaigns/" + campaign + "/stop")).with(boss)).andExpect(status().isConflict());

        GOOGLE.retryAfter = Instant.now().plus(2, ChronoUnit.HOURS);
        long waiting = json(body(post("/easyapply/campaigns"), Map.of("subject", "Hello", "body", "Hi",
                "recipients", List.of(Map.of("email", "ratelimit@hooli.com")))).with(eve), 201).path("id").asLong();
        waitForStatus(waiting, "PAUSED");
        JsonNode stopped = json(ajax(post("/easyapply/admin/campaigns/" + waiting + "/stop")).with(boss), 200);
        assertThat(stopped.path("status").asText()).isEqualTo("CANCELED");
        assertThat(jdbc.queryForObject("select status from campaign_recipients where campaign_id = ?", String.class, waiting)).isEqualTo("SKIPPED");
        JsonNode log = json(get("/easyapply/admin/activity").with(boss), 200);
        assertThat(log.at("/items/0/action").asText()).isEqualTo("CAMPAIGN_STOPPED");
        assertThat(log.at("/items/0/details/campaignId").asLong()).isEqualTo(waiting);
    }

    // ------------------------------------------------------------------ overview

    @Test
    void theOverviewAddsUp() throws Exception {
        ZoneId paris = ZoneId.of("Europe/Paris");
        LocalDate today = LocalDate.now(paris);
        Instant lateYesterday = today.minusDays(1).atTime(23, 30).atZone(paris).toInstant();
        Instant earlyYesterday = today.minusDays(1).atTime(0, 10).atZone(paris).toInstant();
        Instant lastPeriod = Instant.now().minus(8, ChronoUnit.DAYS);
        jdbc.update("update app_users set created_at = ?", time(Instant.now().minus(400, ChronoUnit.DAYS)));

        long payer = signUpAt("sub-payer", "payer@acme-test.dev", earlyYesterday);
        STRIPE.put("sub_payer", payer, "price_pro");
        webhook("customer.subscription.created", "sub_payer");
        long late = signUpAt("sub-late", "late@acme-test.dev", lateYesterday);
        STRIPE.put("sub_late", late, "price_starter");
        STRIPE.status.put("sub_late", "past_due");
        webhook("customer.subscription.updated", "sub_late");
        long friend = signUpAt("sub-friend", "friend@acme-test.dev", lastPeriod);
        json(body(put("/easyapply/admin/users/" + friend + "/plan"), Map.of("plan", "PRO")).with(boss), 200);
        long ending = signUpAt("sub-ending", "ending@acme-test.dev", lastPeriod.minus(1, ChronoUnit.DAYS));
        jdbc.update("update subscriptions set trial_ends_at = ? where user_id = ?", time(Instant.now().plus(1, ChronoUnit.DAYS)), ending);
        long over = signUpAt("sub-over", "over@acme-test.dev", Instant.now().minus(60, ChronoUnit.DAYS));
        jdbc.update("update subscriptions set trial_ends_at = ? where user_id = ?", time(Instant.now().minus(40, ChronoUnit.DAYS)), over);
        connectGmail("sub-payer");
        jdbc.update("insert into usage_counters (user_id, period_start, companies_used, sends_used, ai_used) values (?, ?, 5, 3, 0)",
                payer, time(BillingService.monthStart(Instant.now())));

        long mine = campaign(payer, "COMPLETED", 4, 1, earlyYesterday);
        sent(mine, earlyYesterday, lateYesterday, Instant.now());
        long older = campaign(ending, "COMPLETED", 2, 0, lastPeriod);
        sent(older, lastPeriod, lastPeriod);
        long stuck = campaign(late, "SENDING", 9, 0, Instant.now().minus(1, ChronoUnit.HOURS));
        jdbc.update("update campaigns set heartbeat_at = now(), updated_at = now() where id = ?", stuck);

        JsonNode o = json(get("/easyapply/admin/overview?days=7&tz=Europe/Paris").with(boss), 200);
        assertThat(o.path("days").asInt()).isEqualTo(7);
        assertThat(o.path("totalAccounts").asInt()).isEqualTo(6);
        assertThat(o.at("/newAccounts/value").asInt()).isEqualTo(2);
        assertThat(o.at("/newAccounts/before").asInt()).isEqualTo(2);
        assertThat(o.at("/emailsSent/value").asInt()).isEqualTo(3);
        assertThat(o.at("/emailsSent/before").asInt()).isEqualTo(2);
        assertThat(o.path("emailsFailed").asInt()).isEqualTo(1);
        assertThat(o.at("/senders/value").asInt()).isEqualTo(1);
        assertThat(o.at("/revenue/monthlyUsd").asInt()).isEqualTo(79 + 29);
        assertThat(o.at("/revenue/paying").asInt()).isEqualTo(2);
        assertThat(o.at("/revenue/complimentary").asInt()).isEqualTo(1);
        assertThat(o.at("/revenue/paymentFailed").asInt()).isEqualTo(1);

        assertThat(o.path("daily")).hasSize(7);
        JsonNode yesterday = o.at("/daily/5");
        assertThat(yesterday.path("date").asText()).isEqualTo(today.minusDays(1).toString());
        assertThat(yesterday.path("accounts").asInt()).isEqualTo(2);
        assertThat(yesterday.path("emails").asInt()).isEqualTo(2);
        assertThat(o.at("/daily/6/emails").asInt()).isEqualTo(1);

        assertThat(plan(o, "PRO").path("accounts").asInt()).isEqualTo(2);
        assertThat(plan(o, "PRO").path("complimentary").asInt()).isEqualTo(1);
        assertThat(plan(o, "STARTER").path("accounts").asInt()).isEqualTo(1);
        assertThat(plan(o, "TRIAL").path("accounts").asInt()).isEqualTo(2); // the boss and the one ending
        assertThat(plan(o, "NONE").path("accounts").asInt()).isEqualTo(1);

        assertThat(o.at("/journey/signedUp").asInt()).isEqualTo(2);
        assertThat(o.at("/journey/gmailConnected").asInt()).isEqualTo(1);
        assertThat(o.at("/journey/foundCompanies").asInt()).isEqualTo(1);
        assertThat(o.at("/journey/sentEmail").asInt()).isEqualTo(1);
        assertThat(o.at("/journey/paying").asInt()).isEqualTo(2);

        assertThat(o.path("attention").findValuesAsText("kind")).containsExactly("PAYMENT_FAILED", "TRIAL_ENDING");
        assertThat(o.at("/attention/0/items/0/user/email").asText()).isEqualTo("late@acme-test.dev");
        // When the payment was due, not the end of a period nobody paid for.
        assertThat(o.at("/attention/0/items/0/date").asText()).isEqualTo(FakeStripe.PERIOD_END.minus(30, ChronoUnit.DAYS).toString());
        assertThat(o.at("/attention/1/items/0/emailsSent").asInt()).isEqualTo(2);
        assertThat(o.at("/live/sending").asInt()).isEqualTo(1);
        assertThat(o.at("/live/stuck").asInt()).isZero();
        assertThat(o.at("/latest/0/kind").asText()).isEqualTo("CAMPAIGN_STARTED");
        assertThat(o.path("latest").size()).isEqualTo(8);
        assertThat(o.path("system").findValuesAsText("id")).containsExactly("PAYMENTS", "SENDING", "SEARCH", "AI");
        assertThat(o.at("/system/0/state").asText()).isEqualTo("WARN"); // Stripe test keys
        assertThat(o.path("admins").toString()).contains("boss@acme-test.dev").contains("second-admin@acme-test.dev");
        assertThat(o.toString()).doesNotContain("sk_test_admin").doesNotContain("whsec_admin");

        // Same day seen from UTC, and nonsense parameters.
        JsonNode utc = json(get("/easyapply/admin/overview?days=30").with(boss), 200);
        assertThat(utc.path("daily")).hasSize(30);
        assertThat(utc.at("/newAccounts/value").asInt()).isEqualTo(4);
        assertThat(json(get("/easyapply/admin/overview?days=-4&tz=Mars/Olympus").with(boss), 200).path("timeZone").asText()).isEqualTo("Z");
    }

    @Test
    void anEmptyAppHasAnOverviewToo() throws Exception {
        JsonNode o = json(get("/easyapply/admin/overview?days=90").with(boss), 200);
        assertThat(o.path("daily")).hasSize(90);
        assertThat(o.at("/emailsSent/value").asInt()).isZero();
        assertThat(o.at("/revenue/monthlyUsd").asInt()).isZero();
        assertThat(o.path("attention")).isEmpty();
        assertThat(o.at("/latest/0/kind").asText()).isEqualTo("SIGNED_UP");
    }

    @Test
    void visitsAreRememberedAtMostOncePerHour() throws Exception {
        long id = signUp("sub-visit", "visit@acme-test.dev");
        OffsetDateTime first = lastSeen(id);
        assertThat(first.toInstant()).isCloseTo(Instant.now(), org.assertj.core.api.Assertions.within(1, ChronoUnit.MINUTES));
        signIn(user("sub-visit", "visit@acme-test.dev"));
        assertThat(lastSeen(id)).isEqualTo(first);
        jdbc.update("update app_users set last_seen_at = now() - interval '2 hours' where id = ?", id);
        signIn(user("sub-visit", "visit@acme-test.dev"));
        assertThat(Duration.between(lastSeen(id).toInstant(), Instant.now())).isLessThan(Duration.ofMinutes(1));
    }

    // ------------------------------------------------------------------ helpers

    private void signIn(RequestPostProcessor who) throws Exception {
        mvc.perform(get("/easyapply/auth/me").with(who)).andExpect(status().isOk());
    }

    private long signUp(String sub, String email) throws Exception {
        signIn(user(sub, email));
        return jdbc.queryForObject("select id from app_users where google_sub = ?", Long.class, sub);
    }

    private long signUpAt(String sub, String email, Instant at) throws Exception {
        long id = signUp(sub, email);
        jdbc.update("update app_users set created_at = ? where id = ?", time(at), id);
        return id;
    }

    private long campaign(long userId, String status, int total, int failed, Instant createdAt) {
        return jdbc.queryForObject("""
                insert into campaigns (user_id, status, mode, subject, body, from_email, total_count, failed_count, created_at, finished_at, updated_at)
                values (?, ?, 'COMPANIES', 's', 'b', 'x@y.z', ?, ?, ?, ?, ?) returning id
                """, Long.class, userId, status, total, failed, time(createdAt), "COMPLETED".equals(status) ? time(createdAt) : null, time(createdAt));
    }

    private void sent(long campaignId, Instant... times) {
        int seq = 0;
        for (Instant at : times) {
            jdbc.update("insert into campaign_recipients (campaign_id, seq, email, status, sent_at) values (?, ?, 'a@b.c', 'SENT', ?)",
                    campaignId, seq++, time(at));
        }
        jdbc.update("update campaigns set sent_count = ? where id = ?", times.length, campaignId);
    }

    private static OffsetDateTime time(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC);
    }

    private OffsetDateTime lastSeen(long id) {
        return jdbc.queryForObject("select last_seen_at from app_users where id = ?", OffsetDateTime.class, id);
    }

    private static JsonNode plan(JsonNode overview, String plan) {
        for (JsonNode count : overview.path("plans")) {
            if (plan.equals(count.path("plan").asText())) {
                return count;
            }
        }
        throw new AssertionError("No plan " + plan);
    }

    private JsonNode detail(long id) throws Exception {
        return json(get("/easyapply/admin/users/" + id).with(boss), 200);
    }

    private JsonNode segments() throws Exception {
        return json(get("/easyapply/admin/users").with(boss), 200).path("segments");
    }

    private List<Long> ids(String query) throws Exception {
        List<Long> ids = new ArrayList<>();
        json(get(java.net.URI.create("/easyapply/admin/users?" + query)).with(boss), 200).at("/users/items")
                .forEach(row -> ids.add(row.path("id").asLong()));
        return ids;
    }

    private JsonNode usage(RequestPostProcessor who) throws Exception {
        return json(get("/easyapply/billing/usage").with(who), 200);
    }

    private JsonNode json(MockHttpServletRequestBuilder request, int expectedStatus) throws Exception {
        MvcResult result = mvc.perform(request).andReturn();
        String content = result.getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(result.getResponse().getStatus()).as(content).isEqualTo(expectedStatus);
        return json.readTree(content);
    }

    private MockHttpServletRequestBuilder body(MockHttpServletRequestBuilder request, Map<String, ?> body) throws Exception {
        return ajax(request).contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body));
    }

    private void waitForStatus(long campaignId, String expected) throws Exception {
        long deadline = System.currentTimeMillis() + 20_000;
        String status;
        while (!(status = jdbc.queryForObject("select status from campaigns where id = ?", String.class, campaignId)).equals(expected)) {
            assertThat(System.currentTimeMillis()).as("campaign is still " + status).isLessThan(deadline);
            Thread.sleep(50);
        }
    }

    private void connectGmail(String sub) {
        Instant now = Instant.now();
        authorizedClients.saveAuthorizedClient(new OAuth2AuthorizedClient(
                        registrations.findByRegistrationId(GmailCredentialService.REGISTRATION_ID), sub,
                        new OAuth2AccessToken(OAuth2AccessToken.TokenType.BEARER, "access-" + sub, now, now.plusSeconds(3600),
                                Set.of("openid", GmailCredentialService.GMAIL_SEND_SCOPE)),
                        new OAuth2RefreshToken("refresh-" + sub, now)),
                new TestingAuthenticationToken(sub, null));
    }

    /** Delivers a signed Stripe event, the way Stripe does. */
    private void webhook(String type, String subscriptionId) throws Exception {
        String object = type.startsWith("invoice.")
                ? "{\"id\":\"in_1\",\"object\":\"invoice\",\"subscription\":\"" + subscriptionId + "\",\"customer\":\"cus_" + subscriptionId + "\"}"
                : STRIPE.json(subscriptionId);
        String payload = "{\"id\":\"evt_1\",\"object\":\"event\",\"api_version\":\"2024-12-18.acacia\",\"type\":\"" + type
                + "\",\"data\":{\"object\":" + object + "}}";
        long timestamp = Instant.now().getEpochSecond();
        String signature = "t=" + timestamp + ",v1=" + Webhook.Util.computeHmacSha256("whsec_admin", timestamp + "." + payload);
        mvc.perform(post("/easyapply/billing/webhook").header("Stripe-Signature", signature)
                .contentType(MediaType.APPLICATION_JSON).content(payload)).andExpect(status().isOk());
    }

    /** The three subscription calls the API makes, with just enough state to behave like Stripe. */
    static final class FakeStripe {

        static final Instant PERIOD_END = Instant.now().plus(20, ChronoUnit.DAYS).truncatedTo(ChronoUnit.SECONDS);

        final HttpServer server;
        final List<String> requests = new CopyOnWriteArrayList<>();
        final Map<String, String> status = new ConcurrentHashMap<>();
        private final Map<String, String> prices = new ConcurrentHashMap<>();
        private final Map<String, Long> owners = new ConcurrentHashMap<>();
        private final Set<String> ending = ConcurrentHashMap.newKeySet();
        volatile boolean down;

        private FakeStripe(HttpServer server) {
            this.server = server;
        }

        static FakeStripe start() {
            try {
                HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
                FakeStripe fake = new FakeStripe(server);
                server.createContext("/v1/subscriptions/", fake::subscription);
                server.start();
                return fake;
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }

        String baseUrl() {
            return "http://127.0.0.1:" + server.getAddress().getPort();
        }

        void reset() {
            requests.clear();
            status.clear();
            prices.clear();
            owners.clear();
            ending.clear();
            down = false;
        }

        void put(String id, long userId, String price) {
            status.put(id, "active");
            prices.put(id, price);
            owners.put(id, userId);
        }

        String json(String id) {
            return """
                    {"id":"%1$s","object":"subscription","status":"%2$s","customer":"cus_%1$s","cancel_at_period_end":%3$s,
                     "current_period_start":%4$d,"current_period_end":%5$d,"metadata":{"appUserId":"%6$d"},
                     "items":{"object":"list","data":[{"id":"si_1","object":"subscription_item","price":{"id":"%7$s","object":"price"}}]}}
                    """.formatted(id, status.get(id), ending.contains(id), PERIOD_END.minus(30, ChronoUnit.DAYS).getEpochSecond(),
                    PERIOD_END.getEpochSecond(), owners.get(id), prices.get(id));
        }

        private void subscription(HttpExchange exchange) throws IOException {
            String path = exchange.getRequestURI().getPath();
            String id = path.substring(path.lastIndexOf('/') + 1);
            String form = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            requests.add((exchange.getRequestMethod() + " " + path + " " + form).trim());
            if (down) {
                respond(exchange, 400, "{\"error\":{\"type\":\"api_error\",\"message\":\"Stripe is down\"}}");
                return;
            }
            if (!status.containsKey(id)) {
                respond(exchange, 404, "{\"error\":{\"type\":\"invalid_request_error\",\"code\":\"resource_missing\",\"message\":\"No such subscription\"}}");
                return;
            }
            switch (HttpMethod.valueOf(exchange.getRequestMethod()).name()) {
                case "DELETE" -> {
                    status.put(id, "canceled");
                    ending.remove(id);
                }
                case "POST" -> {
                    if (form.contains("cancel_at_period_end=true")) {
                        ending.add(id);
                    } else if (form.contains("cancel_at_period_end=false")) {
                        ending.remove(id);
                    }
                }
                default -> {
                    // GET
                }
            }
            respond(exchange, 200, json(id));
        }

        private static void respond(HttpExchange exchange, int code, String body) throws IOException {
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(code, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        }
    }
}
