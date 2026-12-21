package com.example.EasyApply.campaign;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;

/** Privacy: attachments (CVs) copied into campaigns are deleted 30 days after the campaign ended. */
@Component
public class CampaignRetentionJob {

    private static final Logger log = LoggerFactory.getLogger(CampaignRetentionJob.class);
    static final Duration ATTACHMENT_RETENTION = Duration.ofDays(30);

    private final CampaignRepository campaigns;

    public CampaignRetentionJob(CampaignRepository campaigns) {
        this.campaigns = campaigns;
    }

    @Scheduled(initialDelayString = "PT5M", fixedDelayString = "PT6H")
    public void purgeOldAttachments() {
        try {
            int purged = campaigns.purgeAttachmentsFinishedBefore(Instant.now().minus(ATTACHMENT_RETENTION));
            if (purged > 0) {
                log.info("Deleted {} campaign attachment(s) older than {} days", purged, ATTACHMENT_RETENTION.toDays());
            }
        } catch (RuntimeException e) {
            log.warn("Attachment retention job failed: {}", e.getMessage());
        }
    }
}
