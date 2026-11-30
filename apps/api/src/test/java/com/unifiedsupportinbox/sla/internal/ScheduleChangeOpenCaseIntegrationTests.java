package com.unifiedsupportinbox.sla.internal;

import static org.assertj.core.api.Assertions.assertThat;

import com.unifiedsupportinbox.UsiApiApplication;
import com.unifiedsupportinbox.sla.BusinessHoursScheduleView;
import com.unifiedsupportinbox.sla.BusinessTimeCalculator;
import com.unifiedsupportinbox.sla.CaseResponseCycles;
import com.unifiedsupportinbox.sla.CaseSlaInitializer;
import com.unifiedsupportinbox.sla.CaseSlaReopenRecorder;
import com.unifiedsupportinbox.testing.PersistenceFixtures;
import com.unifiedsupportinbox.testing.TestInfrastructure;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.ObjectMapper;

/** The organization calendar is global: saving it re-times every open Case from that moment. */
@Tag("integration")
class ScheduleChangeOpenCaseIntegrationTests {

    private static final PostgreSQLContainer POSTGRES = TestInfrastructure.postgres();
    private static final BusinessTimeCalculator BUSINESS_TIME = new BusinessTimeCalculator();
    private static final Duration TARGET = Duration.ofMinutes(15);
    private static final Duration TOLERANCE = Duration.ofSeconds(2);

    private static ConfigurableApplicationContext context;
    private static JdbcTemplate jdbc;
    private static ObjectMapper json;
    private static Authentication admin;
    private static PersistenceFixtures fixtures;

    @BeforeAll
    static void start() {
        POSTGRES.start();
        context = new SpringApplicationBuilder(UsiApiApplication.class).profiles("test").run(
                "--server.port=0", "--spring.datasource.url=" + POSTGRES.getJdbcUrl(),
                "--spring.datasource.username=" + POSTGRES.getUsername(),
                "--spring.datasource.password=" + POSTGRES.getPassword(),
                "--spring.datasource.driver-class-name=" + POSTGRES.getDriverClassName(),
                "--spring.flyway.enabled=true", "--spring.jpa.hibernate.ddl-auto=validate",
                "--spring.session.jdbc.initialize-schema=never", "--usi.bootstrap-admin.enabled=false",
                // Reminders and escalations are driven explicitly by the assertions below.
                "--usi.sla.monitor-interval=1h", "--usi.cases.waiting-timeout.poll-interval=1h");
        jdbc = context.getBean(JdbcTemplate.class);
        json = context.getBean(ObjectMapper.class);
        fixtures = new PersistenceFixtures(jdbc);
        admin = new UsernamePasswordAuthenticationToken(fixtures.user().id().toString(), null,
                List.of(new SimpleGrantedAuthority("manage_schedule")));
    }

    @AfterAll
    static void stop() {
        if (context != null) context.close();
        POSTGRES.stop();
    }

    @BeforeEach
    void closeEveryEarlierCase() {
        jdbc.update("UPDATE cases SET status = 'RESOLVED', resolution_category = 'SOLVED', resolved_at = CURRENT_TIMESTAMP WHERE status <> 'RESOLVED'");
        save(allDay());
    }

    @Test
    void aClockPausedOutsideBusinessHoursStartsCountingUnderTheNewCalendar() {
        save(closedUntilLaterThisWeek());
        Instant received = now();
        UUID caseId = openCase(received);
        assertThat(countsNow(caseId)).isFalse();
        assertThat(remaining(caseId)).isEqualTo(TARGET);

        Instant before = now();
        save(allDay());
        Instant after = now();

        assertThat(countsNow(caseId)).isTrue();
        assertThat(operational(caseId, "due_at")).isBetween(before.plus(TARGET).minus(TOLERANCE), after.plus(TARGET).plus(TOLERANCE));
        assertThat(operational(caseId, "started_at")).isCloseTo(received, org.assertj.core.api.Assertions.within(1, ChronoUnit.MILLIS));
        assertThat(operational(caseId, "warning_at")).isBetween(before.plus(Duration.ofSeconds(675)).minus(TOLERANCE),
                after.plus(Duration.ofSeconds(675)).plus(TOLERANCE));
        // The whole business target is unchanged, so progress stays continuous.
        assertThat(BUSINESS_TIME.measure(operationalSchedule(caseId), operational(caseId, "started_at"), operational(caseId, "due_at")))
                .isBetween(TARGET.minus(TOLERANCE), TARGET.plus(TOLERANCE));
        for (String column : List.of("first_response_due_at", "unclaimed_warning_at", "unclaimed_breach_at")) {
            assertThat(sla(caseId, column)).as(column).isBefore(after.plus(Duration.ofHours(24)));
        }
        assertThat(sla(caseId, "first_response_due_at")).isBetween(before.plus(TARGET).minus(TOLERANCE), after.plus(TARGET).plus(TOLERANCE));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM outbox_events WHERE aggregate_id = ? AND type = 'case.sla_changed'",
                Integer.class, caseId)).isGreaterThanOrEqualTo(2);
    }

    @Test
    void aRunningClockKeepsItsConsumedTimeAndContinuesUnderEveryLaterCalendar() {
        UUID caseId = openCase(now().minus(Duration.ofMinutes(10)));
        Duration left = Duration.ofMinutes(5);
        assertThat(remaining(caseId)).isBetween(left.minus(TOLERANCE), left);

        save(closedUntilLaterThisWeek());
        assertThat(countsNow(caseId)).isFalse();
        assertThat(remaining(caseId)).isBetween(left.minus(TOLERANCE), left);

        save(allDay());
        assertThat(countsNow(caseId)).isTrue();
        assertThat(remaining(caseId)).isBetween(left.minus(TOLERANCE.multipliedBy(2)), left);
        assertThat(BUSINESS_TIME.measure(operationalSchedule(caseId), operational(caseId, "started_at"), operational(caseId, "due_at")))
                .isBetween(TARGET.minus(TOLERANCE), TARGET.plus(TOLERANCE));
    }

    @Test
    void aDateExceptionChangeAlsoAppliesToOpenCases() {
        UUID caseId = openCase(now());
        LocalDate today = LocalDate.now(ZoneOffset.UTC);
        List<BusinessHoursService.ExceptionInput> closed = IntStream.range(0, 2)
                .mapToObj(offset -> new BusinessHoursService.ExceptionInput(today.plusDays(offset).toString(), "CLOSED", null, null, null))
                .toList();
        context.getBean(BusinessHoursService.class).replaceExceptions(admin, closed);

        assertThat(countsNow(caseId)).isFalse();
        assertThat(operational(caseId, "due_at")).isAfter(today.plusDays(2).atStartOfDay().toInstant(ZoneOffset.UTC));

        context.getBean(BusinessHoursService.class).replaceExceptions(admin, List.of());
        assertThat(countsNow(caseId)).isTrue();
        assertThat(remaining(caseId)).isBetween(TARGET.minus(TOLERANCE.multipliedBy(2)), TARGET);
    }

    @Test
    void historyIsNeverRewrittenAndAnUnchangedCalendarChangesNothing() {
        UUID overdue = openCase(now().minus(Duration.ofHours(1)));
        UUID resolved = openCase(now());
        jdbc.update("UPDATE cases SET status = 'RESOLVED', resolution_category = 'SOLVED', resolved_at = CURRENT_TIMESTAMP WHERE id = ?", resolved);
        UUID open = openCase(now());
        Instant overdueDue = operational(overdue, "due_at");
        Instant overdueFirstDue = sla(overdue, "first_response_due_at");
        Instant resolvedDue = operational(resolved, "due_at");
        Instant openDue = operational(open, "due_at");
        long events = count("SELECT count(*) FROM outbox_events WHERE type = 'case.sla_changed'");

        save(allDay());
        assertThat(operational(open, "due_at")).isEqualTo(openDue);
        assertThat(count("SELECT count(*) FROM outbox_events WHERE type = 'case.sla_changed'")).isEqualTo(events);

        save(closedUntilLaterThisWeek());
        assertThat(operational(overdue, "due_at")).isEqualTo(overdueDue);
        assertThat(sla(overdue, "first_response_due_at")).isEqualTo(overdueFirstDue);
        assertThat(operational(resolved, "due_at")).isEqualTo(resolvedDue);
        assertThat(operational(open, "due_at")).isAfter(openDue);
    }

    @Test
    void startupMovesCasesLeftOnAnEarlierCalendar() {
        save(closedUntilLaterThisWeek());
        UUID caseId = openCase(now());
        // The stored schedule changes without passing through the service, as it did before this behaviour existed.
        UUID schedule = jdbc.queryForObject("SELECT id FROM business_hours WHERE active", UUID.class);
        jdbc.update("DELETE FROM business_hour_intervals WHERE business_hours_id = ?", schedule);
        for (int day = 1; day <= 7; day++) {
            jdbc.update("""
                    INSERT INTO business_hour_intervals (business_hours_id, day_of_week, start_time, end_time)
                    VALUES (?, ?, TIME '00:00', TIME '24:00')
                    """, schedule, day);
        }
        assertThat(countsNow(caseId)).isFalse();

        assertThat(context.getBean(OpenCaseCalendarService.class).reconcile()).isEqualTo(1);

        assertThat(countsNow(caseId)).isTrue();
        assertThat(remaining(caseId)).isBetween(TARGET.minus(TOLERANCE), TARGET);
        assertThat(context.getBean(OpenCaseCalendarService.class).reconcile()).isZero();
    }

    @Test
    void aReopenedCaseContinuesUnderTheCalendarSavedWhileItWasClosed() {
        save(closedUntilLaterThisWeek());
        UUID caseId = openCase(now());
        jdbc.update("UPDATE cases SET status = 'RESOLVED', resolution_category = 'SOLVED', resolved_at = CURRENT_TIMESTAMP WHERE id = ?", caseId);
        jdbc.update("UPDATE case_sla SET first_response_stopped_at = CURRENT_TIMESTAMP WHERE case_id = ?", caseId);
        save(allDay());
        assertThat(sla(caseId, "first_response_due_at")).isAfter(now().plus(Duration.ofDays(1)));

        Instant before = now();
        context.getBean(CaseSlaReopenRecorder.class).restartUnclaimed(caseId, before);

        assertThat(sla(caseId, "first_response_due_at"))
                .isBetween(before.plus(TARGET).minus(TOLERANCE), before.plus(TARGET).plus(TOLERANCE));
    }

    private static void save(List<BusinessHoursService.IntervalInput> intervals) {
        context.getBean(BusinessHoursService.class).replaceActive(admin, "UTC", intervals);
    }

    private static List<BusinessHoursService.IntervalInput> allDay() {
        return IntStream.rangeClosed(1, 7)
                .mapToObj(day -> new BusinessHoursService.IntervalInput(day, "00:00", "24:00")).toList();
    }

    /** One short window three days from now, so the calendar is certainly closed today. */
    private static List<BusinessHoursService.IntervalInput> closedUntilLaterThisWeek() {
        int day = LocalDate.now(ZoneOffset.UTC).plusDays(3).getDayOfWeek().getValue();
        return List.of(new BusinessHoursService.IntervalInput(day, "09:00", "17:00"));
    }

    private static UUID openCase(Instant received) {
        UUID id = jdbc.queryForObject("""
                INSERT INTO cases (customer_id, integration_id, channel_id, provider, external_conversation_id)
                VALUES (?, ?, ?, 'SLACK', ?) RETURNING id
                """, UUID.class, fixtures.customer().id(), fixtures.integration().id(), fixtures.channel().id(),
                "schedule-" + UUID.randomUUID());
        context.getBean(CaseSlaInitializer.class).initialize(id, received);
        context.getBean(CaseResponseCycles.class).customerMessage(id, UUID.randomUUID(), received);
        return id;
    }

    private static Instant now() {
        return jdbc.queryForObject("SELECT clock_timestamp()", OffsetDateTime.class).toInstant();
    }

    private static Instant operational(UUID caseId, String column) {
        return jdbc.queryForObject("SELECT " + column + " FROM case_operational_deadlines WHERE case_id = ? AND ended_at IS NULL",
                OffsetDateTime.class, caseId).toInstant();
    }

    private static Instant sla(UUID caseId, String column) {
        return jdbc.queryForObject("SELECT " + column + " FROM case_sla WHERE case_id = ?", OffsetDateTime.class, caseId)
                .toInstant();
    }

    private static BusinessHoursScheduleView operationalSchedule(UUID caseId) {
        return json.readValue(jdbc.queryForObject(
                "SELECT schedule::text FROM case_operational_deadlines WHERE case_id = ? AND ended_at IS NULL",
                String.class, caseId), BusinessHoursScheduleView.class);
    }

    private static Duration remaining(UUID caseId) {
        return BUSINESS_TIME.measure(operationalSchedule(caseId), now(), operational(caseId, "due_at"));
    }

    private static boolean countsNow(UUID caseId) {
        Instant now = now();
        return !BUSINESS_TIME.measure(operationalSchedule(caseId), now, now.plusSeconds(30)).isZero();
    }

    private static long count(String sql) {
        return jdbc.queryForObject(sql, Long.class);
    }
}
