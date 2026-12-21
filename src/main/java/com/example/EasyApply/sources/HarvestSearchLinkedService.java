package com.example.EasyApply.sources;

import com.example.EasyApply.Data.CompanyDetailsRequest;
import com.example.EasyApply.common.ApiException;
import com.example.EasyApply.common.ErrorCodes;
import com.example.EasyApply.sources.data.CompanySearchResponse;
import com.example.EasyApply.sources.data.HarvestCompanyDetailsResponse;
import com.example.EasyApply.sources.data.HarvestCompanyDetailsResponse.Company;
import com.example.EasyApply.sources.data.HarvestCompanyDetailsResponse.CompanyLocation;
import com.example.EasyApply.sources.data.HarvestCompanyDetailsResponse.Industry;
import com.example.EasyApply.sources.data.HarvestCompanySearchResponse;
import com.example.EasyApply.sources.data.HarvestCompanySearchResponse.HarvestCompanyShort;
import com.example.EasyApply.sources.data.HarvestCompanySearchResponse.Pagination;
import com.example.EasyApply.sources.data.LinkedInRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import org.springframework.web.util.UriComponentsBuilder;

import java.net.URI;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * LinkedIn company search through Harvest API.
 * 1) {@code GET /linkedin/company-search} for candidates (paginated via {@code page})
 * 2) {@code GET /linkedin/company?url=} for the website (needed for email scraping), in parallel and cached
 */
@Service
@ConditionalOnProperty(name = "easyapply.linkedin.provider", havingValue = "harvest", matchIfMissing = true)
public class HarvestSearchLinkedService implements SearchLinkedService {

    private static final Logger log = LoggerFactory.getLogger(HarvestSearchLinkedService.class);
    private static final String SEARCH_URL = "https://api.harvest-api.com/linkedin/company-search";
    private static final String COMPANY_URL = "https://api.harvest-api.com/linkedin/company";

    private final HarvestClient harvest;

    public HarvestSearchLinkedService(HarvestClient harvest) {
        this.harvest = harvest;
    }

    @Override
    public CompanySearchResponse searchCompanies(LinkedInRequest request) {
        String search = joinNonBlank(request.getKeywords(), " ");
        int page = request.getPage() > 0 ? request.getPage() : 1;
        if (search.isBlank()) {
            throw ApiException.badRequest(ErrorCodes.VALIDATION_FAILED, "Add at least one keyword.");
        }
        harvest.requireConfigured();

        UriComponentsBuilder uriBuilder = UriComponentsBuilder.fromUriString(SEARCH_URL)
                .queryParam("search", search)
                .queryParam("page", page);
        String location = joinNonBlank(request.getLocation(), ", ");
        if (!location.isBlank()) {
            uriBuilder.queryParam("location", location);
        }
        URI uri = uriBuilder.build().encode().toUri();

        HarvestCompanySearchResponse response = harvest.get(uri, HarvestCompanySearchResponse.class);
        if (response == null) {
            return CompanySearchResponse.of(List.of(), page, 0);
        }
        if (response.getError() != null && !response.getError().isBlank()) {
            log.warn("Harvest company search error: {}", response.getError());
            throw ApiException.upstream(ErrorCodes.PROVIDER_ERROR, "LinkedIn search failed. Please try again.");
        }

        List<HarvestCompanyShort> elements = response.getElements();
        if (elements == null || elements.isEmpty()) {
            return CompanySearchResponse.of(List.of(), page, paginationTotalPages(response.getPagination(), page, false));
        }

        Set<String> excludeIds = toLowerSet(request.getExcludeIds());
        Set<String> excludeUrls = toLowerSet(request.getExcludeLinkedInUrls());
        int limit = request.getLimit() > 0 ? request.getLimit() : elements.size();
        List<HarvestCompanyShort> selected = elements.stream()
                .filter(c -> c.getName() != null && !c.getName().isBlank())
                .filter(c -> !isExcluded(c, excludeIds, excludeUrls))
                .limit(limit)
                .collect(Collectors.toList());

        List<CompanyDetailsRequest> companies = harvest.mapParallel(selected, this::toCompanyDetails);
        return CompanySearchResponse.of(companies, page, paginationTotalPages(response.getPagination(), page, true));
    }

    private CompanyDetailsRequest toCompanyDetails(HarvestCompanyShort shortCompany) {
        Company details = fetchCompanyDetails(shortCompany);
        String website = details != null ? blankToNull(details.getWebsite()) : null;
        String name = details != null && details.getName() != null && !details.getName().isBlank()
                ? details.getName()
                : shortCompany.getName();

        String country = null;
        String state = null;
        if (details != null && details.getLocations() != null) {
            CompanyLocation hq = details.getLocations().stream()
                    .filter(CompanyLocation::isHeadquarter)
                    .findFirst()
                    .orElse(details.getLocations().isEmpty() ? null : details.getLocations().get(0));
            if (hq != null) {
                country = hq.getCountry();
                state = hq.getCity();
            }
        }
        if (country == null && shortCompany.getLocation() != null) {
            country = shortCompany.getLocation().getLinkedinText();
        }

        String domain = shortCompany.getIndustries();
        if (details != null && details.getIndustries() != null && !details.getIndustries().isEmpty()) {
            Industry first = details.getIndustries().get(0);
            domain = first.getTitle() != null ? first.getTitle() : first.getName();
        }

        return new CompanyDetailsRequest(
                website,
                name,
                country,
                state,
                domain,
                blankToNull(shortCompany.getId()),
                blankToNull(shortCompany.getLinkedinUrl())
        );
    }

    private Company fetchCompanyDetails(HarvestCompanyShort shortCompany) {
        UriComponentsBuilder builder = UriComponentsBuilder.fromUriString(COMPANY_URL);
        String cacheKey;
        if (shortCompany.getLinkedinUrl() != null && !shortCompany.getLinkedinUrl().isBlank()) {
            builder.queryParam("url", shortCompany.getLinkedinUrl());
            cacheKey = "company:" + shortCompany.getLinkedinUrl().toLowerCase(Locale.ROOT);
        } else if (shortCompany.getUniversalName() != null && !shortCompany.getUniversalName().isBlank()) {
            builder.queryParam("universalName", shortCompany.getUniversalName());
            cacheKey = "company-name:" + shortCompany.getUniversalName().toLowerCase(Locale.ROOT);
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

    private static boolean isExcluded(HarvestCompanyShort company, Set<String> excludeIds, Set<String> excludeUrls) {
        if (company.getId() != null && excludeIds.contains(company.getId().toLowerCase(Locale.ROOT))) {
            return true;
        }
        if (company.getLinkedinUrl() != null && excludeUrls.contains(company.getLinkedinUrl().toLowerCase(Locale.ROOT))) {
            return true;
        }
        return company.getUniversalName() != null && excludeIds.contains(company.getUniversalName().toLowerCase(Locale.ROOT));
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
        // Harvest sometimes omits pagination: assume another page only if this one had results.
        return hadElements ? requestedPage + 1 : Math.max(requestedPage - 1, 0);
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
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
