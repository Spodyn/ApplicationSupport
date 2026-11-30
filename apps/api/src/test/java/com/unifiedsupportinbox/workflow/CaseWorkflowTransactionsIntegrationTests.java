package com.unifiedsupportinbox.workflow;

import static org.assertj.core.api.Assertions.*;

import com.unifiedsupportinbox.ApiProblemCode;
import com.unifiedsupportinbox.ApiProblemException;
import com.unifiedsupportinbox.UsiApiApplication;
import com.unifiedsupportinbox.cases.CaseStatus;
import com.unifiedsupportinbox.identity.UserRole;
import com.unifiedsupportinbox.sla.CaseOperationalDeadlines;
import com.unifiedsupportinbox.sla.CaseResponseCycles;
import com.unifiedsupportinbox.sla.CaseSlaInitializer;
import com.unifiedsupportinbox.sla.CaseSlaWaitingRecorder;
import com.unifiedsupportinbox.testing.TestInfrastructure;
import com.unifiedsupportinbox.workflow.CaseTransitionPolicy.*;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionTemplate;
import org.slf4j.MDC;
import org.testcontainers.postgresql.PostgreSQLContainer;

@Tag("integration")
class CaseWorkflowTransactionsIntegrationTests {
    private static final PostgreSQLContainer POSTGRES = TestInfrastructure.postgres();
    private static ConfigurableApplicationContext context;
    private static JdbcTemplate jdbc;
    private static CaseWorkflowTransactions workflow;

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
                "--usi.cases.waiting-timeout.scheduler-enabled=false");
        jdbc = context.getBean(JdbcTemplate.class);
        workflow = context.getBean(CaseWorkflowTransactions.class);
    }

    @AfterAll
    static void stop() {
        if (context != null) context.close();
        POSTGRES.stop();
    }

    @Test
    void applicationHintsCommitWithChangesAndDisappearOnRollback() {
        var transaction = new org.springframework.transaction.support.TransactionTemplate(
                context.getBean(org.springframework.transaction.PlatformTransactionManager.class));
        String name = "Realtime " + UUID.randomUUID();
        Integer before = jdbc.queryForObject("SELECT count(*) FROM outbox_events WHERE type = 'application.settings_changed'", Integer.class);
        transaction.executeWithoutResult(tx -> {
            jdbc.update("INSERT INTO customers(name) VALUES (?)", name);
            tx.setRollbackOnly();
        });
        assertThat(jdbc.queryForObject("SELECT count(*) FROM outbox_events WHERE type = 'application.settings_changed'", Integer.class))
                .isEqualTo(before);
        jdbc.update("INSERT INTO customers(name) VALUES (?)", name);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM outbox_events WHERE type = 'application.settings_changed'", Integer.class))
                .isEqualTo(before + 1);
        assertThat(jdbc.queryForList("SELECT payload_json::text FROM outbox_events WHERE type = 'application.settings_changed'", String.class))
                .allMatch("{}"::equals);
    }

    @Test
    void persistsPolicyDecisionAndReturnsAuthoritativeAvailability() {
        UUID id = newCase();
        Actor actor = newActor();
        var claimed = execute(id, 0, actor, Action.CLAIM);
        assertThat(claimed.state().status()).isEqualTo(CaseStatus.VERIFICATION);
        assertThat(claimed.state().ownerId()).isEqualTo(actor.id());
        assertThat(claimed.version()).isEqualTo(1);
        assertThat(claimed.availableActions()).contains(Action.REPLY, Action.RESOLVE).doesNotContain(Action.CLAIM);
        assertThat(jdbc.queryForObject("SELECT claimed_at IS NOT NULL FROM cases WHERE id = ?", Boolean.class, id)).isTrue();
        assertThat(jdbc.queryForObject("""
                SELECT correlation_id FROM audit_events
                WHERE action = 'CASE_CLAIM' AND entity_id = ?
                """, String.class, id)).isEqualTo("workflow-audit-test");
        assertThat(jdbc.queryForObject("""
                SELECT actor_user_id FROM audit_events
                WHERE action = 'CASE_CLAIM' AND entity_id = ?
                """, UUID.class, id)).isEqualTo(actor.id());
        var resolved = execute(id, 1, actor, Action.RESOLVE);
        assertThat(resolved.state().status()).isEqualTo(CaseStatus.RESOLVED);
        assertThat(resolved.state().ownerId()).isEqualTo(actor.id());
        assertThat(resolved.version()).isEqualTo(2);
        assertThat(resolved.availableActions()).containsExactly(Action.MARK_READ);
        assertThat(jdbc.queryForObject("SELECT resolved_at IS NOT NULL FROM cases WHERE id = ?", Boolean.class, id)).isTrue();
        assertThatThrownBy(() -> execute(id, 2, actor, Action.CLAIM)).isInstanceOf(ApiProblemException.class);
    }

    @Test
    void ignoreResultImmediatelyReflectsLifetimeClaimRestriction() {
        var result = execute(newCase(), 0, newActor(), Action.IGNORE);
        assertThat(result.state().status()).isEqualTo(CaseStatus.PARTIALLY_IGNORED);
        assertThat(result.availableActions()).doesNotContain(Action.CLAIM, Action.REPLY);
    }

    @Test
    void repeatedIgnoreWithANewKeyIsSuccessfulAndDoesNotChangeVoteAuditVersionOrRealtime() {
        UUID id = newCase();
        UUID user = newActor().id();
        var ignores = context.getBean(CaseIgnoreService.class);
        var first = ignores.ignore(id, user, "reason", "first", "test");
        var repeated = ignores.ignore(id, user, "reason", "second", "test");
        assertThat(repeated.status()).isEqualTo(200);
        assertThat(repeated.body()).isEqualTo(first.body());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM case_ignore_votes WHERE case_id = ?", Integer.class, id)).isOne();
        assertThat(jdbc.queryForObject("SELECT version FROM cases WHERE id = ?", Long.class, id)).isOne();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_events WHERE entity_id = ? AND action = 'CASE_IGNORE'", Integer.class, id)).isOne();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM outbox_events WHERE aggregate_id = ? AND type = 'case.updated'", Integer.class, id)).isOne();
        assertThat(context.getBean(CaseDetailService.class).detail(id, user).availableActions()).doesNotContain("IGNORE", "CLAIM", "REPLY");
        assertThat(context.getBean(CaseDetailService.class).detail(id, user).currentUserHasActiveIgnoreVote()).isTrue();
        assertThat(context.getBean(CaseDetailService.class).detail(id, newActor().id()).availableActions()).contains("IGNORE", "CLAIM");
        assertThatThrownBy(() -> ignores.ignore(id, user, "different request", "first", "test"))
                .isInstanceOf(ApiProblemException.class);
    }

    @Test
    void repeatVoteAfterThresholdReturnsCurrentTerminalStateWithoutReopeningOrAddingEffects() {
        UUID id = newCase();
        UUID first = newActor().id();
        UUID second = newActor().id();
        var ignores = context.getBean(CaseIgnoreService.class);
        ignores.ignore(id, first, null, "first", "test");
        var terminal = ignores.ignore(id, second, null, "second", "test");
        assertThat(ignores.ignore(id, first, null, "repeat-first", "test").body()).isEqualTo(terminal.body());
        assertThat(ignores.ignore(id, second, null, "repeat-second", "test").body()).isEqualTo(terminal.body());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM case_ignore_votes WHERE case_id = ?", Integer.class, id)).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT version FROM cases WHERE id = ?", Long.class, id)).isEqualTo(2);
        assertThatThrownBy(() -> ignores.ignore(id, newActor().id(), null, "third", "test"))
                .isInstanceOf(ApiProblemException.class);
        jdbc.update("UPDATE users SET active = FALSE WHERE id = ?", first);
        assertThatThrownBy(() -> ignores.ignore(id, first, null, "inactive", "test"))
                .isInstanceOf(ApiProblemException.class);
    }

    @Test
    void concurrentSameUserIgnoreCommandsAreOneVoteAndConcurrentDifferentUsersReachThreshold() throws Exception {
        UUID id = newCase();
        UUID first = newActor().id();
        UUID second = newActor().id();
        var ignores = context.getBean(CaseIgnoreService.class);
        var ready = new CountDownLatch(2);
        var start = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var one = pool.submit(() -> { ready.countDown(); start.await(); return ignores.ignore(id, first, null, "concurrent-1", "test"); });
            var two = pool.submit(() -> { ready.countDown(); start.await(); return ignores.ignore(id, first, null, "concurrent-2", "test"); });
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            assertThat(one.get(10, TimeUnit.SECONDS).body()).isEqualTo(two.get(10, TimeUnit.SECONDS).body());
        }
        assertThat(ignores.ignore(id, second, null, "different-user", "test").body().path("status").asText()).isEqualTo("IGNORED");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM case_ignore_votes WHERE case_id = ?", Integer.class, id)).isEqualTo(2);
    }

    @Test
    void resettingActiveVoteAllowsAnotherVoteWhileLifetimeRestrictionRemains() {
        UUID id = newCase();
        UUID user = newActor().id();
        var ignores = context.getBean(CaseIgnoreService.class);
        ignores.ignore(id, user, null, "before-reset", "test");
        jdbc.update("UPDATE case_ignore_votes SET active = FALSE, deactivated_at = now() WHERE case_id = ?", id);
        jdbc.update("UPDATE cases SET status = 'NEW', version = version + 1 WHERE id = ?", id);
        assertThat(context.getBean(CaseDetailService.class).detail(id, user).availableActions()).contains("IGNORE").doesNotContain("CLAIM", "REPLY");
        assertThat(context.getBean(CaseDetailService.class).detail(id, user).currentUserHasActiveIgnoreVote()).isFalse();
        assertThat(ignores.ignore(id, user, null, "after-reset", "test").body().path("ignoreScore").asInt()).isOne();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM case_ignore_votes WHERE case_id = ?", Integer.class, id)).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM case_ignore_votes WHERE case_id = ? AND active", Integer.class, id)).isOne();
    }

    @Test
    void simultaneousDifferentVotersReachThresholdOnceAndSnapshotWeightsSurviveRepeat() throws Exception {
        UUID id = newCase();
        UUID first = newActor().id();
        UUID second = newActor().id();
        var ignores = context.getBean(CaseIgnoreService.class);
        var ready = new CountDownLatch(2);
        var start = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var one = pool.submit(() -> { ready.countDown(); start.await(); return ignores.ignore(id, first, null, "first", "test"); });
            var two = pool.submit(() -> { ready.countDown(); start.await(); return ignores.ignore(id, second, null, "second", "test"); });
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            assertThat(one.get(10, TimeUnit.SECONDS).status()).isEqualTo(200);
            assertThat(two.get(10, TimeUnit.SECONDS).status()).isEqualTo(200);
        }
        assertThat(jdbc.queryForObject("SELECT status FROM cases WHERE id = ?", String.class, id)).isEqualTo("IGNORED");
        assertThat(jdbc.queryForObject("SELECT version FROM cases WHERE id = ?", Long.class, id)).isEqualTo(2);
        UUID weighted = newCase();
        jdbc.update("INSERT INTO user_ignore_vote_weights (user_id, weight, configured_by) VALUES (?, 2, ?)", first, second);
        var terminal = ignores.ignore(weighted, first, null, "weighted", "test");
        jdbc.update("UPDATE user_ignore_vote_weights SET weight = 1 WHERE user_id = ?", first);
        assertThat(ignores.ignore(weighted, first, null, "repeat-weighted", "test").body()).isEqualTo(terminal.body());
        assertThat(jdbc.queryForObject("SELECT weight FROM case_ignore_votes WHERE case_id = ?", Integer.class, weighted)).isEqualTo(2);
    }

    @Test
    void waitingExpiryRemindsTheOwnerWithoutChangingWorkflowOrSendingACustomerMessage() {
        UUID id = newCase();
        UUID owner = newActor().id();
        UUID other = newActor().id();
        Instant now = Instant.parse("2026-11-26T12:00:00Z");
        context.getBean(CaseSlaInitializer.class).initialize(id, now.minusSeconds(180));
        context.getBean(CaseSlaWaitingRecorder.class).pauseForWaiting(id, now.minusSeconds(120));
        jdbc.update("""
                UPDATE cases SET status = 'WAITING_FOR_CUSTOMER', owner_user_id = ?, claimed_at = now(),
                    waiting_until = '2026-11-26T11:59:00Z'
                WHERE id = ?
                """, owner, id);
        jdbc.update("""
                INSERT INTO case_operational_deadlines (case_id, kind, started_at, due_at)
                VALUES (?, 'FOLLOW_UP', '2026-11-26T11:58:00Z', '2026-11-26T11:59:00Z')
                """, id);

        Object worker = context.getBean("operationalDeadlineService");
        assertThat((Integer) org.springframework.test.util.ReflectionTestUtils.invokeMethod(worker, "remindDue", now)).isOne();
        assertThat((Integer) org.springframework.test.util.ReflectionTestUtils.invokeMethod(worker, "remindDue", now)).isZero();
        assertThat(jdbc.queryForObject("""
                SELECT c.workflow_status = 'WAITING_ON_CUSTOMER' AND c.owner_user_id = ?
                       AND c.waiting_until IS NOT NULL AND s.paused_at IS NOT NULL
                FROM cases c JOIN case_sla s ON s.case_id = c.id WHERE c.id = ?
                """, Boolean.class, owner, id)).isTrue();
        assertThat(jdbc.queryForList("""
                SELECT r.user_id FROM case_deadline_reminder_recipients r
                JOIN case_operational_deadlines d ON d.id = r.deadline_id WHERE d.case_id = ?
                """, UUID.class, id)).containsExactly(owner).doesNotContain(other);
        assertThat(jdbc.queryForObject("SELECT breached_at FROM case_operational_deadlines WHERE case_id = ?",
                java.time.OffsetDateTime.class, id)).isNull();
        assertThat(jdbc.queryForList("SELECT type FROM outbox_events WHERE aggregate_id = ?", String.class, id))
                .containsExactly("case.sla_changed");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM messages WHERE case_id = ?", Integer.class, id)).isZero();
    }

    @Test
    void consecutiveCustomerMessagesResetResponseDeadlinesAndExpiredSupportDeadlinesAreRecordedOnce() {
        UUID id = newCase();
        Actor owner = newActor();
        execute(id, 0, owner, Action.CLAIM);
        Instant start = Instant.parse("2099-01-05T09:00:00Z"); // Monday, seeded UTC schedule
        context.getBean(CaseSlaInitializer.class).initialize(id, start);
        var cycles = context.getBean(CaseResponseCycles.class);
        var reminders = context.getBean("operationalDeadlineService");

        cycles.customerMessage(id, UUID.randomUUID(), start);
        assertActiveDeadline(id, "FRT", start, start.plusSeconds(675), start.plusSeconds(900));
        Instant second = start.plusSeconds(240);
        UUID secondMessage = UUID.randomUUID();
        cycles.customerMessage(id, secondMessage, second);
        cycles.customerMessage(id, secondMessage, second.plusSeconds(60));
        Instant firstDue = second.plusSeconds(900);
        assertActiveDeadline(id, "FRT", second, second.plusSeconds(675), firstDue);
        ReflectionTestUtils.invokeMethod(reminders, "remindDue", firstDue.minusSeconds(1));
        assertThat(supportReminderCount(id)).isZero();
        ReflectionTestUtils.invokeMethod(reminders, "remindDue", firstDue);
        ReflectionTestUtils.invokeMethod(reminders, "remindDue", firstDue.plusSeconds(1));
        assertThat(supportReminderCount(id)).isOne();

        Instant replied = firstDue.plusSeconds(2);
        UUID reply = UUID.randomUUID();
        new TransactionTemplate(context.getBean(org.springframework.transaction.PlatformTransactionManager.class))
                .executeWithoutResult(tx -> {
                    context.getBean(CaseOperationalDeadlines.class).followUp(id, reply, replied, replied.plusSeconds(86400));
                    cycles.humanResponse(id, reply, replied);
                });
        Instant next = start.plusSeconds(3600);
        cycles.customerMessage(id, UUID.randomUUID(), next);
        assertActiveDeadline(id, "NRT", next, next.plusSeconds(1350), next.plusSeconds(1800));
        Instant restart = next.plusSeconds(360);
        cycles.customerMessage(id, UUID.randomUUID(), restart);
        Instant nextDue = restart.plusSeconds(1800);
        assertActiveDeadline(id, "NRT", restart, restart.plusSeconds(1350), nextDue);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM case_next_response_cycles WHERE case_id = ?", Integer.class, id)).isOne();
        ReflectionTestUtils.invokeMethod(reminders, "remindDue", nextDue);
        ReflectionTestUtils.invokeMethod(reminders, "remindDue", nextDue.plusSeconds(1));
        assertThat(supportReminderCount(id)).isEqualTo(2);
        assertThat(jdbc.queryForList("""
                SELECT breached_at FROM case_operational_deadlines
                WHERE case_id = ? AND breached_at IS NOT NULL ORDER BY breached_at
                """, OffsetDateTime.class, id).stream().map(OffsetDateTime::toInstant))
                .containsExactly(firstDue, nextDue);
    }

    private static void assertActiveDeadline(UUID caseId, String kind, Instant start, Instant warning, Instant due) {
        var deadline = jdbc.queryForMap("""
                SELECT kind, extract(epoch FROM started_at)::bigint AS start,
                    extract(epoch FROM warning_at)::bigint AS warning, extract(epoch FROM due_at)::bigint AS due
                FROM case_operational_deadlines WHERE case_id = ? AND ended_at IS NULL
                """, caseId);
        assertThat(deadline).containsEntry("kind", kind).containsEntry("start", start.getEpochSecond())
                .containsEntry("warning", warning.getEpochSecond()).containsEntry("due", due.getEpochSecond());
    }

    private static int supportReminderCount(UUID caseId) {
        return jdbc.queryForObject("""
                SELECT count(*) FROM case_deadline_reminder_recipients r
                JOIN case_operational_deadlines d ON d.id = r.deadline_id
                WHERE d.case_id = ? AND d.kind IN ('FRT', 'NRT')
                """, Integer.class, caseId);
    }

    @Test
    void legacyUnassignedWaitingRequiresAnExplicitEligibleClaimAndResumesSla() {
        UUID caseId = newCase();
        UUID voter = newActor().id();
        UUID owner = newActor().id();
        Instant pausedAt = Instant.now().minusSeconds(120);
        context.getBean(CaseSlaInitializer.class).initialize(caseId, pausedAt.minusSeconds(60));
        context.getBean(CaseIgnoreService.class).ignore(caseId, voter, null, "vote-before-legacy-wait", "test");
        jdbc.update("UPDATE case_ignore_votes SET active = FALSE, deactivated_at = now() WHERE case_id = ?", caseId);
        jdbc.update("UPDATE cases SET status = 'WAITING_FOR_CUSTOMER', waiting_until = now() + interval '2 hours' WHERE id = ?", caseId);
        context.getBean(CaseSlaWaitingRecorder.class).pauseForWaiting(caseId, pausedAt);

        var details = context.getBean(CaseDetailService.class);
        var claims = context.getBean(CaseClaimService.class);
        assertThat(details.detail(caseId, owner).availableActions()).contains("CLAIM").doesNotContain("REPLY", "RESOLVE", "IGNORE");
        assertThat(details.detail(caseId, voter).availableActions()).doesNotContain("CLAIM");
        assertThatThrownBy(() -> claims.claim(caseId, voter, "legacy-voter", "test")).isInstanceOf(ApiProblemException.class);
        assertThat(jdbc.queryForObject("SELECT owner_user_id FROM cases WHERE id = ?", UUID.class, caseId)).isNull();
        assertThat(claims.claim(caseId, owner, "legacy-claim", "test").status()).isEqualTo(200);
        assertThat(details.detail(caseId, owner).availableActions()).contains("REPLY", "RESOLVE").doesNotContain("CLAIM");
        assertThat(jdbc.queryForObject("""
                SELECT c.workflow_status = 'OPEN' AND c.owner_user_id = ? AND c.waiting_until IS NULL
                    AND s.paused_at IS NULL
                FROM cases c JOIN case_sla s ON s.case_id = c.id WHERE c.id = ?
                """, Boolean.class, owner, caseId)).isTrue();
    }

    @Test
    void effectFailureRollsBackWorkflowAndOtherWrites() {
        UUID id = newCase();
        Actor actor = newActor();
        assertThatThrownBy(() -> workflow.execute(id, 0,
                state -> new CaseWorkflowTransactions.Command(actor, Action.CLAIM, Input.empty()),
                decision -> {
                    jdbc.update("UPDATE users SET display_name = 'rolled-back' WHERE id = ?", actor.id());
                    throw new IllegalStateException("Simulated outbox/audit failure");
                })).isInstanceOf(IllegalStateException.class);
        assertThat(jdbc.queryForObject("SELECT status FROM cases WHERE id = ?", String.class, id)).isEqualTo("NEW");
        assertThat(jdbc.queryForObject("SELECT version FROM cases WHERE id = ?", Long.class, id)).isZero();
        assertThat(jdbc.queryForObject("SELECT display_name FROM users WHERE id = ?", String.class, actor.id())).isEqualTo("Agent");
    }

    @Test
    void staleVersionAndMissingCaseDoNotInvokeCommandOrEffects() {
        UUID id = newCase();
        execute(id, 0, newActor(), Action.CLAIM);
        for (UUID candidate : new UUID[] {id, UUID.randomUUID()}) {
            assertThatThrownBy(() -> workflow.execute(candidate, 0,
                    state -> { throw new AssertionError("Must not load stale command"); },
                    decision -> { throw new AssertionError("Must not write effects"); }))
                    .isInstanceOfSatisfying(ApiProblemException.class, ex -> assertThat(ex.code())
                            .isEqualTo(candidate.equals(id) ? ApiProblemCode.CONFLICT : ApiProblemCode.RESOURCE_NOT_FOUND));
        }
    }

    @Test
    void concurrentClaimsHaveExactlyOneWinner() throws Exception {
        UUID id = newCase();
        Actor first = newActor();
        Actor second = newActor();
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch go = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var a = executor.submit(() -> raceClaim(id, first, ready, go));
            var b = executor.submit(() -> raceClaim(id, second, ready, go));
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            go.countDown();
            assertThat((a.get(20, TimeUnit.SECONDS) ? 1 : 0) + (b.get(20, TimeUnit.SECONDS) ? 1 : 0)).isEqualTo(1);
        } finally { go.countDown(); }
        assertThat(jdbc.queryForObject("SELECT version FROM cases WHERE id = ?", Long.class, id)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT owner_user_id FROM cases WHERE id = ?", UUID.class, id)).isIn(first.id(), second.id());
    }

    private static boolean raceClaim(UUID id, Actor actor, CountDownLatch ready, CountDownLatch go) throws Exception {
        ready.countDown();
        if (!go.await(10, TimeUnit.SECONDS)) throw new IllegalStateException("Barrier timed out");
        try { execute(id, 0, actor, Action.CLAIM); return true; }
        catch (ApiProblemException ex) {
            assertThat(ex.code()).isEqualTo(ApiProblemCode.CONFLICT);
            return false;
        }
    }

    private static CaseWorkflowTransactions.Result execute(UUID id, long version, Actor actor, Action action) {
        try (MDC.MDCCloseable ignored = MDC.putCloseable("correlationId", "workflow-audit-test")) {
            return workflow.execute(id, version,
                    state -> new CaseWorkflowTransactions.Command(actor, action, Input.empty()),
                    decision -> {}); // This suite isolates persistence; dedicated commands own business effects.
        }
    }

    private static Actor newActor() {
        UUID id = jdbc.queryForObject("""
                INSERT INTO users (email, display_name, role, active)
                VALUES (?, 'Agent', 'USER', TRUE) RETURNING id
                """, UUID.class, UUID.randomUUID() + "@example.test");
        return new Actor(id, true, UserRole.USER, Set.of(), false);
    }

    private static UUID newCase() {
        String suffix = UUID.randomUUID().toString();
        UUID customer = jdbc.queryForObject("INSERT INTO customers (name, external_ref) VALUES (?, ?) RETURNING id",
                UUID.class, "Customer " + suffix, suffix);
        UUID integration = jdbc.queryForObject("""
                INSERT INTO integrations (provider, display_name, status, health, workspace_external_id)
                VALUES ('SLACK', 'Slack', 'ENABLED', 'HEALTHY', ?) RETURNING id
                """, UUID.class, suffix);
        UUID channel = jdbc.queryForObject("""
                INSERT INTO channels (integration_id, external_channel_id, name, customer_id, ignored, grouping_strategy, active)
                VALUES (?, ?, 'support', ?, FALSE, 'SLACK_ROOT_THREAD', TRUE) RETURNING id
                """, UUID.class, integration, suffix, customer);
        return jdbc.queryForObject("""
                INSERT INTO cases (customer_id, integration_id, channel_id, provider, external_conversation_id)
                VALUES (?, ?, ?, 'SLACK', ?) RETURNING id
                """, UUID.class, customer, integration, channel, suffix);
    }
}
