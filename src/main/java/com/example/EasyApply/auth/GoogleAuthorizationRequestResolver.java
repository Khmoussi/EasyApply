package com.example.EasyApply.auth;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.client.web.DefaultOAuth2AuthorizationRequestResolver;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizationRequestResolver;
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationRequest;

/**
 * Google sign-in with offline access (a refresh token for background sending).
 *
 * <p>Query parameters on {@code /oauth2/authorization/google}:
 * <ul>
 *   <li>{@code consent=1} shows Google's consent screen again (reconnect Gmail / grant a missing permission).</li>
 *   <li>{@code redirect=/path} returns to that page of the app after sign-in.</li>
 * </ul>
 */
public class GoogleAuthorizationRequestResolver implements OAuth2AuthorizationRequestResolver {

    public static final String REDIRECT_ATTRIBUTE = "easyapply.login.redirect";

    private final DefaultOAuth2AuthorizationRequestResolver delegate;

    public GoogleAuthorizationRequestResolver(ClientRegistrationRepository clientRegistrationRepository) {
        this.delegate = new DefaultOAuth2AuthorizationRequestResolver(clientRegistrationRepository, "/oauth2/authorization");
    }

    @Override
    public OAuth2AuthorizationRequest resolve(HttpServletRequest request) {
        return customize(request, delegate.resolve(request));
    }

    @Override
    public OAuth2AuthorizationRequest resolve(HttpServletRequest request, String clientRegistrationId) {
        return customize(request, delegate.resolve(request, clientRegistrationId));
    }

    private OAuth2AuthorizationRequest customize(HttpServletRequest request, OAuth2AuthorizationRequest authorizationRequest) {
        if (authorizationRequest == null) {
            return null;
        }
        String redirect = request.getParameter("redirect");
        boolean consent = "1".equals(request.getParameter("consent"));
        if (isSafeAppPath(redirect)) {
            request.getSession().setAttribute(REDIRECT_ATTRIBUTE, redirect);
        } else if (!consent) {
            // A fresh sign-in without a target must not reuse the target of an earlier, abandoned one.
            // (The automatic consent retry keeps it: it continues the same sign-in.)
            request.getSession().removeAttribute(REDIRECT_ATTRIBUTE);
        }
        return OAuth2AuthorizationRequest.from(authorizationRequest)
                .additionalParameters(params -> {
                    params.put("access_type", "offline");
                    params.put("include_granted_scopes", "true");
                    params.put("prompt", consent ? "consent" : "select_account");
                })
                .build();
    }

    /** Only same-app relative paths (no scheme, no protocol-relative "//host", no backslashes). */
    public static boolean isSafeAppPath(String path) {
        return path != null
                && path.length() <= 200
                && path.startsWith("/")
                && !path.startsWith("//")
                && !path.contains("\\")
                && !path.contains("://")
                && path.chars().noneMatch(c -> c < 0x20);
    }
}
