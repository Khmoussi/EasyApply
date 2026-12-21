package com.example.EasyApply.domain;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface CompanyEmailRepository extends JpaRepository<CompanyEmail, Long> {
    Optional<CompanyEmail> findByCompanyIdAndEmailIgnoreCase(Long companyId, String email);

    /** Emails already found for a website by earlier scrapes (any user), oldest first. */
    @Query("""
            select ce.email from CompanyEmail ce
            where ce.company.websiteKey = :websiteKey
            order by ce.firstSeenAt asc, ce.id asc
            """)
    List<String> findEmailsByWebsiteKey(@Param("websiteKey") String websiteKey);
}
