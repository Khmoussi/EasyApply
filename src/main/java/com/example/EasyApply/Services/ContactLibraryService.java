package com.example.EasyApply.Services;

import com.example.EasyApply.Data.CompanyDetailsRequest;
import com.example.EasyApply.Data.ContactDto;
import com.example.EasyApply.common.PageResponse;
import com.example.EasyApply.domain.AppUser;
import com.example.EasyApply.domain.AppUserRepository;
import com.example.EasyApply.domain.Company;
import com.example.EasyApply.domain.CompanyEmail;
import com.example.EasyApply.domain.CompanyEmailRepository;
import com.example.EasyApply.domain.CompanyRepository;
import com.example.EasyApply.domain.UserContact;
import com.example.EasyApply.domain.UserContactRepository;
import com.example.EasyApply.scraping.ScrapedContact;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.IOException;
import java.io.Writer;
import java.net.URI;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;

/**
 * The shared company directory (companies + emails found by scrapes) and each user's personal library.
 * Only scraped, public company addresses enter the shared directory; addresses typed in by a user never do.
 */
@Service
public class ContactLibraryService {

    private static final Logger log = LoggerFactory.getLogger(ContactLibraryService.class);

    private final CompanyRepository companyRepository;
    private final CompanyEmailRepository companyEmailRepository;
    private final UserContactRepository userContactRepository;
    private final AppUserRepository appUserRepository;
    private final TransactionTemplate tx;

    public ContactLibraryService(
            CompanyRepository companyRepository,
            CompanyEmailRepository companyEmailRepository,
            UserContactRepository userContactRepository,
            AppUserRepository appUserRepository,
            PlatformTransactionManager transactionManager
    ) {
        this.companyRepository = companyRepository;
        this.companyEmailRepository = companyEmailRepository;
        this.userContactRepository = userContactRepository;
        this.appUserRepository = appUserRepository;
        this.tx = new TransactionTemplate(transactionManager);
    }

    /**
     * Upserts companies + emails into the directory and links them into the user's library.
     * Each contact is saved on its own, so one conflicting row (two users scraping the same site at once)
     * never loses the others. Returns how many contacts were new to the user's library.
     */
    public int saveScrapeResults(AppUser user, List<ScrapedContact> results, List<String> keywords, List<String> locations) {
        if (results == null || results.isEmpty()) {
            return 0;
        }
        String keywordsText = join(keywords);
        String locationText = join(locations);
        int saved = 0;
        for (ScrapedContact result : results) {
            String email = normalizeEmail(result.email());
            CompanyDetailsRequest details = result.company();
            if (email == null || details == null || details.getWebsite() == null || details.getWebsite().isBlank()) {
                continue;
            }
            for (int attempt = 0; attempt < 2; attempt++) {
                try {
                    Boolean created = tx.execute(status -> saveOne(user.getId(), email, details, keywordsText, locationText));
                    if (Boolean.TRUE.equals(created)) {
                        saved++;
                    }
                    break;
                } catch (DataIntegrityViolationException race) {
                    if (attempt == 1) {
                        log.debug("Could not save contact {}: {}", email, race.getMessage());
                    }
                }
            }
        }
        return saved;
    }

    private boolean saveOne(Long userId, String email, CompanyDetailsRequest details, String keywordsText, String locationText) {
        Company company = upsertCompany(details, keywordsText, locationText);
        CompanyEmail companyEmail = companyEmailRepository
                .findByCompanyIdAndEmailIgnoreCase(company.getId(), email)
                .orElseGet(() -> {
                    CompanyEmail created = new CompanyEmail();
                    created.setCompany(company);
                    created.setEmail(email);
                    return companyEmailRepository.saveAndFlush(created);
                });
        if (userContactRepository.findByUserIdAndCompanyEmailId(userId, companyEmail.getId()).isPresent()) {
            return false;
        }
        UserContact contact = new UserContact();
        contact.setUser(appUserRepository.getReferenceById(userId));
        contact.setCompanyEmail(companyEmail);
        userContactRepository.saveAndFlush(contact);
        return true;
    }

    @Transactional(readOnly = true)
    public PageResponse<ContactDto> listMine(AppUser user, String keyword, String location, boolean neverContacted,
                                             Integer page, Integer size) {
        PageRequest pageable = PageRequest.of(PageResponse.safePage(page), PageResponse.safeSize(size, 50, 200));
        return PageResponse.of(
                userContactRepository.searchByUser(user.getId(), blankToEmpty(keyword), blankToEmpty(location), neverContacted, pageable),
                this::toDto);
    }

    @Transactional(readOnly = true)
    public PageResponse<ContactDto> searchDirectory(String keyword, String location, Integer page, Integer size) {
        PageRequest pageable = PageRequest.of(PageResponse.safePage(page), PageResponse.safeSize(size, 50, 200));
        return PageResponse.of(
                companyRepository.searchDirectory(blankToEmpty(keyword), blankToEmpty(location), pageable),
                this::toDirectoryDto);
    }

    /** The whole personal library (personal data export). */
    @Transactional(readOnly = true)
    public List<ContactDto> allMine(AppUser user) {
        return userContactRepository.findAllByUserId(user.getId()).stream().map(this::toDto).toList();
    }

    @Transactional
    public int deleteMine(AppUser user, Collection<Long> contactIds) {
        if (contactIds == null || contactIds.isEmpty()) {
            return 0;
        }
        return userContactRepository.deleteForUser(user.getId(), contactIds);
    }

    /** Marks the address as contacted in the user's library (called after each successful send). */
    public void recordSent(Long userId, String email, Instant at) {
        String normalized = normalizeEmail(email);
        if (normalized != null) {
            userContactRepository.markSent(userId, normalized, at);
        }
    }

    /** Previously found emails for a website (lets the scraper skip sites it already knows). */
    @Transactional(readOnly = true)
    public List<String> knownEmailsForWebsite(String website) {
        if (website == null || website.isBlank()) {
            return List.of();
        }
        return companyEmailRepository.findEmailsByWebsiteKey(normalizeWebsiteKey(website));
    }

    @Transactional(readOnly = true)
    public void exportCsv(AppUser user, Writer out) throws IOException {
        out.write('﻿'); // BOM so Excel opens UTF-8 correctly
        out.write("email,company,website,country,state,domain,linkedin,keywords,location,saved_at,last_sent_at\r\n");
        for (UserContact contact : userContactRepository.findAllByUserId(user.getId())) {
            CompanyEmail ce = contact.getCompanyEmail();
            Company c = ce.getCompany();
            out.write(String.join(",",
                    csv(ce.getEmail()), csv(c.getName()), csv(c.getWebsite()), csv(c.getCountry()), csv(c.getState()),
                    csv(c.getDomain()), csv(c.getLinkedinUrl()), csv(c.getKeywords()), csv(c.getLocationText()),
                    csv(contact.getSavedAt() == null ? null : contact.getSavedAt().toString()),
                    csv(contact.getLastSentAt() == null ? null : contact.getLastSentAt().toString())));
            out.write("\r\n");
        }
        out.flush();
    }

    private Company upsertCompany(CompanyDetailsRequest details, String keywordsText, String locationText) {
        String websiteKey = normalizeWebsiteKey(details.getWebsite());
        Company company = companyRepository.findByWebsiteKey(websiteKey).orElseGet(Company::new);
        company.setWebsiteKey(websiteKey);
        company.setWebsite(truncate(details.getWebsite().trim(), 512));
        if (details.getName() != null && !details.getName().isBlank()) {
            company.setName(truncate(details.getName().trim(), 512));
        } else if (company.getName() == null) {
            company.setName(truncate(websiteKey, 512));
        }
        if (details.getCountry() != null) {
            company.setCountry(truncate(blankToNull(details.getCountry()), 255));
        }
        if (details.getState() != null) {
            company.setState(truncate(blankToNull(details.getState()), 255));
        }
        if (details.getDomain() != null) {
            company.setDomain(truncate(blankToNull(details.getDomain()), 255));
        }
        if (details.getLinkedinUrl() != null) {
            company.setLinkedinUrl(truncate(blankToNull(details.getLinkedinUrl()), 1024));
        }
        if (details.getId() != null) {
            company.setProviderId(truncate(blankToNull(details.getId()), 128));
        }
        company.setKeywords(truncate(mergeText(company.getKeywords(), keywordsText), 2000));
        company.setLocationText(truncate(mergeText(company.getLocationText(), locationText), 1000));
        return companyRepository.saveAndFlush(company);
    }

    private ContactDto toDto(UserContact contact) {
        CompanyEmail ce = contact.getCompanyEmail();
        Company c = ce.getCompany();
        ContactDto dto = baseDto(c, ce.getEmail());
        dto.setContactId(contact.getId());
        dto.setSavedAt(contact.getSavedAt());
        dto.setLastSentAt(contact.getLastSentAt());
        return dto;
    }

    private ContactDto toDirectoryDto(CompanyEmail ce) {
        Company c = ce.getCompany();
        ContactDto dto = baseDto(c, ce.getEmail());
        dto.setSavedAt(ce.getFirstSeenAt());
        return dto;
    }

    private ContactDto baseDto(Company c, String email) {
        ContactDto dto = new ContactDto();
        dto.setCompanyId(c.getId());
        dto.setEmail(email);
        dto.setCompanyName(c.getName());
        dto.setWebsite(c.getWebsite());
        dto.setCountry(c.getCountry());
        dto.setState(c.getState());
        dto.setDomain(c.getDomain());
        dto.setLinkedinUrl(c.getLinkedinUrl());
        dto.setKeywords(c.getKeywords());
        dto.setLocationText(c.getLocationText());
        return dto;
    }

    public static String normalizeWebsiteKey(String website) {
        String raw = website.trim();
        try {
            String withScheme = raw.matches("(?i)^https?://.*") ? raw : "https://" + raw;
            URI uri = URI.create(withScheme);
            String host = uri.getHost() != null ? uri.getHost() : raw;
            String path = uri.getPath() != null ? uri.getPath() : "";
            String key = (host + path).toLowerCase(Locale.ROOT);
            while (key.endsWith("/")) {
                key = key.substring(0, key.length() - 1);
            }
            if (key.startsWith("www.")) {
                key = key.substring(4);
            }
            return truncate(key, 512);
        } catch (Exception e) {
            String key = raw.toLowerCase(Locale.ROOT);
            while (key.endsWith("/")) {
                key = key.substring(0, key.length() - 1);
            }
            return truncate(key, 512);
        }
    }

    /** CSV cell, quoted, and protected against spreadsheet formula injection. */
    static String csv(String value) {
        if (value == null) {
            return "";
        }
        String v = value;
        if (!v.isEmpty() && "=+-@\t\r".indexOf(v.charAt(0)) >= 0) {
            v = "'" + v;
        }
        return "\"" + v.replace("\"", "\"\"") + "\"";
    }

    private static String normalizeEmail(String email) {
        if (email == null || email.isBlank()) {
            return null;
        }
        return email.trim().toLowerCase(Locale.ROOT);
    }

    private static String join(List<String> values) {
        if (values == null || values.isEmpty()) {
            return null;
        }
        List<String> cleaned = new ArrayList<>();
        for (String v : values) {
            if (v != null && !v.isBlank()) {
                cleaned.add(v.trim());
            }
        }
        return cleaned.isEmpty() ? null : String.join(" ", cleaned);
    }

    private static String mergeText(String existing, String incoming) {
        if (incoming == null || incoming.isBlank()) {
            return existing;
        }
        if (existing == null || existing.isBlank()) {
            return incoming;
        }
        String lowerExisting = existing.toLowerCase(Locale.ROOT);
        StringBuilder out = new StringBuilder(existing);
        for (String token : incoming.split("\\s+")) {
            if (token.isBlank()) {
                continue;
            }
            if (!lowerExisting.contains(token.toLowerCase(Locale.ROOT))) {
                out.append(' ').append(token);
                lowerExisting = out.toString().toLowerCase(Locale.ROOT);
            }
        }
        return out.toString();
    }

    private static String truncate(String value, int max) {
        if (value == null) {
            return null;
        }
        return value.length() <= max ? value : value.substring(0, max);
    }

    private static String blankToEmpty(String value) {
        return value == null ? "" : value.trim();
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
