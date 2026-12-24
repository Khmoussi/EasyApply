package com.example.EasyApply.campaign;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

/**
 * State changes are conditional single-statement updates ("... where status = X"), so the API, the dispatcher
 * and a sender never overwrite each other's transitions.
 */

public interface CampaignRepository extends JpaRepository<Campaign, Long> {

    Page<Campaign> findByUserIdOrderByCreatedAtDesc(Long userId, Pageable pageable);

    Optional<Campaign> findByIdAndUserId(Long id, Long userId);

    long countByUserIdAndStatusIn(Long userId, Collection<CampaignStatus> statuses);

    @Query(value = """
            select c.id from campaigns c
            where c.status = 'QUEUED'
              and not exists (select 1 from campaigns s where s.user_id = c.user_id and s.status = 'SENDING')
              and not exists (select 1 from app_users u where u.id = c.user_id and u.suspended_at is not null)
            order by c.created_at
            limit :limit
            """, nativeQuery = true)
    List<Long> findClaimable(@Param("limit") int limit);

    @Transactional
    @Modifying(clearAutomatically = true)
    @Query("""
            update Campaign c set c.status = com.example.EasyApply.campaign.CampaignStatus.SENDING,
                c.heartbeatAt = :now, c.startedAt = coalesce(c.startedAt, :now), c.updatedAt = :now
            where c.id = :id and c.status = com.example.EasyApply.campaign.CampaignStatus.QUEUED
            """)
    int claim(@Param("id") Long id, @Param("now") Instant now);

    /** Returns 0 when the campaign is no longer SENDING (paused or cancelled meanwhile): the sender stops. */
    @Transactional
    @Modifying(clearAutomatically = true)
    @Query("""
            update Campaign c set c.heartbeatAt = :now
            where c.id = :id and c.status = com.example.EasyApply.campaign.CampaignStatus.SENDING
            """)
    int heartbeat(@Param("id") Long id, @Param("now") Instant now);

    @Transactional
    @Modifying(clearAutomatically = true)
    @Query("""
            update Campaign c set c.status = com.example.EasyApply.campaign.CampaignStatus.QUEUED, c.updatedAt = :now
            where c.status = com.example.EasyApply.campaign.CampaignStatus.SENDING
              and (c.heartbeatAt is null or c.heartbeatAt < :staleBefore)
            """)
    int requeueStale(@Param("staleBefore") Instant staleBefore, @Param("now") Instant now);

    @Transactional
    @Modifying(clearAutomatically = true)
    @Query("""
            update Campaign c set c.status = com.example.EasyApply.campaign.CampaignStatus.QUEUED, c.updatedAt = :now
            where c.id in :ids and c.status = com.example.EasyApply.campaign.CampaignStatus.SENDING
            """)
    int requeue(@Param("ids") Collection<Long> ids, @Param("now") Instant now);

    @Transactional
    @Modifying(clearAutomatically = true)
    @Query("""
            update Campaign c set c.status = com.example.EasyApply.campaign.CampaignStatus.QUEUED,
                c.pauseReason = null, c.resumeAt = null, c.updatedAt = :now
            where c.status = com.example.EasyApply.campaign.CampaignStatus.PAUSED
              and c.resumeAt is not null and c.resumeAt <= :now
            """)
    int autoResume(@Param("now") Instant now);

    @Transactional
    @Modifying(clearAutomatically = true)
    @Query("""
            update Campaign c set c.status = com.example.EasyApply.campaign.CampaignStatus.PAUSED,
                c.pauseReason = :reason, c.lastError = :error, c.resumeAt = :resumeAt, c.updatedAt = :now
            where c.id = :id and c.status = com.example.EasyApply.campaign.CampaignStatus.SENDING
            """)
    int pauseSending(@Param("id") Long id, @Param("reason") String reason, @Param("error") String error,
                     @Param("resumeAt") Instant resumeAt, @Param("now") Instant now);

    @Transactional
    @Modifying(clearAutomatically = true)
    @Query("""
            update Campaign c set c.status = com.example.EasyApply.campaign.CampaignStatus.COMPLETED,
                c.finishedAt = :now, c.pauseReason = null, c.resumeAt = null, c.updatedAt = :now
            where c.id = :id and c.status = com.example.EasyApply.campaign.CampaignStatus.SENDING
            """)
    int complete(@Param("id") Long id, @Param("now") Instant now);

    @Transactional
    @Modifying(clearAutomatically = true)
    @Query("update Campaign c set c.sentCount = c.sentCount + 1, c.updatedAt = :now where c.id = :id")
    int incrementSent(@Param("id") Long id, @Param("now") Instant now);

    @Transactional
    @Modifying(clearAutomatically = true)
    @Query("update Campaign c set c.failedCount = c.failedCount + :n, c.lastError = :error, c.updatedAt = :now where c.id = :id")
    int addFailed(@Param("id") Long id, @Param("n") int n, @Param("error") String error, @Param("now") Instant now);

    @Transactional
    @Modifying(clearAutomatically = true)
    @Query(value = """
            delete from campaign_attachments a
            using campaigns c
            where a.campaign_id = c.id and c.finished_at is not null and c.finished_at < :cutoff
            """, nativeQuery = true)
    int purgeAttachmentsFinishedBefore(@Param("cutoff") Instant cutoff);

    /** Stops everything a user has in flight (account deletion): a running sender stops at its next heartbeat. */
    @Transactional
    @Modifying(clearAutomatically = true)
    @Query("""
            update Campaign c set c.status = com.example.EasyApply.campaign.CampaignStatus.CANCELED,
                c.pauseReason = null, c.resumeAt = null, c.finishedAt = :now, c.updatedAt = :now
            where c.userId = :userId and c.status in (
                com.example.EasyApply.campaign.CampaignStatus.QUEUED,
                com.example.EasyApply.campaign.CampaignStatus.SENDING,
                com.example.EasyApply.campaign.CampaignStatus.PAUSED)
            """)
    int cancelAllActiveForUser(@Param("userId") Long userId, @Param("now") Instant now);

    /**
     * Stops sending for a suspended account: a running sender stops at its next heartbeat and nothing resumes by
     * itself. Campaigns the user paused keep their own reason.
     */
    @Transactional
    @Modifying(clearAutomatically = true)
    @Query("""
            update Campaign c set c.status = com.example.EasyApply.campaign.CampaignStatus.PAUSED,
                c.pauseReason = 'ACCOUNT_SUSPENDED', c.resumeAt = null, c.updatedAt = :now
            where c.userId = :userId and (
                c.status in (com.example.EasyApply.campaign.CampaignStatus.QUEUED,
                             com.example.EasyApply.campaign.CampaignStatus.SENDING)
                or (c.status = com.example.EasyApply.campaign.CampaignStatus.PAUSED and c.resumeAt is not null))
            """)
    int pauseAllForSuspendedUser(@Param("userId") Long userId, @Param("now") Instant now);

    /** Stops one campaign for good (admin). Returns 0 when it had already finished. */
    @Transactional
    @Modifying(clearAutomatically = true)
    @Query("""
            update Campaign c set c.status = com.example.EasyApply.campaign.CampaignStatus.CANCELED,
                c.pauseReason = null, c.resumeAt = null, c.finishedAt = :now, c.updatedAt = :now
            where c.id = :id and c.status in (
                com.example.EasyApply.campaign.CampaignStatus.QUEUED,
                com.example.EasyApply.campaign.CampaignStatus.SENDING,
                com.example.EasyApply.campaign.CampaignStatus.PAUSED)
            """)
    int cancelActive(@Param("id") Long id, @Param("now") Instant now);

    @Transactional
    @Modifying(clearAutomatically = true)
    @Query(value = "delete from campaigns where user_id = :userId", nativeQuery = true)
    int deleteAllForUser(@Param("userId") Long userId);
}
