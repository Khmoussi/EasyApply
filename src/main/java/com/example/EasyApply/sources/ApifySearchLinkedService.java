package com.example.EasyApply.sources;

import com.example.EasyApply.Data.CompanyDetailsRequest;
import com.example.EasyApply.common.ApiException;
import com.example.EasyApply.common.ErrorCodes;
import com.example.EasyApply.common.OutboundHttp;
import com.example.EasyApply.sources.data.CompanySearchResponse;
import com.example.EasyApply.sources.data.LinkedInCompanyDTO;
import com.example.EasyApply.sources.data.LinkedInRequest;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestTemplate;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Alternative company search through an Apify actor (enable with EASYAPPLY_LINKEDIN_PROVIDER=apify). */
@Service
@ConditionalOnProperty(name = "easyapply.linkedin.provider", havingValue = "apify")
public class ApifySearchLinkedService implements SearchLinkedService {

    private static final Logger log = LoggerFactory.getLogger(ApifySearchLinkedService.class);
    private static final String ACTOR_URL =
            "https://api.apify.com/v2/acts/bebity~linkedin-premium-actor/run-sync-get-dataset-items";

    private final String apiKey;
    private final RestTemplate restTemplate = OutboundHttp.restTemplate(Duration.ofSeconds(10), Duration.ofSeconds(310));
    private final ObjectMapper objectMapper = new ObjectMapper().configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    public ApifySearchLinkedService(@Value("${easyapply.apify.api-key:}") String apiKey) {
        this.apiKey = apiKey == null ? "" : apiKey.trim();
    }

    @Override
    public CompanySearchResponse searchCompanies(LinkedInRequest request) {
        if (apiKey.isEmpty()) {
            throw ApiException.unavailable(ErrorCodes.PROVIDER_NOT_CONFIGURED,
                    "LinkedIn search isn't available right now. Please try again later.");
        }
        int page = request.getPage() > 0 ? request.getPage() : 1;
        if (page > 1) {
            // The sync actor has no page cursor: only the first page exists.
            return new CompanySearchResponse(List.of(), page, 1, false);
        }

        Map<String, Object> body = new HashMap<>();
        body.put("action", "get-companies");
        body.put("limit", request.getLimit());
        body.put("keywords", request.getKeywords());

        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.setBearerAuth(apiKey);

        try {
            String rawJson = restTemplate.exchange(ACTOR_URL, HttpMethod.POST, new HttpEntity<>(body, headers), String.class).getBody();
            log.debug("Apify response: {}", rawJson == null ? "<empty>" : rawJson.substring(0, Math.min(rawJson.length(), 2000)));
            if (rawJson == null || rawJson.isBlank()) {
                return new CompanySearchResponse(List.of(), 1, 1, false);
            }
            List<LinkedInCompanyDTO> companies = objectMapper.readValue(rawJson, new TypeReference<>() {
            });
            return new CompanySearchResponse(
                    mapToCompanyDetails(companies, toLowerSet(request.getExcludeIds()), toLowerSet(request.getExcludeLinkedInUrls())),
                    1, 1, false);
        } catch (HttpStatusCodeException e) {
            log.warn("Apify LinkedIn search failed with HTTP {}", e.getStatusCode().value());
            if (e.getStatusCode().value() == 408) {
                throw ApiException.upstream(ErrorCodes.PROVIDER_ERROR, "The search took too long. Try fewer results or narrower keywords.");
            }
            throw ApiException.upstream(ErrorCodes.PROVIDER_ERROR, "LinkedIn search failed. Please try again.");
        } catch (ResourceAccessException e) {
            throw ApiException.upstream(ErrorCodes.PROVIDER_ERROR, "LinkedIn search timed out. Please try again.");
        } catch (Exception e) {
            log.warn("Apify LinkedIn search returned an unreadable response: {}", e.getMessage());
            throw ApiException.upstream(ErrorCodes.PROVIDER_ERROR, "LinkedIn search failed. Please try again.");
        }
    }

    private List<CompanyDetailsRequest> mapToCompanyDetails(List<LinkedInCompanyDTO> companies, Set<String> excludeIds, Set<String> excludeUrls) {
        List<CompanyDetailsRequest> result = new ArrayList<>();
        for (LinkedInCompanyDTO company : companies) {
            if (company.getStatus() != null && !"FOUND".equalsIgnoreCase(company.getStatus())) {
                continue;
            }
            if (company.getName() == null || company.getName().isBlank()) {
                continue;
            }
            String linkedinUrl = blankToNull(company.getLinkedinUrl());
            String id = blankToNull(company.getCompanyId());
            if (id != null && excludeIds.contains(id.toLowerCase(Locale.ROOT))) {
                continue;
            }
            if (linkedinUrl != null && excludeUrls.contains(linkedinUrl.toLowerCase(Locale.ROOT))) {
                continue;
            }
            String country = company.getHeadquarter() != null ? company.getHeadquarter().getCountry() : null;
            String state = company.getHeadquarter() != null ? company.getHeadquarter().getCity() : null;
            result.add(new CompanyDetailsRequest(company.getWebsiteUrl(), company.getName(), country, state,
                    company.getIndustry(), id, linkedinUrl));
        }
        return result;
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

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
