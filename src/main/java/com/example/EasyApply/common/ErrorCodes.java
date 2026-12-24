package com.example.EasyApply.common;

/** Stable machine-readable error codes shared with the frontend. */
public final class ErrorCodes {

    public static final String UNAUTHENTICATED = "UNAUTHENTICATED";
    public static final String FORBIDDEN = "FORBIDDEN";
    public static final String ACCOUNT_SUSPENDED = "ACCOUNT_SUSPENDED";
    public static final String NOT_FOUND = "NOT_FOUND";
    public static final String VALIDATION_FAILED = "VALIDATION_FAILED";
    public static final String MALFORMED_REQUEST = "MALFORMED_REQUEST";
    public static final String FILE_TOO_LARGE = "FILE_TOO_LARGE";
    public static final String INVALID_FILE = "INVALID_FILE";
    public static final String RATE_LIMITED = "RATE_LIMITED";
    public static final String CSRF_CHECK_FAILED = "CSRF_CHECK_FAILED";
    public static final String INTERNAL_ERROR = "INTERNAL_ERROR";

    public static final String QUOTA_EXCEEDED = "QUOTA_EXCEEDED";
    public static final String TRIAL_EXPIRED = "TRIAL_EXPIRED";
    public static final String SUBSCRIPTION_INACTIVE = "SUBSCRIPTION_INACTIVE";

    public static final String PROVIDER_NOT_CONFIGURED = "PROVIDER_NOT_CONFIGURED";
    public static final String PROVIDER_ERROR = "PROVIDER_ERROR";
    public static final String AI_NOT_CONFIGURED = "AI_NOT_CONFIGURED";
    public static final String AI_ERROR = "AI_ERROR";

    public static final String GMAIL_REAUTH_REQUIRED = "GMAIL_REAUTH_REQUIRED";
    public static final String ACCOUNT_CONFLICT = "ACCOUNT_CONFLICT";
    public static final String EMAIL_NOT_VERIFIED = "EMAIL_NOT_VERIFIED";

    public static final String BILLING_NOT_CONFIGURED = "BILLING_NOT_CONFIGURED";
    public static final String BILLING_ERROR = "BILLING_ERROR";
    public static final String ALREADY_SUBSCRIBED = "ALREADY_SUBSCRIBED";
    public static final String NO_BILLING_ACCOUNT = "NO_BILLING_ACCOUNT";

    public static final String CAMPAIGN_STATE = "CAMPAIGN_STATE";

    /** An admin action that doesn't fit the account's current state (e.g. giving a plan the customer already pays for). */
    public static final String ADMIN_CONFLICT = "ADMIN_CONFLICT";

    private ErrorCodes() {
    }
}
