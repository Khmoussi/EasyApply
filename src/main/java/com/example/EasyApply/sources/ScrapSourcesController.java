package com.example.EasyApply.sources;

import com.example.EasyApply.Services.BillingService;
import com.example.EasyApply.auth.CurrentUser;
import com.example.EasyApply.common.RateLimiter;
import com.example.EasyApply.domain.AppUser;
import com.example.EasyApply.sources.data.CompanySearchResponse;
import com.example.EasyApply.sources.data.JobSearchResponse;
import com.example.EasyApply.sources.data.LinkedInJobSearchRequest;
import com.example.EasyApply.sources.data.LinkedInRequest;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Duration;

/** LinkedIn company and job search (paid upstream calls: metered per company returned, and rate limited). */
@RestController
@RequestMapping("/scrap-sources")
public class ScrapSourcesController {

    private final SearchLinkedService searchLinkedService;
    private final HarvestJobSearchService harvestJobSearchService;
    private final BillingService billingService;
    private final RateLimiter rateLimiter;

    public ScrapSourcesController(
            SearchLinkedService searchLinkedService,
            HarvestJobSearchService harvestJobSearchService,
            BillingService billingService,
            RateLimiter rateLimiter
    ) {
        this.searchLinkedService = searchLinkedService;
        this.harvestJobSearchService = harvestJobSearchService;
        this.billingService = billingService;
        this.rateLimiter = rateLimiter;
    }

    @PostMapping("/searchLinked")
    public CompanySearchResponse search(@CurrentUser AppUser user, @RequestBody LinkedInRequest request) {
        rateLimiter.check("search", user.getId(), 30, Duration.ofMinutes(10));
        request.setLimit(billingService.assertCanSearch(user, request.getLimit()));
        CompanySearchResponse result = searchLinkedService.searchCompanies(request);
        billingService.recordCompanies(user, result.getCompanies() != null ? result.getCompanies().size() : 0);
        return result;
    }

    /** Job offers → company websites (same scrape / send path as company search). */
    @PostMapping("/searchJobs")
    public JobSearchResponse searchJobs(@CurrentUser AppUser user, @RequestBody LinkedInJobSearchRequest request) {
        rateLimiter.check("search", user.getId(), 30, Duration.ofMinutes(10));
        request.setLimit(billingService.assertCanSearch(user, request.getLimit()));
        JobSearchResponse result = harvestJobSearchService.searchJobs(request);
        billingService.recordCompanies(user, result.getJobs() != null ? result.getJobs().size() : 0);
        return result;
    }
}
