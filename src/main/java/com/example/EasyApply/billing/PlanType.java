package com.example.EasyApply.billing;

/**
 * Plan catalog. Metered: companies found by searches, emails sent, AI letter generations.
 * Website scrapes and the contact library are not metered (only rate limited).
 *
 * Keep the frontend catalog (EasyApplyFrontend/src/app/config/plans.ts) in sync.
 */
public enum PlanType {
    TRIAL("Trial", 0, 30, 30, 10, 15),
    STARTER("Starter", 29, 200, 200, 50, 150),
    PRO("Pro", 79, 1000, 1000, 100, 600);

    private final String displayName;
    private final int priceUsd;
    private final int companiesPerMonth;
    private final int sendsPerMonth;
    private final int maxSearchLimit;
    private final int aiPerMonth;

    PlanType(String displayName, int priceUsd, int companiesPerMonth, int sendsPerMonth, int maxSearchLimit, int aiPerMonth) {
        this.displayName = displayName;
        this.priceUsd = priceUsd;
        this.companiesPerMonth = companiesPerMonth;
        this.sendsPerMonth = sendsPerMonth;
        this.maxSearchLimit = maxSearchLimit;
        this.aiPerMonth = aiPerMonth;
    }

    /** Plans are declared from the smallest to the largest. */
    public boolean isBetterThan(PlanType other) {
        return compareTo(other) > 0;
    }

    public String getDisplayName() {
        return displayName;
    }

    public int getPriceUsd() {
        return priceUsd;
    }

    public int getCompaniesPerMonth() {
        return companiesPerMonth;
    }

    public int getSendsPerMonth() {
        return sendsPerMonth;
    }

    public int getMaxSearchLimit() {
        return maxSearchLimit;
    }

    public int getAiPerMonth() {
        return aiPerMonth;
    }
}
