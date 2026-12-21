package com.example.EasyApply.sources;

import com.example.EasyApply.Data.CompanyDetailsRequest;
import com.example.EasyApply.common.ApiException;
import com.example.EasyApply.common.ErrorCodes;
import com.example.EasyApply.sources.data.HarvestCompanyDetailsResponse;
import com.example.EasyApply.sources.data.HarvestCompanyDetailsResponse.Company;
import com.example.EasyApply.sources.data.HarvestCompanyDetailsResponse.CompanyLocation;
import com.example.EasyApply.sources.data.HarvestCompanyDetailsResponse.Industry;
import com.example.EasyApply.sources.data.HarvestJobDetailsResponse;
import com.example.EasyApply.sources.data.HarvestJobDetailsResponse.Job;
import com.example.EasyApply.sources.data.HarvestJobSearchResponse;
import com.example.EasyApply.sources.data.HarvestJobSearchResponse.HarvestJobShort;
import com.example.EasyApply.sources.data.HarvestJobSearchResponse.JobCompany;
import com.example.EasyApply.sources.data.HarvestJobSearchResponse.Pagination;
import com.example.EasyApply.sources.data.JobSearchResponse;
import com.example.EasyApply.sources.data.LinkedInJobSearchRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.util.UriComponentsBuilder;

import java.net.URI;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * LinkedIn job search through Harvest API.
 * <ol>
 *   <li>{@code GET /linkedin/job-search} for job candidates</li>
 *   <li>{@code GET /linkedin/job} for the description (job-specific letters)</li>
 *   <li>{@code GET /linkedin/company} for the company website (email scrape)</li>
 * </ol>
 * Detail lookups run in parallel and are cached for a day.
 */
@Service
public class HarvestJobSearchService {

    private static final Logger log = LoggerFactory.getLogger(HarvestJobSearchService.class);
    private static final String JOB_SEARCH_URL = "https://api.harvest-api.com/linkedin/job-search";
    private static final String JOB_URL = "https://api.harvest-api.com/linkedin/job";
    private static final String COMPANY_URL = "https://api.harvest-api.com/linkedin/company";
    private static final int JOB_DESCRIPTION_MAX_CHARS = 2500;

    private final HarvestClient harvest;

    public HarvestJobSearchService(HarvestClient harvest) {
        this.harvest = harvest;
    }

    public JobSearchResponse searchJobs(LinkedInJobSearchRequest request) {
        String search = joinNonBlank(request.getKeywords(), " ");
        int page = request.getPage() > 0 ? request.getPage() : 1;
        if (search.isBlank()) {
            throw ApiException.badRequest(ErrorCodes.VALIDATION_FAILED, "Add at least one keyword.");
        }
        harvest.requireConfigured();

        UriComponentsBuilder uriBuilder = UriComponentsBuilder.fromUriString(JOB_SEARCH_URL)
                .queryParam("search", search)
                .queryParam("page", page);
        String location = joinNonBlank(request.getLocation(), ", ");
        if (!location.isBlank()) {
            uriBuilder.queryParam("location", location);
        }
        addIfPresent(uriBuilder, "sortBy", request.getSortBy());
        addIfPresent(uriBuilder, "workplaceType", request.getWorkplaceType());
        addIfPresent(uriBuilder, "employmentType", request.getEmploymentType());
        addIfPresent(uriBuilder, "postedLimit", request.getPostedLimit());
        addIfPresent(uriBuilder, "experienceLevel", request.getExperienceLevel());
        addIfPresent(uriBuilder, "salary", request.getSalary());
        addIfPresent(uriBuilder, "easyApply", request.getEasyApply());
        URI uri = uriBuilder.build().encode().toUri();

        HarvestJobSearchResponse response = harvest.get(uri, HarvestJobSearchResponse.class);
        if (response == null) {
            return JobSearchResponse.of(List.of(), page, 0);
        }
        if (response.getError() != null && !response.getError().isBlank()) {
            log.warn("Harvest job search error: {}", response.getError());
            throw ApiException.upstream(ErrorCodes.PROVIDER_ERROR, "LinkedIn job search failed. Please try again.");
        }

        List<HarvestJobShort> elements = response.getElements();
        if (elements == null || elements.isEmpty()) {
            return JobSearchResponse.of(List.of(), page, paginationTotalPages(response.getPagination(), page, false));
        }

        // Only skip already-seen jobs (the same company may appear for different roles).
        Set<String> excludeJobIds = toLowerSet(request.getExcludeJobIds());
        int limit = request.getLimit() > 0 ? request.getLimit() : elements.size();
        List<HarvestJobShort> selected = elements.stream()
                .filter(j -> j.getId() == null || !excludeJobIds.contains(j.getId().toLowerCase(Locale.ROOT)))
                .filter(HarvestJobSearchService::hasCompanyReference)
                .limit(limit)
                .collect(Collectors.toList());

        List<CompanyDetailsRequest> jobs = harvest.mapParallel(selected, this::enrichJob);
        return JobSearchResponse.of(jobs, page, paginationTotalPages(response.getPagination(), page, true));
    }

    private static boolean hasCompanyReference(HarvestJobShort job) {
        JobCompany company = job.getCompany();
        return company != null
                && ((company.getLinkedinUrl() != null && !company.getLinkedinUrl().isBlank())
                || (company.getUniversalName() != null && !company.getUniversalName().isBlank()));
    }

    private CompanyDetailsRequest enrichJob(HarvestJobShort job) {
        JobCompany jobCompany = job.getCompany();
        Job details = fetchJobDetails(job);
        Company company = fetchCompanyDetails(jobCompany);

        String name = firstNonBlank(
                company != null ? company.getName() : null,
                details != null ? details.getCompanyName() : null,
                jobCompany.getName()
        );
        if (name == null) {
            return null;
        }
        String jobTitle = firstNonBlank(details != null ? details.getTitle() : null, job.getTitle());
        String jobUrl = firstNonBlank(details != null ? details.getLinkedinUrl() : null, job.getUrl());
        String jobDescription = truncate(details != null ? details.getDescriptionText() : null, JOB_DESCRIPTION_MAX_CHARS);
        String jobLocation = firstNonBlank(
                details != null && details.getLocation() != null ? details.getLocation().getLinkedinText() : null,
                job.getLocation() != null ? job.getLocation().getLinkedinText() : null
        );

        String website = company != null ? blankToNull(company.getWebsite()) : null;
        String country = null;
        String state = null;
        if (company != null && company.getLocations() != null) {
            CompanyLocation hq = company.getLocations().stream()
                    .filter(CompanyLocation::isHeadquarter)
                    .findFirst()
                    .orElse(company.getLocations().isEmpty() ? null : company.getLocations().get(0));
            if (hq != null) {
                country = hq.getCountry();
                state = hq.getCity();
            }
        }
        if (country == null && jobLocation != null) {
            country = jobLocation;
        }

        String domain = null;
        if (company != null && company.getIndustries() != null && !company.getIndustries().isEmpty()) {
            Industry first = company.getIndustries().get(0);
            domain = firstNonBlank(first.getTitle(), first.getName());
        }

        String companyLinkedInUrl = firstNonBlank(
                company != null ? company.getLinkedinUrl() : null,
                jobCompany.getLinkedinUrl(),
                details != null ? details.getCompanyLink() : null
        );

        CompanyDetailsRequest row = new CompanyDetailsRequest(
                website, name, country, state, domain, blankToNull(job.getId()), companyLinkedInUrl);
        row.setJobId(blankToNull(job.getId()));
        row.setJobTitle(jobTitle);
        row.setJobUrl(jobUrl);
        row.setJobDescription(jobDescription);
        row.setJobLocation(jobLocation);
        row.setEasyApply(job.getEasyApply());
        return row;
    }

    private Job fetchJobDetails(HarvestJobShort job) {
        UriComponentsBuilder builder = UriComponentsBuilder.fromUriString(JOB_URL);
        String cacheKey;
        if (job.getId() != null && !job.getId().isBlank()) {
            builder.queryParam("jobId", job.getId());
            cacheKey = "job:" + job.getId();
        } else if (job.getUrl() != null && !job.getUrl().isBlank()) {
            builder.queryParam("url", job.getUrl());
            cacheKey = "job-url:" + job.getUrl();
        } else {
            return null;
        }
        HarvestJobDetailsResponse response = harvest.getCached(cacheKey, builder.build().encode().toUri(), HarvestJobDetailsResponse.class);
        if (response == null || (response.getError() != null && !response.getError().isBlank())) {
            return null;
        }
        return response.getElement();
    }

    private Company fetchCompanyDetails(JobCompany jobCompany) {
        UriComponentsBuilder builder = UriComponentsBuilder.fromUriString(COMPANY_URL);
        String cacheKey;
        if (jobCompany.getLinkedinUrl() != null && !jobCompany.getLinkedinUrl().isBlank()) {
            builder.queryParam("url", jobCompany.getLinkedinUrl());
            cacheKey = "company:" + jobCompany.getLinkedinUrl().toLowerCase(Locale.ROOT);
        } else if (jobCompany.getUniversalName() != null && !jobCompany.getUniversalName().isBlank()) {
            builder.queryParam("universalName", jobCompany.getUniversalName());
            cacheKey = "company-name:" + jobCompany.getUniversalName().toLowerCase(Locale.ROOT);
        } else {
            return null;
        }
        HarvestCompanyDetailsResponse response = harvest.getCached(
                cacheKey, builder.build().encode().toUri(), HarvestCompanyDetailsResponse.class);
        if (response == null || (response.getError() != null && !response.getError().isBlank())) {
            return null;
        }
        return response.getElement();
    }

    private static void addIfPresent(UriComponentsBuilder builder, String name, String value) {
        if (value != null && !value.isBlank()) {
            builder.queryParam(name, value.trim());
        }
    }

    private static Set<String> toLowerSet(List<String> values) {
        Set<String> set = new HashSet<>();
        if (values == null) {
            return set;
        }
        for (String v : values) {
            if (v != null && !v.isBlank()) {
                set.add(v.trim().toLowerCase(Locale.ROOT));
            }
        }
        return set;
    }

    private static int paginationTotalPages(Pagination pagination, int requestedPage, boolean hadElements) {
        if (pagination != null && pagination.getTotalPages() > 0) {
            return pagination.getTotalPages();
        }
        return hadElements ? requestedPage + 1 : Math.max(requestedPage - 1, 0);
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static String firstNonBlank(String... values) {
        for (String v : values) {
            if (v != null && !v.isBlank()) {
                return v.trim();
            }
        }
        return null;
    }

    private static String truncate(String value, int max) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.length() <= max ? trimmed : trimmed.substring(0, max) + "…";
    }

    private static String joinNonBlank(List<String> values, String delimiter) {
        if (values == null || values.isEmpty()) {
            return "";
        }
        return values.stream()
                .filter(v -> v != null && !v.isBlank())
                .map(String::trim)
                .collect(Collectors.joining(delimiter));
    }
}
