package com.example.EasyApply.Services;

import com.example.EasyApply.billing.PlanType;
import com.example.EasyApply.billing.SubscriptionStatus;
import com.example.EasyApply.common.ApiException;
import com.example.EasyApply.common.ErrorCodes;
import com.example.EasyApply.domain.AppUser;
import com.example.EasyApply.domain.Subscription;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.stripe.Stripe;
import com.stripe.exception.InvalidRequestException;
import com.stripe.exception.SignatureVerificationException;
import com.stripe.exception.StripeException;
import com.stripe.model.Customer;
import com.stripe.model.Event;
import com.stripe.model.SubscriptionItem;
import com.stripe.model.checkout.Session;
import com.stripe.net.RequestOptions;
import com.stripe.net.Webhook;
import com.stripe.param.CustomerCreateParams;
import com.stripe.param.SubscriptionUpdateParams;
import com.stripe.param.checkout.SessionCreateParams;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Stripe Checkout, Billing Portal and webhooks.
 *
 * <p>Configuration (environment): {@code STRIPE_SECRET_KEY}, {@code STRIPE_WEBHOOK_SECRET},
 * {@code STRIPE_PRICE_STARTER}, {@code STRIPE_PRICE_PRO}. Until they are set, checkout answers
 * {@code 503 BILLING_NOT_CONFIGURED} and the rest of the product keeps working (trial plan).
 *
 * <p>Webhooks never trust the event payload for state: they re-read the subscription from Stripe and
 * apply its current status. That makes them idempotent, safe against out-of-order delivery and
 * independent of the webhook endpoint's API version.
 */
@Service
public class StripeBillingService {

    private static final Logger log = LoggerFactory.getLogger(StripeBillingService.class);

    private final BillingService billingService;
    private final ObjectMapper objectMapper;

    @Value("${easyapply.stripe.secret-key:}")
    private String secretKey;

    @Value("${easyapply.stripe.webhook-secret:}")
    private String webhookSecret;

    @Value("${easyapply.stripe.price-starter:}")
    private String priceStarter;

    @Value("${easyapply.stripe.price-pro:}")
    private String pricePro;

    /** Enable once Stripe Tax is set up in the dashboard (collects the billing address and adds VAT / sales tax). */
    @Value("${easyapply.stripe.automatic-tax:false}")
    private boolean automaticTax;

    @Value("${easyapply.frontend-url:http://localhost:4200}")
    private String frontendUrl;

    public StripeBillingService(BillingService billingService, ObjectMapper objectMapper) {
        this.billingService = billingService;
        this.objectMapper = objectMapper;
    }

    @PostConstruct
    void init() {
        if (hasText(secretKey)) {
            Stripe.apiKey = secretKey.trim();
            Stripe.setMaxNetworkRetries(2);
        }
        if (!isConfigured()) {
            log.info("Stripe is not configured yet: checkout is disabled until STRIPE_SECRET_KEY, "
                    + "STRIPE_PRICE_STARTER and STRIPE_PRICE_PRO are set.");
        } else if (!hasText(webhookSecret)) {
            log.warn("STRIPE_WEBHOOK_SECRET is not set: paid plans will not be activated after checkout.");
        }
    }

    public boolean isConfigured() {
        return hasText(secretKey) && hasText(priceStarter) && hasText(pricePro);
    }

    // ---------------------------------------------------------------- checkout & portal

    public String createCheckoutSession(AppUser user, String planName) {
        requireConfigured();
        PlanType plan = parsePaidPlan(planName);
        Subscription sub = billingService.getOrRefreshSubscription(user);
        if (hasText(sub.getStripeSubscriptionId())
                && (sub.getStatus() == SubscriptionStatus.ACTIVE || sub.getStatus() == SubscriptionStatus.PAST_DUE)) {
            throw ApiException.conflict(ErrorCodes.ALREADY_SUBSCRIBED,
                    "You already have an active subscription. Use \"Manage billing\" to change or cancel your plan.");
        }
        String customerId = ensureStripeCustomer(user, sub);
        String base = frontendBase();

        SessionCreateParams.Builder params = SessionCreateParams.builder()
                .setMode(SessionCreateParams.Mode.SUBSCRIPTION)
                .setCustomer(customerId)
                .setClientReferenceId(String.valueOf(user.getId()))
                .setSuccessUrl(base + "/pricing?checkout=success&session_id={CHECKOUT_SESSION_ID}")
                .setCancelUrl(base + "/pricing?checkout=cancel")
                .setAllowPromotionCodes(true)
                .addLineItem(SessionCreateParams.LineItem.builder()
                        .setQuantity(1L)
                        .setPrice(priceFor(plan))
                        .build())
                .setSubscriptionData(SessionCreateParams.SubscriptionData.builder()
                        .putMetadata("appUserId", String.valueOf(user.getId()))
                        .putMetadata("plan", plan.name())
                        .build())
                .putMetadata("appUserId", String.valueOf(user.getId()))
                .putMetadata("plan", plan.name());
        if (automaticTax) {
            params.setAutomaticTax(SessionCreateParams.AutomaticTax.builder().setEnabled(true).build())
                    .setCustomerUpdate(SessionCreateParams.CustomerUpdate.builder()
                            .setAddress(SessionCreateParams.CustomerUpdate.Address.AUTO)
                            .setName(SessionCreateParams.CustomerUpdate.Name.AUTO)
                            .build())
                    .setTaxIdCollection(SessionCreateParams.TaxIdCollection.builder().setEnabled(true).build());
        }
        try {
            return Session.create(params.build()).getUrl();
        } catch (StripeException e) {
            throw stripeFailure("create a checkout session", e);
        }
    }

    public String createPortalSession(AppUser user) {
        requireConfigured();
        Subscription sub = billingService.ensureTrialSubscription(user);
        if (!hasText(sub.getStripeCustomerId())) {
            throw ApiException.badRequest(ErrorCodes.NO_BILLING_ACCOUNT,
                    "You don't have a billing account yet. Choose a plan first.");
        }
        com.stripe.param.billingportal.SessionCreateParams params =
                com.stripe.param.billingportal.SessionCreateParams.builder()
                        .setCustomer(sub.getStripeCustomerId())
                        .setReturnUrl(frontendBase() + "/account")
                        .build();
        try {
            return com.stripe.model.billingportal.Session.create(params).getUrl();
        } catch (StripeException e) {
            throw stripeFailure("open the billing portal", e);
        }
    }

    /**
     * Ends billing immediately before an account is deleted. Throws when Stripe can't be reached, so the
     * account is never deleted while the customer keeps being charged.
     */
    public void cancelImmediatelyForAccountDeletion(Subscription sub) {
        if (sub == null || !hasText(sub.getStripeSubscriptionId())) {
            return;
        }
        if (sub.getStatus() == SubscriptionStatus.CANCELED || sub.getStatus() == SubscriptionStatus.EXPIRED) {
            return;
        }
        if (!hasText(secretKey)) {
            throw new ApiException(HttpStatus.CONFLICT, ErrorCodes.BILLING_ERROR,
                    "Your subscription could not be cancelled automatically. Cancel it from \"Manage billing\" first.");
        }
        try {
            com.stripe.model.Subscription remote = com.stripe.model.Subscription.retrieve(sub.getStripeSubscriptionId());
            if (!isOver(remote)) {
                remote.cancel();
            }
            log.info("Cancelled Stripe subscription {} for account deletion", sub.getStripeSubscriptionId());
        } catch (InvalidRequestException e) {
            if (e.getStatusCode() != null && e.getStatusCode() == 404) {
                return; // already gone on Stripe's side
            }
            throw stripeFailure("cancel your subscription", e);
        } catch (StripeException e) {
            throw stripeFailure("cancel your subscription", e);
        }
    }

    // ---------------------------------------------------------------- admin

    /**
     * Ends a paid subscription: right away, or once the period already paid for is over. The local row follows
     * Stripe's answer, without waiting for the webhook. Messages are written for an admin.
     */
    public Subscription cancelSubscription(Subscription local, boolean immediately) {
        requireSecretKey();
        try {
            com.stripe.model.Subscription remote = com.stripe.model.Subscription.retrieve(local.getStripeSubscriptionId());
            if (!isOver(remote)) {
                remote = immediately
                        ? remote.cancel()
                        : remote.update(SubscriptionUpdateParams.builder().setCancelAtPeriodEnd(true).build());
            }
            applyRemoteState(local, remote);
            log.info("Admin: Stripe subscription {} {}", local.getStripeSubscriptionId(),
                    immediately ? "cancelled" : "set to end with the current period");
        } catch (InvalidRequestException e) {
            if (!Integer.valueOf(404).equals(e.getStatusCode())) {
                throw stripeFailure("end this subscription", e);
            }
            if (!immediately) {
                throw ApiException.conflict(ErrorCodes.BILLING_ERROR,
                        "Stripe doesn't know this subscription (it may belong to test mode or another account). End it now to remove the plan here.");
            }
            // Stripe has nothing left to charge: only the local copy still says "paid".
            local.setStatus(SubscriptionStatus.CANCELED);
            local.setCancelAtPeriodEnd(false);
        } catch (StripeException e) {
            throw stripeFailure("end this subscription", e);
        }
        return billingService.save(local);
    }

    /** Undoes a scheduled cancellation: the subscription renews as before. */
    public Subscription keepSubscription(Subscription local) {
        requireSecretKey();
        try {
            com.stripe.model.Subscription remote = com.stripe.model.Subscription.retrieve(local.getStripeSubscriptionId());
            if (Boolean.TRUE.equals(remote.getCancelAtPeriodEnd())) {
                remote = remote.update(SubscriptionUpdateParams.builder().setCancelAtPeriodEnd(false).build());
            } else if (remote.getCancelAt() != null) {
                remote = remote.update(SubscriptionUpdateParams.builder()
                        .setCancelAt(com.stripe.param.common.EmptyParam.EMPTY).build());
            }
            applyRemoteState(local, remote);
        } catch (StripeException e) {
            throw stripeFailure("keep this subscription", e);
        }
        return billingService.save(local);
    }

    /** The customer's page in the Stripe dashboard, or null without a Stripe customer. */
    public String dashboardUrl(String customerId) {
        return hasText(customerId)
                ? "https://dashboard.stripe.com/" + (isTestMode() ? "test/" : "") + "customers/" + customerId
                : null;
    }

    public boolean isTestMode() {
        return hasText(secretKey) && secretKey.contains("_test_");
    }

    public boolean hasWebhookSecret() {
        return hasText(webhookSecret);
    }

    private void requireSecretKey() {
        if (!hasText(secretKey)) {
            throw ApiException.unavailable(ErrorCodes.BILLING_NOT_CONFIGURED,
                    "Stripe isn't set up on this server, so the subscription can't be changed from here.");
        }
    }

    private static boolean isOver(com.stripe.model.Subscription remote) {
        return "canceled".equals(remote.getStatus()) || "incomplete_expired".equals(remote.getStatus());
    }

    private String ensureStripeCustomer(AppUser user, Subscription sub) {
        if (hasText(sub.getStripeCustomerId())) {
            return sub.getStripeCustomerId();
        }
        CustomerCreateParams params = CustomerCreateParams.builder()
                .setEmail(user.getEmail())
                .setName(user.getName())
                .putMetadata("appUserId", String.valueOf(user.getId()))
                .build();
        // Same key for concurrent / retried calls: Stripe returns the same customer instead of a duplicate.
        RequestOptions options = RequestOptions.builder()
                .setIdempotencyKey("easyapply-customer-" + user.getId())
                .build();
        try {
            Customer customer = Customer.create(params, options);
            Subscription fresh = billingService.findByUserId(user.getId());
            Subscription target = fresh != null ? fresh : sub;
            target.setStripeCustomerId(customer.getId());
            billingService.save(target);
            return customer.getId();
        } catch (StripeException e) {
            throw stripeFailure("create your billing account", e);
        }
    }

    // ---------------------------------------------------------------- webhooks

    /** Verifies and processes a webhook. Exceptions other than a bad signature make Stripe retry later. */
    public void handleWebhook(String payload, String sigHeader) throws SignatureVerificationException {
        if (!hasText(webhookSecret) || !hasText(secretKey)) {
            throw ApiException.unavailable(ErrorCodes.BILLING_NOT_CONFIGURED, "Stripe webhooks are not configured.");
        }
        Event event = Webhook.constructEvent(payload, sigHeader, webhookSecret.trim());
        String type = event.getType();
        JsonNode object = dataObject(payload);
        log.info("Stripe webhook {} ({})", type, event.getId());

        switch (type) {
            case "checkout.session.completed", "checkout.session.async_payment_succeeded" -> onCheckoutCompleted(object);
            case "customer.subscription.created",
                 "customer.subscription.updated",
                 "customer.subscription.deleted",
                 "customer.subscription.paused",
                 "customer.subscription.resumed" ->
                    syncSubscription(text(object, "id"), text(object, "customer"), metadataUserId(object));
            case "invoice.paid", "invoice.payment_succeeded", "invoice.payment_failed",
                 "invoice.payment_action_required" -> {
                String subscriptionId = invoiceSubscriptionId(object);
                if (subscriptionId != null) {
                    syncSubscription(subscriptionId, text(object, "customer"), null);
                }
            }
            default -> log.debug("Ignoring Stripe event {}", type);
        }
    }

    private void onCheckoutCompleted(JsonNode session) {
        if (!"subscription".equals(text(session, "mode"))) {
            return;
        }
        String subscriptionId = text(session, "subscription");
        Long userId = parseId(text(session, "client_reference_id"));
        if (userId == null) {
            userId = metadataUserId(session);
        }
        if (subscriptionId == null) {
            log.warn("Checkout session {} has no subscription", text(session, "id"));
            return;
        }
        syncSubscription(subscriptionId, text(session, "customer"), userId);
    }

    /** Reads the subscription from Stripe and applies its current state to the matching local row. */
    void syncSubscription(String subscriptionId, String customerId, Long userIdHint) {
        if (subscriptionId == null) {
            return;
        }
        com.stripe.model.Subscription remote;
        try {
            remote = com.stripe.model.Subscription.retrieve(subscriptionId);
        } catch (InvalidRequestException e) {
            if (Integer.valueOf(404).equals(e.getStatusCode())) {
                // Unknown to this Stripe account/mode (e.g. a test-mode event sent to the live endpoint): retrying won't help.
                log.warn("Stripe subscription {} not found; event ignored", subscriptionId);
                return;
            }
            throw new IllegalStateException("Could not load Stripe subscription " + subscriptionId, e);
        } catch (StripeException e) {
            // Let Stripe retry the webhook later.
            throw new IllegalStateException("Could not load Stripe subscription " + subscriptionId, e);
        }
        Long userId = userIdHint != null ? userIdHint : parseId(remote.getMetadata() == null ? null : remote.getMetadata().get("appUserId"));
        Subscription local = billingService.findByStripeSubscriptionId(subscriptionId);
        if (local == null && userId != null) {
            local = billingService.findByUserId(userId);
        }
        if (local == null) {
            local = billingService.findByStripeCustomerId(customerId != null ? customerId : remote.getCustomer());
        }
        if (local == null) {
            log.warn("No local account for Stripe subscription {} (customer {})", subscriptionId, remote.getCustomer());
            return;
        }
        if (applyRemoteState(local, remote)) {
            billingService.save(local);
            log.info("Subscription {} -> plan={} status={} cancelAtPeriodEnd={}",
                    local.getId(), local.getPlan(), local.getStatus(), local.isCancelAtPeriodEnd());
        }
    }

    /**
     * Maps a Stripe subscription onto the local row. Returns false when the event concerns an older
     * subscription that must not override the current one.
     */
    boolean applyRemoteState(Subscription local, com.stripe.model.Subscription remote) {
        String status = remote.getStatus() == null ? "" : remote.getStatus();
        boolean live = switch (status) {
            case "active", "trialing", "past_due" -> true;
            default -> false;
        };
        boolean sameSubscription = remote.getId() != null && remote.getId().equals(local.getStripeSubscriptionId());
        if (!sameSubscription && hasText(local.getStripeSubscriptionId()) && !live) {
            // Stale event about a previous subscription (e.g. an old one being cancelled): ignore.
            return false;
        }
        if (!sameSubscription && !live && !"canceled".equals(status) && !"unpaid".equals(status)) {
            // incomplete / incomplete_expired / paused for a subscription we never activated: nothing to do.
            return false;
        }

        local.setStripeSubscriptionId(remote.getId());
        if (hasText(remote.getCustomer())) {
            local.setStripeCustomerId(remote.getCustomer());
        }
        if (remote.getCurrentPeriodStart() != null) {
            local.setCurrentPeriodStart(Instant.ofEpochSecond(remote.getCurrentPeriodStart()));
        }
        if (remote.getCurrentPeriodEnd() != null) {
            local.setCurrentPeriodEnd(Instant.ofEpochSecond(remote.getCurrentPeriodEnd()));
        }
        local.setCancelAtPeriodEnd(Boolean.TRUE.equals(remote.getCancelAtPeriodEnd()) || remote.getCancelAt() != null);

        switch (status) {
            case "active", "trialing" -> {
                local.setStatus(SubscriptionStatus.ACTIVE);
                local.setPlan(resolvePlan(remote, local.getPlan()));
            }
            case "past_due" -> {
                // Grace period while Stripe retries the payment: the product keeps working.
                local.setStatus(SubscriptionStatus.PAST_DUE);
                local.setPlan(resolvePlan(remote, local.getPlan()));
            }
            case "canceled" -> {
                local.setStatus(SubscriptionStatus.CANCELED);
                local.setCancelAtPeriodEnd(false);
            }
            case "unpaid", "paused", "incomplete_expired" -> local.setStatus(SubscriptionStatus.EXPIRED);
            default -> {
                // incomplete: the first payment has not gone through yet, keep the current state.
            }
        }
        return true;
    }

    private PlanType resolvePlan(com.stripe.model.Subscription remote, PlanType fallback) {
        if (remote.getItems() != null && remote.getItems().getData() != null) {
            for (SubscriptionItem item : remote.getItems().getData()) {
                String priceId = item.getPrice() != null ? item.getPrice().getId() : null;
                if (priceId == null) {
                    continue;
                }
                if (priceId.equals(trim(pricePro))) {
                    return PlanType.PRO;
                }
                if (priceId.equals(trim(priceStarter))) {
                    return PlanType.STARTER;
                }
            }
        }
        String fromMetadata = remote.getMetadata() != null ? remote.getMetadata().get("plan") : null;
        if (fromMetadata != null) {
            try {
                PlanType plan = PlanType.valueOf(fromMetadata);
                if (plan != PlanType.TRIAL) {
                    return plan;
                }
            } catch (IllegalArgumentException ignored) {
                // fall through
            }
        }
        if (remote.getItems() != null && remote.getItems().getData() != null && !remote.getItems().getData().isEmpty()) {
            log.warn("Stripe subscription {} uses a price that matches neither STRIPE_PRICE_STARTER nor STRIPE_PRICE_PRO",
                    remote.getId());
        }
        return fallback == null || fallback == PlanType.TRIAL ? PlanType.STARTER : fallback;
    }

    // ---------------------------------------------------------------- public catalog

    public Map<String, Object> publicConfig() {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("configured", isConfigured());
        map.put("trialDays", BillingService.TRIAL_DAYS);
        map.put("starterPriceUsd", PlanType.STARTER.getPriceUsd());
        map.put("proPriceUsd", PlanType.PRO.getPriceUsd());
        List<Map<String, Object>> plans = new ArrayList<>();
        for (PlanType plan : PlanType.values()) {
            Map<String, Object> p = new LinkedHashMap<>();
            p.put("id", plan.name());
            p.put("name", plan.getDisplayName());
            p.put("priceUsd", plan.getPriceUsd());
            p.put("companiesPerMonth", plan.getCompaniesPerMonth());
            p.put("sendsPerMonth", plan.getSendsPerMonth());
            p.put("aiPerMonth", plan.getAiPerMonth());
            p.put("maxSearchLimit", plan.getMaxSearchLimit());
            plans.add(p);
        }
        map.put("plans", plans);
        return map;
    }

    // ---------------------------------------------------------------- helpers

    private void requireConfigured() {
        if (!isConfigured()) {
            throw ApiException.unavailable(ErrorCodes.BILLING_NOT_CONFIGURED,
                    "Online payments are not available yet. Please try again later.");
        }
    }

    private PlanType parsePaidPlan(String planName) {
        try {
            PlanType plan = PlanType.valueOf(planName == null ? "" : planName.trim().toUpperCase());
            if (plan != PlanType.TRIAL) {
                return plan;
            }
        } catch (IllegalArgumentException ignored) {
            // fall through
        }
        throw ApiException.badRequest(ErrorCodes.VALIDATION_FAILED, "Choose the Starter or Pro plan.");
    }

    private String priceFor(PlanType plan) {
        return trim(plan == PlanType.PRO ? pricePro : priceStarter);
    }

    private ApiException stripeFailure(String action, StripeException e) {
        log.error("Stripe failed to {}: {} (request {})", action, e.getMessage(), e.getRequestId());
        return ApiException.upstream(ErrorCodes.BILLING_ERROR,
                "We couldn't " + action + " right now. Please try again in a moment.");
    }

    private JsonNode dataObject(String payload) {
        try {
            return objectMapper.readTree(payload).path("data").path("object");
        } catch (Exception e) {
            throw new IllegalArgumentException("Unreadable Stripe payload", e);
        }
    }

    /** Invoices name their subscription differently depending on the API version. */
    private static String invoiceSubscriptionId(JsonNode invoice) {
        String direct = text(invoice, "subscription");
        if (direct != null) {
            return direct;
        }
        JsonNode nested = invoice.path("parent").path("subscription_details").path("subscription");
        if (nested.isTextual()) {
            return nested.asText();
        }
        if (nested.isObject()) {
            return text(nested, "id");
        }
        return null;
    }

    private static Long metadataUserId(JsonNode object) {
        JsonNode value = object.path("metadata").path("appUserId");
        return value.isTextual() ? parseId(value.asText()) : null;
    }

    /** Text of a field that may be an id string or an expanded object. */
    private static String text(JsonNode node, String field) {
        JsonNode value = node.path(field);
        if (value.isTextual() && !value.asText().isBlank()) {
            return value.asText();
        }
        if (value.isObject() && value.path("id").isTextual()) {
            return value.path("id").asText();
        }
        return null;
    }

    private static Long parseId(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return Long.parseLong(value.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private String frontendBase() {
        return frontendUrl.replaceAll("/+$", "");
    }

    private static boolean hasText(String s) {
        return s != null && !s.isBlank();
    }

    private static String trim(String s) {
        return s == null ? null : s.trim();
    }
}
