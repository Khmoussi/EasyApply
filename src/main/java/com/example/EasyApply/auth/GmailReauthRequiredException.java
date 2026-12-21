package com.example.EasyApply.auth;

import com.example.EasyApply.common.ApiException;
import com.example.EasyApply.common.ErrorCodes;
import org.springframework.http.HttpStatus;

/** The user must sign in again with Google (and grant Gmail access) before emails can be sent. */
public class GmailReauthRequiredException extends ApiException {

    public GmailReauthRequiredException() {
        super(HttpStatus.CONFLICT, ErrorCodes.GMAIL_REAUTH_REQUIRED,
                "Reconnect your Gmail account so EasyApply can send emails for you.");
    }
}
