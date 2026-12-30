package com.unifiedsupportinbox;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.UUID;

import com.unifiedsupportinbox.OutboxEventStore.OutboxEvent;
import com.unifiedsupportinbox.testing.TestInfrastructure;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.postgresql.PostgreSQLContainer;

@Tag("integration")
class OutboxClaimFencingIntegrationTests {

    private static final PostgreSQLContainer POSTGRES = TestInfrastructure.postgres();

    private JdbcTemplate jdbcTemplate;
    private OutboxEventStore store;

    @BeforeAll
    static void startPostgres() {
        POSTGRES.start();
    }

    @AfterAll
    static void stopPostgres() {
        POSTGRES.stop();
    }

    @BeforeEach
    void resetDatabase() {
        TestInfrastructure.resetPostgres(POSTGRES);

        DriverManagerDataSource dataSource = new DriverManagerDataSource();
        dataSource.setUrl(POSTGRES.getJdbcUrl());
        dataSource.setUsername(POSTGRES.getUsername());
        dataSource.setPassword(POSTGRES.getPassword());

        jdbcTemplate = new JdbcTemplate(dataSource);
        store = new OutboxEventStore(jdbcTemplate, new DataSourceTransactionManager(dataSource));
    }

    @Test
    void staleClaimCannotCheckpointOrReleaseAReclaimedEvent() {
        UUID eventId = jdbcTemplate.queryForObject("""
                INSERT INTO outbox_events (
                    type, aggregate_type, aggregate_id, payload_json, status,
                    next_attempt_at, attempts, created_at, published_at, correlation_id
                )
                VALUES ('case.fenced', 'case', ?, '{}'::jsonb, 'PENDING',
                        CURRENT_TIMESTAMP, 0, CURRENT_TIMESTAMP, NULL, 'corr-fencing')
                RETURNING id
                """, UUID.class, UUID.randomUUID());

        OutboxEvent firstClaim = store.claimDue(1, Duration.ofMinutes(5)).getFirst();
        assertThat(firstClaim.id()).isEqualTo(eventId);
        assertThat(firstClaim.attempts()).isEqualTo(1);

        expireClaim(eventId);

        OutboxEvent secondClaim = store.claimDue(1, Duration.ofMinutes(5)).getFirst();
        assertThat(secondClaim.id()).isEqualTo(eventId);
        assertThat(secondClaim.attempts()).isEqualTo(2);

        assertThat(store.markPublished(eventId, firstClaim.attempts())).isFalse();
        assertThat(store.releaseForRetry(eventId, firstClaim.attempts(), Duration.ofSeconds(1))).isFalse();

        OutboxEvent stillOwnedBySecondClaim = store.findById(eventId).orElseThrow();
        assertThat(stillOwnedBySecondClaim.status()).isEqualTo("PROCESSING");
        assertThat(stillOwnedBySecondClaim.attempts()).isEqualTo(2);
        assertThat(stillOwnedBySecondClaim.publishedAt()).isNull();

        assertThat(store.markPublished(eventId, secondClaim.attempts())).isTrue();
        OutboxEvent published = store.findById(eventId).orElseThrow();
        assertThat(published.status()).isEqualTo("PUBLISHED");
        assertThat(published.attempts()).isEqualTo(2);
        assertThat(published.publishedAt()).isNotNull();
    }

    @Test
    void cleanupRemovesOnlyEventsPublishedLongerAgoThanTheRetention() {
        for (int days : new int[] {0, 6, 8, 30}) {
            jdbcTemplate.update("""
                    INSERT INTO outbox_events (type, aggregate_type, aggregate_id, payload_json, status, published_at, correlation_id)
                    VALUES ('case.old', 'case', ?, '{}'::jsonb, 'PUBLISHED', CURRENT_TIMESTAMP - make_interval(days => ?), 'corr')
                    """, UUID.randomUUID(), days);
        }
        jdbcTemplate.update("""
                INSERT INTO outbox_events (type, aggregate_type, aggregate_id, payload_json, status, created_at, next_attempt_at, correlation_id)
                SELECT 'case.unsent', 'case', uuidv7(), '{}'::jsonb, state, CURRENT_TIMESTAMP - INTERVAL '30 days',
                       CURRENT_TIMESTAMP - INTERVAL '30 days', 'corr'
                FROM unnest(ARRAY['PENDING', 'PROCESSING']) AS state
                """);

        assertThat(store.deletePublishedBefore(Duration.ofDays(7), 1)).isEqualTo(2);

        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM outbox_events WHERE status = 'PUBLISHED'", Integer.class)).isEqualTo(2);
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM outbox_events WHERE type = 'case.unsent'", Integer.class)).isEqualTo(2);
        assertThat(store.deletePublishedBefore(Duration.ofDays(7), 1)).isZero();
    }

    private void expireClaim(UUID eventId) {
        jdbcTemplate.update("""
                UPDATE outbox_events
                SET next_attempt_at = CURRENT_TIMESTAMP - INTERVAL '1 second'
                WHERE id = ?
                """, eventId);
    }
}
