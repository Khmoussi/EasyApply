package com.example.EasyApply.campaign;

public enum RecipientStatus {
    PENDING,
    /** Handed to Gmail; becomes SENT or FAILED right after. */
    SENDING,
    SENT,
    FAILED,
    /** Not sent because the campaign was cancelled. */
    SKIPPED
}
