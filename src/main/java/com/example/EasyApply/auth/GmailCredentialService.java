package com.example.EasyApply.auth;

import com.example.EasyApply.domain.AppUser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.oauth2.client.AuthorizedClientServiceOAuth2AuthorizedClientManager;
import org.springframework.security.oauth2.client.OAuth2AuthorizeRequest;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClient;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientProviderBuilder;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.core.OAuth2AccessToken;
import org.springframework.security.oauth2.core.OAuth2AuthorizationException;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.Set;

/** Hands out valid Gmail access tokens for background work, refreshing them when needed. */
@Service
public class GmailCredentialService {

    public static final String REGISTRATION_ID = "google";
    public static final String GMAIL_SEND_SCOPE = "https://www.googleapis.com/auth/gmail.send";

    private static final Logger log = LoggerFactory.getLogger(GmailCredentialService.class);

    private final JpaOAuth2AuthorizedClientService clientService;
    private final AuthorizedClientServiceOAuth2AuthorizedClientManager manager;

    public GmailCredentialService(
            ClientRegistrationRepository clientRegistrationRepository,
            JpaOAuth2AuthorizedClientService clientService
    ) {
        this.clientService = clientService;
        this.manager = new AuthorizedClientServiceOAuth2AuthorizedClientManager(clientRegistrationRepository, clientService);
        this.manager.setAuthorizedClientProvider(OAuth2AuthorizedClientProviderBuilder.builder()
                .refreshToken(refresh -> refresh.clockSkew(Duration.ofMinutes(2)))
                .build());
    }

    /**
     * A currently valid access token for the user's Gmail.
     *
     * @throws GmailReauthRequiredException when there is no usable grant (never connected, revoked, or the
     *                                      Gmail permission was not granted)
     */
    public String accessToken(AppUser user) {
        OAuth2AuthorizedClient client;
        try {
            client = manager.authorize(OAuth2AuthorizeRequest.withClientRegistrationId(REGISTRATION_ID)
                    .principal(user.getGoogleSub())
                    .build());
        } catch (OAuth2AuthorizationException e) {
            log.info("Google token refresh failed for user {}: {}", user.getId(), e.getError().getErrorCode());
            throw new GmailReauthRequiredException();
        }
        if (client == null) {
            throw new GmailReauthRequiredException();
        }
        OAuth2AccessToken token = client.getAccessToken();
        Instant expiresAt = token.getExpiresAt();
        if (expiresAt != null && expiresAt.isBefore(Instant.now().plusSeconds(30))) {
            throw new GmailReauthRequiredException(); // expired and no refresh token
        }
        Set<String> scopes = token.getScopes();
        if (scopes != null && !scopes.isEmpty() && !scopes.contains(GMAIL_SEND_SCOPE)) {
            throw new GmailReauthRequiredException();
        }
        return token.getTokenValue();
    }

    /** Called after Gmail answered 401: the next {@link #accessToken} call refreshes. */
    public void invalidateAccessToken(AppUser user) {
        clientService.expireAccessToken(REGISTRATION_ID, user.getGoogleSub());
    }

    /** True when campaigns can be sent in the background (offline access + Gmail permission). */
    public boolean isConnected(AppUser user) {
        if (!clientService.hasRefreshToken(REGISTRATION_ID, user.getGoogleSub())) {
            return false;
        }
        Set<String> scopes = clientService.grantedScopes(REGISTRATION_ID, user.getGoogleSub());
        return scopes.isEmpty() || scopes.contains(GMAIL_SEND_SCOPE);
    }

    public boolean hasRefreshToken(String googleSub) {
        return clientService.hasRefreshToken(REGISTRATION_ID, googleSub);
    }

    public void disconnect(AppUser user) {
        clientService.removeAuthorizedClient(REGISTRATION_ID, user.getGoogleSub());
    }
}
