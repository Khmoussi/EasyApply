package com.example.EasyApply.scraping;

import com.example.EasyApply.Data.CompanyDetailsRequest;
import com.example.EasyApply.Data.ScrapeEmailsRequest;
import com.example.EasyApply.Services.BillingService;
import com.example.EasyApply.Services.ContactLibraryService;
import com.example.EasyApply.auth.CurrentUser;
import com.example.EasyApply.common.ApiException;
import com.example.EasyApply.common.ErrorCodes;
import com.example.EasyApply.common.RateLimiter;
import com.example.EasyApply.domain.AppUser;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Finds contact emails on company websites (send at most 25 companies per request; 10 gives smooth progress). */
@RestController
@RequestMapping("/scrap")
public class ScrapController {

    static final int MAX_COMPANIES_PER_REQUEST = 25;

    private final ScrapService scrapService;
    private final ContactLibraryService contactLibraryService;
    private final BillingService billingService;
    private final RateLimiter rateLimiter;

    public ScrapController(
            ScrapService scrapService,
            ContactLibraryService contactLibraryService,
            BillingService billingService,
            RateLimiter rateLimiter
    ) {
        this.scrapService = scrapService;
        this.contactLibraryService = contactLibraryService;
        this.billingService = billingService;
        this.rateLimiter = rateLimiter;
    }

    public record ScrapeItem(
            String website,
            String name,
            String status,
            String email,
            List<String> emails,
            CompanyDetailsRequest company
    ) {
    }

    @PostMapping(value = "/getEmails", consumes = MediaType.APPLICATION_JSON_VALUE)
    public Map<String, Object> findEmails(@CurrentUser AppUser user, @RequestBody ScrapeEmailsRequest request) {
        List<CompanyDetailsRequest> companies = request == null ? List.of() : request.getCompanies().stream()
                .filter(c -> c != null && c.getWebsite() != null && !c.getWebsite().isBlank())
                .toList();
        if (companies.isEmpty()) {
            throw ApiException.badRequest(ErrorCodes.VALIDATION_FAILED, "Select at least one company with a website.");
        }
        if (companies.size() > MAX_COMPANIES_PER_REQUEST) {
            throw ApiException.badRequest(ErrorCodes.VALIDATION_FAILED,
                    "Send at most " + MAX_COMPANIES_PER_REQUEST + " companies per request.");
        }
        billingService.requireActive(user);
        rateLimiter.check("scrape", user.getId(), 120, Duration.ofHours(1));

        List<ScrapService.CompanyResult> results = scrapService.scrape(companies, Duration.ofSeconds(60));

        List<ScrapeItem> items = new ArrayList<>(results.size());
        List<ScrapedContact> found = new ArrayList<>();
        Map<String, CompanyDetailsRequest> successMap = new LinkedHashMap<>();
        Map<String, String> failedMap = new LinkedHashMap<>();
        for (ScrapService.CompanyResult result : results) {
            CompanyDetailsRequest company = result.company();
            ScrapService.SiteResult site = result.site();
            items.add(new ScrapeItem(company.getWebsite(), company.getName(), site.status().name(), site.email(),
                    site.emails(), company));
            if (site.email() != null) {
                found.add(new ScrapedContact(site.email(), company));
                successMap.putIfAbsent(site.email(), company);
            } else {
                failedMap.put(company.getWebsite(), company.getName());
            }
        }
        int saved = contactLibraryService.saveScrapeResults(user, found, request.getKeywords(), request.getLocations());

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("results", items);
        body.put("found", found.size());
        body.put("savedToLibrary", saved);
        // Older clients read these two maps.
        body.put("successMap", successMap);
        body.put("failedMap", failedMap);
        return body;
    }
}
