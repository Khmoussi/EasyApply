package com.example.EasyApply.domain;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Optional;

public interface SubscriptionRepository extends JpaRepository<Subscription, Long> {

    Optional<Subscription> findByUserId(Long userId);

    Optional<Subscription> findByStripeCustomerId(String stripeCustomerId);

    Optional<Subscription> findByStripeSubscriptionId(String stripeSubscriptionId);

    /** Race-free trial creation for a new user. */
    @Modifying
    @Query(value = """
            insert into subscriptions (user_id, plan, status, trial_ends_at, current_period_start,
                                       current_period_end, cancel_at_period_end, updated_at)
            values (:userId, 'TRIAL', 'TRIALING', :trialEndsAt, :periodStart, :periodEnd, false, :now)
            on conflict (user_id) do nothing
            """, nativeQuery = true)
    int insertTrialIfMissing(
            @Param("userId") Long userId,
            @Param("trialEndsAt") Instant trialEndsAt,
            @Param("periodStart") Instant periodStart,
            @Param("periodEnd") Instant periodEnd,
            @Param("now") Instant now
    );

    /** Serializes admin changes to one user's plan. */
    @Query(value = "select id from subscriptions where user_id = :userId for update", nativeQuery = true)
    Optional<Long> lockByUserId(@Param("userId") Long userId);

    @Modifying(clearAutomatically = true)
    @Query(value = """
            update subscriptions set granted_plan = :plan, granted_until = :until, granted_at = :now,
                                     granted_by = :grantedBy, grant_note = :note
            where user_id = :userId
            """, nativeQuery = true)
    int grantPlan(
            @Param("userId") Long userId,
            @Param("plan") String plan,
            @Param("until") Instant until,
            @Param("grantedBy") String grantedBy,
            @Param("note") String note,
            @Param("now") Instant now
    );

    @Modifying(clearAutomatically = true)
    @Query(value = """
            update subscriptions set granted_plan = null, granted_until = null, granted_at = null,
                                     granted_by = null, grant_note = null
            where user_id = :userId and granted_plan is not null
            """, nativeQuery = true)
    int removeGrant(@Param("userId") Long userId);

    /** Turns a paid plan that was set by hand in the database back into the user's own trial. */
    @Modifying(clearAutomatically = true)
    @Query(value = """
            update subscriptions
            set plan = 'TRIAL', status = case when trial_ends_at > :now then 'TRIALING' else 'EXPIRED' end,
                cancel_at_period_end = false, updated_at = :now
            where user_id = :userId and plan <> 'TRIAL' and status in ('ACTIVE', 'PAST_DUE')
              and coalesce(stripe_subscription_id, '') = ''
            """, nativeQuery = true)
    int resetPlanSetByHand(@Param("userId") Long userId, @Param("now") Instant now);

    /** Returns 0 when the user is no longer on a trial (they subscribed meanwhile). */
    @Modifying(clearAutomatically = true)
    @Query(value = """
            update subscriptions set trial_ends_at = :endsAt, status = 'TRIALING', updated_at = :now
            where user_id = :userId and plan = 'TRIAL' and coalesce(stripe_subscription_id, '') = ''
            """, nativeQuery = true)
    int extendTrial(@Param("userId") Long userId, @Param("endsAt") Instant endsAt, @Param("now") Instant now);

    @Modifying
    @Query("delete from Subscription s where s.user.id = :userId")
    int deleteByUserId(@Param("userId") Long userId);
}
