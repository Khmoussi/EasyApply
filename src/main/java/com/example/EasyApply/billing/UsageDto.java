package com.example.EasyApply.billing;

import java.time.Instant;

public class UsageDto {
    private String plan;
    private String planName;
    private String status;
    private Instant trialEndsAt;
    private Integer trialDaysLeft;
    /** Usage window (calendar month, UTC). */
    private Instant periodStart;
    private Instant periodEnd;
    /** Paid subscription period (from Stripe). */
    private Instant subscriptionPeriodEnd;
    private boolean cancelAtPeriodEnd;
    private boolean paymentIssue;
    private boolean stripeManaged;
    /** The plan was given for free by an admin; {@code complimentaryUntil} is null when it has no end date. */
    private boolean complimentary;
    private Instant complimentaryUntil;
    private int companiesUsed;
    private int companiesLimit;
    private int companiesRemaining;
    private int sendsUsed;
    private int sendsLimit;
    private int sendsRemaining;
    private int aiUsed;
    private int aiLimit;
    private int aiRemaining;
    private int maxSearchLimit;
    private boolean canUseProduct;

    public String getPlan() {
        return plan;
    }

    public void setPlan(String plan) {
        this.plan = plan;
    }

    public String getPlanName() {
        return planName;
    }

    public void setPlanName(String planName) {
        this.planName = planName;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }

    public Instant getTrialEndsAt() {
        return trialEndsAt;
    }

    public void setTrialEndsAt(Instant trialEndsAt) {
        this.trialEndsAt = trialEndsAt;
    }

    public Integer getTrialDaysLeft() {
        return trialDaysLeft;
    }

    public void setTrialDaysLeft(Integer trialDaysLeft) {
        this.trialDaysLeft = trialDaysLeft;
    }

    public Instant getPeriodStart() {
        return periodStart;
    }

    public void setPeriodStart(Instant periodStart) {
        this.periodStart = periodStart;
    }

    public Instant getPeriodEnd() {
        return periodEnd;
    }

    public void setPeriodEnd(Instant periodEnd) {
        this.periodEnd = periodEnd;
    }

    public Instant getSubscriptionPeriodEnd() {
        return subscriptionPeriodEnd;
    }

    public void setSubscriptionPeriodEnd(Instant subscriptionPeriodEnd) {
        this.subscriptionPeriodEnd = subscriptionPeriodEnd;
    }

    public boolean isCancelAtPeriodEnd() {
        return cancelAtPeriodEnd;
    }

    public void setCancelAtPeriodEnd(boolean cancelAtPeriodEnd) {
        this.cancelAtPeriodEnd = cancelAtPeriodEnd;
    }

    public boolean isPaymentIssue() {
        return paymentIssue;
    }

    public void setPaymentIssue(boolean paymentIssue) {
        this.paymentIssue = paymentIssue;
    }

    public boolean isStripeManaged() {
        return stripeManaged;
    }

    public void setStripeManaged(boolean stripeManaged) {
        this.stripeManaged = stripeManaged;
    }

    public boolean isComplimentary() {
        return complimentary;
    }

    public void setComplimentary(boolean complimentary) {
        this.complimentary = complimentary;
    }

    public Instant getComplimentaryUntil() {
        return complimentaryUntil;
    }

    public void setComplimentaryUntil(Instant complimentaryUntil) {
        this.complimentaryUntil = complimentaryUntil;
    }

    public int getCompaniesUsed() {
        return companiesUsed;
    }

    public void setCompaniesUsed(int companiesUsed) {
        this.companiesUsed = companiesUsed;
    }

    public int getCompaniesLimit() {
        return companiesLimit;
    }

    public void setCompaniesLimit(int companiesLimit) {
        this.companiesLimit = companiesLimit;
    }

    public int getCompaniesRemaining() {
        return companiesRemaining;
    }

    public void setCompaniesRemaining(int companiesRemaining) {
        this.companiesRemaining = companiesRemaining;
    }

    public int getSendsUsed() {
        return sendsUsed;
    }

    public void setSendsUsed(int sendsUsed) {
        this.sendsUsed = sendsUsed;
    }

    public int getSendsLimit() {
        return sendsLimit;
    }

    public void setSendsLimit(int sendsLimit) {
        this.sendsLimit = sendsLimit;
    }

    public int getSendsRemaining() {
        return sendsRemaining;
    }

    public void setSendsRemaining(int sendsRemaining) {
        this.sendsRemaining = sendsRemaining;
    }

    public int getAiUsed() {
        return aiUsed;
    }

    public void setAiUsed(int aiUsed) {
        this.aiUsed = aiUsed;
    }

    public int getAiLimit() {
        return aiLimit;
    }

    public void setAiLimit(int aiLimit) {
        this.aiLimit = aiLimit;
    }

    public int getAiRemaining() {
        return aiRemaining;
    }

    public void setAiRemaining(int aiRemaining) {
        this.aiRemaining = aiRemaining;
    }

    public int getMaxSearchLimit() {
        return maxSearchLimit;
    }

    public void setMaxSearchLimit(int maxSearchLimit) {
        this.maxSearchLimit = maxSearchLimit;
    }

    public boolean isCanUseProduct() {
        return canUseProduct;
    }

    public void setCanUseProduct(boolean canUseProduct) {
        this.canUseProduct = canUseProduct;
    }
}
