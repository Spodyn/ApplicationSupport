package com.unifiedsupportinbox.audit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.UUID;

import javax.sql.DataSource;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SimpleDriverDataSource;
import org.testcontainers.postgresql.PostgreSQLContainer;

import com.unifiedsupportinbox.testing.TestInfrastructure;

@Tag("integration")
class AuditEventSchemaIntegrationTests {

    private static final PostgreSQLContainer POSTGRES = TestInfrastructure.postgres();
    private static JdbcTemplate jdbc;

    @BeforeAll
    static void startDatabase() throws Exception {
        POSTGRES.start();
        TestInfrastructure.resetPostgres(POSTGRES);
        DataSource dataSource = new SimpleDriverDataSource(
                (java.sql.Driver) Class.forName(POSTGRES.getDriverClassName()).getDeclaredConstructor().newInstance(),
                POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        jdbc = new JdbcTemplate(dataSource);
    }

    @AfterAll
    static void stopDatabase() {
        POSTGRES.stop();
    }

    @Test
    void auditEventsAreAppendOnly() {
        UUID id = insertAuditEvent();

        assertThatThrownBy(() -> jdbc.update("UPDATE audit_events SET action = 'CHANGED' WHERE id = ?", id))
                .isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> jdbc.update("DELETE FROM audit_events WHERE id = ?", id))
                .isInstanceOf(DataAccessException.class);
    }

    @Test
    void activityQueryBindsParametersForInitialAndCursorPages() {
        CaseActivityRepository repository = new CaseActivityRepository(jdbc);
        UUID absentCase = UUID.randomUUID();
        assertThat(repository.find(absentCase, UUID.randomUUID(), null, null, 50)).isEmpty();
        assertThat(repository.find(absentCase, UUID.randomUUID(), java.time.Instant.now(), UUID.randomUUID(), 50)).isEmpty();
    }

    @Test
    void linkedPostResolutionCaseShowsTheContinuationInBothActivityHistories() {
        String key = "continuation-" + UUID.randomUUID();
        UUID customer = jdbc.queryForObject("INSERT INTO customers (name, external_ref) VALUES (?, ?) RETURNING id",
                UUID.class, "Customer " + key, key);
        UUID integration = jdbc.queryForObject("""
                INSERT INTO integrations (provider, display_name, status, health, workspace_external_id)
                VALUES ('SLACK', 'Slack', 'ENABLED', 'HEALTHY', ?) RETURNING id
                """, UUID.class, key);
        UUID channel = jdbc.queryForObject("""
                INSERT INTO channels (integration_id, external_channel_id, name, customer_id, ignored, grouping_strategy, active)
                VALUES (?, ?, 'support', ?, FALSE, 'SLACK_ROOT_THREAD', TRUE) RETURNING id
                """, UUID.class, integration, key, customer);
        UUID resolved = jdbc.queryForObject("""
                INSERT INTO cases (customer_id, integration_id, channel_id, provider, external_conversation_id,
                    external_thread_key, status, resolved_at)
                VALUES (?, ?, ?, 'SLACK', ?, 'thread', 'RESOLVED', now()) RETURNING id
                """, UUID.class, customer, integration, channel, key);
        UUID successor = jdbc.queryForObject("""
                INSERT INTO cases (customer_id, integration_id, channel_id, provider, external_conversation_id,
                    external_thread_key, status, related_case_id)
                VALUES (?, ?, ?, 'SLACK', ?, 'thread', 'NEW', ?) RETURNING id
                """, UUID.class, customer, integration, channel, key, resolved);
        CaseActivityRepository repository = new CaseActivityRepository(jdbc);

        var onSuccessor = repository.find(successor, UUID.randomUUID(), null, null, 50);
        var onResolved = repository.find(resolved, UUID.randomUUID(), null, null, 50);

        assertThat(onSuccessor).extracting(CaseActivityService.RawActivity::action).containsExactly("CASE_CONTINUED_FROM");
        assertThat(onSuccessor.getFirst().relatedCaseId()).isEqualTo(resolved);
        assertThat(onResolved).extracting(CaseActivityService.RawActivity::action).containsExactly("CASE_CONTINUED_IN");
        assertThat(onResolved.getFirst().relatedCaseId()).isEqualTo(successor);
        assertThat(onResolved.getFirst().actorType()).isEqualTo(AuditActorType.PROVIDER);
    }

    @Test
    void providesCaseEntityAndTimeIndexes() {
        List<String> indexes = jdbc.queryForList(
                "SELECT indexname FROM pg_indexes WHERE schemaname = 'public' AND tablename = 'audit_events'",
                String.class);

        assertThat(indexes).contains(
                "idx_audit_events_case_occurred",
                "idx_audit_events_entity_occurred",
                "idx_audit_events_occurred");
    }

    private static UUID insertAuditEvent() {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO audit_events (
                    id, actor_type, action, entity_type, entity_id, correlation_id, metadata_json
                ) VALUES (?, 'SYSTEM', 'CASE_CREATED', 'CASE', ?, 'correlation-audit-test', '{}'::jsonb)
                """, id, UUID.randomUUID());
        return id;
    }
}
