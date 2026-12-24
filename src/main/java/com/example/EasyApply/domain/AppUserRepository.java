package com.example.EasyApply.domain;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Optional;

public interface AppUserRepository extends JpaRepository<AppUser, Long> {
    Optional<AppUser> findByGoogleSub(String googleSub);

    Optional<AppUser> findByEmailIgnoreCase(String email);

    @Transactional
    @Modifying(clearAutomatically = true)
    @Query(value = """
            update app_users set last_seen_at = :now
            where id = :id and (last_seen_at is null or last_seen_at < :notSince)
            """, nativeQuery = true)
    int touchLastSeen(@Param("id") Long id, @Param("now") Instant now, @Param("notSince") Instant notSince);

    /** Returns 0 when the account was already suspended. */
    @Transactional
    @Modifying(clearAutomatically = true)
    @Query(value = """
            update app_users set suspended_at = :now, suspended_reason = :reason
            where id = :id and suspended_at is null
            """, nativeQuery = true)
    int suspend(@Param("id") Long id, @Param("reason") String reason, @Param("now") Instant now);

    /** Returns 0 when the account was not suspended. */
    @Transactional
    @Modifying(clearAutomatically = true)
    @Query(value = """
            update app_users set suspended_at = null, suspended_reason = null
            where id = :id and suspended_at is not null
            """, nativeQuery = true)
    int restore(@Param("id") Long id);
}
