package com.example.EasyApply.campaign;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;


public interface CampaignRecipientRepository extends JpaRepository<CampaignRecipient, Long> {

    Optional<CampaignRecipient> findFirstByCampaignIdAndStatusOrderBySeqAsc(Long campaignId, RecipientStatus status);

    List<CampaignRecipient> findByCampaignIdOrderBySeqAsc(Long campaignId);

    long countByCampaignIdAndStatus(Long campaignId, RecipientStatus status);

    /** PENDING → SENDING (one attempt). 0 when another sender took it or the campaign was cancelled. */
    @Transactional
    @Modifying(clearAutomatically = true)
    @Query("""
            update CampaignRecipient r set r.status = com.example.EasyApply.campaign.RecipientStatus.SENDING,
                r.attempts = r.attempts + 1
            where r.id = :id and r.status = com.example.EasyApply.campaign.RecipientStatus.PENDING
            """)
    int markSending(@Param("id") Long id);

    @Transactional
    @Modifying(clearAutomatically = true)
    @Query("""
            update CampaignRecipient r set r.status = com.example.EasyApply.campaign.RecipientStatus.SENT,
                r.sentAt = :now, r.gmailMessageId = :messageId, r.error = null
            where r.id = :id
            """)
    int markSent(@Param("id") Long id, @Param("messageId") String messageId, @Param("now") Instant now);

    @Transactional
    @Modifying(clearAutomatically = true)
    @Query("""
            update CampaignRecipient r set r.status = com.example.EasyApply.campaign.RecipientStatus.FAILED, r.error = :error
            where r.id = :id
            """)
    int markFailed(@Param("id") Long id, @Param("error") String error);

    /** Back to PENDING for a retry; the attempt counts (network errors, Google-side failures). */
    @Transactional
    @Modifying(clearAutomatically = true)
    @Query("""
            update CampaignRecipient r set r.status = com.example.EasyApply.campaign.RecipientStatus.PENDING, r.error = :error
            where r.id = :id
            """)
    int retryLater(@Param("id") Long id, @Param("error") String error);

    /** Back to PENDING without counting the attempt (the campaign paused for a reason unrelated to this address). */
    @Transactional
    @Modifying(clearAutomatically = true)
    @Query("""
            update CampaignRecipient r set r.status = com.example.EasyApply.campaign.RecipientStatus.PENDING,
                r.attempts = case when r.attempts > 0 then r.attempts - 1 else 0 end
            where r.id = :id
            """)
    int releaseUnsent(@Param("id") Long id);

    /** Recipients left in SENDING by a crash: we can't know whether Gmail got them, so never resend silently. */
    @Transactional
    @Modifying(clearAutomatically = true)
    @Query("""
            update CampaignRecipient r set r.status = com.example.EasyApply.campaign.RecipientStatus.FAILED, r.error = :error
            where r.campaignId = :campaignId and r.status = com.example.EasyApply.campaign.RecipientStatus.SENDING
            """)
    int failInterrupted(@Param("campaignId") Long campaignId, @Param("error") String error);

    @Transactional
    @Modifying(clearAutomatically = true)
    @Query("""
            update CampaignRecipient r set r.status = com.example.EasyApply.campaign.RecipientStatus.SKIPPED
            where r.campaignId = :campaignId and r.status = com.example.EasyApply.campaign.RecipientStatus.PENDING
            """)
    int skipPending(@Param("campaignId") Long campaignId);

    @Transactional
    @Modifying(clearAutomatically = true)
    @Query("""
            update CampaignRecipient r set r.status = com.example.EasyApply.campaign.RecipientStatus.PENDING,
                r.attempts = 0, r.error = null
            where r.campaignId = :campaignId and r.status = com.example.EasyApply.campaign.RecipientStatus.FAILED
            """)
    int requeueFailed(@Param("campaignId") Long campaignId);

    /** Last successful send to each address by this user (for "already contacted" warnings). */
    @Query("""
            select lower(r.email), max(r.sentAt) from CampaignRecipient r, Campaign c
            where c.id = r.campaignId and c.userId = :userId
              and r.status = com.example.EasyApply.campaign.RecipientStatus.SENT
              and lower(r.email) in :emails
            group by lower(r.email)
            """)
    List<Object[]> lastSentByEmail(@Param("userId") Long userId, @Param("emails") Collection<String> emails);
}
