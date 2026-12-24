package com.example.EasyApply.Controllers;

import com.example.EasyApply.Services.BillingService;
import com.example.EasyApply.Services.StripeBillingService;
import com.example.EasyApply.auth.CurrentUser;
import com.example.EasyApply.billing.UsageDto;
import com.example.EasyApply.common.RateLimiter;
import com.example.EasyApply.domain.AppUser;
import com.stripe.exception.SignatureVerificationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Duration;
import java.util.Map;

@RestController
@RequestMapping("/easyapply/billing")
public class BillingController {

    private final BillingService billingService;
    private final StripeBillingService stripeBillingService;
    private final RateLimiter rateLimiter;

    public BillingController(BillingService billingService, StripeBillingService stripeBillingService, RateLimiter rateLimiter) {
        this.billingService = billingService;
        this.stripeBillingService = stripeBillingService;
        this.rateLimiter = rateLimiter;
    }

    @GetMapping("/usage")
    public UsageDto usage(@CurrentUser(allowSuspended = true) AppUser user) {
        return billingService.getUsage(user);
    }

    /** Public: plan catalog and whether online payment is available. */
    @GetMapping("/config")
    public Map<String, Object> config() {
        return stripeBillingService.publicConfig();
    }

    public record CheckoutRequest(String plan) {
    }

    @PostMapping("/checkout")
    public Map<String, String> checkout(@CurrentUser AppUser user, @RequestBody(required = false) CheckoutRequest body) {
        rateLimiter.check("checkout", user.getId(), 20, Duration.ofMinutes(10));
        String plan = body != null && body.plan() != null ? body.plan() : "STARTER";
        return Map.of("url", stripeBillingService.createCheckoutSession(user, plan));
    }

    @PostMapping("/portal")
    public Map<String, String> portal(@CurrentUser(allowSuspended = true) AppUser user) {
        rateLimiter.check("portal", user.getId(), 20, Duration.ofMinutes(10));
        return Map.of("url", stripeBillingService.createPortalSession(user));
    }

    /** Stripe → us. Authenticated by the Stripe-Signature header, not by a session. */
    @PostMapping("/webhook")
    public ResponseEntity<String> webhook(
            @RequestBody String payload,
            @RequestHeader(value = "Stripe-Signature", required = false) String signature
    ) {
        try {
            stripeBillingService.handleWebhook(payload, signature != null ? signature : "");
            return ResponseEntity.ok("ok");
        } catch (SignatureVerificationException e) {
            return ResponseEntity.status(HttpStatus.BAD_REQUEST).body("invalid signature");
        }
    }
}
