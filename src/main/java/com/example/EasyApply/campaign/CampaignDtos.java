package com.example.EasyApply.campaign;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;

import java.time.Instant;
import java.util.List;

/** Request and response bodies of the campaign API. */
public final class CampaignDtos {

    public static final int MAX_RECIPIENTS = 500;

    private CampaignDtos() {
    }

    public enum AttachmentChoice { NONE, SAVED_CV, UPLOAD }

    public record RecipientInput(
            @NotBlank @Size(max = 320) String email,
            @Size(max = 300) String companyName,
            @Size(max = 300) String jobTitle,
            @Size(max = 1000) String jobUrl,
            @Size(max = 20000) String body
    ) {
    }

    public record CreateCampaignRequest(
            @Size(max = 32) String mode,
            @NotBlank @Size(max = 300) String subject,
            @NotBlank @Size(max = 20000) String body,
            @Size(max = 100) String senderName,
            AttachmentChoice attachment,
            @NotEmpty @Size(max = MAX_RECIPIENTS) List<@Valid RecipientInput> recipients
    ) {
    }

    public record CampaignSummary(
            Long id,
            String status,
            String mode,
            String subject,
            int totalCount,
            int sentCount,
            int failedCount,
            int remainingCount,
            String pauseReason,
            String pauseMessage,
            String lastError,
            Instant resumeAt,
            String attachmentName,
            Instant createdAt,
            Instant startedAt,
            Instant finishedAt
    ) {
        static CampaignSummary of(Campaign c) {
            PauseReason reason = PauseReason.parse(c.getPauseReason());
            int remaining = c.getStatus() == CampaignStatus.CANCELED
                    ? 0
                    : Math.max(0, c.getTotalCount() - c.getSentCount() - c.getFailedCount());
            return new CampaignSummary(
                    c.getId(),
                    c.getStatus().name(),
                    c.getMode(),
                    c.getSubject(),
                    c.getTotalCount(),
                    c.getSentCount(),
                    c.getFailedCount(),
                    remaining,
                    c.getStatus() == CampaignStatus.PAUSED ? c.getPauseReason() : null,
                    c.getStatus() == CampaignStatus.PAUSED && reason != null ? reason.getMessage() : null,
                    c.getLastError(),
                    c.getStatus() == CampaignStatus.PAUSED ? c.getResumeAt() : null,
                    c.getAttachmentName(),
                    c.getCreatedAt(),
                    c.getStartedAt(),
                    c.getFinishedAt()
            );
        }
    }

    public record RecipientView(
            Long id,
            String email,
            String companyName,
            String jobTitle,
            String jobUrl,
            boolean customLetter,
            String status,
            String error,
            int attempts,
            Instant sentAt
    ) {
        static RecipientView of(CampaignRecipient r) {
            return new RecipientView(
                    r.getId(),
                    r.getEmail(),
                    r.getCompanyName(),
                    r.getJobTitle(),
                    r.getJobUrl(),
                    r.getBody() != null && !r.getBody().isBlank(),
                    r.getStatus().name(),
                    r.getError(),
                    r.getAttempts(),
                    r.getSentAt()
            );
        }
    }

    public record CampaignDetail(
            CampaignSummary campaign,
            String body,
            String senderName,
            String fromEmail,
            List<RecipientView> recipients
    ) {
    }
}
