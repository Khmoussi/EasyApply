package com.example.EasyApply.campaign;

/** Why a campaign is paused; shown to the user with a matching action. */
public enum PauseReason {
    USER("Paused by you."),
    GMAIL_REAUTH_REQUIRED("Gmail access has expired. Reconnect Gmail, then resume the campaign."),
    QUOTA_EXCEEDED("You've reached this month's email limit. Upgrade your plan to continue now, or it resumes automatically next month."),
    SUBSCRIPTION_INACTIVE("Your plan is no longer active. Choose a plan, then resume the campaign."),
    RATE_LIMITED("Gmail asked us to slow down. Sending resumes automatically in a few minutes."),
    DAILY_LIMIT("Your Gmail account reached its daily sending limit. Sending resumes automatically later."),
    GMAIL_UNAVAILABLE("Gmail is temporarily unavailable. Sending resumes automatically."),
    ACCOUNT_SUSPENDED("Stopped while your account was suspended. Resume it when you're ready.");

    private final String message;

    PauseReason(String message) {
        this.message = message;
    }

    public String getMessage() {
        return message;
    }

    public static PauseReason parse(String value) {
        if (value == null) {
            return null;
        }
        try {
            return PauseReason.valueOf(value);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
