package com.example.EasyApply.admin;

import com.example.EasyApply.admin.AdminActivityLog.Action;
import com.example.EasyApply.admin.AdminDtos.CampaignPage;
import com.example.EasyApply.admin.AdminDtos.CampaignRow;
import com.example.EasyApply.admin.AdminDtos.Person;
import com.example.EasyApply.campaign.CampaignService;
import com.example.EasyApply.common.ApiException;
import com.example.EasyApply.common.ErrorCodes;
import com.example.EasyApply.common.PageResponse;
import com.example.EasyApply.domain.AppUser;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/** Everyone's campaigns as progress and status. What people write, and to whom, stays private. */
@Service
public class AdminCampaignService {

    /** Senders beat every few seconds: silence this long means something is wrong. */
    static final Duration STUCK_AFTER = Duration.ofMinutes(15);

    private static final Pattern EMAIL_ADDRESS = Pattern.compile("[^\\s<>\"',;:()]+@[^\\s<>\"',;:()]+");

    private static final Map<String, String> SEGMENTS = new LinkedHashMap<>();

    static {
        SEGMENTS.put("all", "true");
        SEGMENTS.put("sending", "c.status in ('QUEUED', 'SENDING')");
        SEGMENTS.put("paused", "c.status = 'PAUSED'");
        SEGMENTS.put("finished", "c.status in ('COMPLETED', 'CANCELED')");
        SEGMENTS.put("errors", "c.failed_count > 0");
        SEGMENTS.put("stuck", AccountSql.CAMPAIGN_STUCK);
    }

    private static final String SELECT = """
            select c.id, c.status, c.mode, c.total_count, c.sent_count, c.failed_count, c.pause_reason, c.resume_at,
                   c.last_error, c.created_at, c.started_at, c.finished_at, %s as stuck,
                   u.id as user_id, u.name as user_name, u.email as user_email, u.picture as user_picture
            from campaigns c join app_users u on u.id = c.user_id
            """.formatted(AccountSql.CAMPAIGN_STUCK);

    private final NamedParameterJdbcTemplate jdbc;
    private final CampaignService campaignService;
    private final AdminActivityLog activityLog;

    public AdminCampaignService(NamedParameterJdbcTemplate jdbc, CampaignService campaignService, AdminActivityLog activityLog) {
        this.jdbc = jdbc;
        this.campaignService = campaignService;
        this.activityLog = activityLog;
    }

    /** Newest first. {@code userId} null means everyone; the segment counts follow the same person. */
    @Transactional(readOnly = true)
    public CampaignPage list(String segment, Long userId, Integer page, Integer size) {
        String condition = SEGMENTS.get(segment == null || segment.isBlank() ? "all" : segment);
        if (condition == null) {
            throw ApiException.badRequest(ErrorCodes.VALIDATION_FAILED, "Unknown campaign filter.");
        }
        int p = PageResponse.safePage(page);
        int s = PageResponse.safeSize(size, 25, 100);
        String owner = userId == null ? "true" : "c.user_id = :userId";
        MapSqlParameterSource params = params().addValue("userId", userId)
                .addValue("size", s).addValue("offset", (long) p * s);

        StringBuilder counts = new StringBuilder("select ");
        SEGMENTS.forEach((name, where) -> counts.append("count(*) filter (where ").append(where).append(") as ").append(name).append(", "));
        counts.setLength(counts.length() - 2);
        Map<String, Long> segments = new LinkedHashMap<>();
        jdbc.query(counts + " from campaigns c where " + owner, params, rs -> {
            for (String name : SEGMENTS.keySet()) {
                segments.put(name, rs.getLong(name));
            }
        });

        long total = segments.getOrDefault(segment == null || segment.isBlank() ? "all" : segment, 0L);
        List<CampaignRow> rows = jdbc.query(
                SELECT + " where " + owner + " and " + condition + " order by c.created_at desc, c.id desc limit :size offset :offset",
                params, ROW);
        return new CampaignPage(new PageResponse<>(rows, p, s, total, (int) ((total + s - 1) / s)), segments);
    }

    List<CampaignRow> latestOf(long userId, int limit) {
        return jdbc.query(SELECT + " where c.user_id = :userId order by c.created_at desc, c.id desc limit :size",
                params().addValue("userId", userId).addValue("size", limit), ROW);
    }

    /** Stops a campaign for good; the emails already sent stay sent. */
    @Transactional
    public CampaignRow stop(AppUser admin, long id) {
        CampaignRow before = find(id);
        if (!campaignService.stop(id)) {
            throw ApiException.conflict(ErrorCodes.CAMPAIGN_STATE, "This campaign has already finished.");
        }
        CampaignRow after = find(id);
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("campaignId", id);
        details.put("sent", after.sent());
        details.put("total", after.total());
        activityLog.record(admin, Action.CAMPAIGN_STOPPED, before.user().id(), before.user().email(), details, null);
        return after;
    }

    private CampaignRow find(long id) {
        return jdbc.query(SELECT + " where c.id = :id", params().addValue("id", id), ROW).stream().findFirst()
                .orElseThrow(() -> ApiException.notFound("Campaign not found."));
    }

    private static MapSqlParameterSource params() {
        return new MapSqlParameterSource("stuckBefore", Sql.time(Instant.now().minus(STUCK_AFTER)));
    }

    private static final RowMapper<CampaignRow> ROW = (rs, n) -> {
        boolean paused = "PAUSED".equals(rs.getString("status"));
        return new CampaignRow(
                rs.getLong("id"),
                new Person(rs.getLong("user_id"), rs.getString("user_name"), rs.getString("user_email"), rs.getString("user_picture")),
                rs.getString("status"),
                rs.getString("mode"),
                rs.getInt("total_count"),
                rs.getInt("sent_count"),
                rs.getInt("failed_count"),
                paused ? rs.getString("pause_reason") : null,
                paused ? Sql.instant(rs, "resume_at") : null,
                withoutAddresses(rs.getString("last_error")),
                rs.getBoolean("stuck"),
                Sql.instant(rs, "created_at"),
                Sql.instant(rs, "started_at"),
                Sql.instant(rs, "finished_at"));
    };

    /** Errors are stored as "recipient@company.com: what went wrong": keep the reason, drop the recipient. */
    static String withoutAddresses(String error) {
        if (error == null || error.isBlank()) {
            return null;
        }
        String cleaned = EMAIL_ADDRESS.matcher(error).replaceAll("[address]").trim();
        return cleaned.startsWith("[address]: ") ? cleaned.substring("[address]: ".length()) : cleaned;
    }
}
