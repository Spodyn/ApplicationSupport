package com.unifiedsupportinbox.sla.internal;

import com.unifiedsupportinbox.OutboxEventStore;
import com.unifiedsupportinbox.sla.BusinessHoursScheduleView;
import com.unifiedsupportinbox.sla.BusinessTimeCalculator;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

/**
 * Applies the organization calendar to open Cases. The business time each Case has already consumed is kept;
 * whatever remains of an unexpired deadline is counted under the new calendar from the moment of the change.
 * Expired deadlines, completed responses and closed Cases are not rewritten.
 */
@Service
class OpenCaseCalendarService {
    private final JdbcTemplate jdbc;
    private final BusinessHoursRepository schedules;
    private final ObjectMapper json;
    private final OutboxEventStore outbox;
    private final BusinessTimeCalculator businessTime = new BusinessTimeCalculator();

    OpenCaseCalendarService(JdbcTemplate jdbc, BusinessHoursRepository schedules, ObjectMapper json,
            OutboxEventStore outbox) {
        this.jdbc = jdbc;
        this.schedules = schedules;
        this.json = json;
        this.outbox = outbox;
    }

    /** Brings open Cases that still follow an earlier calendar onto the active one. */
    @Transactional
    int reconcile() {
        schedules.lockActiveForShare();
        return schedules.findActive().map(this::apply).orElse(0);
    }

    /** The caller holds the schedule row, which new Cases wait for before taking their snapshot. */
    @Transactional(propagation = Propagation.MANDATORY)
    int apply(BusinessHoursScheduleView calendar) {
        // Case rows first, as for every other SLA writer; only then is the change instant read.
        List<UUID> open = jdbc.query("""
                SELECT id FROM cases WHERE status NOT IN ('RESOLVED', 'IGNORED') ORDER BY id FOR UPDATE
                """, (rs, row) -> rs.getObject(1, UUID.class));
        Instant at = jdbc.queryForObject("SELECT clock_timestamp()", OffsetDateTime.class).toInstant();
        return (int) open.stream().filter(caseId -> retime(caseId, calendar, at, false)).count();
    }

    /** Re-times one locked Case. A resumed Case also continues its stopped first response. */
    @Transactional(propagation = Propagation.MANDATORY)
    boolean retime(UUID caseId, BusinessHoursScheduleView calendar, Instant at, boolean resumed) {
        boolean responses = retimeResponses(caseId, calendar, at, resumed);
        boolean operational = retimeOperational(caseId, calendar, at);
        if (!responses && !operational) return false;
        outbox.append("case.sla_changed", "case", caseId,
                json.createObjectNode().put("caseId", caseId.toString()).toString(), UUID.randomUUID().toString());
        return true;
    }

    private boolean retimeResponses(UUID caseId, BusinessHoursScheduleView calendar, Instant at, boolean resumed) {
        Responses sla = jdbc.query("""
                SELECT s.response_schedule::text, s.first_response_completed_at, s.first_response_stopped_at,
                       s.first_response_warning_at, s.first_response_due_at, s.unclaimed_completed_at,
                       s.unclaimed_warning_at, s.unclaimed_breach_at, s.in_progress_warning_at, s.in_progress_breach_at,
                       LEAST(c.created_at, s.first_response_started_at, s.unclaimed_started_at) AS earliest
                FROM case_sla s JOIN cases c ON c.id = s.case_id
                WHERE s.case_id = ? AND s.response_schedule IS NOT NULL FOR UPDATE OF s
                """, (rs, row) -> new Responses(rs.getString("response_schedule"),
                rs.getObject("first_response_completed_at") == null
                        && (resumed || rs.getObject("first_response_stopped_at") == null),
                instant(rs, "first_response_warning_at"), instant(rs, "first_response_due_at"),
                rs.getObject("unclaimed_completed_at") == null,
                instant(rs, "unclaimed_warning_at"), instant(rs, "unclaimed_breach_at"),
                instant(rs, "in_progress_warning_at"), instant(rs, "in_progress_breach_at"),
                instant(rs, "earliest")), caseId).stream().findFirst().orElse(null);
        if (sla == null) return false;
        BusinessHoursScheduleView current = read(sla.schedule());
        if (current.sameRules(calendar)) return false;
        Change change = new Change(current, calendar, at);
        boolean first = sla.awaitingFirstResponse();
        jdbc.update("""
                UPDATE case_sla SET response_schedule = ?::jsonb, first_response_warning_at = ?,
                    first_response_due_at = ?, unclaimed_warning_at = ?, unclaimed_breach_at = ?,
                    in_progress_warning_at = ?, in_progress_breach_at = ?, updated_at = ?
                WHERE case_id = ?
                """, snapshot(current.followedBy(calendar, at), sla.earliest()),
                utc(first ? change.move(sla.firstWarning()) : sla.firstWarning()),
                utc(first ? change.move(sla.firstDue()) : sla.firstDue()),
                utc(sla.unclaimed() ? change.move(sla.unclaimedWarning()) : sla.unclaimedWarning()),
                utc(sla.unclaimed() ? change.move(sla.unclaimedBreach()) : sla.unclaimedBreach()),
                utc(change.move(sla.progressWarning())), utc(change.move(sla.progressBreach())), utc(at), caseId);
        List<Cycle> cycles = jdbc.query("""
                SELECT id, started_at, warning_at, due_at FROM case_next_response_cycles
                WHERE case_id = ? AND ended_at IS NULL
                """, (rs, row) -> new Cycle(rs.getObject("id", UUID.class), instant(rs, "started_at"),
                instant(rs, "warning_at"), instant(rs, "due_at")), caseId);
        for (Cycle cycle : cycles) {
            jdbc.update("""
                    UPDATE case_next_response_cycles SET warning_at = ?, due_at = ?
                    WHERE id = ? AND ended_at IS NULL
                    """, utc(later(cycle.started(), change.move(cycle.warning()))),
                    utc(later(cycle.started(), change.move(cycle.due()))), cycle.id());
        }
        return true;
    }

    /** Only an unexpired support response consumes the calendar; lateness and follow-ups use elapsed time. */
    private boolean retimeOperational(UUID caseId, BusinessHoursScheduleView calendar, Instant at) {
        List<Operational> active = jdbc.query("""
                SELECT id, schedule::text, started_at, warning_at, due_at FROM case_operational_deadlines
                WHERE case_id = ? AND ended_at IS NULL AND schedule IS NOT NULL AND due_at > ?
                """, (rs, row) -> new Operational(rs.getObject("id", UUID.class), rs.getString("schedule"),
                instant(rs, "started_at"), instant(rs, "warning_at"), instant(rs, "due_at")), caseId, utc(at));
        boolean changed = false;
        for (Operational deadline : active) {
            BusinessHoursScheduleView current = read(deadline.schedule());
            if (current.sameRules(calendar)) continue;
            Change change = new Change(current, calendar, at);
            Instant warning = deadline.warning() == null ? null
                    : later(deadline.started(), change.move(deadline.warning()));
            jdbc.update("""
                    UPDATE case_operational_deadlines SET schedule = ?::jsonb, warning_at = ?, due_at = ? WHERE id = ?
                    """, snapshot(current.followedBy(calendar, at), deadline.started()), utc(warning),
                    utc(later(deadline.started(), change.move(deadline.due()))), deadline.id());
            changed = true;
        }
        return changed;
    }

    private BusinessHoursScheduleView read(String snapshot) {
        return json.readValue(snapshot, BusinessHoursScheduleView.class);
    }

    private String snapshot(BusinessHoursScheduleView schedule, Instant earliest) {
        return json.writeValueAsString(schedule.forgetBefore(earliest));
    }

    private static Instant later(Instant first, Instant second) {
        return first.isAfter(second) ? first : second;
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }

    private static OffsetDateTime utc(Instant value) {
        return value == null ? null : value.atOffset(ZoneOffset.UTC);
    }

    /** Moves a future instant so the business time left before it stays the same. */
    private final class Change {
        private final BusinessHoursScheduleView from;
        private final BusinessHoursScheduleView to;
        private final Instant at;

        private Change(BusinessHoursScheduleView from, BusinessHoursScheduleView to, Instant at) {
            this.from = from;
            this.to = to;
            this.at = at;
        }

        Instant move(Instant value) {
            if (value == null || !value.isAfter(at)) return value;
            return businessTime.add(to, at, businessTime.measure(from, at, value));
        }
    }

    private record Responses(String schedule, boolean awaitingFirstResponse, Instant firstWarning, Instant firstDue,
            boolean unclaimed, Instant unclaimedWarning, Instant unclaimedBreach, Instant progressWarning,
            Instant progressBreach, Instant earliest) {}
    private record Cycle(UUID id, Instant started, Instant warning, Instant due) {}
    private record Operational(UUID id, String schedule, Instant started, Instant warning, Instant due) {}
}
