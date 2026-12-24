package com.example.EasyApply.campaign;

import com.example.EasyApply.Services.BillingService;
import com.example.EasyApply.auth.GmailCredentialService;
import com.example.EasyApply.auth.GmailReauthRequiredException;
import com.example.EasyApply.campaign.CampaignDtos.AttachmentChoice;
import com.example.EasyApply.campaign.CampaignDtos.CampaignDetail;
import com.example.EasyApply.campaign.CampaignDtos.CampaignSummary;
import com.example.EasyApply.campaign.CampaignDtos.CreateCampaignRequest;
import com.example.EasyApply.campaign.CampaignDtos.RecipientInput;
import com.example.EasyApply.campaign.CampaignDtos.RecipientView;
import com.example.EasyApply.common.ApiException;
import com.example.EasyApply.common.DocumentFiles;
import com.example.EasyApply.common.ErrorCodes;
import com.example.EasyApply.common.PageResponse;
import com.example.EasyApply.domain.AppUser;
import com.example.EasyApply.mail.EmailComposer;
import com.example.EasyApply.mail.LetterTemplate;
import com.example.EasyApply.profile.ProfileService;
import com.example.EasyApply.profile.UserDocument;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

@Service
public class CampaignService {

    /** Unfinished campaigns (queued, sending or paused) a user may have at once. */
    public static final int MAX_ACTIVE_CAMPAIGNS = 5;
    private static final Set<String> MODES = Set.of("COMPANIES", "JOBS", "CONTACTS", "MANUAL");

    private final CampaignRepository campaigns;
    private final CampaignRecipientRepository recipients;
    private final CampaignAttachmentRepository attachments;
    private final BillingService billingService;
    private final GmailCredentialService gmailCredentials;
    private final ProfileService profileService;
    private final CampaignDispatcher dispatcher;
    private final TransactionTemplate tx;

    public CampaignService(
            CampaignRepository campaigns,
            CampaignRecipientRepository recipients,
            CampaignAttachmentRepository attachments,
            BillingService billingService,
            GmailCredentialService gmailCredentials,
            ProfileService profileService,
            CampaignDispatcher dispatcher,
            PlatformTransactionManager transactionManager
    ) {
        this.campaigns = campaigns;
        this.recipients = recipients;
        this.attachments = attachments;
        this.billingService = billingService;
        this.gmailCredentials = gmailCredentials;
        this.profileService = profileService;
        this.dispatcher = dispatcher;
        this.tx = new TransactionTemplate(transactionManager);
    }

    public CampaignSummary create(AppUser user, CreateCampaignRequest request, MultipartFile upload) {
        String mode = request.mode() == null ? "COMPANIES" : request.mode().trim().toUpperCase(Locale.ROOT);
        if (!MODES.contains(mode)) {
            throw ApiException.badRequest(ErrorCodes.VALIDATION_FAILED, "Unknown campaign mode.");
        }
        String senderName = clean(request.senderName(), 100);
        if (senderName == null) {
            senderName = clean(user.getName(), 100);
        }
        String subject = clean(request.subject(), 300);
        String body = request.body() == null ? "" : request.body().strip();
        if (subject == null || body.isEmpty()) {
            throw ApiException.badRequest(ErrorCodes.VALIDATION_FAILED, "Add a subject and a message.");
        }
        checkPlaceholders(subject, body, senderName);

        List<RecipientInput> unique = dedupe(request.recipients());
        if (unique.isEmpty()) {
            throw ApiException.badRequest(ErrorCodes.VALIDATION_FAILED, "Add at least one recipient.");
        }
        for (RecipientInput r : unique) {
            if (r.body() != null && !r.body().isBlank()) {
                checkPlaceholders(subject, r.body(), senderName);
            }
        }

        if (!gmailCredentials.isConnected(user)) {
            throw new GmailReauthRequiredException();
        }
        billingService.assertCanSend(user, unique.size());
        long active = campaigns.countByUserIdAndStatusIn(user.getId(),
                EnumSet.of(CampaignStatus.QUEUED, CampaignStatus.SENDING, CampaignStatus.PAUSED));
        if (active >= MAX_ACTIVE_CAMPAIGNS) {
            throw ApiException.conflict(ErrorCodes.CAMPAIGN_STATE,
                    "You already have " + active + " campaigns in progress. Let one finish or cancel it first.");
        }

        EmailComposer.Attachment attachment = resolveAttachment(user, request.attachment(), upload);
        String finalSenderName = senderName;
        Campaign saved = tx.execute(status -> {
            Campaign campaign = new Campaign();
            campaign.setUserId(user.getId());
            campaign.setStatus(CampaignStatus.QUEUED);
            campaign.setMode(mode);
            campaign.setSubject(subject);
            campaign.setBody(body);
            campaign.setSenderName(finalSenderName);
            campaign.setFromEmail(user.getEmail());
            campaign.setAttachmentName(attachment != null ? attachment.filename() : null);
            campaign.setTotalCount(unique.size());
            Campaign persisted = campaigns.save(campaign);

            List<CampaignRecipient> rows = new ArrayList<>(unique.size());
            int seq = 0;
            for (RecipientInput input : unique) {
                CampaignRecipient row = new CampaignRecipient();
                row.setCampaignId(persisted.getId());
                row.setSeq(seq++);
                row.setEmail(input.email().trim());
                row.setCompanyName(clean(input.companyName(), 300));
                row.setJobTitle(clean(input.jobTitle(), 300));
                row.setJobUrl(cleanUrl(input.jobUrl()));
                row.setBody(input.body() == null || input.body().isBlank() ? null : input.body().strip());
                row.setStatus(RecipientStatus.PENDING);
                rows.add(row);
            }
            recipients.saveAll(rows);
            if (attachment != null) {
                attachments.save(new CampaignAttachment(
                        persisted.getId(), attachment.filename(), attachment.contentType(), attachment.content()));
            }
            return persisted;
        });
        dispatcher.wakeUp();
        return CampaignSummary.of(saved);
    }

    public PageResponse<CampaignSummary> list(AppUser user, Integer page, Integer size) {
        int p = PageResponse.safePage(page);
        int s = PageResponse.safeSize(size, 20, 100);
        return PageResponse.of(campaigns.findByUserIdOrderByCreatedAtDesc(user.getId(), PageRequest.of(p, s)), CampaignSummary::of);
    }

    public CampaignDetail get(AppUser user, Long id) {
        return detail(owned(user, id));
    }

    /** Every campaign of the user with its recipients, newest first (personal data export). */
    public List<CampaignDetail> exportAll(AppUser user) {
        List<CampaignDetail> all = new ArrayList<>();
        int page = 0;
        Page<Campaign> batch;
        do {
            batch = campaigns.findByUserIdOrderByCreatedAtDesc(user.getId(), PageRequest.of(page++, 100));
            for (Campaign campaign : batch.getContent()) {
                all.add(detail(campaign));
            }
        } while (batch.hasNext());
        return all;
    }

    private CampaignDetail detail(Campaign campaign) {
        List<RecipientView> rows = recipients.findByCampaignIdOrderBySeqAsc(campaign.getId()).stream()
                .map(RecipientView::of)
                .toList();
        return new CampaignDetail(CampaignSummary.of(campaign), campaign.getBody(), campaign.getSenderName(),
                campaign.getFromEmail(), rows);
    }

    public CampaignSummary pause(AppUser user, Long id) {
        Campaign campaign = owned(user, id);
        if (campaign.getStatus() != CampaignStatus.QUEUED && campaign.getStatus() != CampaignStatus.SENDING) {
            throw stateError("Only queued or sending campaigns can be paused.");
        }
        tx.executeWithoutResult(status -> {
            Campaign c = campaigns.findById(id).orElseThrow();
            if (c.getStatus() == CampaignStatus.QUEUED || c.getStatus() == CampaignStatus.SENDING) {
                c.setStatus(CampaignStatus.PAUSED);
                c.setPauseReason(PauseReason.USER.name());
                c.setResumeAt(null);
            }
        });
        return CampaignSummary.of(owned(user, id));
    }

    public CampaignSummary resume(AppUser user, Long id) {
        Campaign campaign = owned(user, id);
        if (campaign.getStatus() != CampaignStatus.PAUSED) {
            throw stateError("Only paused campaigns can be resumed.");
        }
        if (!gmailCredentials.isConnected(user)) {
            throw new GmailReauthRequiredException();
        }
        int remaining = (int) recipients.countByCampaignIdAndStatus(id, RecipientStatus.PENDING);
        billingService.assertCanSend(user, Math.min(1, remaining));
        tx.executeWithoutResult(status -> {
            Campaign c = campaigns.findById(id).orElseThrow();
            if (c.getStatus() == CampaignStatus.PAUSED) {
                c.setStatus(CampaignStatus.QUEUED);
                c.setPauseReason(null);
                c.setResumeAt(null);
            }
        });
        dispatcher.wakeUp();
        return CampaignSummary.of(owned(user, id));
    }

    public CampaignSummary cancel(AppUser user, Long id) {
        Campaign campaign = owned(user, id);
        if (!campaign.getStatus().isActive()) {
            throw stateError("This campaign has already finished.");
        }
        tx.executeWithoutResult(status -> {
            Campaign c = campaigns.findById(id).orElseThrow();
            if (c.getStatus().isActive()) {
                c.setStatus(CampaignStatus.CANCELED);
                c.setPauseReason(null);
                c.setResumeAt(null);
                c.setFinishedAt(Instant.now());
            }
        });
        recipients.skipPending(id);
        return CampaignSummary.of(owned(user, id));
    }

    /** Stops anyone's campaign for good (admin); unsent recipients are skipped. False when it had already finished. */
    public boolean stop(Long id) {
        if (campaigns.cancelActive(id, Instant.now()) == 0) {
            return false;
        }
        recipients.skipPending(id);
        return true;
    }

    /** Sends the failed emails of a finished campaign again. */
    public CampaignSummary retryFailed(AppUser user, Long id) {
        Campaign campaign = owned(user, id);
        if (campaign.getStatus() != CampaignStatus.COMPLETED) {
            throw stateError("Failed emails can be retried once the campaign has finished.");
        }
        int failed = (int) recipients.countByCampaignIdAndStatus(id, RecipientStatus.FAILED);
        if (failed == 0) {
            throw stateError("There are no failed emails to retry.");
        }
        if (!gmailCredentials.isConnected(user)) {
            throw new GmailReauthRequiredException();
        }
        billingService.assertCanSend(user, failed);
        tx.executeWithoutResult(status -> {
            Campaign c = campaigns.findById(id).orElseThrow();
            if (c.getStatus() != CampaignStatus.COMPLETED) {
                return;
            }
            int requeued = recipients.requeueFailed(id);
            c.setFailedCount(Math.max(0, c.getFailedCount() - requeued));
            c.setStatus(CampaignStatus.QUEUED);
            c.setFinishedAt(null);
            c.setLastError(null);
        });
        dispatcher.wakeUp();
        return CampaignSummary.of(owned(user, id));
    }

    /** When each address was last emailed by this user (addresses never emailed are absent). */
    public Map<String, Instant> lastSent(AppUser user, Collection<String> emails) {
        Set<String> normalized = new LinkedHashSet<>();
        for (String email : emails) {
            if (email != null && !email.isBlank() && normalized.size() < 1000) {
                normalized.add(email.trim().toLowerCase(Locale.ROOT));
            }
        }
        Map<String, Instant> result = new LinkedHashMap<>();
        if (normalized.isEmpty()) {
            return result;
        }
        for (Object[] row : recipients.lastSentByEmail(user.getId(), normalized)) {
            result.put((String) row[0], (Instant) row[1]);
        }
        return result;
    }

    // ---------------------------------------------------------------- helpers

    private Campaign owned(AppUser user, Long id) {
        return campaigns.findByIdAndUserId(id, user.getId())
                .orElseThrow(() -> ApiException.notFound("Campaign not found."));
    }

    private EmailComposer.Attachment resolveAttachment(AppUser user, AttachmentChoice choice, MultipartFile upload) {
        AttachmentChoice effective = choice != null ? choice : (upload != null && !upload.isEmpty() ? AttachmentChoice.UPLOAD : AttachmentChoice.NONE);
        return switch (effective) {
            case NONE -> null;
            case SAVED_CV -> {
                UserDocument cv = profileService.loadCv(user).orElseThrow(() ->
                        ApiException.badRequest(ErrorCodes.INVALID_FILE, "You haven't saved a CV yet. Upload one in your account."));
                yield new EmailComposer.Attachment(cv.getFilename(), cv.getContentType(), cv.getContent());
            }
            case UPLOAD -> {
                DocumentFiles.Validated file = DocumentFiles.validate(upload);
                yield new EmailComposer.Attachment(file.filename(), file.contentType(), file.content());
            }
        };
    }

    private static List<RecipientInput> dedupe(List<RecipientInput> input) {
        Map<String, RecipientInput> byEmail = new LinkedHashMap<>();
        List<String> invalid = new ArrayList<>();
        for (RecipientInput r : input == null ? List.<RecipientInput>of() : input) {
            if (r == null || r.email() == null) {
                continue;
            }
            String raw = r.email().trim();
            String address = EmailComposer.bareAddress(raw);
            if (address == null) {
                invalid.add(raw);
                continue;
            }
            // "Jobs <jobs@acme.com>" and "JOBS@acme.com" are the same mailbox: keep one, stored as the bare address.
            byEmail.putIfAbsent(address.toLowerCase(Locale.ROOT),
                    new RecipientInput(address, r.companyName(), r.jobTitle(), r.jobUrl(), r.body()));
        }
        if (!invalid.isEmpty()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, ErrorCodes.VALIDATION_FAILED,
                    "Some email addresses are not valid: " + String.join(", ", invalid.subList(0, Math.min(5, invalid.size())))
                            + (invalid.size() > 5 ? " …" : ""),
                    Map.of("invalidEmails", invalid));
        }
        if (byEmail.size() > CampaignDtos.MAX_RECIPIENTS) {
            throw ApiException.badRequest(ErrorCodes.VALIDATION_FAILED,
                    "A campaign can have at most " + CampaignDtos.MAX_RECIPIENTS + " recipients.");
        }
        return new ArrayList<>(byEmail.values());
    }

    private static void checkPlaceholders(String subject, String body, String senderName) {
        List<String> unknown = new ArrayList<>(LetterTemplate.unknownPlaceholders(subject));
        for (String p : LetterTemplate.unknownPlaceholders(body)) {
            if (!unknown.contains(p)) {
                unknown.add(p);
            }
        }
        if (!unknown.isEmpty()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, ErrorCodes.VALIDATION_FAILED,
                    "Unknown placeholder " + String.join(", ", unknown)
                            + ". Use {{company}}, {{jobTitle}} or {{name}}.",
                    Map.of("unknownPlaceholders", unknown));
        }
        String both = subject + "\n" + body;
        boolean needsName = both.contains("[Your Name]")
                || both.matches("(?s).*\\{\\{\\s*(?i:name|senderName|yourName)\\s*}}.*");
        if (needsName && senderName == null) {
            throw ApiException.badRequest(ErrorCodes.VALIDATION_FAILED, "Add your name: your letter uses it as a placeholder.");
        }
    }

    private static ApiException stateError(String message) {
        return ApiException.conflict(ErrorCodes.CAMPAIGN_STATE, message);
    }

    private static String clean(String value, int max) {
        if (value == null) {
            return null;
        }
        String trimmed = value.replaceAll("[\\r\\n\\t]+", " ").trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        return trimmed.length() <= max ? trimmed : trimmed.substring(0, max);
    }

    private static String cleanUrl(String value) {
        String url = clean(value, 1000);
        if (url == null) {
            return null;
        }
        String lower = url.toLowerCase(Locale.ROOT);
        return lower.startsWith("http://") || lower.startsWith("https://") ? url : null;
    }
}
