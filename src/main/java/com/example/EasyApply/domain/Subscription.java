package com.example.EasyApply.domain;

import com.example.EasyApply.billing.PlanType;
import com.example.EasyApply.billing.SubscriptionStatus;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.OneToOne;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;

import java.time.Instant;

/**
 * What a user has: their trial or paid plan ({@code plan} and {@code status}, driven by the trial and Stripe),
 * plus an optional complimentary plan given by an admin ({@code granted*}). The two never overwrite each other;
 * {@link com.example.EasyApply.Services.BillingService#effectivePlan} says which one applies.
 */
@Entity
@Table(
        name = "subscriptions",
        uniqueConstraints = @UniqueConstraint(name = "uk_subscriptions_user", columnNames = "user_id")
)
public class Subscription {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @OneToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "user_id", nullable = false)
    private AppUser user;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 32)
    private PlanType plan;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 32)
    private SubscriptionStatus status;

    @Column(name = "trial_ends_at")
    private Instant trialEndsAt;

    @Column(name = "current_period_start")
    private Instant currentPeriodStart;

    @Column(name = "current_period_end")
    private Instant currentPeriodEnd;

    @Column(name = "stripe_customer_id", length = 128)
    private String stripeCustomerId;

    @Column(name = "stripe_subscription_id", length = 128)
    private String stripeSubscriptionId;

    @Column(name = "cancel_at_period_end", nullable = false)
    private boolean cancelAtPeriodEnd;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    // Read-only here: written by the single-statement updates in SubscriptionRepository, so a Stripe webhook
    // saving a stale entity can't erase a complimentary plan.

    @Enumerated(EnumType.STRING)
    @Column(name = "granted_plan", length = 32, insertable = false, updatable = false)
    private PlanType grantedPlan;

    /** When the complimentary plan ends; null means no end date. */
    @Column(name = "granted_until", insertable = false, updatable = false)
    private Instant grantedUntil;

    @Column(name = "granted_at", insertable = false, updatable = false)
    private Instant grantedAt;

    @Column(name = "granted_by", length = 320, insertable = false, updatable = false)
    private String grantedBy;

    @Column(name = "grant_note", length = 500, insertable = false, updatable = false)
    private String grantNote;

    @PrePersist
    @PreUpdate
    void touch() {
        updatedAt = Instant.now();
    }

    public Long getId() {
        return id;
    }

    public AppUser getUser() {
        return user;
    }

    public void setUser(AppUser user) {
        this.user = user;
    }

    public PlanType getPlan() {
        return plan;
    }

    public void setPlan(PlanType plan) {
        this.plan = plan;
    }

    public SubscriptionStatus getStatus() {
        return status;
    }

    public void setStatus(SubscriptionStatus status) {
        this.status = status;
    }

    public Instant getTrialEndsAt() {
        return trialEndsAt;
    }

    public void setTrialEndsAt(Instant trialEndsAt) {
        this.trialEndsAt = trialEndsAt;
    }

    public Instant getCurrentPeriodStart() {
        return currentPeriodStart;
    }

    public void setCurrentPeriodStart(Instant currentPeriodStart) {
        this.currentPeriodStart = currentPeriodStart;
    }

    public Instant getCurrentPeriodEnd() {
        return currentPeriodEnd;
    }

    public void setCurrentPeriodEnd(Instant currentPeriodEnd) {
        this.currentPeriodEnd = currentPeriodEnd;
    }

    public String getStripeCustomerId() {
        return stripeCustomerId;
    }

    public void setStripeCustomerId(String stripeCustomerId) {
        this.stripeCustomerId = stripeCustomerId;
    }

    public String getStripeSubscriptionId() {
        return stripeSubscriptionId;
    }

    public void setStripeSubscriptionId(String stripeSubscriptionId) {
        this.stripeSubscriptionId = stripeSubscriptionId;
    }

    public boolean isCancelAtPeriodEnd() {
        return cancelAtPeriodEnd;
    }

    public void setCancelAtPeriodEnd(boolean cancelAtPeriodEnd) {
        this.cancelAtPeriodEnd = cancelAtPeriodEnd;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }

    public PlanType getGrantedPlan() {
        return grantedPlan;
    }

    public Instant getGrantedUntil() {
        return grantedUntil;
    }

    public Instant getGrantedAt() {
        return grantedAt;
    }

    public String getGrantedBy() {
        return grantedBy;
    }

    public String getGrantNote() {
        return grantNote;
    }

    /** True while a complimentary plan runs, even if the person's own plan is as good or better. */
    public boolean isGrantRunning() {
        return grantedPlan != null && (grantedUntil == null || Instant.now().isBefore(grantedUntil));
    }

    /** True when Stripe manages (or managed) this subscription. */
    public boolean isStripeManaged() {
        return stripeSubscriptionId != null && !stripeSubscriptionId.isBlank();
    }

    /** True while the customer pays through Stripe, including the grace period after a failed payment. */
    public boolean isPaying() {
        return isStripeManaged() && (status == SubscriptionStatus.ACTIVE || status == SubscriptionStatus.PAST_DUE);
    }

    /** A paid plan Stripe knows nothing about: it was set by hand in the database, so nobody pays for it. */
    public boolean isSetByHand() {
        return !isStripeManaged() && plan != PlanType.TRIAL
                && (status == SubscriptionStatus.ACTIVE || status == SubscriptionStatus.PAST_DUE);
    }
}
