package com.example.EasyApply.admin;

import com.example.EasyApply.Services.BillingService;
import com.example.EasyApply.Services.StripeBillingService;
import com.example.EasyApply.account.AccountService;
import com.example.EasyApply.admin.AdminActivityLog.Action;
import com.example.EasyApply.admin.AdminDtos.Billing;
import com.example.EasyApply.admin.AdminDtos.CancelWhen;
import com.example.EasyApply.admin.AdminDtos.Grant;
import com.example.EasyApply.admin.AdminDtos.GivePlanRequest;
import com.example.EasyApply.admin.AdminDtos.Usage;
import com.example.EasyApply.admin.AdminDtos.UserDetail;
import com.example.EasyApply.admin.AdminDtos.UserPage;
import com.example.EasyApply.admin.AdminDtos.UserRow;
import com.example.EasyApply.billing.PlanType;
import com.example.EasyApply.campaign.CampaignRepository;
import com.example.EasyApply.common.ApiException;
import com.example.EasyApply.common.ErrorCodes;
import com.example.EasyApply.common.PageResponse;
import com.example.EasyApply.domain.AppUser;
import com.example.EasyApply.domain.AppUserRepository;
import com.example.EasyApply.domain.Subscription;
import com.example.EasyApply.domain.SubscriptionRepository;
import com.example.EasyApply.domain.UsageCounter;
import com.example.EasyApply.domain.UsageCounterRepository;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Finding accounts and changing their plan, trial, usage and standing.
 *
 * <p>Giving a plan never touches what the person has on their own (trial or Stripe subscription): it is a layer on
 * top, and removing it brings back exactly what was underneath. A plan someone pays for can only be ended through
 * Stripe, so nobody loses a plan while they keep being charged for it.
 */
@Service
public class AdminUserService {

    private static final int RECENT = 6;

    private static final Map<String, String> SEGMENTS = new LinkedHashMap<>();
    private static final Map<String, String> SORTS = Map.of(
            "newest", "a.created_at desc",
            "last-seen", "a.last_seen_at desc nulls last",
            "most-sent", "emails_sent desc",
            "name", "lower(coalesce(nullif(a.name, ''), a.email))"
    );

    static {
        SEGMENTS.put("all", "true");
        SEGMENTS.put("paying", "a.paying");
        SEGMENTS.put("complimentary", "a.complimentary");
        SEGMENTS.put("trial", "a.access = 'TRIAL'");
        SEGMENTS.put("ended", "a.access in ('TRIAL_ENDED', 'CANCELED')");
        SEGMENTS.put("suspended", "a.suspended_at is not null");
        SEGMENTS.put("payment-failed", "a.attention = 'PAYMENT_FAILED'");
        SEGMENTS.put("leaving", "a.attention = 'LEAVING'");
        SEGMENTS.put("trial-ending", "a.attention = 'TRIAL_ENDING'");
        SEGMENTS.put("complimentary-ending", "a.attention = 'COMPLIMENTARY_ENDING'");
    }

    private static final String ACCOUNTS = "with accounts as (" + AccountSql.ACCOUNTS + ") ";

    private static final String ROWS = ACCOUNTS + """
            select a.*, %s as gmail_connected,
                   coalesce(m.companies_used, 0) as companies_used, coalesce(m.sends_used, 0) as sends_used,
                   coalesce(m.ai_used, 0) as ai_used,
                   coalesce(t.campaigns, 0) as campaigns, coalesce(t.emails_sent, 0) as emails_sent
            from accounts a
            left join usage_counters m on m.user_id = a.id and m.period_start = :month
            left join (select user_id, count(*) as campaigns, sum(sent_count) as emails_sent
                       from campaigns group by user_id) t on t.user_id = a.id
            """.formatted(AccountSql.GMAIL_CONNECTED);

    private final NamedParameterJdbcTemplate jdbc;
    private final AppUserRepository users;
    private final SubscriptionRepository subscriptions;
    private final UsageCounterRepository usageCounters;
    private final CampaignRepository campaigns;
    private final BillingService billingService;
    private final StripeBillingService stripeBillingService;
    private final AccountService accountService;
    private final AdminCampaignService campaignService;
    private final AdminActivityLog activityLog;
    private final AdminAccess adminAccess;
    private final TransactionTemplate tx;
    private final TransactionTemplate readTx;

    public AdminUserService(
            NamedParameterJdbcTemplate jdbc,
            AppUserRepository users,
            SubscriptionRepository subscriptions,
            UsageCounterRepository usageCounters,
            CampaignRepository campaigns,
            BillingService billingService,
            StripeBillingService stripeBillingService,
            AccountService accountService,
            AdminCampaignService campaignService,
            AdminActivityLog activityLog,
            AdminAccess adminAccess,
            PlatformTransactionManager transactionManager
    ) {
        this.jdbc = jdbc;
        this.users = users;
        this.subscriptions = subscriptions;
        this.usageCounters = usageCounters;
        this.campaigns = campaigns;
        this.billingService = billingService;
        this.stripeBillingService = stripeBillingService;
        this.accountService = accountService;
        this.campaignService = campaignService;
        this.activityLog = activityLog;
        this.adminAccess = adminAccess;
        this.tx = new TransactionTemplate(transactionManager);
        this.readTx = new TransactionTemplate(transactionManager);
        this.readTx.setReadOnly(true);
    }

    // ---------------------------------------------------------------- reading

    public record UserQuery(String text, String segment, String plan, String sort, Integer page, Integer size) {
    }

    public UserPage list(UserQuery query) {
        int page = PageResponse.safePage(query.page());
        int size = PageResponse.safeSize(query.size(), 25, 100);
        MapSqlParameterSource params = params().addValue("size", size).addValue("offset", (long) page * size);
        String where = where(query, params);
        String sort = SORTS.get(hasText(query.sort()) ? query.sort() : "newest");
        if (sort == null) {
            throw ApiException.badRequest(ErrorCodes.VALIDATION_FAILED, "Unknown sort order.");
        }
        return readTx.execute(status -> {
            Long total = jdbc.queryForObject(ACCOUNTS + "select count(*) from accounts a where " + where, params, Long.class);
            long count = total == null ? 0 : total;
            List<UserRow> rows = count <= (long) page * size ? List.of() : jdbc.query(
                    ROWS + " where " + where + " order by " + sort + ", a.id desc limit :size offset :offset",
                    params, (rs, n) -> row(rs));
            return new UserPage(new PageResponse<>(rows, page, size, count, (int) ((count + size - 1) / size)), segments(params));
        });
    }

    private Map<String, Long> segments(MapSqlParameterSource params) {
        StringBuilder sql = new StringBuilder(ACCOUNTS).append("select ");
        SEGMENTS.forEach((name, where) -> sql.append("count(*) filter (where ").append(where).append(") as \"").append(name).append("\", "));
        sql.setLength(sql.length() - 2);
        Map<String, Long> counts = new LinkedHashMap<>();
        jdbc.query(sql + " from accounts a", params, rs -> {
            for (String name : SEGMENTS.keySet()) {
                counts.put(name, rs.getLong(name));
            }
        });
        return counts;
    }

    private static String where(UserQuery query, MapSqlParameterSource params) {
        String segment = SEGMENTS.get(hasText(query.segment()) ? query.segment() : "all");
        if (segment == null) {
            throw ApiException.badRequest(ErrorCodes.VALIDATION_FAILED, "Unknown filter.");
        }
        StringBuilder where = new StringBuilder(segment);
        if (hasText(query.plan())) {
            // "On Pro" means using it: accounts whose Pro ended are in the "ended" filter.
            where.append(" and a.plan = :plan and a.access not in ('TRIAL_ENDED', 'CANCELED')");
            params.addValue("plan", parsePlan(query.plan()).name());
        }
        if (hasText(query.text())) {
            String text = query.text().trim().toLowerCase(Locale.ROOT);
            if (text.length() > 100) {
                text = text.substring(0, 100);
            }
            params.addValue("like", Sql.contains(text)).addValue("exact", text);
            where.append(" and (lower(a.email) like :like escape '\\' or lower(coalesce(a.name, '')) like :like escape '\\'")
                    .append(" or lower(a.stripe_customer_id) = :exact or lower(a.stripe_subscription_id) = :exact");
            String digits = text.startsWith("#") ? text.substring(1) : text;
            if (digits.matches("\\d{1,18}")) {
                where.append(" or a.id = :id");
                params.addValue("id", Long.parseLong(digits));
            }
            where.append(")");
        }
        return where.toString();
    }

    public UserDetail get(long id) {
        return readTx.execute(status -> detail(id));
    }

    private UserDetail detail(long id) {
        Instant now = Instant.now();
        return jdbc.query(ROWS + " where a.id = :id", params().addValue("id", id), (rs, n) -> new UserDetail(
                        row(rs),
                        rs.getString("suspended_reason"),
                        BillingService.monthEnd(now),
                        billing(rs),
                        campaignService.latestOf(id, RECENT),
                        activityLog.page(id, 0, RECENT).items()))
                .stream().findFirst()
                .orElseThrow(() -> ApiException.notFound("This account doesn't exist, or was deleted."));
    }

    private UserRow row(ResultSet rs) throws SQLException {
        PlanType plan = PlanType.valueOf(rs.getString("plan"));
        String email = rs.getString("email");
        return new UserRow(
                rs.getLong("id"),
                rs.getString("name"),
                email,
                rs.getString("picture"),
                adminAccess.isAdminEmail(email),
                Sql.instant(rs, "created_at"),
                Sql.instant(rs, "last_seen_at"),
                Sql.instant(rs, "suspended_at"),
                rs.getBoolean("gmail_connected"),
                plan.name(),
                rs.getString("access"),
                accessEndsAt(rs),
                rs.getBoolean("complimentary"),
                new Usage(rs.getInt("companies_used"), plan.getCompaniesPerMonth(),
                        rs.getInt("sends_used"), plan.getSendsPerMonth(),
                        rs.getInt("ai_used"), plan.getAiPerMonth()),
                rs.getInt("campaigns"),
                rs.getLong("emails_sent"));
    }

    private static Instant accessEndsAt(ResultSet rs) throws SQLException {
        return switch (AccountSql.Access.valueOf(rs.getString("access"))) {
            case COMPLIMENTARY -> rs.getBoolean("grant_in_use") ? Sql.instant(rs, "granted_until") : null;
            case PAID, PAYMENT_FAILED -> rs.getBoolean("cancel_at_period_end") ? Sql.instant(rs, "current_period_end") : null;
            case TRIAL, TRIAL_ENDED -> Sql.instant(rs, "trial_ends_at");
            case CANCELED -> null;
        };
    }

    private Billing billing(ResultSet rs) throws SQLException {
        PlanType own = PlanType.valueOf(rs.getString("own_plan"));
        boolean paying = rs.getBoolean("paying");
        String grantedPlan = rs.getBoolean("granted") ? rs.getString("granted_plan") : null;
        Grant grant = grantedPlan == null ? null : new Grant(
                grantedPlan,
                Sql.instant(rs, "granted_until"),
                Sql.instant(rs, "granted_at"),
                rs.getString("granted_by"),
                rs.getString("grant_note"),
                rs.getBoolean("grant_in_use"));
        return new Billing(
                own.name(),
                rs.getString("own_status"),
                rs.getBoolean("own_access"),
                paying,
                paying ? own.getPriceUsd() : 0,
                Sql.instant(rs, "trial_ends_at"),
                paying ? Sql.instant(rs, "current_period_end") : null,
                rs.getBoolean("cancel_at_period_end"),
                rs.getBoolean("set_by_hand"),
                own == PlanType.TRIAL && rs.getString("stripe_subscription_id").isEmpty(),
                stripeBillingService.dashboardUrl(rs.getString("stripe_customer_id")),
                grant);
    }

    // ---------------------------------------------------------------- plans

    /** Gives a plan for free, until a date or without end. Replaces an earlier complimentary plan. */
    public UserDetail givePlan(AppUser admin, long id, GivePlanRequest request) {
        PlanType plan = parsePlan(request.plan());
        if (plan == PlanType.TRIAL) {
            throw invalid("Choose Starter or Pro.");
        }
        Instant now = Instant.now();
        Instant until = request.expiresAt();
        if (until != null && !until.isAfter(now)) {
            throw invalid("Choose an end date in the future.");
        }
        if (until != null && until.isAfter(now.plus(3660, ChronoUnit.DAYS))) {
            throw invalid("Choose an end date within the next ten years, or no end date.");
        }
        String note = clean(request.note());

        return change(id, user -> {
            Subscription sub = lockedSubscription(user);
            if (sub.isPaying() && !sub.isCancelAtPeriodEnd() && !plan.isBetterThan(sub.getPlan())) {
                throw conflict(name(user) + " already pays for " + sub.getPlan().getDisplayName()
                        + ". To make it free, cancel the paid subscription first.");
            }
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("plan", plan.name());
            details.put("until", until == null ? null : until.toString());
            if (billingService.isComplimentary(sub)) {
                details.put("previousPlan", billingService.effectivePlan(sub).name());
            }
            subscriptions.resetPlanSetByHand(id, now);
            subscriptions.grantPlan(id, plan.name(), until, admin.getEmail(), note, now);
            activityLog.record(admin, Action.PLAN_GIVEN, id, user.getEmail(), details, note);
        });
    }

    /** Takes a complimentary plan back: the person returns to their own trial or subscription. */
    public UserDetail removePlan(AppUser admin, long id) {
        return change(id, user -> {
            Subscription sub = lockedSubscription(user);
            boolean setByHand = sub.isSetByHand();
            if (!sub.isGrantRunning() && !setByHand) {
                throw conflict(sub.isPaying()
                        ? name(user) + " pays for " + sub.getPlan().getDisplayName() + ". Cancel the subscription instead."
                        : name(user) + " has no complimentary plan to remove.");
            }
            boolean grantRemoved = sub.isGrantRunning()
                    && (!setByHand || sub.getGrantedPlan().isBetterThan(sub.getPlan()));
            Instant until = grantRemoved ? sub.getGrantedUntil() : null;
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("plan", (grantRemoved ? sub.getGrantedPlan() : sub.getPlan()).name());
            details.put("until", until == null ? null : until.toString());
            subscriptions.removeGrant(id);
            subscriptions.resetPlanSetByHand(id, Instant.now());
            activityLog.record(admin, Action.PLAN_REMOVED, id, user.getEmail(), details, null);
        });
    }

    /** Adds days to a trial, starting today when it is already over. */
    public UserDetail extendTrial(AppUser admin, long id, int days) {
        return change(id, user -> {
            Subscription sub = lockedSubscription(user);
            Instant now = Instant.now();
            Instant current = sub.getTrialEndsAt();
            Instant endsAt = (current != null && current.isAfter(now) ? current : now).plus(days, ChronoUnit.DAYS);
            if (subscriptions.extendTrial(id, endsAt, now) == 0) {
                throw conflict(name(user) + " is past the trial: they already had a paid plan. Give them a plan for free instead.");
            }
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("days", days);
            details.put("until", endsAt.toString());
            activityLog.record(admin, Action.TRIAL_EXTENDED, id, user.getEmail(), details, null);
        });
    }

    /** Ends a paid subscription in Stripe. By default the customer keeps the plan until the period they paid for is over. */
    public UserDetail cancelSubscription(AppUser admin, long id, CancelWhen when) {
        AppUser user = find(id);
        Subscription sub = payingSubscription(user);
        if (when == CancelWhen.PERIOD_END && sub.isCancelAtPeriodEnd()) {
            throw conflict("This subscription is already set to end.");
        }
        PlanType plan = sub.getPlan();
        // No transaction around the Stripe call: it would hold one of the few database connections while waiting.
        Subscription updated = stripeBillingService.cancelSubscription(sub, when == CancelWhen.NOW);
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("plan", plan.name());
        if (when != CancelWhen.NOW && updated.getCurrentPeriodEnd() != null) {
            details.put("until", updated.getCurrentPeriodEnd().toString());
        }
        activityLog.record(admin, when == CancelWhen.NOW ? Action.SUBSCRIPTION_CANCELED : Action.SUBSCRIPTION_CANCEL_SCHEDULED,
                id, user.getEmail(), details, null);
        return get(id);
    }

    /** Undoes a cancellation that was scheduled for the end of the period. */
    public UserDetail keepSubscription(AppUser admin, long id) {
        AppUser user = find(id);
        Subscription sub = payingSubscription(user);
        if (!sub.isCancelAtPeriodEnd()) {
            throw conflict("This subscription isn't set to end.");
        }
        stripeBillingService.keepSubscription(sub);
        activityLog.record(admin, Action.SUBSCRIPTION_KEPT, id, user.getEmail(), Map.of("plan", sub.getPlan().name()), null);
        return get(id);
    }

    /** Starts this month's counters again from zero. */
    public UserDetail resetUsage(AppUser admin, long id) {
        return change(id, user -> {
            Instant month = BillingService.monthStart(Instant.now());
            UsageCounter usage = usageCounters.findByUserIdAndPeriodStart(id, month).orElse(null);
            if (usage == null || usage.getCompaniesUsed() + usage.getSendsUsed() + usage.getAiUsed() == 0) {
                throw conflict(name(user) + " hasn't used anything this month.");
            }
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("companies", usage.getCompaniesUsed());
            details.put("emails", usage.getSendsUsed());
            details.put("letters", usage.getAiUsed());
            usageCounters.reset(id, month);
            activityLog.record(admin, Action.USAGE_RESET, id, user.getEmail(), details, null);
        });
    }

    // ---------------------------------------------------------------- standing

    /** Locks the person out of everything but their data and bills, and stops their campaigns. */
    public UserDetail suspend(AppUser admin, long id, String reason) {
        String note = clean(reason);
        return change(id, user -> {
            requireNotAdmin(user, "suspend");
            Instant now = Instant.now();
            if (users.suspend(id, note, now) == 0) {
                throw conflict(name(user) + " is already suspended.");
            }
            int paused = campaigns.pauseAllForSuspendedUser(id, now);
            activityLog.record(admin, Action.ACCOUNT_SUSPENDED, id, user.getEmail(), Map.of("campaigns", paused), note);
        });
    }

    /** Lets the person back in. Their campaigns stay paused until they resume them. */
    public UserDetail restore(AppUser admin, long id) {
        return change(id, user -> {
            if (users.restore(id) == 0) {
                throw conflict(name(user) + " isn't suspended.");
            }
            activityLog.record(admin, Action.ACCOUNT_RESTORED, id, user.getEmail(), Map.of(), null);
        });
    }

    /** Same as when people delete their own account: billing is cancelled first, then everything is erased. */
    public void delete(AppUser admin, long id, String confirmEmail) {
        AppUser user = find(id);
        requireNotAdmin(user, "delete");
        if (!user.getEmail().equalsIgnoreCase(confirmEmail.trim())) {
            throw invalid("Type the email address of the account to confirm.");
        }
        try {
            accountService.deleteAccount(user);
        } catch (ApiException e) {
            if (ErrorCodes.BILLING_ERROR.equals(e.getCode())) {
                throw new ApiException(HttpStatus.BAD_GATEWAY, ErrorCodes.BILLING_ERROR,
                        "Stripe didn't confirm the end of the subscription, so nothing was deleted. Try again, or cancel it in Stripe first.");
            }
            throw e;
        }
        // The address is gone with the account: only the number stays in the log.
        activityLog.record(admin, Action.ACCOUNT_DELETED, id, null, Map.of(), null);
    }

    // ---------------------------------------------------------------- helpers

    private interface Change {
        void apply(AppUser user);
    }

    /** Runs a change and its log entry in one transaction, then returns the account as it is now. */
    private UserDetail change(long id, Change change) {
        return tx.execute(status -> {
            change.apply(find(id));
            return detail(id);
        });
    }

    private AppUser find(long id) {
        return users.findById(id).orElseThrow(() -> ApiException.notFound("This account doesn't exist, or was deleted."));
    }

    private Subscription lockedSubscription(AppUser user) {
        // Lock before loading: the entity must show what the previous holder of the lock committed.
        if (subscriptions.lockByUserId(user.getId()).isEmpty()) {
            billingService.ensureTrialSubscription(user);
        }
        return billingService.findByUserId(user.getId());
    }

    private Subscription payingSubscription(AppUser user) {
        Subscription sub = billingService.findByUserId(user.getId());
        if (sub == null || !sub.isPaying()) {
            throw conflict(name(user) + " has no paid subscription.");
        }
        return sub;
    }

    private void requireNotAdmin(AppUser user, String verb) {
        if (adminAccess.isAdminEmail(user.getEmail())) {
            throw conflict("You can't " + verb + " an admin. Remove the address from EASYAPPLY_ADMIN_EMAILS first.");
        }
    }

    private static MapSqlParameterSource params() {
        Instant now = Instant.now();
        return new MapSqlParameterSource()
                .addValue("now", Sql.time(now))
                .addValue("month", Sql.time(BillingService.monthStart(now)));
    }

    private static PlanType parsePlan(String value) {
        try {
            return PlanType.valueOf(value.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw invalid("Unknown plan.");
        }
    }

    private static String name(AppUser user) {
        return hasText(user.getName()) ? user.getName().trim() : user.getEmail();
    }

    private static String clean(String text) {
        if (!hasText(text)) {
            return null;
        }
        String trimmed = text.trim();
        return trimmed.length() <= AdminDtos.MAX_NOTE ? trimmed : trimmed.substring(0, AdminDtos.MAX_NOTE);
    }

    private static boolean hasText(String text) {
        return text != null && !text.isBlank();
    }

    private static ApiException invalid(String message) {
        return ApiException.badRequest(ErrorCodes.VALIDATION_FAILED, message);
    }

    private static ApiException conflict(String message) {
        return ApiException.conflict(ErrorCodes.ADMIN_CONFLICT, message);
    }
}
