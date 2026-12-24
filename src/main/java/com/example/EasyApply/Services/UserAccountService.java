package com.example.EasyApply.Services;

import com.example.EasyApply.common.ApiException;
import com.example.EasyApply.common.ErrorCodes;
import com.example.EasyApply.domain.AppUser;
import com.example.EasyApply.domain.AppUserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.oauth2.core.user.OAuth2User;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import java.util.Objects;

@Service
public class UserAccountService {

    private static final Logger log = LoggerFactory.getLogger(UserAccountService.class);
    private static final Duration VISIT_PRECISION = Duration.ofHours(1);

    private final AppUserRepository appUserRepository;
    private final BillingService billingService;
    private final TransactionTemplate tx;

    public UserAccountService(
            AppUserRepository appUserRepository,
            BillingService billingService,
            PlatformTransactionManager transactionManager
    ) {
        this.appUserRepository = appUserRepository;
        this.billingService = billingService;
        this.tx = new TransactionTemplate(transactionManager);
    }

    /** The account behind an authenticated request (created on the fly if login-time sync was missed). */
    public AppUser resolve(OAuth2User principal) {
        if (principal == null) {
            throw ApiException.unauthorized("Sign in with Google to continue.");
        }
        return appUserRepository.findByGoogleSub(principal.getName())
                .orElseGet(() -> syncFromOAuth(principal));
    }

    /** Remembers when the user last opened the app. Precise to the hour, to keep it to one write per visit. */
    public void recordVisit(AppUser user) {
        Instant now = Instant.now();
        Instant notSince = now.minus(VISIT_PRECISION);
        if (user.getLastSeenAt() == null || user.getLastSeenAt().isBefore(notSince)) {
            appUserRepository.touchLastSeen(user.getId(), now, notSince);
        }
    }

    /**
     * Creates or refreshes the account from the Google profile and makes sure it has a subscription row.
     * Safe when two requests race on a first login: the loser re-reads the row the winner created.
     */
    public AppUser syncFromOAuth(OAuth2User principal) {
        try {
            return tx.execute(status -> doSync(principal));
        } catch (DataIntegrityViolationException race) {
            return tx.execute(status -> doSync(principal));
        }
    }

    private AppUser doSync(OAuth2User principal) {
        String sub = principal.getName();
        String email = normalizeEmail(principal.getAttribute("email"));
        if (email == null) {
            throw ApiException.badRequest(ErrorCodes.EMAIL_NOT_VERIFIED, "Your Google account has no email address.");
        }
        Object verified = principal.getAttribute("email_verified");
        if (Boolean.FALSE.equals(verified) || "false".equals(String.valueOf(verified))) {
            throw ApiException.badRequest(ErrorCodes.EMAIL_NOT_VERIFIED, "Please verify your Google email address first.");
        }
        String name = principal.getAttribute("name");
        String picture = principal.getAttribute("picture");

        AppUser user = appUserRepository.findByGoogleSub(sub).orElse(null);
        String emailToStore = email;
        if (user == null) {
            // Google never reuses a "sub": the same address on another Google account means the address changed
            // hands (e.g. a reassigned work mailbox). Never hand the existing account's data to the new owner.
            if (appUserRepository.findByEmailIgnoreCase(email).isPresent()) {
                log.warn("Sign-in refused: the email of a new Google account already belongs to another EasyApply account");
                throw ApiException.conflict(ErrorCodes.ACCOUNT_CONFLICT,
                        "An EasyApply account already exists for this email address with a different Google account. "
                                + "Contact support to recover it.");
            }
            user = new AppUser();
        } else if (!email.equalsIgnoreCase(user.getEmail())) {
            Long userId = user.getId();
            boolean takenByAnother = appUserRepository.findByEmailIgnoreCase(email)
                    .filter(other -> !other.getId().equals(userId))
                    .isPresent();
            if (takenByAnother) {
                log.warn("User {} changed their Google email to one used by another account; keeping the old one", userId);
                emailToStore = user.getEmail();
            }
        }

        boolean changed = user.getId() == null
                || !Objects.equals(user.getGoogleSub(), sub)
                || !Objects.equals(user.getEmail(), emailToStore)
                || !Objects.equals(user.getName(), name)
                || !Objects.equals(user.getPicture(), picture);
        if (changed) {
            user.setGoogleSub(sub);
            user.setEmail(emailToStore);
            user.setName(name);
            user.setPicture(picture);
            user = appUserRepository.saveAndFlush(user);
        }
        billingService.ensureTrialSubscription(user);
        return user;
    }

    private static String normalizeEmail(Object raw) {
        if (raw == null) {
            return null;
        }
        String email = raw.toString().trim().toLowerCase(Locale.ROOT);
        return email.isEmpty() ? null : email;
    }
}
