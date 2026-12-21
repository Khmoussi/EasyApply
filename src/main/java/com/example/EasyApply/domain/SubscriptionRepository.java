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

    @Modifying
    @Query("delete from Subscription s where s.user.id = :userId")
    int deleteByUserId(@Param("userId") Long userId);
}
