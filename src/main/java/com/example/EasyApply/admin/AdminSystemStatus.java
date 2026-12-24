package com.example.EasyApply.admin;

import com.example.EasyApply.Services.StripeBillingService;
import com.example.EasyApply.admin.AdminDtos.Check;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/** Which parts of the server are set up. Says whether a key is there, never what it is. */
@Component
public class AdminSystemStatus {

    private final StripeBillingService stripe;
    private final String searchProvider;
    private final boolean searchReady;
    private final boolean aiReady;
    private final boolean tokenKeyReady;
    private final String redirectAllTo;

    public AdminSystemStatus(
            StripeBillingService stripe,
            @Value("${easyapply.linkedin.provider:harvest}") String searchProvider,
            @Value("${easyapply.harvest.api-key:}") String harvestKey,
            @Value("${easyapply.apify.api-key:}") String apifyKey,
            @Value("${easyapply.openrouter.api-key:}") String openRouterKey,
            @Value("${easyapply.security.token-encryption-key:}") String tokenKey,
            @Value("${easyapply.mail.redirect-all-to:}") String redirectAllTo
    ) {
        this.stripe = stripe;
        boolean apify = "apify".equalsIgnoreCase(searchProvider.trim());
        this.searchProvider = apify ? "Apify" : "Harvest";
        this.searchReady = !(apify ? apifyKey : harvestKey).isBlank();
        this.aiReady = !openRouterKey.isBlank();
        this.tokenKeyReady = !tokenKey.isBlank();
        this.redirectAllTo = redirectAllTo.trim();
    }

    /** {@code gmailApiOff}: campaigns Google refuses because the Gmail API is off in the Google Cloud project. */
    List<Check> checks(long gmailApiOff) {
        List<Check> checks = new ArrayList<>();
        checks.add(payments());
        checks.add(sending(gmailApiOff));
        checks.add(searchReady
                ? new Check("SEARCH", "OK", searchProvider + " is connected.")
                : new Check("SEARCH", "OFF", "The " + searchProvider + " key is missing: searches don't work."));
        checks.add(aiReady
                ? new Check("AI", "OK", "OpenRouter is connected.")
                : new Check("AI", "OFF", "OPENROUTER_API_KEY is missing: AI letters don't work."));
        return checks;
    }

    private Check payments() {
        if (!stripe.isConfigured()) {
            return new Check("PAYMENTS", "OFF", "Stripe isn't set up yet: nobody can subscribe.");
        }
        if (!stripe.hasWebhookSecret()) {
            return new Check("PAYMENTS", "WARN", "STRIPE_WEBHOOK_SECRET is missing: paid plans won't start after checkout.");
        }
        return stripe.isTestMode()
                ? new Check("PAYMENTS", "WARN", "Stripe is in test mode: no real money moves.")
                : new Check("PAYMENTS", "OK", "Stripe is live.");
    }

    private Check sending(long gmailApiOff) {
        if (gmailApiOff > 0) {
            return new Check("SENDING", "WARN", "Google refuses to send for " + gmailApiOff
                    + (gmailApiOff == 1 ? " campaign" : " campaigns") + ": check that the Gmail API is on in Google Cloud.");
        }
        if (!redirectAllTo.isEmpty()) {
            return new Check("SENDING", "WARN", "Test mode: every email goes to " + redirectAllTo + ", not to the companies.");
        }
        if (!tokenKeyReady) {
            return new Check("SENDING", "WARN", "EASYAPPLY_TOKEN_ENCRYPTION_KEY is missing: people must reconnect Gmail after every restart.");
        }
        return new Check("SENDING", "OK", "Campaigns are sent through each person's Gmail.");
    }
}
