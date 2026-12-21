package com.example.EasyApply.billing;

public enum SubscriptionStatus {
    TRIALING,
    ACTIVE,
    /** Last payment failed; Stripe is retrying. The product stays usable during this grace period. */
    PAST_DUE,
    CANCELED,
    EXPIRED
}
