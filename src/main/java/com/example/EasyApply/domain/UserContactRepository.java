package com.example.EasyApply.domain;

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

public interface UserContactRepository extends JpaRepository<UserContact, Long> {

    Optional<UserContact> findByUserIdAndCompanyEmailId(Long userId, Long companyEmailId);

    @Query("""
            select uc from UserContact uc
            join fetch uc.companyEmail ce
            join fetch ce.company c
            where uc.user.id = :userId
            order by uc.savedAt desc, uc.id desc
            """)
    List<UserContact> findAllByUserId(@Param("userId") Long userId);

    @Query(value = """
            select uc from UserContact uc
            join fetch uc.companyEmail ce
            join fetch ce.company c
            where uc.user.id = :userId
              and (:keyword = '' or lower(c.name) like lower(concat('%', :keyword, '%'))
                or lower(coalesce(c.domain, '')) like lower(concat('%', :keyword, '%'))
                or lower(coalesce(c.keywords, '')) like lower(concat('%', :keyword, '%'))
                or lower(ce.email) like lower(concat('%', :keyword, '%')))
              and (:location = '' or lower(coalesce(c.country, '')) like lower(concat('%', :location, '%'))
                or lower(coalesce(c.state, '')) like lower(concat('%', :location, '%'))
                or lower(coalesce(c.locationText, '')) like lower(concat('%', :location, '%')))
              and (:neverContacted = false or uc.lastSentAt is null)
            order by uc.savedAt desc, uc.id desc
            """,
            countQuery = """
            select count(uc) from UserContact uc
            join uc.companyEmail ce
            join ce.company c
            where uc.user.id = :userId
              and (:keyword = '' or lower(c.name) like lower(concat('%', :keyword, '%'))
                or lower(coalesce(c.domain, '')) like lower(concat('%', :keyword, '%'))
                or lower(coalesce(c.keywords, '')) like lower(concat('%', :keyword, '%'))
                or lower(ce.email) like lower(concat('%', :keyword, '%')))
              and (:location = '' or lower(coalesce(c.country, '')) like lower(concat('%', :location, '%'))
                or lower(coalesce(c.state, '')) like lower(concat('%', :location, '%'))
                or lower(coalesce(c.locationText, '')) like lower(concat('%', :location, '%')))
              and (:neverContacted = false or uc.lastSentAt is null)
            """)
    Page<UserContact> searchByUser(
            @Param("userId") Long userId,
            @Param("keyword") String keyword,
            @Param("location") String location,
            @Param("neverContacted") boolean neverContacted,
            Pageable pageable
    );

    @Transactional
    @Modifying
    @Query("delete from UserContact uc where uc.user.id = :userId and uc.id in :ids")
    int deleteForUser(@Param("userId") Long userId, @Param("ids") Collection<Long> ids);

    @Transactional
    @Modifying
    @Query("""
            update UserContact uc set uc.lastSentAt = :at
            where uc.user.id = :userId
              and uc.companyEmail.id in (select ce.id from CompanyEmail ce where lower(ce.email) = :email)
            """)
    int markSent(@Param("userId") Long userId, @Param("email") String email, @Param("at") Instant at);

    @Transactional
    @Modifying
    @Query("delete from UserContact uc where uc.user.id = :userId")
    int deleteAllForUser(@Param("userId") Long userId);
}
