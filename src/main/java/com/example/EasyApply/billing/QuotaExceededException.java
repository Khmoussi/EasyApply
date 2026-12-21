package com.example.EasyApply.billing;

/** Rendered as HTTP 402 with the plan, usage and limit, so the app can show an upgrade prompt. */
public class QuotaExceededException extends RuntimeException {

    private final String code;
    private final String metric;
    private final int used;
    private final int limit;
    private final PlanType plan;
    private final int requested;

    public QuotaExceededException(String code, String metric, int used, int limit, PlanType plan) {
        this(code, metric, used, limit, plan, 0);
    }

    /** {@code requested}: how many units the rejected action needed (e.g. recipients of a campaign), 0 if unknown. */
    public QuotaExceededException(String code, String metric, int used, int limit, PlanType plan, int requested) {
        super(describe(code, metric, used, limit, requested));
        this.code = code;
        this.metric = metric;
        this.used = used;
        this.limit = limit;
        this.plan = plan;
        this.requested = requested;
    }

    private static String describe(String code, String metric, int used, int limit, int requested) {
        if ("TRIAL_EXPIRED".equals(code)) {
            return "Your free trial has ended. Choose a plan to keep going.";
        }
        if ("SUBSCRIPTION_INACTIVE".equals(code)) {
            return "Your subscription is no longer active. Choose a plan to keep going.";
        }
        String what = switch (metric) {
            case "companies" -> "company searches";
            case "sends" -> "emails";
            case "ai" -> "AI letter generations";
            default -> metric;
        };
        int left = Math.max(0, limit - used);
        if (left == 0) {
            return "You've used all " + limit + " " + what + " included in your plan this month. Upgrade to continue.";
        }
        if (requested > left) {
            return "This needs " + requested + " " + what + " but only " + left + " are left this month. "
                    + "Remove some or upgrade your plan.";
        }
        return "You've used " + used + " of " + limit + " " + what + " this month. Upgrade to continue.";
    }

    public String getCode() {
        return code;
    }

    public String getMetric() {
        return metric;
    }

    public int getUsed() {
        return used;
    }

    public int getLimit() {
        return limit;
    }

    public PlanType getPlan() {
        return plan;
    }

    public int getRequested() {
        return requested;
    }

    public int getRemaining() {
        return Math.max(0, limit - used);
    }
}
