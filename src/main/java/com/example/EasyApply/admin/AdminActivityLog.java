package com.example.EasyApply.admin;

import com.example.EasyApply.common.PageResponse;
import com.example.EasyApply.domain.AppUser;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;

/**
 * Who did what in the admin area. Every change made there adds one entry, in the same transaction where possible.
 * Entries are never edited; deleting an account erases that person's address and notes from them.
 */
@Component
public class AdminActivityLog {

    public enum Action {
        PLAN_GIVEN,
        PLAN_REMOVED,
        SUBSCRIPTION_CANCEL_SCHEDULED,
        SUBSCRIPTION_CANCELED,
        SUBSCRIPTION_KEPT,
        TRIAL_EXTENDED,
        USAGE_RESET,
        ACCOUNT_SUSPENDED,
        ACCOUNT_RESTORED,
        ACCOUNT_DELETED,
        CAMPAIGN_STOPPED
    }

    public record Entry(Long id, Instant at, String admin, String action, Long userId, String userEmail,
                        JsonNode details, String note) {
    }

    private static final String COLUMNS =
            "select id, created_at, admin_email, action, target_user_id, target_email, details::text as details, note from admin_actions";

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;

    public AdminActivityLog(JdbcTemplate jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    public void record(AppUser admin, Action action, Long userId, String userEmail, Map<String, ?> details, String note) {
        jdbc.update("""
                        insert into admin_actions (created_at, admin_user_id, admin_email, action, target_user_id, target_email, details, note)
                        values (?, ?, ?, ?, ?, ?, cast(? as jsonb), ?)
                        """,
                OffsetDateTime.now(ZoneOffset.UTC), admin.getId(), admin.getEmail(), action.name(), userId, userEmail,
                details == null || details.isEmpty() ? null : write(details), note);
    }

    /** Newest first; {@code userId} null means everyone. */
    public PageResponse<Entry> page(Long userId, int page, int size) {
        String where = userId == null ? "" : " where target_user_id = ?";
        Object[] filter = userId == null ? new Object[0] : new Object[]{userId};
        Long total = jdbc.queryForObject("select count(*) from admin_actions" + where, Long.class, filter);
        long count = total == null ? 0 : total;
        Object[] args = userId == null
                ? new Object[]{size, (long) page * size}
                : new Object[]{userId, size, (long) page * size};
        List<Entry> items = jdbc.query(COLUMNS + where + " order by created_at desc, id desc limit ? offset ?", rowMapper(), args);
        return new PageResponse<>(items, page, size, count, (int) ((count + size - 1) / size));
    }

    /** The person asked to be forgotten: keep what was done and when, not who it was done to. */
    public void forgetUser(Long userId) {
        jdbc.update("update admin_actions set target_email = null, note = null where target_user_id = ?", userId);
    }

    private RowMapper<Entry> rowMapper() {
        return (rs, n) -> new Entry(
                rs.getLong("id"),
                rs.getObject("created_at", OffsetDateTime.class).toInstant(),
                rs.getString("admin_email"),
                rs.getString("action"),
                rs.getObject("target_user_id", Long.class),
                rs.getString("target_email"),
                read(rs.getString("details")),
                rs.getString("note"));
    }

    private String write(Map<String, ?> details) {
        try {
            return json.writeValueAsString(details);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Could not write the details of an admin action", e);
        }
    }

    private JsonNode read(String details) {
        if (details == null) {
            return null;
        }
        try {
            return json.readTree(details);
        } catch (JsonProcessingException e) {
            return null;
        }
    }
}
