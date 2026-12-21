package com.example.EasyApply.campaign;

public enum CampaignStatus {
    /** Waiting for a sender slot. */
    QUEUED,
    /** Being sent right now. */
    SENDING,
    /** Stopped until the user resumes it, or until {@code resumeAt} (rate limits, new month). */
    PAUSED,
    /** Every recipient was processed (some may have failed). */
    COMPLETED,
    /** Stopped for good by the user; unsent recipients are skipped. */
    CANCELED;

    public boolean isActive() {
        return this == QUEUED || this == SENDING || this == PAUSED;
    }
}
