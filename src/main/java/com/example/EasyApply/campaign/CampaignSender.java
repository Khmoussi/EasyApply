package com.example.EasyApply.campaign;

import com.example.EasyApply.Services.BillingService;
import com.example.EasyApply.Services.ContactLibraryService;
import com.example.EasyApply.auth.GmailCredentialService;
import com.example.EasyApply.auth.GmailReauthRequiredException;
import com.example.EasyApply.domain.AppUser;
import com.example.EasyApply.domain.AppUserRepository;
import com.example.EasyApply.domain.Subscription;
import com.example.EasyApply.mail.EmailComposer;
import com.example.EasyApply.mail.GmailClient;
import com.example.EasyApply.mail.GmailSendException;
import com.example.EasyApply.mail.LetterTemplate;
import jakarta.mail.MessagingException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.BooleanSupplier;

/**
 * Sends one campaign, one email at a time, until it is done, paused or cancelled.
 *
 * <p>Per email: reserve one send from the monthly quota, get a fresh Gmail token, send, record. Failures refund
 * the reservation and are classified: bad recipient → that email fails; temporary error → retried; expired
 * access, quota or Gmail limits → the whole campaign pauses with a reason the user can act on (and resumes by
 * itself when the reason is temporary).
 */
@Component
public class CampaignSender {

    private static final Logger log = LoggerFactory.getLogger(CampaignSender.class);

    private final CampaignRepository campaigns;
    private final CampaignRecipientRepository recipients;
    private final CampaignAttachmentRepository attachments;
    private final AppUserRepository users;
    private final BillingService billingService;
    private final GmailCredentialService gmailCredentials;
    private final GmailClient gmailClient;
    private final EmailComposer composer;
    private final ContactLibraryService contactLibrary;

    private final long sendDelayMs;
    private final String redirectAllTo;
    private final int maxAttempts;

    public CampaignSender(
            CampaignRepository campaigns,
            CampaignRecipientRepository recipients,
            CampaignAttachmentRepository attachments,
            AppUserRepository users,
            BillingService billingService,
            GmailCredentialService gmailCredentials,
            GmailClient gmailClient,
            EmailComposer composer,
            ContactLibraryService contactLibrary,
            @Value("${easyapply.mail.send-delay-ms:1500}") long sendDelayMs,
            @Value("${easyapply.mail.redirect-all-to:}") String redirectAllTo,
            @Value("${easyapply.mail.max-attempts:3}") int maxAttempts
    ) {
        this.campaigns = campaigns;
        this.recipients = recipients;
        this.attachments = attachments;
        this.users = users;
        this.billingService = billingService;
        this.gmailCredentials = gmailCredentials;
        this.gmailClient = gmailClient;
        this.composer = composer;
        this.contactLibrary = contactLibrary;
        this.sendDelayMs = Math.max(0, sendDelayMs);
        this.redirectAllTo = redirectAllTo == null || redirectAllTo.isBlank() ? null : redirectAllTo.trim();
        this.maxAttempts = Math.max(1, maxAttempts);
        if (this.redirectAllTo != null) {
            log.warn("easyapply.mail.redirect-all-to is set: every campaign email goes to {} instead of the real recipient",
                    this.redirectAllTo);
        }
    }

    /** Runs until the campaign leaves the SENDING state or {@code stopping} turns true. */
    public void run(long campaignId, BooleanSupplier stopping) {
        Campaign campaign = campaigns.findById(campaignId).orElse(null);
        if (campaign == null) {
            return;
        }
        AppUser user = users.findById(campaign.getUserId()).orElse(null);
        if (user == null) {
            campaigns.pauseSending(campaignId, PauseReason.USER.name(), "Account not found", null, Instant.now());
            return;
        }
        int interrupted = recipients.failInterrupted(campaignId,
                "Interrupted while sending (server restart). Check your Gmail Sent folder before retrying.");
        if (interrupted > 0) {
            campaigns.addFailed(campaignId, interrupted, "Some emails were interrupted by a server restart.", Instant.now());
        }
        EmailComposer.Attachment attachment = attachments.findById(campaignId)
                .map(a -> new EmailComposer.Attachment(a.getFilename(), a.getContentType(), a.getContent()))
                .orElse(null);
        if (campaign.getAttachmentName() != null && attachment == null) {
            campaigns.pauseSending(campaignId, PauseReason.USER.name(),
                    "The attachment is no longer available. Cancel this campaign and start a new one.", null, Instant.now());
            return;
        }

        boolean tokenRefreshed = false;
        while (!stopping.getAsBoolean()) {
            if (campaigns.heartbeat(campaignId, Instant.now()) == 0) {
                return; // paused or cancelled by the user
            }
            CampaignRecipient recipient = recipients
                    .findFirstByCampaignIdAndStatusOrderBySeqAsc(campaignId, RecipientStatus.PENDING)
                    .orElse(null);
            if (recipient == null) {
                campaigns.complete(campaignId, Instant.now());
                log.info("Campaign {} completed", campaignId);
                return;
            }

            Instant period = billingService.reserveSend(user);
            if (period == null) {
                pauseForBilling(campaignId, user);
                return;
            }

            String accessToken;
            try {
                accessToken = gmailCredentials.accessToken(user);
            } catch (GmailReauthRequiredException e) {
                billingService.refundSend(user, period);
                pause(campaignId, PauseReason.GMAIL_REAUTH_REQUIRED, null, null);
                return;
            }

            if (recipients.markSending(recipient.getId()) == 0) {
                billingService.refundSend(user, period);
                continue;
            }

            byte[] message;
            try {
                message = composer.compose(buildEmail(campaign, recipient, user, attachment));
            } catch (MessagingException | RuntimeException e) {
                billingService.refundSend(user, period);
                fail(campaignId, recipient, "Invalid email address or content: " + e.getMessage());
                continue;
            }

            try {
                String messageId = gmailClient.send(accessToken, message);
                Instant now = Instant.now();
                recipients.markSent(recipient.getId(), messageId, now);
                campaigns.incrementSent(campaignId, now);
                contactLibrary.recordSent(user.getId(), recipient.getEmail(), now);
                tokenRefreshed = false;
            } catch (GmailSendException e) {
                billingService.refundSend(user, period);
                switch (e.getKind()) {
                    case AUTH -> {
                        recipients.releaseUnsent(recipient.getId());
                        if (!tokenRefreshed) {
                            tokenRefreshed = true;
                            gmailCredentials.invalidateAccessToken(user);
                            continue;
                        }
                        pause(campaignId, PauseReason.GMAIL_REAUTH_REQUIRED, e.getMessage(), null);
                        return;
                    }
                    case REAUTH_REQUIRED -> {
                        recipients.releaseUnsent(recipient.getId());
                        pause(campaignId, PauseReason.GMAIL_REAUTH_REQUIRED, e.getMessage(), null);
                        return;
                    }
                    case RATE_LIMITED -> {
                        recipients.releaseUnsent(recipient.getId());
                        pause(campaignId, PauseReason.RATE_LIMITED, e.getMessage(), resumeAfter(e, Duration.ofMinutes(15)));
                        return;
                    }
                    case DAILY_LIMIT -> {
                        recipients.releaseUnsent(recipient.getId());
                        pause(campaignId, PauseReason.DAILY_LIMIT, e.getMessage(), resumeAfter(e, Duration.ofHours(6)));
                        return;
                    }
                    case SERVICE_DISABLED -> {
                        recipients.releaseUnsent(recipient.getId());
                        pause(campaignId, PauseReason.GMAIL_UNAVAILABLE, e.getMessage(), Instant.now().plus(Duration.ofMinutes(30)));
                        return;
                    }
                    case RECIPIENT_REJECTED -> fail(campaignId, recipient, e.getMessage());
                    case TRANSIENT -> {
                        if (recipient.getAttempts() + 1 >= maxAttempts) {
                            fail(campaignId, recipient, e.getMessage());
                        } else {
                            recipients.retryLater(recipient.getId(), e.getMessage());
                            sleep(Duration.ofSeconds(5L * (recipient.getAttempts() + 1)), stopping);
                        }
                    }
                }
            } catch (RuntimeException e) {
                billingService.refundSend(user, period);
                log.error("Unexpected error sending campaign {} recipient {}", campaignId, recipient.getId(), e);
                if (recipient.getAttempts() + 1 >= maxAttempts) {
                    fail(campaignId, recipient, "Unexpected error while sending.");
                } else {
                    recipients.retryLater(recipient.getId(), "Unexpected error while sending.");
                }
            }
            sleep(nextDelay(), stopping);
        }
    }

    private EmailComposer.Email buildEmail(Campaign campaign, CampaignRecipient recipient, AppUser user,
                                           EmailComposer.Attachment attachment) {
        LetterTemplate.Values values = LetterTemplate.valuesFor(
                recipient.getCompanyName(), recipient.getJobTitle(), campaign.getSenderName(), recipient.getEmail());
        String template = recipient.getBody() != null && !recipient.getBody().isBlank() ? recipient.getBody() : campaign.getBody();
        String subject = LetterTemplate.render(campaign.getSubject(), values);
        String to = recipient.getEmail();
        if (redirectAllTo != null) {
            subject = "[TEST → " + to + "] " + subject;
            to = redirectAllTo;
        }
        return new EmailComposer.Email(
                user.getEmail(),
                campaign.getSenderName(),
                to,
                subject,
                LetterTemplate.render(template, values),
                attachment
        );
    }

    /** Google's own "retry after" time when it gave one (kept between 1 minute and 24 hours), else the default. */
    static Instant resumeAfter(GmailSendException e, Duration fallback) {
        Instant now = Instant.now();
        Instant retryAfter = e.getRetryAfter();
        if (retryAfter == null) {
            return now.plus(fallback);
        }
        Instant earliest = now.plus(Duration.ofMinutes(1));
        Instant latest = now.plus(Duration.ofHours(24));
        return retryAfter.isBefore(earliest) ? earliest : retryAfter.isAfter(latest) ? latest : retryAfter;
    }

    private void pauseForBilling(long campaignId, AppUser user) {
        Subscription sub = billingService.getOrRefreshSubscription(user);
        if (billingService.canUseProduct(sub)) {
            // Out of sends this month: resume automatically when the new month starts.
            pause(campaignId, PauseReason.QUOTA_EXCEEDED, null, BillingService.monthEnd(Instant.now()));
        } else {
            pause(campaignId, PauseReason.SUBSCRIPTION_INACTIVE, null, null);
        }
    }

    private void pause(long campaignId, PauseReason reason, String error, Instant resumeAt) {
        campaigns.pauseSending(campaignId, reason.name(), truncate(error, 1000), resumeAt, Instant.now());
        log.info("Campaign {} paused: {}{}", campaignId, reason, resumeAt != null ? " until " + resumeAt : "");
    }

    private void fail(long campaignId, CampaignRecipient recipient, String error) {
        String message = truncate(error == null ? "Failed" : error, 500);
        recipients.markFailed(recipient.getId(), message);
        campaigns.addFailed(campaignId, 1, truncate(recipient.getEmail() + ": " + message, 1000), Instant.now());
    }

    private Duration nextDelay() {
        if (sendDelayMs == 0) {
            return Duration.ZERO;
        }
        long jitter = (long) (sendDelayMs * 0.3);
        return Duration.ofMillis(sendDelayMs + ThreadLocalRandom.current().nextLong(-jitter, jitter + 1));
    }

    private static void sleep(Duration duration, BooleanSupplier stopping) {
        long until = System.nanoTime() + duration.toNanos();
        try {
            while (!stopping.getAsBoolean()) {
                long remainingMs = (until - System.nanoTime()) / 1_000_000;
                if (remainingMs <= 0) {
                    return;
                }
                Thread.sleep(Math.min(remainingMs, 250));
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static String truncate(String value, int max) {
        if (value == null) {
            return null;
        }
        return value.length() <= max ? value : value.substring(0, max - 1) + "…";
    }
}
