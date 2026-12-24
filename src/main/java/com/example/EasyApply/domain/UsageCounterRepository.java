package com.example.EasyApply.domain;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Optional;

public interface UsageCounterRepository extends JpaRepository<UsageCounter, Long> {

    Optional<UsageCounter> findByUserIdAndPeriodStart(Long userId, Instant periodStart);

    /** Race-free "create if missing" (two concurrent first requests must not fail). */
    @Modifying
    @Query(value = """
            insert into usage_counters (user_id, period_start, companies_used, sends_used, ai_used)
            values (:userId, :periodStart, 0, 0, 0)
            on conflict (user_id, period_start) do nothing
            """, nativeQuery = true)
    int insertIfMissing(@Param("userId") Long userId, @Param("periodStart") Instant periodStart);

    @Modifying(clearAutomatically = true)
    @Query(value = """
            update usage_counters set companies_used = companies_used + :n
            where user_id = :userId and period_start = :periodStart
            """, nativeQuery = true)
    int addCompanies(@Param("userId") Long userId, @Param("periodStart") Instant periodStart, @Param("n") int n);

    /** Reserves one send if the user is still under the limit. Returns 1 on success, 0 when exhausted. */
    @Modifying(clearAutomatically = true)
    @Query(value = """
            update usage_counters set sends_used = sends_used + 1
            where user_id = :userId and period_start = :periodStart and sends_used < :limit
            """, nativeQuery = true)
    int reserveSend(@Param("userId") Long userId, @Param("periodStart") Instant periodStart, @Param("limit") int limit);

    @Modifying(clearAutomatically = true)
    @Query(value = """
            update usage_counters set sends_used = greatest(sends_used - 1, 0)
            where user_id = :userId and period_start = :periodStart
            """, nativeQuery = true)
    int refundSend(@Param("userId") Long userId, @Param("periodStart") Instant periodStart);

    /** Reserves one AI generation if under the limit. Returns 1 on success, 0 when exhausted. */
    @Modifying(clearAutomatically = true)
    @Query(value = """
            update usage_counters set ai_used = ai_used + 1
            where user_id = :userId and period_start = :periodStart and ai_used < :limit
            """, nativeQuery = true)
    int reserveAi(@Param("userId") Long userId, @Param("periodStart") Instant periodStart, @Param("limit") int limit);

    @Modifying(clearAutomatically = true)
    @Query(value = """
            update usage_counters set ai_used = greatest(ai_used - 1, 0)
            where user_id = :userId and period_start = :periodStart
            """, nativeQuery = true)
    int refundAi(@Param("userId") Long userId, @Param("periodStart") Instant periodStart);

    @Modifying(clearAutomatically = true)
    @Query(value = """
            update usage_counters set companies_used = 0, sends_used = 0, ai_used = 0
            where user_id = :userId and period_start = :periodStart
            """, nativeQuery = true)
    int reset(@Param("userId") Long userId, @Param("periodStart") Instant periodStart);

    @Modifying
    @Query("delete from UsageCounter u where u.user.id = :userId")
    int deleteByUserId(@Param("userId") Long userId);
}
