package com.unifiedsupportinbox.audit;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
class LogViewRepository {
    /** Work on Cases and messages; everything else in the permanent history is a change of the environment. */
    private static final String WORK = "(e.case_id IS NOT NULL OR e.entity_type = 'message' OR e.action = 'CUSTOMER_NOTE_UPDATED')";
    private static final String HISTORY = """
            SELECT e.id, e.occurred_at, e.actor_type, e.actor_user_id, e.actor_reference, e.action, upper(e.entity_type) AS entity_type,
                   e.entity_id, e.case_id,
                   CASE WHEN e.action LIKE '%\\_FAILED' OR e.action LIKE '%\\_UNCERTAIN' THEN 'ERROR' ELSE 'OK' END AS outcome,
                   e.metadata_json ->> 'errorCode' AS error_code, NULL::integer AS http_status, e.correlation_id, e.metadata_json
            FROM audit_events e WHERE\s""";
    private static final String RECENT = " > now() - make_interval(days => " + AppLog.KEEP_DAYS + ")";
    private static final String CHANGES = HISTORY + "e.case_id IS NULL AND NOT " + WORK;
    private static final String ACTIVITY = HISTORY + WORK + " AND e.occurred_at" + RECENT + """

            UNION ALL
            SELECT id, occurred_at, actor_type, actor_user_id, actor_reference, action, entity_type, entity_id, case_id,
                   outcome, error_code, http_status, correlation_id, metadata_json
            FROM app_log_events WHERE occurred_at""" + RECENT + """

            UNION ALL
            SELECT id, created_at, 'PROVIDER', NULL, NULL, 'CASE_CREATED', 'CASE', id, id, 'OK', NULL, NULL, NULL, '{}'::jsonb
            FROM cases WHERE created_at""" + RECENT;

    /** The owner's console shares this installation, but the companies in it are not this company's business. */
    private static final String OWNER_ONLY = "(entry.entity_type LIKE 'PLATFORM%' OR entry.action LIKE 'PLATFORM%'"
            + " OR COALESCE(entry.metadata_json ->> 'route', '') LIKE '/api/v1/platform%')";

    private final JdbcTemplate jdbc;

    LogViewRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    List<LogViewService.Entry> find(LogViewService.Filters filters, Instant beforeTime, UUID beforeId, int limit) {
        StringBuilder sql = new StringBuilder("SELECT * FROM (SELECT entry.*, COALESCE(entry.actor_reference, actor.email) AS actor_email,"
                + " actor.display_name AS actor_name, related.reference AS case_reference,"
                + """
                 COALESCE(related.reference, subject_user.email, customer.name, channel.name, integration.display_name,
                          entry.metadata_json ->> 'name', entry.metadata_json ->> 'slug') AS subject
                FROM (""").append(filters.kind() == LogViewService.Kind.AUDIT ? CHANGES : ACTIVITY).append("""
                ) entry
                LEFT JOIN users actor ON actor.id = entry.actor_user_id
                LEFT JOIN cases related ON related.id = entry.case_id
                LEFT JOIN users subject_user ON entry.entity_type = 'USER' AND subject_user.id = entry.entity_id
                LEFT JOIN customers customer ON entry.entity_type = 'CUSTOMER' AND customer.id = entry.entity_id
                LEFT JOIN channels channel ON entry.entity_type = 'CHANNEL' AND channel.id = entry.entity_id
                LEFT JOIN integrations integration ON entry.entity_type = 'INTEGRATION' AND integration.id = entry.entity_id
                WHERE TRUE""");
        List<Object> parameters = new ArrayList<>();
        append(sql, parameters, "entry.occurred_at >= ?", filters.from());
        append(sql, parameters, "entry.occurred_at < ?", filters.to());
        append(sql, parameters, "entry.action = ?", filters.action());
        if (!filters.owner()) sql.append(" AND NOT ").append(OWNER_ONLY);
        if (filters.errorsOnly()) sql.append(" AND entry.outcome = 'ERROR'");
        if (beforeTime != null) {
            sql.append(" AND (entry.occurred_at, entry.id) < (?, ?)");
            parameters.add(OffsetDateTime.ofInstant(beforeTime, ZoneOffset.UTC));
            parameters.add(beforeId);
        }
        sql.append(") found WHERE TRUE");
        append(sql, parameters, "lower(actor_email) = lower(?)", filters.person());
        if (filters.search() != null) {
            sql.append(" AND position(lower(?) IN lower(concat_ws(' ', actor_email, actor_name, subject, error_code, correlation_id))) > 0");
            parameters.add(filters.search());
        }
        sql.append(" ORDER BY occurred_at DESC, id DESC LIMIT ?");
        parameters.add(limit);
        return jdbc.query(sql.toString(), (rs, row) -> new LogViewService.Entry(
                rs.getObject("id", UUID.class), rs.getObject("occurred_at", OffsetDateTime.class).toInstant(),
                AuditActorType.valueOf(rs.getString("actor_type")), rs.getString("actor_email"), rs.getString("actor_name"),
                rs.getString("action"), rs.getString("entity_type"), rs.getString("subject"),
                rs.getObject("case_id", UUID.class), rs.getString("case_reference"), "ERROR".equals(rs.getString("outcome")),
                rs.getString("error_code"), rs.getObject("http_status", Integer.class), rs.getString("correlation_id"),
                rs.getString("metadata_json")), parameters.toArray());
    }

    List<String> actions(LogViewService.Kind kind, boolean owner) {
        return jdbc.queryForList("SELECT DISTINCT action FROM (" + (kind == LogViewService.Kind.AUDIT ? CHANGES : ACTIVITY)
                + ") entry" + (owner ? "" : " WHERE NOT " + OWNER_ONLY) + " ORDER BY action", String.class);
    }

    List<String> people(LogViewService.Kind kind, boolean owner) {
        return jdbc.queryForList("SELECT DISTINCT COALESCE(entry.actor_reference, actor.email) AS email FROM ("
                + (kind == LogViewService.Kind.AUDIT ? CHANGES : ACTIVITY)
                + ") entry LEFT JOIN users actor ON actor.id = entry.actor_user_id"
                + " WHERE COALESCE(entry.actor_reference, actor.email) IS NOT NULL" + (owner ? "" : " AND NOT " + OWNER_ONLY) + " ORDER BY email LIMIT 500", String.class);
    }

    private static void append(StringBuilder sql, List<Object> parameters, String clause, Object value) {
        if (value == null) return;
        sql.append(" AND ").append(clause);
        parameters.add(value instanceof Instant instant ? OffsetDateTime.ofInstant(instant, ZoneOffset.UTC) : value);
    }
}
