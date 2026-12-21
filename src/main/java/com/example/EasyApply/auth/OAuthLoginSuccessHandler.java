package com.example.EasyApply.auth;

import com.example.EasyApply.Services.UserAccountService;
import com.example.EasyApply.common.ApiException;
import com.example.EasyApply.common.ErrorCodes;
import com.example.EasyApply.domain.AppUser;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.core.user.OAuth2User;
import org.springframework.security.web.authentication.AuthenticationSuccessHandler;
import org.springframework.stereotype.Component;

import java.io.IOException;

/**
 * After Google sign-in: create/refresh the account, then send the browser back to the app.
 *
 * <p>Background sending needs a refresh token, which Google only issues together with a consent screen. Users
 * who granted access before (when no offline access was requested) get the consent screen once more.
 */
@Component
public class OAuthLoginSuccessHandler implements AuthenticationSuccessHandler {

    private static final Logger log = LoggerFactory.getLogger(OAuthLoginSuccessHandler.class);
    private static final String CONSENT_RETRIED = "easyapply.login.consentRetried";

    private final UserAccountService userAccountService;
    private final GmailCredentialService gmailCredentialService;
    private final String frontendBase;

    public OAuthLoginSuccessHandler(
            UserAccountService userAccountService,
            GmailCredentialService gmailCredentialService,
            @Value("${easyapply.frontend-url:http://localhost:4200}") String frontendUrl
    ) {
        this.userAccountService = userAccountService;
        this.gmailCredentialService = gmailCredentialService;
        this.frontendBase = frontendUrl.replaceAll("/+$", "");
    }

    @Override
    public void onAuthenticationSuccess(HttpServletRequest request, HttpServletResponse response, Authentication authentication)
            throws IOException {
        HttpSession session = request.getSession();
        String redirect = (String) session.getAttribute(GoogleAuthorizationRequestResolver.REDIRECT_ATTRIBUTE);

        AppUser user;
        try {
            user = userAccountService.syncFromOAuth((OAuth2User) authentication.getPrincipal());
        } catch (RuntimeException e) {
            log.warn("Sign-in rejected: {}", e.getMessage());
            session.invalidate();
            String reason = "failed";
            if (e instanceof ApiException api) {
                if (ErrorCodes.ACCOUNT_CONFLICT.equals(api.getCode())) {
                    reason = "conflict";
                } else if (ErrorCodes.EMAIL_NOT_VERIFIED.equals(api.getCode())) {
                    reason = "unverified";
                }
            }
            response.sendRedirect(frontendBase + "/?login=" + reason);
            return;
        }

        if (!gmailCredentialService.hasRefreshToken(user.getGoogleSub()) && session.getAttribute(CONSENT_RETRIED) == null) {
            session.setAttribute(CONSENT_RETRIED, Boolean.TRUE);
            response.sendRedirect(request.getContextPath() + "/oauth2/authorization/google?consent=1");
            return;
        }
        session.removeAttribute(CONSENT_RETRIED);
        session.removeAttribute(GoogleAuthorizationRequestResolver.REDIRECT_ATTRIBUTE);

        String target = GoogleAuthorizationRequestResolver.isSafeAppPath(redirect) ? redirect : "/campaign";
        response.sendRedirect(frontendBase + target);
    }
}
