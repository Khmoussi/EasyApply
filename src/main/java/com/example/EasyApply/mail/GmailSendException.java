package com.example.EasyApply.mail;

import java.time.Instant;

/** A Gmail API send failure, classified so the campaign sender knows whether to retry, skip or pause. */
public class GmailSendException extends Exception {

    public enum Kind {
        /** 401: the access token was rejected; refresh it and retry once. */
        AUTH,
        /** Missing Gmail permission or revoked access: the user must reconnect. */
        REAUTH_REQUIRED,
        /** Short-term rate limit: pause and resume later. */
        RATE_LIMITED,
        /** Daily sending limit of the Gmail account reached: resume tomorrow. */
        DAILY_LIMIT,
        /** This recipient can't receive the message (bad address, message rejected): skip it. */
        RECIPIENT_REJECTED,
        /** The Gmail API is disabled for this Google Cloud project or blocked by the user's organisation. */
        SERVICE_DISABLED,
        /** Network error or Google-side 5xx: retry with backoff. */
        TRANSIENT
    }

    private final Kind kind;
    private final int httpStatus;
    private final Instant retryAfter;

    public GmailSendException(Kind kind, int httpStatus, String message) {
        this(kind, httpStatus, message, null);
    }

    public GmailSendException(Kind kind, int httpStatus, String message, Instant retryAfter) {
        super(message);
        this.kind = kind;
        this.httpStatus = httpStatus;
        this.retryAfter = retryAfter;
    }

    public GmailSendException(Kind kind, String message, Throwable cause) {
        super(message, cause);
        this.kind = kind;
        this.httpStatus = 0;
        this.retryAfter = null;
    }

    public Kind getKind() {
        return kind;
    }

    public int getHttpStatus() {
        return httpStatus;
    }

    /** When Google says sending may start again (from "Retry after ..." or a Retry-After header), if known. */
    public Instant getRetryAfter() {
        return retryAfter;
    }
}
