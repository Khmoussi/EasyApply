package com.example.EasyApply.auth;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Optional;

public interface OAuthCredentialRepository extends JpaRepository<OAuthCredential, Long> {

    Optional<OAuthCredential> findByClientRegistrationIdAndPrincipalName(String clientRegistrationId, String principalName);

    /**
     * Insert-or-update in one statement (two logins racing can't hit the unique key). A login that returns
     * no refresh token keeps the one already stored.
     */
    @Modifying
    @Query(value = """
            insert into oauth_credentials (client_registration_id, principal_name, access_token, access_token_issued_at,
                                           access_token_expires_at, access_token_scopes, refresh_token,
                                           refresh_token_issued_at, updated_at)
            values (:registrationId, :principal, :accessToken, :issuedAt, :expiresAt, :scopes, :refreshToken,
                    :refreshIssuedAt, :now)
            on conflict (client_registration_id, principal_name) do update set
                access_token = excluded.access_token,
                access_token_issued_at = excluded.access_token_issued_at,
                access_token_expires_at = excluded.access_token_expires_at,
                access_token_scopes = excluded.access_token_scopes,
                refresh_token = coalesce(excluded.refresh_token, oauth_credentials.refresh_token),
                refresh_token_issued_at = case when excluded.refresh_token is null
                                               then oauth_credentials.refresh_token_issued_at
                                               else excluded.refresh_token_issued_at end,
                updated_at = excluded.updated_at
            """, nativeQuery = true)
    int upsert(
            @Param("registrationId") String registrationId,
            @Param("principal") String principal,
            @Param("accessToken") String accessToken,
            @Param("issuedAt") Instant issuedAt,
            @Param("expiresAt") Instant expiresAt,
            @Param("scopes") String scopes,
            @Param("refreshToken") String refreshToken,
            @Param("refreshIssuedAt") Instant refreshIssuedAt,
            @Param("now") Instant now
    );

    /** Forces the next use to refresh the access token (after Gmail rejected it). */
    @Modifying
    @Query("""
            update OAuthCredential c set c.accessTokenIssuedAt = :issuedAt, c.accessTokenExpiresAt = :expiresAt
            where c.clientRegistrationId = :registrationId and c.principalName = :principal
            """)
    int expireAccessToken(
            @Param("registrationId") String registrationId,
            @Param("principal") String principal,
            @Param("issuedAt") Instant issuedAt,
            @Param("expiresAt") Instant expiresAt
    );

    @Modifying
    @Query("delete from OAuthCredential c where c.clientRegistrationId = :registrationId and c.principalName = :principal")
    int deleteByRegistrationAndPrincipal(@Param("registrationId") String registrationId, @Param("principal") String principal);

    @Modifying
    @Query("delete from OAuthCredential c where c.principalName = :principal")
    int deleteByPrincipal(@Param("principal") String principal);
}
