package com.example.EasyApply.admin;

import com.example.EasyApply.admin.AdminDtos.AttentionGroup;
import com.example.EasyApply.admin.AdminDtos.AttentionItem;
import com.example.EasyApply.admin.AdminDtos.Day;
import com.example.EasyApply.admin.AdminDtos.Event;
import com.example.EasyApply.admin.AdminDtos.Journey;
import com.example.EasyApply.admin.AdminDtos.Live;
import com.example.EasyApply.admin.AdminDtos.Overview;
import com.example.EasyApply.admin.AdminDtos.Person;
import com.example.EasyApply.admin.AdminDtos.PlanCount;
import com.example.EasyApply.admin.AdminDtos.Revenue;
import com.example.EasyApply.admin.AdminDtos.Trend;
import com.example.EasyApply.billing.PlanType;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/**
 * The numbers on the admin overview, in one read-only transaction (one database connection; the pool is small).
 * Accounts that were deleted are gone from every number, past days included.
 */
@Service
public class AdminOverviewService {

    private static final int ITEMS_PER_GROUP = 4;
    private static final int LATEST_EVENTS = 8;

    private static final String ACCOUNTS = "with accounts as (" + AccountSql.ACCOUNTS + ") ";

    private final NamedParameterJdbcTemplate jdbc;
    private final AdminSystemStatus systemStatus;
    private final AdminAccess adminAccess;

    public AdminOverviewService(NamedParameterJdbcTemplate jdbc, AdminSystemStatus systemStatus, AdminAccess adminAccess) {
        this.jdbc = jdbc;
        this.systemStatus = systemStatus;
        this.adminAccess = adminAccess;
    }

    /** The last {@code days} calendar days in the admin's time zone, today included. */
    @Transactional(readOnly = true)
    public Overview overview(int days, ZoneId zone) {
        Instant now = Instant.now();
        LocalDate firstDay = LocalDate.now(zone).minusDays(days - 1L);
        Instant from = firstDay.atStartOfDay(zone).toInstant();
        // The period before has the same length to the minute, so today's unfinished day compares fairly.
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("now", Sql.time(now))
                .addValue("from", Sql.time(from))
                .addValue("beforeFrom", Sql.time(from.minus(days, ChronoUnit.DAYS)))
                .addValue("beforeTo", Sql.time(now.minus(days, ChronoUnit.DAYS)))
                .addValue("weekAgo", Sql.time(now.minus(7, ChronoUnit.DAYS)))
                .addValue("stuckBefore", Sql.time(now.minus(AdminCampaignService.STUCK_AFTER)))
                .addValue("perGroup", ITEMS_PER_GROUP)
                .addValue("latest", LATEST_EVENTS)
                .addValue("days", IntStream.range(0, days)
                        .mapToObj(i -> firstDay.plusDays(i).atStartOfDay(zone).toInstant().toString())
                        .collect(Collectors.joining(",", "{", "}")));

        Accounts accounts = accounts(params);
        Sending sending = sending(params);
        Live live = live(params);
        return new Overview(
                now, days, zone.getId(),
                accounts.total, accounts.suspended, accounts.created, sending.emails, sending.failed, sending.senders,
                accounts.visitors, accounts.revenue,
                daily(params, firstDay, days), accounts.plans,
                journey(params), live, attention(params), latest(params),
                systemStatus.checks(sending.gmailApiOff), adminAccess.emails());
    }

    // ---------------------------------------------------------------- numbers

    private record Accounts(long total, long suspended, long visitors, Trend created, Revenue revenue, List<PlanCount> plans) {
    }

    private Accounts accounts(MapSqlParameterSource params) {
        return jdbc.queryForObject(ACCOUNTS + """
                select count(*) as total,
                       count(*) filter (where suspended_at is not null) as suspended,
                       count(*) filter (where last_seen_at >= :weekAgo) as visitors,
                       count(*) filter (where created_at >= :from) as created,
                       count(*) filter (where created_at >= :beforeFrom and created_at < :beforeTo) as created_before,
                       count(*) filter (where paying and own_plan = 'STARTER') as paying_starter,
                       count(*) filter (where paying and own_plan = 'PRO') as paying_pro,
                       count(*) filter (where access = 'PAYMENT_FAILED') as payment_failed,
                       count(*) filter (where on_plan and plan = 'PRO') as on_pro,
                       count(*) filter (where on_plan and plan = 'PRO' and complimentary) as free_pro,
                       count(*) filter (where on_plan and plan = 'STARTER') as on_starter,
                       count(*) filter (where on_plan and plan = 'STARTER' and complimentary) as free_starter,
                       count(*) filter (where on_plan and plan = 'TRIAL') as on_trial,
                       count(*) filter (where not on_plan) as on_nothing
                from (select a.*, a.access not in ('TRIAL_ENDED', 'CANCELED') as on_plan from accounts a) x
                """, params, (rs, n) -> {
            long payingStarter = rs.getLong("paying_starter");
            long payingPro = rs.getLong("paying_pro");
            long freePro = rs.getLong("free_pro");
            long freeStarter = rs.getLong("free_starter");
            return new Accounts(
                    rs.getLong("total"), rs.getLong("suspended"), rs.getLong("visitors"),
                    new Trend(rs.getLong("created"), rs.getLong("created_before")),
                    new Revenue(payingStarter * PlanType.STARTER.getPriceUsd() + payingPro * PlanType.PRO.getPriceUsd(),
                            payingStarter + payingPro, freePro + freeStarter, rs.getLong("payment_failed")),
                    List.of(new PlanCount("PRO", rs.getLong("on_pro"), freePro),
                            new PlanCount("STARTER", rs.getLong("on_starter"), freeStarter),
                            new PlanCount("TRIAL", rs.getLong("on_trial"), 0),
                            new PlanCount("NONE", rs.getLong("on_nothing"), 0)));
        });
    }

    private record Sending(Trend emails, long failed, Trend senders, long gmailApiOff) {
    }

    private Sending sending(MapSqlParameterSource params) {
        return jdbc.queryForObject("""
                select count(*) filter (where r.sent_at >= :from) as emails,
                       count(*) filter (where r.sent_at < :beforeTo) as emails_before,
                       count(distinct c.user_id) filter (where r.sent_at >= :from) as senders,
                       count(distinct c.user_id) filter (where r.sent_at < :beforeTo) as senders_before,
                       (select coalesce(sum(f.failed_count), 0) from campaigns f where f.created_at >= :from) as failed,
                       (select count(*) from campaigns p where p.status = 'PAUSED' and p.pause_reason = 'GMAIL_UNAVAILABLE') as gmail_api_off
                from campaign_recipients r join campaigns c on c.id = r.campaign_id
                where r.sent_at >= :beforeFrom
                """, params, (rs, n) -> new Sending(
                new Trend(rs.getLong("emails"), rs.getLong("emails_before")),
                rs.getLong("failed"),
                new Trend(rs.getLong("senders"), rs.getLong("senders_before")),
                rs.getLong("gmail_api_off")));
    }

    private List<Day> daily(MapSqlParameterSource params, LocalDate firstDay, int days) {
        long[] emails = perDay("select sent_at as at from campaign_recipients where sent_at >= :from", params, days);
        long[] accounts = perDay("select created_at as at from app_users where created_at >= :from", params, days);
        List<Day> result = new ArrayList<>(days);
        for (int i = 0; i < days; i++) {
            result.add(new Day(firstDay.plusDays(i), emails[i], accounts[i]));
        }
        return result;
    }

    /** Counts per calendar day of the admin's time zone; the boundaries come from Java so DST days are right. */
    private long[] perDay(String source, MapSqlParameterSource params, int days) {
        long[] counts = new long[days];
        jdbc.query("select width_bucket(t.at, cast(:days as timestamptz[])) as day, count(*) as n from (" + source + ") t group by 1",
                params, (ResultSet rs) -> {
                    int day = rs.getInt("day");
                    if (day >= 1 && day <= days) {
                        counts[day - 1] = rs.getLong("n");
                    }
                });
        return counts;
    }

    private Journey journey(MapSqlParameterSource params) {
        return jdbc.queryForObject(ACCOUNTS + """
                select count(*) as signed_up,
                       count(*) filter (where x.gmail) as gmail,
                       count(*) filter (where x.found) as found,
                       count(*) filter (where x.sent) as sent,
                       count(*) filter (where x.paying) as paying
                from (
                    select a.paying, %s as gmail,
                           (exists (select 1 from usage_counters m where m.user_id = a.id and m.companies_used > 0)
                             or exists (select 1 from user_contacts k where k.user_id = a.id)) as found,
                           exists (select 1 from campaigns c where c.user_id = a.id and c.sent_count > 0) as sent
                    from accounts a where a.created_at >= :from
                ) x
                """.formatted(AccountSql.GMAIL_CONNECTED), params, (rs, n) -> new Journey(
                rs.getLong("signed_up"), rs.getLong("gmail"), rs.getLong("found"), rs.getLong("sent"), rs.getLong("paying")));
    }

    private Live live(MapSqlParameterSource params) {
        return jdbc.queryForObject("""
                select count(*) filter (where c.status = 'SENDING') as sending,
                       count(*) filter (where c.status = 'QUEUED') as queued,
                       count(*) filter (where c.status = 'PAUSED') as paused,
                       count(*) filter (where %s) as stuck
                from campaigns c where c.status in ('SENDING', 'QUEUED', 'PAUSED')
                """.formatted(AccountSql.CAMPAIGN_STUCK), params, (rs, n) -> new Live(
                rs.getLong("sending"), rs.getLong("queued"), rs.getLong("paused"), rs.getLong("stuck")));
    }

    // ---------------------------------------------------------------- lists

    /** Accounts worth a look, most urgent kind first, each kind with its total and the first few people. */
    private List<AttentionGroup> attention(MapSqlParameterSource params) {
        Map<AccountSql.Attention, Long> totals = new EnumMap<>(AccountSql.Attention.class);
        Map<AccountSql.Attention, List<AttentionItem>> items = new EnumMap<>(AccountSql.Attention.class);
        jdbc.query(ACCOUNTS + """
                select x.*, (select coalesce(sum(c.sent_count), 0) from campaigns c where c.user_id = x.id) as emails_sent
                from (
                    select f.*, count(*) over (partition by f.attention) as total,
                           row_number() over (partition by f.attention order by f.at nulls last, f.id) as place
                    from (
                        select a.id, a.name, a.email, a.picture, a.plan, a.attention,
                               case a.attention when 'TRIAL_ENDING' then a.trial_ends_at
                                                when 'COMPLIMENTARY_ENDING' then a.granted_until
                                                -- Stripe starts the new period even when its payment fails.
                                                when 'PAYMENT_FAILED' then a.current_period_start
                                                else a.current_period_end end as at
                        from accounts a where a.attention is not null
                    ) f
                ) x
                where x.place <= :perGroup
                order by x.place
                """, params, (ResultSet rs) -> {
            AccountSql.Attention kind = AccountSql.Attention.valueOf(rs.getString("attention"));
            totals.put(kind, rs.getLong("total"));
            items.computeIfAbsent(kind, k -> new ArrayList<>()).add(new AttentionItem(
                    person(rs), rs.getString("plan"), Sql.instant(rs, "at"), rs.getLong("emails_sent")));
        });
        return totals.entrySet().stream()
                .map(e -> new AttentionGroup(e.getKey().name(), e.getValue(), items.get(e.getKey())))
                .toList();
    }

    private List<Event> latest(MapSqlParameterSource params) {
        return jdbc.query("""
                select e.*, u.id, u.name, u.email, u.picture
                from (
                    (select 'SIGNED_UP' as kind, created_at as at, id as user_id, null::bigint as campaign_id,
                            0 as total, 0 as sent, 0 as failed
                     from app_users order by created_at desc limit :latest)
                    union all
                    (select 'CAMPAIGN_STARTED', created_at, user_id, id, total_count, sent_count, failed_count
                     from campaigns order by created_at desc limit :latest)
                    union all
                    (select 'CAMPAIGN_FINISHED', finished_at, user_id, id, total_count, sent_count, failed_count
                     from campaigns where status = 'COMPLETED' and finished_at is not null
                     order by finished_at desc limit :latest)
                ) e join app_users u on u.id = e.user_id
                order by e.at desc limit :latest
                """, params, (rs, n) -> new Event(
                rs.getString("kind"), Sql.instant(rs, "at"), person(rs), rs.getObject("campaign_id", Long.class),
                rs.getInt("total"), rs.getInt("sent"), rs.getInt("failed")));
    }

    private static Person person(ResultSet rs) throws SQLException {
        return new Person(rs.getLong("id"), rs.getString("name"), rs.getString("email"), rs.getString("picture"));
    }
}
