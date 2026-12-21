package com.example.EasyApply.auth;

import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClient;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientService;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.core.OAuth2AccessToken;
import org.springframework.security.oauth2.core.OAuth2RefreshToken;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * Stores Google OAuth tokens in Postgres (encrypted), so the background campaign sender can use and refresh
 * them after the user has closed the tab or the server restarted. The principal name is the Google
 * {@code sub} ({@link com.example.EasyApply.domain.AppUser#getGoogleSub()}).
 */
public class JpaOAuth2AuthorizedClientService implements OAuth2AuthorizedClientService {

    private final ClientRegistrationRepository clientRegistrationRepository;
    private final OAuthCredentialRepository repository;
    private final TokenCipher cipher;
    private final TransactionTemplate tx;

    public JpaOAuth2AuthorizedClientService(
            ClientRegistrationRepository clientRegistrationRepository,
            OAuthCredentialRepository repository,
            TokenCipher cipher,
            PlatformTransactionManager transactionManager
    ) {
        this.clientRegistrationRepository = clientRegistrationRepository;
        this.repository = repository;
        this.cipher = cipher;
        this.tx = new TransactionTemplate(transactionManager);
    }

    @Override
    @SuppressWarnings("unchecked")
    public <T extends OAuth2AuthorizedClient> T loadAuthorizedClient(String clientRegistrationId, String principalName) {
        ClientRegistration registration = clientRegistrationRepository.findByRegistrationId(clientRegistrationId);
        if (registration == null || principalName == null) {
            return null;
        }
        OAuthCredential row = repository
                .findByClientRegistrationIdAndPrincipalName(clientRegistrationId, principalName)
                .orElse(null);
        if (row == null) {
            return null;
        }
        String accessValue = cipher.decrypt(row.getAccessToken());
        String refreshValue = cipher.decrypt(row.getRefreshToken());
        if (accessValue == null && refreshValue == null) {
            return null; // encrypted with another key: the user has to sign in again
        }
        Instant issuedAt = row.getAccessTokenIssuedAt();
        Instant expiresAt = row.getAccessTokenExpiresAt();
        if (accessValue == null || issuedAt == null || expiresAt == null || !issuedAt.isBefore(expiresAt)) {
            // Unusable access token: present it as expired so a refresh happens before use.
            accessValue = accessValue != null ? accessValue : "expired";
            expiresAt = Instant.now().minusSeconds(3600);
            issuedAt = expiresAt.minusSeconds(1);
        }
        OAuth2AccessToken accessToken = new OAuth2AccessToken(
                OAuth2AccessToken.TokenType.BEARER, accessValue, issuedAt, expiresAt, parseScopes(row.getAccessTokenScopes()));
        OAuth2RefreshToken refreshToken = refreshValue == null
                ? null
                : new OAuth2RefreshToken(refreshValue, row.getRefreshTokenIssuedAt());
        return (T) new OAuth2AuthorizedClient(registration, principalName, accessToken, refreshToken);
    }

    @Override
    public void saveAuthorizedClient(OAuth2AuthorizedClient client, Authentication principal) {
        OAuth2AccessToken access = client.getAccessToken();
        OAuth2RefreshToken refresh = client.getRefreshToken();
        Instant now = Instant.now();
        tx.executeWithoutResult(status -> repository.upsert(
                client.getClientRegistration().getRegistrationId(),
                principal.getName(),
                cipher.encrypt(access.getTokenValue()),
                access.getIssuedAt(),
                access.getExpiresAt(),
                String.join(" ", access.getScopes()),
                refresh == null ? null : cipher.encrypt(refresh.getTokenValue()),
                refresh == null ? null : (refresh.getIssuedAt() != null ? refresh.getIssuedAt() : now),
                now
        ));
    }

    @Override
    public void removeAuthorizedClient(String clientRegistrationId, String principalName) {
        tx.executeWithoutResult(status -> repository.deleteByRegistrationAndPrincipal(clientRegistrationId, principalName));
    }

    public void expireAccessToken(String clientRegistrationId, String principalName) {
        Instant expired = Instant.now().minusSeconds(3600);
        tx.executeWithoutResult(status ->
                repository.expireAccessToken(clientRegistrationId, principalName, expired.minusSeconds(1), expired));
    }

    public boolean hasRefreshToken(String clientRegistrationId, String principalName) {
        return repository.findByClientRegistrationIdAndPrincipalName(clientRegistrationId, principalName)
                .map(row -> cipher.decrypt(row.getRefreshToken()) != null)
                .orElse(false);
    }

    public Set<String> grantedScopes(String clientRegistrationId, String principalName) {
        return repository.findByClientRegistrationIdAndPrincipalName(clientRegistrationId, principalName)
                .map(row -> parseScopes(row.getAccessTokenScopes()))
                .orElse(Set.of());
    }

    private static Set<String> parseScopes(String scopes) {
        if (scopes == null || scopes.isBlank()) {
            return Set.of();
        }
        return new LinkedHashSet<>(Arrays.asList(scopes.trim().split("[\\s,]+")));
    }
}
