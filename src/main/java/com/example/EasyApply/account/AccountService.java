package com.example.EasyApply.account;

import com.example.EasyApply.Services.BillingService;
import com.example.EasyApply.Services.ContactLibraryService;
import com.example.EasyApply.Services.StripeBillingService;
import com.example.EasyApply.admin.AdminActivityLog;
import com.example.EasyApply.auth.GmailCredentialService;
import com.example.EasyApply.auth.JpaOAuth2AuthorizedClientService;
import com.example.EasyApply.auth.OAuthCredentialRepository;
import com.example.EasyApply.campaign.CampaignRepository;
import com.example.EasyApply.campaign.CampaignService;
import com.example.EasyApply.common.OutboundHttp;
import com.example.EasyApply.domain.AppUser;
import com.example.EasyApply.domain.Subscription;
import com.example.EasyApply.domain.SubscriptionRepository;
import com.example.EasyApply.domain.UsageCounterRepository;
import com.example.EasyApply.domain.UserContactRepository;
import com.example.EasyApply.profile.ProfileService;
import com.example.EasyApply.profile.UserDocumentRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;

import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/** Self-service account deletion and personal data export (GDPR articles 15, 17 and 20). */
@Service
public class AccountService {

    private static final Logger log = LoggerFactory.getLogger(AccountService.class);

    private final BillingService billingService;
    private final StripeBillingService stripeBillingService;
    private final CampaignService campaignService;
    private final CampaignRepository campaigns;
    private final ContactLibraryService contactLibrary;
    private final ProfileService profileService;
    private final UserDocumentRepository documents;
    private final UserContactRepository contacts;
    private final UsageCounterRepository usageCounters;
    private final SubscriptionRepository subscriptions;
    private final OAuthCredentialRepository credentials;
    private final JpaOAuth2AuthorizedClientService authorizedClients;
    private final AdminActivityLog adminActivity;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final RestClient http = OutboundHttp.restClient(Duration.ofSeconds(5), Duration.ofSeconds(10));
    private final URI googleRevokeUrl;

    public AccountService(
            BillingService billingService,
            StripeBillingService stripeBillingService,
            CampaignService campaignService,
            CampaignRepository campaigns,
            ContactLibraryService contactLibrary,
            ProfileService profileService,
            UserDocumentRepository documents,
            UserContactRepository contacts,
            UsageCounterRepository usageCounters,
            SubscriptionRepository subscriptions,
            OAuthCredentialRepository credentials,
            JpaOAuth2AuthorizedClientService authorizedClients,
            AdminActivityLog adminActivity,
            JdbcTemplate jdbc,
            PlatformTransactionManager transactionManager,
            @Value("${easyapply.google.revoke-url:https://oauth2.googleapis.com/revoke}") String googleRevokeUrl
    ) {
        this.googleRevokeUrl = URI.create(googleRevokeUrl);
        this.billingService = billingService;
        this.stripeBillingService = stripeBillingService;
        this.campaignService = campaignService;
        this.campaigns = campaigns;
        this.contactLibrary = contactLibrary;
        this.profileService = profileService;
        this.documents = documents;
        this.contacts = contacts;
        this.usageCounters = usageCounters;
        this.subscriptions = subscriptions;
        this.credentials = credentials;
        this.authorizedClients = authorizedClients;
        this.adminActivity = adminActivity;
        this.jdbc = jdbc;
        this.tx = new TransactionTemplate(transactionManager);
    }

    /**
     * Deletes the account and everything that belongs to it. Billing is cancelled first: when Stripe can't be
     * reached nothing is deleted, so a deleted user is never charged again. The shared company directory
     * (public business addresses found on company websites) is not personal data and stays.
     */
    public void deleteAccount(AppUser user) {
        Long userId = user.getId();
        String googleSub = user.getGoogleSub();

        campaigns.cancelAllActiveForUser(userId, Instant.now());
        stripeBillingService.cancelImmediatelyForAccountDeletion(billingService.findByUserId(userId));
        String grantToRevoke = googleGrant(googleSub);

        tx.executeWithoutResult(status -> {
            // Lock the user row: a campaign sender finishing its last email can no longer add rows for this user.
            jdbc.queryForList("select id from app_users where id = ? for update", Long.class, userId);
            campaigns.deleteAllForUser(userId);
            documents.deleteAllForUser(userId);
            contacts.deleteAllForUser(userId);
            usageCounters.deleteByUserId(userId);
            subscriptions.deleteByUserId(userId);
            credentials.deleteByPrincipal(googleSub);
            adminActivity.forgetUser(userId);
            jdbc.update("delete from spring_session where principal_name = ?", googleSub);
            jdbc.update("delete from app_users where id = ?", userId);
        });
        log.info("Deleted account {}", userId);

        if (grantToRevoke != null) {
            Thread.ofVirtual().name("revoke-google-grant").start(() -> revokeGoogleGrant(grantToRevoke));
        }
    }

    /** Everything stored about the user, as one JSON document. Tokens and file contents are not included. */
    public Map<String, Object> exportData(AppUser user) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("exportedAt", Instant.now());

        Map<String, Object> account = new LinkedHashMap<>();
        account.put("id", user.getId());
        account.put("email", user.getEmail());
        account.put("name", user.getName());
        account.put("picture", user.getPicture());
        account.put("createdAt", user.getCreatedAt());
        account.put("lastSeenAt", user.getLastSeenAt());
        if (user.isSuspended()) {
            account.put("suspendedAt", user.getSuspendedAt());
            account.put("suspendedReason", user.getSuspendedReason());
        }
        out.put("account", account);

        Subscription sub = billingService.findByUserId(user.getId());
        if (sub != null) {
            Map<String, Object> subscription = new LinkedHashMap<>();
            subscription.put("plan", sub.getPlan());
            subscription.put("status", sub.getStatus());
            subscription.put("trialEndsAt", sub.getTrialEndsAt());
            subscription.put("currentPeriodStart", sub.getCurrentPeriodStart());
            subscription.put("currentPeriodEnd", sub.getCurrentPeriodEnd());
            subscription.put("cancelAtPeriodEnd", sub.isCancelAtPeriodEnd());
            subscription.put("billingAccount", sub.getStripeCustomerId() != null);
            if (sub.getGrantedPlan() != null) {
                Map<String, Object> complimentary = new LinkedHashMap<>();
                complimentary.put("plan", sub.getGrantedPlan());
                complimentary.put("since", sub.getGrantedAt());
                complimentary.put("until", sub.getGrantedUntil());
                complimentary.put("note", sub.getGrantNote());
                subscription.put("complimentaryPlan", complimentary);
            }
            out.put("subscription", subscription);
        }
        out.put("usageThisMonth", billingService.getUsage(user));
        out.put("savedCv", profileService.cvMeta(user).map(ProfileService::toJson).orElse(null));
        out.put("contacts", contactLibrary.allMine(user));
        out.put("campaigns", campaignService.exportAll(user));
        // What our team changed on this account. Who did it stays out: that is the admin's personal data.
        out.put("changesByOurTeam", adminActivity.page(user.getId(), 0, 1000).items().stream().map(entry -> {
            Map<String, Object> change = new LinkedHashMap<>();
            change.put("at", entry.at());
            change.put("action", entry.action());
            change.put("details", entry.details());
            change.put("note", entry.note());
            return change;
        }).toList());
        return out;
    }

    private String googleGrant(String googleSub) {
        try {
            OAuth2AuthorizedClient client =
                    authorizedClients.loadAuthorizedClient(GmailCredentialService.REGISTRATION_ID, googleSub);
            if (client == null) {
                return null;
            }
            // Revoking the refresh token revokes the whole grant, access tokens included.
            return client.getRefreshToken() != null
                    ? client.getRefreshToken().getTokenValue()
                    : client.getAccessToken().getTokenValue();
        } catch (RuntimeException e) {
            log.warn("Could not load the Google grant to revoke: {}", e.toString());
            return null;
        }
    }

    private void revokeGoogleGrant(String token) {
        try {
            MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
            form.add("token", token);
            http.post()
                    .uri(googleRevokeUrl)
                    .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                    .body(form)
                    .retrieve()
                    .toBodilessEntity();
        } catch (RuntimeException e) {
            // Best effort: an expired or already revoked grant answers 400.
            log.info("Google grant revocation did not succeed: {}", e.getMessage());
        }
    }
}
