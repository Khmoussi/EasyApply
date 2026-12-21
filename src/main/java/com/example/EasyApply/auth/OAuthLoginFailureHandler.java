package com.example.EasyApply.auth;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.web.authentication.AuthenticationFailureHandler;
import org.springframework.stereotype.Component;

import java.io.IOException;

@Component
public class OAuthLoginFailureHandler implements AuthenticationFailureHandler {

    private static final Logger log = LoggerFactory.getLogger(OAuthLoginFailureHandler.class);

    private final String frontendBase;

    public OAuthLoginFailureHandler(@Value("${easyapply.frontend-url:http://localhost:4200}") String frontendUrl) {
        this.frontendBase = frontendUrl.replaceAll("/+$", "");
    }

    @Override
    public void onAuthenticationFailure(HttpServletRequest request, HttpServletResponse response, AuthenticationException exception)
            throws IOException {
        String code = exception instanceof OAuth2AuthenticationException oauth ? oauth.getError().getErrorCode() : "unknown";
        if ("authorization_request_not_found".equals(code)) {
            // The session cookie did not survive the round-trip to Google (cookie settings / blocked cookies).
            log.warn("Google sign-in failed: session cookie lost during the OAuth round-trip "
                    + "(check SESSION_COOKIE_SAME_SITE / SESSION_COOKIE_SECURE and the redirect URI host)");
        } else {
            log.info("Google sign-in failed: {}", code);
        }
        String reason = "access_denied".equals(code) ? "denied" : "failed";
        response.sendRedirect(frontendBase + "/?login=" + reason);
    }
}
