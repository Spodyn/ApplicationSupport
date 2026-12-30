package com.unifiedsupportinbox.mail.internal;

import static org.assertj.core.api.Assertions.assertThat;

import com.unifiedsupportinbox.notification.NotificationDeliveryQueue.NotificationIntent;
import com.unifiedsupportinbox.InboundEventStore;
import com.unifiedsupportinbox.integration.IntegrationProvider;
import com.unifiedsupportinbox.messaging.InboundMessageCommandHandler;
import com.unifiedsupportinbox.testing.TestInfrastructure;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.temporal.TemporalAdjusters;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** DEC-WEEKLY-REPORT-001: the Monday summary is queued once per ISO week, for rule recipients, with metadata only. */
@Tag("integration")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@ActiveProfiles("test")
class WeeklyReportIntegrationTests {

    private static final PostgreSQLContainer POSTGRES = TestInfrastructure.postgres();
    private static final ZoneId WARSAW = ZoneId.of("Europe/Warsaw");
    private static final String CUSTOMER_TEXT = "secret customer conversation text";

    @Autowired private JdbcTemplate jdbc;
    @Autowired private InboundEventStore inboundEvents;
    @Autowired private InboundMessageCommandHandler inboundMessages;
    @Autowired private WeeklyReportScheduler scheduler;
    @Autowired private EmailNotificationFanout fanout;
    @Autowired private MailCredentialCipher cipher;
    @Autowired private ObjectMapper json;

    private UUID integrationId;
    private UUID channelId;
    private int sequence;

    @DynamicPropertySource
    static void infrastructureProperties(DynamicPropertyRegistry registry) {
        POSTGRES.start();
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.datasource.driver-class-name", POSTGRES::getDriverClassName);
        registry.add("spring.flyway.enabled", () -> true);
        registry.add("usi.outbox.relay-enabled", () -> false);
        registry.add("usi.messages.delivery-worker.enabled", () -> false);
        registry.add("usi.bootstrap-admin.enabled", () -> false);
    }

    @AfterAll
    static void stopInfrastructure() {
        POSTGRES.stop();
    }

    @BeforeEach
    void reset() {
        TestInfrastructure.resetPostgres(POSTGRES);
        jdbc.update("UPDATE business_hours SET timezone_id = 'Europe/Warsaw' WHERE active");
        jdbc.update("UPDATE mail_settings SET enabled = TRUE, host = 'smtp.example.test', from_address = 'support@example.test'");
        jdbc.update("INSERT INTO users (email, display_name, role, active) VALUES ('report-admin@example.test', 'Admin', 'ADMIN', TRUE)");
        UUID customerId = jdbc.queryForObject("INSERT INTO customers (name, external_ref) VALUES ('Acme', ?) RETURNING id", UUID.class,
                "report-" + UUID.randomUUID());
        integrationId = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO integrations (id, provider, display_name, status, health, workspace_external_id)
                VALUES (?, 'SLACK', 'Synthetic report', 'ENABLED', 'HEALTHY', ?)
                """, integrationId, "T-" + integrationId);
        channelId = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO channels (id, integration_id, external_channel_id, name, customer_id, ignored, grouping_strategy, active, metadata_json)
                VALUES (?, ?, 'C-report', 'support', ?, FALSE, 'SLACK_ROOT_THREAD', TRUE, '{}'::jsonb)
                """, channelId, integrationId, customerId);
    }

    @Test
    void theReportIsQueuedOnMondayFromEightOncePerIsoWeekForRuleRecipients() {
        rule("[\"weekly_report\"]", "[{\"type\":\"ADMINS\"},{\"type\":\"ADDRESS\",\"value\":\"ops@example.test\"},{\"type\":\"CASE_OWNER\"}]");
        rule("[\"sla_breached\"]", "[{\"type\":\"ADDRESS\",\"value\":\"sla-only@example.test\"}]");
        LocalDate monday = LocalDate.now(WARSAW).with(TemporalAdjusters.next(DayOfWeek.MONDAY));

        assertThat(scheduler.runOnce(at(monday.minusDays(1), 23, 0))).isZero();
        assertThat(scheduler.runOnce(at(monday, 7, 59))).isZero();
        assertThat(scheduler.runOnce(at(monday, 8, 0))).isEqualTo(2);
        assertThat(scheduler.runOnce(at(monday, 15, 0))).isZero();

        String week = WeeklyReportScheduler.isoWeek(monday.minusWeeks(1));
        assertThat(jdbc.queryForList("SELECT deduplication_key FROM mail_deliveries WHERE template = 'WEEKLY_REPORT' ORDER BY recipient",
                String.class)).containsExactly("weekly-report:" + week + "|ops@example.test", "weekly-report:" + week + "|report-admin@example.test");

        jdbc.update("UPDATE mail_settings SET enabled = FALSE");
        jdbc.update("DELETE FROM mail_deliveries");
        assertThat(scheduler.runOnce(at(monday, 9, 0))).isZero();
    }

    @Test
    void theReportSummarisesLastWeekWithFiguresAndReferencesButNoConversationText() {
        rule("[\"weekly_report\"]", "[{\"type\":\"ADDRESS\",\"value\":\"ops@example.test\"}]");
        UUID answered = intake("t-1");
        UUID breached = intake("t-2");
        jdbc.update("""
                UPDATE case_sla SET first_response_started_at = now() - interval '10 minutes',
                    first_response_completed_at = now() - interval '5 minutes', first_response_due_at = now() - interval '1 minute'
                WHERE case_id = ?
                """, answered);
        jdbc.update("""
                UPDATE case_sla SET first_response_started_at = now() - interval '30 minutes', first_response_completed_at = NULL,
                    first_response_due_at = now() - interval '2 minutes'
                WHERE case_id = ?
                """, breached);
        LocalDate monday = LocalDate.now(WARSAW).with(TemporalAdjusters.next(DayOfWeek.MONDAY));
        assertThat(scheduler.runOnce(at(monday, 8, 30))).isEqualTo(1);

        byte[] ciphertext = jdbc.queryForObject("SELECT payload_ciphertext FROM mail_deliveries", byte[].class);
        assertThat(new String(ciphertext, java.nio.charset.StandardCharsets.ISO_8859_1)).doesNotContain("support");
        JsonNode payload = json.readTree(cipher.decrypt(MailCredentialCipher.PAYLOAD, ciphertext));
        assertThat(payload.path("created").asLong()).isEqualTo(2);
        assertThat(payload.path("open").asLong()).isEqualTo(2);
        assertThat(payload.path("slaDue").asLong()).isEqualTo(2);
        assertThat(payload.path("slaMet").asLong()).isEqualTo(1);
        assertThat(payload.path("medianFirstResponseSeconds").asLong()).isBetween(299L, 301L);

        var mail = MailTemplates.weeklyReport("ops@example.test", "Acme Support", payload, "https://usi.example.test");
        assertThat(mail.subject()).isEqualTo("[Acme Support] Weekly report " + WeeklyReportScheduler.isoWeek(monday.minusWeeks(1)));
        assertThat(mail.text()).contains("New Cases: 2", "Still open: 2", "First reply: 5 min (median)", "Replies on time: 1 of 2 (50%)",
                "support (Slack): 2", reference(answered), reference(breached), "https://usi.example.test/statistics");
        assertThat(mail.text() + mail.html()).doesNotContain(CUSTOMER_TEXT);
    }

    @Test
    void aCaseNotificationCarriesTheOwnerAndTheReplyDeadlineOnlyWhileTheReplyIsMissing() {
        rule("[\"sla_breached\"]", "[{\"type\":\"ADDRESS\",\"value\":\"ops@example.test\"}]");
        UUID caseId = intake("t-notice");
        jdbc.update("UPDATE cases SET status = 'VERIFICATION', claimed_at = now(),"
                + " owner_user_id = (SELECT id FROM users WHERE email = 'report-admin@example.test') WHERE id = ?", caseId);

        JsonNode waiting = notice(caseId);
        assertThat(waiting.path("reference").asString()).isEqualTo(reference(caseId));
        assertThat(waiting.path("customer").asString()).isEqualTo("Acme");
        assertThat(waiting.path("owner").asString()).isEqualTo("Admin");
        assertThat(Instant.parse(waiting.path("replyDue").asString())).isAfter(Instant.now().minusSeconds(60));

        jdbc.update("UPDATE case_sla SET first_response_completed_at = now() WHERE case_id = ?", caseId);
        assertThat(notice(caseId).has("replyDue")).isFalse();
    }

    private JsonNode notice(UUID caseId) {
        jdbc.update("DELETE FROM mail_deliveries");
        fanout.observe(new NotificationIntent("sla_breached:" + UUID.randomUUID(), "sla_breached", "critical",
                "{\"caseId\":\"" + caseId + "\"}", "report-test"));
        return json.readTree(cipher.decrypt(MailCredentialCipher.PAYLOAD,
                jdbc.queryForObject("SELECT payload_ciphertext FROM mail_deliveries", byte[].class)));
    }

    private void rule(String events, String recipients) {
        jdbc.update("INSERT INTO mail_notification_rules (name, event_types, recipients) VALUES (?, ?::jsonb, ?::jsonb)",
                "rule-" + UUID.randomUUID(), events, recipients);
    }

    private static Instant at(LocalDate date, int hour, int minute) {
        return date.atTime(LocalTime.of(hour, minute)).atZone(WARSAW).toInstant();
    }

    private UUID intake(String thread) {
        String key = "report-" + (++sequence);
        var event = inboundEvents.persistAuthenticated("SLACK", integrationId, "event-" + key, "{}", "report-test");
        return inboundMessages.handle(new InboundMessageCommandHandler.Command(event.id(), integrationId, channelId,
                IntegrationProvider.SLACK, "event-" + key, "C-report", key, thread, "customer", CUSTOMER_TEXT,
                InboundMessageCommandHandler.Mutation.CREATE, Instant.now(), "report-" + key)).caseId();
    }

    private String reference(UUID caseId) {
        return jdbc.queryForObject("SELECT reference FROM cases WHERE id = ?", String.class, caseId);
    }
}
