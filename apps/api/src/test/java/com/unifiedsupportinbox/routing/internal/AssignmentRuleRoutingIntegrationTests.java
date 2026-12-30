package com.unifiedsupportinbox.routing.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.unifiedsupportinbox.ApiProblemException;
import com.unifiedsupportinbox.InboundEventStore;
import com.unifiedsupportinbox.integration.IntegrationProvider;
import com.unifiedsupportinbox.messaging.InboundMessageCommandHandler;
import com.unifiedsupportinbox.routing.internal.AssignmentRuleAdminService.RuleInput;
import com.unifiedsupportinbox.testing.TestInfrastructure;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** DEC-ROUTING-RULES-001: rules run at Case creation, in order, and round-robin skips away or inactive people. */
@Tag("integration")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@ActiveProfiles("test")
class AssignmentRuleRoutingIntegrationTests {

    private static final PostgreSQLContainer POSTGRES = TestInfrastructure.postgres();

    @Autowired private JdbcTemplate jdbc;
    @Autowired private InboundEventStore inboundEvents;
    @Autowired private InboundMessageCommandHandler inboundMessages;
    @Autowired private AssignmentRuleAdminService admin;

    private UUID integrationId;
    private UUID channelId;
    private UUID otherChannelId;
    private UUID customerId;
    private UUID adminId;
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
        adminId = user("Admin", "ADMIN");
        customerId = jdbc.queryForObject("INSERT INTO customers (name, external_ref) VALUES ('Routing customer', ?) RETURNING id",
                UUID.class, "routing-" + UUID.randomUUID());
        integrationId = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO integrations (id, provider, display_name, status, health, workspace_external_id)
                VALUES (?, 'SLACK', 'Synthetic routing', 'ENABLED', 'HEALTHY', ?)
                """, integrationId, "T-" + integrationId);
        channelId = channel("C-routing", customerId);
        otherChannelId = channel("C-other", null);
    }

    @Test
    void firstMatchingRuleAssignsTheNewCaseWithAssignSemanticsAndSystemAudit() {
        UUID billing = user("Billing", "USER");
        UUID first = user("Anna", "USER");
        UUID second = user("Bartek", "USER");
        UUID phraseRule = admin.create(adminAuth(), rule("Faktury", "USER", List.of(billing), List.of(), List.of(), List.of("faktura"))).id();
        admin.create(adminAuth(), rule("Kanał", "ROUND_ROBIN", List.of(first, second), List.of(channelId), List.of(), List.of()));

        UUID invoiceCase = intake(channelId, "Pytanie: FAKTURA nr 7 jest błędna");
        assertThat(owner(invoiceCase)).isEqualTo(billing);
        assertThat(status(invoiceCase)).isEqualTo("VERIFICATION");
        assertThat(jdbc.queryForObject("SELECT claimed_at IS NOT NULL FROM cases WHERE id = ?", Boolean.class, invoiceCase)).isTrue();
        assertThat(jdbc.queryForObject("SELECT unclaimed_completed_at IS NOT NULL FROM case_sla WHERE case_id = ?", Boolean.class,
                invoiceCase)).isTrue();
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM audit_events
                WHERE case_id = ? AND action = 'CASE_ASSIGN' AND actor_type = 'SYSTEM' AND actor_user_id IS NULL
                  AND metadata_json ->> 'assignmentRuleId' = ? AND metadata_json ->> 'ownerUserId' = ?
                """, Integer.class, invoiceCase, phraseRule.toString(), billing.toString())).isEqualTo(1);

        List<UUID> rotation = new ArrayList<>();
        for (int i = 0; i < 3; i++) rotation.add(owner(intake(channelId, "Nie działa logowanie")));
        assertThat(rotation).containsExactly(first, second, first);

        UUID unmatched = intake(otherChannelId, "Inny kanał bez frazy");
        assertThat(owner(unmatched)).isNull();
        assertThat(status(unmatched)).isEqualTo("NEW");
    }

    @Test
    void roundRobinSkipsAwayAndInactivePeopleAndLeavesTheCaseNewWhenNobodyIsAvailable() {
        UUID away = user("Away", "USER");
        UUID inactive = user("Inactive", "USER");
        UUID present = user("Present", "USER");
        admin.create(adminAuth(), rule("Wszyscy", "ROUND_ROBIN", List.of(away, inactive, present), List.of(), List.of(), List.of()));
        jdbc.update("UPDATE users SET away_until = now() + interval '2 days' WHERE id = ?", away);
        jdbc.update("UPDATE users SET active = FALSE WHERE id = ?", inactive);

        assertThat(owner(intake(channelId, "Pierwsza"))).isEqualTo(present);
        assertThat(owner(intake(channelId, "Druga"))).isEqualTo(present);

        jdbc.update("UPDATE users SET away_until = now() - interval '1 minute' WHERE id = ?", away);
        assertThat(owner(intake(channelId, "Powrót"))).isEqualTo(away);

        jdbc.update("UPDATE users SET away_until = now() + interval '1 day' WHERE id IN (?, ?)", away, present);
        UUID nobody = intake(channelId, "Nikt nie jest dostępny");
        assertThat(owner(nobody)).isNull();
        assertThat(status(nobody)).isEqualTo("NEW");
    }

    @Test
    void disabledRulesAreSkippedAndAnAwaySinglePersonFallsThroughToTheNextRule() {
        UUID disabledTarget = user("Disabled target", "USER");
        UUID awayPerson = user("Away person", "USER");
        UUID fallback = user("Fallback", "USER");
        RuleInput disabled = new RuleInput("Wyłączona", false, List.of(), List.of(customerId), List.of(), List.of(), AssignmentRule.TargetType.USER,
                List.of(disabledTarget), null);
        admin.create(adminAuth(), disabled);
        admin.create(adminAuth(), rule("Klient", "USER", List.of(awayPerson), List.of(), List.of(customerId), List.of()));
        admin.create(adminAuth(), rule("Reszta", "USER", List.of(fallback), List.of(), List.of(), List.of()));
        jdbc.update("UPDATE users SET away_until = now() + interval '3 hours' WHERE id = ?", awayPerson);

        assertThat(owner(intake(channelId, "Wiadomość klienta"))).isEqualTo(fallback);
    }

    @Test
    void administrationValidatesRulesReordersAndRejectsStaleOrForeignChanges() {
        UUID person = user("Person", "USER");
        UUID other = user("Other", "USER");
        var a = admin.create(adminAuth(), rule("A", "USER", List.of(person), List.of(), List.of(), List.of(" Pilne ", "pilne", "")));
        var b = admin.create(adminAuth(), rule("B", "ROUND_ROBIN", List.of(person, other), List.of(channelId), List.of(), List.of()));
        assertThat(a.phrases()).containsExactly("Pilne");
        assertThat(b.position()).isGreaterThan(a.position());

        assertThatThrownBy(() -> admin.create(adminAuth(), rule("Za dużo", "USER", List.of(person, other), List.of(), List.of(), List.of())))
                .isInstanceOf(ApiProblemException.class);
        assertThatThrownBy(() -> admin.create(adminAuth(), rule("Brak kanału", "USER", List.of(person), List.of(UUID.randomUUID()),
                List.of(), List.of()))).isInstanceOf(ApiProblemException.class);
        assertThatThrownBy(() -> admin.create(userAuth(person), rule("Nie admin", "USER", List.of(person), List.of(), List.of(), List.of())))
                .isInstanceOf(ApiProblemException.class);

        var reordered = admin.reorder(adminAuth(), List.of(b.id(), a.id()));
        assertThat(reordered.rules()).extracting(AssignmentRuleAdminService.RuleView::id).containsExactly(b.id(), a.id());
        assertThatThrownBy(() -> admin.reorder(adminAuth(), List.of(a.id()))).isInstanceOf(ApiProblemException.class);

        var renamed = admin.update(adminAuth(), a.id(), new RuleInput("A2", true, List.of(), List.of(), List.of(), List.of(),
                AssignmentRule.TargetType.USER, List.of(person), a.version() + 1));
        assertThat(renamed.name()).isEqualTo("A2");
        assertThatThrownBy(() -> admin.update(adminAuth(), a.id(), new RuleInput("A3", true, List.of(), List.of(), List.of(), List.of(),
                AssignmentRule.TargetType.USER, List.of(person), a.version()))).isInstanceOf(ApiProblemException.class);

        admin.delete(adminAuth(), b.id());
        assertThat(admin.catalog(adminAuth()).rules()).extracting(AssignmentRuleAdminService.RuleView::id).containsExactly(a.id());
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM audit_events WHERE entity_type = 'ASSIGNMENT_RULE'
                  AND action IN ('ASSIGNMENT_RULE_CREATED', 'ASSIGNMENT_RULES_REORDERED', 'ASSIGNMENT_RULE_UPDATED', 'ASSIGNMENT_RULE_DELETED')
                """, Integer.class)).isEqualTo(5);
    }

    private UUID intake(UUID channel, String body) {
        String key = "routing-" + (++sequence);
        String external = jdbc.queryForObject("SELECT external_channel_id FROM channels WHERE id = ?", String.class, channel);
        var event = inboundEvents.persistAuthenticated("SLACK", integrationId, "event-" + key, "{}", "routing-test");
        return inboundMessages.handle(new InboundMessageCommandHandler.Command(
                event.id(), integrationId, channel, IntegrationProvider.SLACK, "event-" + key,
                external, key, "thread-" + key, "customer", body,
                InboundMessageCommandHandler.Mutation.CREATE, Instant.now(), "routing-" + key)).caseId();
    }

    private UUID channel(String external, UUID customer) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO channels (id, integration_id, external_channel_id, name, customer_id, ignored, grouping_strategy, active,
                    metadata_json)
                VALUES (?, ?, ?, ?, ?, FALSE, 'SLACK_ROOT_THREAD', TRUE, '{}'::jsonb)
                """, id, integrationId, external, external.toLowerCase(), customer);
        return id;
    }

    private UUID user(String name, String role) {
        return jdbc.queryForObject("INSERT INTO users (email, display_name, role, active) VALUES (?, ?, ?, TRUE) RETURNING id",
                UUID.class, "routing-" + UUID.randomUUID() + "@example.com", name, role);
    }

    private UUID owner(UUID caseId) {
        return jdbc.queryForObject("SELECT owner_user_id FROM cases WHERE id = ?", UUID.class, caseId);
    }

    private String status(UUID caseId) {
        return jdbc.queryForObject("SELECT status FROM cases WHERE id = ?", String.class, caseId);
    }

    private static RuleInput rule(String name, String type, List<UUID> targets, List<UUID> channels, List<UUID> customers,
            List<String> phrases) {
        return new RuleInput(name, true, channels, customers, phrases, List.of(), AssignmentRule.TargetType.valueOf(type), targets, null);
    }

    private Authentication adminAuth() {
        return UsernamePasswordAuthenticationToken.authenticated(adminId.toString(), null,
                List.of(new SimpleGrantedAuthority("ROLE_ADMIN"), new SimpleGrantedAuthority("manage_integrations")));
    }

    private static Authentication userAuth(UUID id) {
        return UsernamePasswordAuthenticationToken.authenticated(id.toString(), null, List.of(new SimpleGrantedAuthority("ROLE_USER")));
    }
}
