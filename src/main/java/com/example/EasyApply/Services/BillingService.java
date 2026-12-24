package com.example.EasyApply.Services;

import com.example.EasyApply.billing.PlanType;
import com.example.EasyApply.billing.QuotaExceededException;
import com.example.EasyApply.billing.SubscriptionStatus;
import com.example.EasyApply.billing.UsageDto;
import com.example.EasyApply.common.ErrorCodes;
import com.example.EasyApply.domain.AppUser;
import com.example.EasyApply.domain.Subscription;
import com.example.EasyApply.domain.SubscriptionRepository;
import com.example.EasyApply.domain.UsageCounter;
import com.example.EasyApply.domain.UsageCounterRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.temporal.ChronoUnit;

/**
 * Plans, trial, complimentary plans and monthly usage quotas. Usage windows are calendar months (UTC).
 * All counter changes are single atomic SQL statements, so concurrent requests and the background
 * campaign sender can never over-spend a quota.
 *
 * <p>The admin user list computes the same plan rules in SQL ({@code admin/AccountSql}); keep both in step.
 */
@Service
public class BillingService {

    public static final int TRIAL_DAYS = 14;

    private final SubscriptionRepository subscriptionRepository;
    private final UsageCounterRepository usageCounterRepository;

    public BillingService(
            SubscriptionRepository subscriptionRepository,
            UsageCounterRepository usageCounterRepository
    ) {
        this.subscriptionRepository = subscriptionRepository;
        this.usageCounterRepository = usageCounterRepository;
    }

    // ---------------------------------------------------------------- subscription

    @Transactional
    public Subscription ensureTrialSubscription(AppUser user) {
        return subscriptionRepository.findByUserId(user.getId()).orElseGet(() -> {
            Instant now = Instant.now();
            subscriptionRepository.insertTrialIfMissing(
                    user.getId(),
                    now.plus(TRIAL_DAYS, ChronoUnit.DAYS),
                    monthStart(now),
                    monthEnd(now),
                    now
            );
            return subscriptionRepository.findByUserId(user.getId()).orElseThrow();
        });
    }

    @Transactional
    public Subscription getOrRefreshSubscription(AppUser user) {
        Subscription sub = ensureTrialSubscription(user);
        if (sub.getStatus() == SubscriptionStatus.TRIALING
                && sub.getTrialEndsAt() != null
                && Instant.now().isAfter(sub.getTrialEndsAt())) {
            sub.setStatus(SubscriptionStatus.EXPIRED);
            subscriptionRepository.save(sub);
        }
        return sub;
    }

    /** True with a running trial, a paid plan or a complimentary one. */
    public boolean canUseProduct(Subscription sub) {
        return hasOwnAccess(sub) || sub.isGrantRunning();
    }

    /**
     * The plan whose limits apply right now: the better of the user's own (trial or paid) and the complimentary
     * one an admin gave them.
     */
    public PlanType effectivePlan(Subscription sub) {
        return isGrantInUse(sub) ? sub.getGrantedPlan() : sub.getPlan();
    }

    /** True when nobody pays for the plan the user currently has. */
    public boolean isComplimentary(Subscription sub) {
        return isGrantInUse(sub) || sub.isSetByHand();
    }

    /** A complimentary plan changes something only while it beats what the user has on their own. */
    private static boolean isGrantInUse(Subscription sub) {
        return sub.isGrantRunning() && (!hasOwnAccess(sub) || sub.getGrantedPlan().isBetterThan(sub.getPlan()));
    }

    private static boolean hasOwnAccess(Subscription sub) {
        return switch (sub.getStatus()) {
            case ACTIVE, PAST_DUE -> true;
            case TRIALING -> sub.getTrialEndsAt() == null || !Instant.now().isAfter(sub.getTrialEndsAt());
            default -> false;
        };
    }

    @Transactional
    public Subscription requireActive(AppUser user) {
        Subscription sub = getOrRefreshSubscription(user);
        if (!canUseProduct(sub)) {
            String code = sub.getPlan() == PlanType.TRIAL && sub.getStripeSubscriptionId() == null
                    ? ErrorCodes.TRIAL_EXPIRED
                    : ErrorCodes.SUBSCRIPTION_INACTIVE;
            throw new QuotaExceededException(code, "subscription", 0, 0, sub.getPlan());
        }
        return sub;
    }

    // ---------------------------------------------------------------- companies (searches)

    /**
     * Validates the company quota and returns the effective search limit (clamped to the plan's
     * per-search maximum and to what is left this month).
     */
    @Transactional
    public int assertCanSearch(AppUser user, int requestedLimit) {
        PlanType plan = effectivePlan(requireActive(user));
        UsageCounter usage = currentUsage(user);

        int remaining = Math.max(0, plan.getCompaniesPerMonth() - usage.getCompaniesUsed());
        if (remaining <= 0) {
            throw new QuotaExceededException(ErrorCodes.QUOTA_EXCEEDED, "companies",
                    usage.getCompaniesUsed(), plan.getCompaniesPerMonth(), plan);
        }
        int limit = requestedLimit > 0 ? requestedLimit : plan.getMaxSearchLimit();
        return Math.min(Math.min(limit, plan.getMaxSearchLimit()), remaining);
    }

    @Transactional
    public void recordCompanies(AppUser user, int n) {
        if (n <= 0) {
            return;
        }
        Instant period = ensureCurrentPeriod(user);
        usageCounterRepository.addCompanies(user.getId(), period, n);
    }

    // ---------------------------------------------------------------- sends

    /** Up-front check before a campaign is queued (the sender still reserves per email). */
    @Transactional
    public void assertCanSend(AppUser user, int recipientCount) {
        PlanType plan = effectivePlan(requireActive(user));
        if (recipientCount <= 0) {
            return;
        }
        UsageCounter usage = currentUsage(user);
        int remaining = plan.getSendsPerMonth() - usage.getSendsUsed();
        if (recipientCount > remaining) {
            throw new QuotaExceededException(ErrorCodes.QUOTA_EXCEEDED, "sends",
                    usage.getSendsUsed(), plan.getSendsPerMonth(), plan, recipientCount);
        }
    }

    /**
     * Atomically reserves one send. Returns the usage period it was charged to (needed to refund),
     * or {@code null} when the user is out of sends or can no longer use the product.
     * Runs in its own transaction so the background sender commits each reservation immediately.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public Instant reserveSend(AppUser user) {
        Subscription sub = getOrRefreshSubscription(user);
        if (!canUseProduct(sub)) {
            return null;
        }
        Instant period = ensureCurrentPeriod(user);
        int updated = usageCounterRepository.reserveSend(user.getId(), period, effectivePlan(sub).getSendsPerMonth());
        return updated == 1 ? period : null;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void refundSend(AppUser user, Instant period) {
        if (period != null) {
            usageCounterRepository.refundSend(user.getId(), period);
        }
    }

    // ---------------------------------------------------------------- AI

    /** Reserves one AI generation or throws a 402 quota error. Returns the period to refund on failure. */
    @Transactional
    public Instant consumeAi(AppUser user) {
        PlanType plan = effectivePlan(requireActive(user));
        Instant period = ensureCurrentPeriod(user);
        if (usageCounterRepository.reserveAi(user.getId(), period, plan.getAiPerMonth()) == 1) {
            return period;
        }
        UsageCounter usage = currentUsage(user);
        throw new QuotaExceededException(ErrorCodes.QUOTA_EXCEEDED, "ai", usage.getAiUsed(), plan.getAiPerMonth(), plan);
    }

    @Transactional
    public void refundAi(AppUser user, Instant period) {
        if (period != null) {
            usageCounterRepository.refundAi(user.getId(), period);
        }
    }

    // ---------------------------------------------------------------- usage summary

    @Transactional
    public UsageDto getUsage(AppUser user) {
        Subscription sub = getOrRefreshSubscription(user);
        PlanType plan = effectivePlan(sub);
        boolean complimentary = isComplimentary(sub);
        UsageCounter usage = currentUsage(user);

        UsageDto dto = new UsageDto();
        dto.setPlan(plan.name());
        dto.setPlanName(plan.getDisplayName());
        dto.setStatus((complimentary ? SubscriptionStatus.ACTIVE : sub.getStatus()).name());
        dto.setComplimentary(complimentary);
        dto.setComplimentaryUntil(isGrantInUse(sub) ? sub.getGrantedUntil() : null);
        dto.setTrialEndsAt(sub.getTrialEndsAt());
        if (!complimentary && sub.getStatus() == SubscriptionStatus.TRIALING && sub.getTrialEndsAt() != null) {
            long hoursLeft = Duration.between(Instant.now(), sub.getTrialEndsAt()).toHours();
            dto.setTrialDaysLeft((int) Math.max(0, (hoursLeft + 23) / 24));
        }
        dto.setPeriodStart(usage.getPeriodStart());
        dto.setPeriodEnd(monthEnd(usage.getPeriodStart()));
        dto.setStripeManaged(sub.isStripeManaged());
        dto.setSubscriptionPeriodEnd(sub.isStripeManaged() ? sub.getCurrentPeriodEnd() : null);
        dto.setCancelAtPeriodEnd(sub.isCancelAtPeriodEnd());
        dto.setPaymentIssue(sub.getStatus() == SubscriptionStatus.PAST_DUE);

        dto.setCompaniesUsed(usage.getCompaniesUsed());
        dto.setCompaniesLimit(plan.getCompaniesPerMonth());
        dto.setCompaniesRemaining(Math.max(0, plan.getCompaniesPerMonth() - usage.getCompaniesUsed()));
        dto.setSendsUsed(usage.getSendsUsed());
        dto.setSendsLimit(plan.getSendsPerMonth());
        dto.setSendsRemaining(Math.max(0, plan.getSendsPerMonth() - usage.getSendsUsed()));
        dto.setAiUsed(usage.getAiUsed());
        dto.setAiLimit(plan.getAiPerMonth());
        dto.setAiRemaining(Math.max(0, plan.getAiPerMonth() - usage.getAiUsed()));
        dto.setMaxSearchLimit(plan.getMaxSearchLimit());
        dto.setCanUseProduct(canUseProduct(sub));
        return dto;
    }

    // ---------------------------------------------------------------- persistence helpers

    @Transactional
    public Subscription save(Subscription subscription) {
        return subscriptionRepository.save(subscription);
    }

    @Transactional(readOnly = true)
    public Subscription findByStripeCustomerId(String customerId) {
        return customerId == null ? null : subscriptionRepository.findByStripeCustomerId(customerId).orElse(null);
    }

    @Transactional(readOnly = true)
    public Subscription findByStripeSubscriptionId(String subscriptionId) {
        return subscriptionId == null ? null : subscriptionRepository.findByStripeSubscriptionId(subscriptionId).orElse(null);
    }

    @Transactional(readOnly = true)
    public Subscription findByUserId(Long userId) {
        return subscriptionRepository.findByUserId(userId).orElse(null);
    }

    private Instant ensureCurrentPeriod(AppUser user) {
        Instant start = monthStart(Instant.now());
        usageCounterRepository.insertIfMissing(user.getId(), start);
        return start;
    }

    private UsageCounter currentUsage(AppUser user) {
        Instant start = ensureCurrentPeriod(user);
        return usageCounterRepository.findByUserIdAndPeriodStart(user.getId(), start).orElseThrow();
    }

    public static Instant monthStart(Instant instant) {
        ZonedDateTime zdt = instant.atZone(ZoneOffset.UTC);
        return zdt.withDayOfMonth(1).toLocalDate().atStartOfDay(ZoneOffset.UTC).toInstant();
    }

    public static Instant monthEnd(Instant instant) {
        ZonedDateTime zdt = instant.atZone(ZoneOffset.UTC);
        return zdt.withDayOfMonth(1).plusMonths(1).toLocalDate().atStartOfDay(ZoneOffset.UTC).toInstant();
    }
}
