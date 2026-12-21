package com.example.EasyApply.Controllers;

import com.example.EasyApply.Data.CustomizeMotivationRequest;
import com.example.EasyApply.Data.CustomizeMotivationResponse;
import com.example.EasyApply.Services.BillingService;
import com.example.EasyApply.Services.OpenRouterMotivationService;
import com.example.EasyApply.auth.CurrentUser;
import com.example.EasyApply.common.RateLimiter;
import com.example.EasyApply.domain.AppUser;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Duration;
import java.time.Instant;

@RestController
@RequestMapping("/easyapply/ai")
public class AiController {

    private final OpenRouterMotivationService openRouterMotivationService;
    private final BillingService billingService;
    private final RateLimiter rateLimiter;

    public AiController(OpenRouterMotivationService openRouterMotivationService, BillingService billingService, RateLimiter rateLimiter) {
        this.openRouterMotivationService = openRouterMotivationService;
        this.billingService = billingService;
        this.rateLimiter = rateLimiter;
    }

    /** One AI rewrite = one unit of the monthly AI quota (refunded when the rewrite fails). */
    @PostMapping("/customizeMotivationLetter")
    public CustomizeMotivationResponse customizeMotivationLetter(@CurrentUser AppUser user, @RequestBody CustomizeMotivationRequest request) {
        rateLimiter.check("ai", user.getId(), 30, Duration.ofMinutes(10));
        Instant period = billingService.consumeAi(user);
        try {
            return new CustomizeMotivationResponse(openRouterMotivationService.customize(request));
        } catch (RuntimeException e) {
            billingService.refundAi(user, period);
            throw e;
        }
    }
}
