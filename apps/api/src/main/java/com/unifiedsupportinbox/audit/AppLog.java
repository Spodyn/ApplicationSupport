package com.unifiedsupportinbox.audit;

import java.util.Map;
import java.util.UUID;
import org.slf4j.MDC;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

/**
 * Results worth seeing in App Logs that are not part of the permanent history (DEC-LOG-VIEWS-001): deliveries and
 * refused or failed requests. Entries disappear after {@value #KEEP_DAYS} days.
 */
@Component
public class AppLog {
    static final int KEEP_DAYS = 100;

    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;

    AppLog(JdbcTemplate jdbc, ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.mapper = mapper;
    }

    public void append(Entry entry) {
        jdbc.update("""
                INSERT INTO app_log_events (actor_type, actor_user_id, actor_reference, action, entity_type, entity_id, case_id,
                    outcome, error_code, http_status, correlation_id, metadata_json)
                VALUES (?, ?, (SELECT email FROM users WHERE id = ?), ?, ?, ?, (SELECT id FROM cases WHERE id = ?), ?, ?, ?, ?, CAST(? AS jsonb))
                """, (entry.actorUserId() == null ? AuditActorType.SYSTEM : AuditActorType.USER).name(), entry.actorUserId(),
                entry.actorUserId(), entry.action(), entry.entityType(), entry.entityId(), entry.caseId(),
                entry.failed() ? "ERROR" : "OK", entry.errorCode(), entry.httpStatus(),
                entry.correlationId() == null ? MDC.get("correlationId") : entry.correlationId(),
                AuditMetadata.sanitize(mapper.valueToTree(entry.details())).toString());
    }

    @Scheduled(fixedDelay = 3_600_000, initialDelay = 120_000)
    void removeExpired() {
        // Bounded: a backlog is worked off over the following runs.
        jdbc.update("""
                DELETE FROM app_log_events WHERE id IN (
                    SELECT id FROM app_log_events WHERE occurred_at < now() - make_interval(days => ?)
                    ORDER BY occurred_at LIMIT 20000 FOR UPDATE SKIP LOCKED)
                """, KEEP_DAYS);
    }

    public record Entry(UUID actorUserId, String action, String entityType, UUID entityId, UUID caseId, boolean failed,
            String errorCode, Integer httpStatus, String correlationId, Map<String, ?> details) {
    }
}
