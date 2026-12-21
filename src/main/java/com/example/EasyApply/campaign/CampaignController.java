package com.example.EasyApply.campaign;

import com.example.EasyApply.auth.CurrentUser;
import com.example.EasyApply.campaign.CampaignDtos.CampaignDetail;
import com.example.EasyApply.campaign.CampaignDtos.CampaignSummary;
import com.example.EasyApply.campaign.CampaignDtos.CreateCampaignRequest;
import com.example.EasyApply.common.PageResponse;
import com.example.EasyApply.common.RateLimiter;
import com.example.EasyApply.domain.AppUser;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.time.Duration;

/**
 * Campaigns are queued and sent in the background; the app polls {@code GET /campaigns/{id}} for progress.
 */
@RestController
@RequestMapping("/easyapply/campaigns")
public class CampaignController {

    private final CampaignService campaignService;
    private final RateLimiter rateLimiter;

    public CampaignController(CampaignService campaignService, RateLimiter rateLimiter) {
        this.campaignService = campaignService;
        this.rateLimiter = rateLimiter;
    }

    /** Multipart: part "campaign" (JSON) and optional part "file" (PDF/DOCX attachment). */
    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    public CampaignSummary createWithUpload(
            @CurrentUser AppUser user,
            @Valid @RequestPart("campaign") CreateCampaignRequest request,
            @RequestPart(value = "file", required = false) MultipartFile file
    ) {
        rateLimiter.check("campaign-create", user.getId(), 20, Duration.ofHours(1));
        return campaignService.create(user, request, file);
    }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    public CampaignSummary create(@CurrentUser AppUser user, @Valid @RequestBody CreateCampaignRequest request) {
        rateLimiter.check("campaign-create", user.getId(), 20, Duration.ofHours(1));
        return campaignService.create(user, request, null);
    }

    @GetMapping
    public PageResponse<CampaignSummary> list(
            @CurrentUser AppUser user,
            @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size
    ) {
        return campaignService.list(user, page, size);
    }

    @GetMapping("/{id}")
    public CampaignDetail get(@CurrentUser AppUser user, @PathVariable Long id) {
        return campaignService.get(user, id);
    }

    @PostMapping("/{id}/pause")
    public CampaignSummary pause(@CurrentUser AppUser user, @PathVariable Long id) {
        return campaignService.pause(user, id);
    }

    @PostMapping("/{id}/resume")
    public CampaignSummary resume(@CurrentUser AppUser user, @PathVariable Long id) {
        return campaignService.resume(user, id);
    }

    @PostMapping("/{id}/cancel")
    public CampaignSummary cancel(@CurrentUser AppUser user, @PathVariable Long id) {
        return campaignService.cancel(user, id);
    }

    @PostMapping("/{id}/retry-failed")
    public CampaignSummary retryFailed(@CurrentUser AppUser user, @PathVariable Long id) {
        rateLimiter.check("campaign-retry", user.getId(), 20, Duration.ofHours(1));
        return campaignService.retryFailed(user, id);
    }
}
