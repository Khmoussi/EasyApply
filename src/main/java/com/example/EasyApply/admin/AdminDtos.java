package com.example.EasyApply.admin;

import com.example.EasyApply.common.PageResponse;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/**
 * Request and response bodies of the admin API.
 *
 * <p>Privacy: the privacy policy promises that nobody reads people's letters. These types carry identities, plans,
 * counts and statuses only: never add letters, subjects, recipients, contacts or CVs here.
 */
public final class AdminDtos {

    public static final int MAX_NOTE = 300;

    private AdminDtos() {
    }

    // ---------------------------------------------------------------- users

    /** This month's usage against the limits of the plan that applies. */
    public record Usage(int companiesUsed, int companiesLimit, int sendsUsed, int sendsLimit, int aiUsed, int aiLimit) {
    }

    public record UserRow(
            Long id,
            String name,
            String email,
            String picture,
            boolean admin,
            Instant createdAt,
            Instant lastSeenAt,
            Instant suspendedAt,
            boolean gmailConnected,
            /* The plan whose limits apply (see AccountSql). */
            String plan,
            String access,
            /* When the current access ends by itself, or ended; null when it goes on. */
            Instant accessEndsAt,
            boolean complimentary,
            Usage usage,
            int campaigns,
            long emailsSent
    ) {
    }

    /** {@code segments}: how many accounts each filter of the list holds, whatever is selected or searched. */
    public record UserPage(PageResponse<UserRow> users, Map<String, Long> segments) {
    }

    /** A complimentary plan. {@code until} null: no end date. {@code inUse} false: the person already has as good or better. */
    public record Grant(String plan, Instant until, Instant since, String by, String note, boolean inUse) {
    }

    /** What the person has on their own, underneath a complimentary plan if there is one. */
    public record Billing(
            String ownPlan,
            String ownStatus,
            boolean ownAccess,
            boolean paying,
            int priceUsd,
            Instant trialEndsAt,
            Instant periodEndsAt,
            boolean cancelAtPeriodEnd,
            /* The plan was written directly in the database: nobody pays for it and Stripe doesn't know about it. */
            boolean setByHand,
            boolean canExtendTrial,
            String stripeUrl,
            Grant grant
    ) {
    }

    public record UserDetail(
            UserRow user,
            String suspendedReason,
            Instant usageResetsAt,
            Billing billing,
            List<CampaignRow> campaigns,
            List<AdminActivityLog.Entry> history
    ) {
    }

    public record GivePlanRequest(@NotBlank String plan, Instant expiresAt, @Size(max = MAX_NOTE) String note) {
    }

    public record ExtendTrialRequest(@Min(1) @Max(90) int days) {
    }

    public enum CancelWhen { PERIOD_END, NOW }

    public record CancelSubscriptionRequest(@NotNull CancelWhen when) {
    }

    public record SuspendRequest(@Size(max = MAX_NOTE) String reason) {
    }

    public record DeleteUserRequest(@NotBlank @Size(max = 320) String confirmEmail) {
    }

    // ---------------------------------------------------------------- campaigns

    /** {@code lastError} has every email address removed. {@code stuck}: should be moving but isn't. */
    public record CampaignRow(
            Long id,
            Person user,
            String status,
            String mode,
            int total,
            int sent,
            int failed,
            String pauseReason,
            Instant resumeAt,
            String lastError,
            boolean stuck,
            Instant createdAt,
            Instant startedAt,
            Instant finishedAt
    ) {
    }

    public record Person(Long id, String name, String email, String picture) {
    }

    public record CampaignPage(PageResponse<CampaignRow> campaigns, Map<String, Long> segments) {
    }

    // ---------------------------------------------------------------- overview

    /** {@code before}: the same number over the period of equal length just before. */
    public record Trend(long value, long before) {
    }

    public record Day(LocalDate date, long emails, long accounts) {
    }

    public record PlanCount(String plan, long accounts, long complimentary) {
    }

    public record Revenue(long monthlyUsd, long paying, long complimentary, long paymentFailed) {
    }

    /** Accounts created in the period, and how many of them did each thing since. Steps are independent counts. */
    public record Journey(long signedUp, long gmailConnected, long foundCompanies, long sentEmail, long paying) {
    }

    public record Live(long sending, long queued, long paused, long stuck) {
    }

    public record AttentionItem(Person user, String plan, Instant date, long emailsSent) {
    }

    public record AttentionGroup(String kind, long total, List<AttentionItem> items) {
    }

    /** {@code kind}: SIGNED_UP, CAMPAIGN_STARTED or CAMPAIGN_FINISHED. */
    public record Event(String kind, Instant at, Person user, Long campaignId, int total, int sent, int failed) {
    }

    /** {@code state}: OK, WARN (works, but look at it) or OFF (not set up). */
    public record Check(String id, String state, String detail) {
    }

    public record Overview(
            Instant generatedAt,
            int days,
            String timeZone,
            long totalAccounts,
            long suspended,
            Trend newAccounts,
            Trend emailsSent,
            long emailsFailed,
            Trend senders,
            long visitorsThisWeek,
            Revenue revenue,
            List<Day> daily,
            List<PlanCount> plans,
            Journey journey,
            Live live,
            List<AttentionGroup> attention,
            List<Event> latest,
            List<Check> system,
            List<String> admins
    ) {
    }
}
