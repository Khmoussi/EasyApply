package com.example.EasyApply.Services;

import com.example.EasyApply.billing.PlanType;
import com.example.EasyApply.billing.SubscriptionStatus;
import com.example.EasyApply.domain.Subscription;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.stripe.net.ApiResource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/** How Stripe subscription states map onto the local plan and status (webhooks re-read the subscription). */
class StripeBillingServiceTest {

    private StripeBillingService service;

    @BeforeEach
    void setUp() {
        service = new StripeBillingService(mock(BillingService.class), new ObjectMapper());
        ReflectionTestUtils.setField(service, "priceStarter", "price_starter");
        ReflectionTestUtils.setField(service, "pricePro", "price_pro");
    }

    @Test
    void activatesThePlanOfTheSubscribedPrice() {
        Subscription local = trial();

        assertThat(service.applyRemoteState(local, remote("sub_1", "active", "price_pro", false))).isTrue();

        assertThat(local.getStatus()).isEqualTo(SubscriptionStatus.ACTIVE);
        assertThat(local.getPlan()).isEqualTo(PlanType.PRO);
        assertThat(local.getStripeSubscriptionId()).isEqualTo("sub_1");
        assertThat(local.getStripeCustomerId()).isEqualTo("cus_1");
        assertThat(local.getCurrentPeriodStart()).isEqualTo(Instant.ofEpochSecond(1765000000L));
        assertThat(local.getCurrentPeriodEnd()).isEqualTo(Instant.ofEpochSecond(1767600000L));
        assertThat(local.isCancelAtPeriodEnd()).isFalse();
    }

    @Test
    void pastDueKeepsThePlanDuringTheGracePeriod() {
        Subscription local = trial();
        service.applyRemoteState(local, remote("sub_1", "past_due", "price_starter", false));

        assertThat(local.getStatus()).isEqualTo(SubscriptionStatus.PAST_DUE);
        assertThat(local.getPlan()).isEqualTo(PlanType.STARTER);
    }

    @Test
    void scheduledCancellationKeepsAccessUntilThePeriodEnds() {
        Subscription local = trial();
        service.applyRemoteState(local, remote("sub_1", "active", "price_starter", true));

        assertThat(local.getStatus()).isEqualTo(SubscriptionStatus.ACTIVE);
        assertThat(local.isCancelAtPeriodEnd()).isTrue();
    }

    @Test
    void cancellationEndsAccess() {
        Subscription local = trial();
        service.applyRemoteState(local, remote("sub_1", "active", "price_pro", true));

        assertThat(service.applyRemoteState(local, remote("sub_1", "canceled", "price_pro", false))).isTrue();

        assertThat(local.getStatus()).isEqualTo(SubscriptionStatus.CANCELED);
        assertThat(local.isCancelAtPeriodEnd()).isFalse();
    }

    @Test
    void unpaidSubscriptionsExpire() {
        Subscription local = trial();
        service.applyRemoteState(local, remote("sub_1", "active", "price_pro", false));
        service.applyRemoteState(local, remote("sub_1", "unpaid", "price_pro", false));

        assertThat(local.getStatus()).isEqualTo(SubscriptionStatus.EXPIRED);
    }

    @Test
    void eventsAboutAnOlderSubscriptionAreIgnored() {
        Subscription local = trial();
        service.applyRemoteState(local, remote("sub_new", "active", "price_pro", false));

        assertThat(service.applyRemoteState(local, remote("sub_old", "canceled", "price_starter", false))).isFalse();

        assertThat(local.getStripeSubscriptionId()).isEqualTo("sub_new");
        assertThat(local.getStatus()).isEqualTo(SubscriptionStatus.ACTIVE);
        assertThat(local.getPlan()).isEqualTo(PlanType.PRO);
    }

    @Test
    void anUnpaidFirstCheckoutChangesNothing() {
        Subscription local = trial();

        assertThat(service.applyRemoteState(local, remote("sub_1", "incomplete", "price_pro", false))).isFalse();

        assertThat(local.getStatus()).isEqualTo(SubscriptionStatus.TRIALING);
        assertThat(local.getPlan()).isEqualTo(PlanType.TRIAL);
    }

    @Test
    void unknownPricesFallBackToTheCheckoutMetadata() {
        Subscription local = trial();
        com.stripe.model.Subscription remote = ApiResource.GSON.fromJson("""
                {"id":"sub_1","object":"subscription","status":"active","customer":"cus_1",
                 "metadata":{"plan":"PRO","appUserId":"7"},
                 "items":{"object":"list","data":[{"id":"si_1","object":"subscription_item","price":{"id":"price_legacy","object":"price"}}]}}
                """, com.stripe.model.Subscription.class);

        service.applyRemoteState(local, remote);

        assertThat(local.getPlan()).isEqualTo(PlanType.PRO);
    }

    private static Subscription trial() {
        Subscription s = new Subscription();
        s.setPlan(PlanType.TRIAL);
        s.setStatus(SubscriptionStatus.TRIALING);
        return s;
    }

    private static com.stripe.model.Subscription remote(String id, String status, String price, boolean cancelAtPeriodEnd) {
        String json = """
                {"id":"%s","object":"subscription","status":"%s","customer":"cus_1","cancel_at_period_end":%s,
                 "current_period_start":1765000000,"current_period_end":1767600000,
                 "items":{"object":"list","data":[{"id":"si_1","object":"subscription_item","price":{"id":"%s","object":"price"}}]}}
                """.formatted(id, status, cancelAtPeriodEnd, price);
        return ApiResource.GSON.fromJson(json, com.stripe.model.Subscription.class);
    }
}
