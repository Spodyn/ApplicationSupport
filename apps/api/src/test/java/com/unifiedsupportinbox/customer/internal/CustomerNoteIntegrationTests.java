package com.unifiedsupportinbox.customer.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.unifiedsupportinbox.ApiProblemException;
import com.unifiedsupportinbox.customer.internal.CustomerNoteService.CustomerNoteInput;
import com.unifiedsupportinbox.testing.TestInfrastructure;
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
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** DEC-CUSTOMER-HISTORY-001: a team-visible customer note with optimistic edits and content-free audit. */
@Tag("integration")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@ActiveProfiles("test")
class CustomerNoteIntegrationTests {

    static final org.testcontainers.postgresql.PostgreSQLContainer POSTGRES = TestInfrastructure.postgres();

    @Autowired CustomerNoteService notes;
    @Autowired CustomerUsageService usage;
    @Autowired JdbcTemplate jdbc;
    UsernamePasswordAuthenticationToken agent;
    UsernamePasswordAuthenticationToken colleague;
    UUID customer;

    @DynamicPropertySource
    static void infrastructure(DynamicPropertyRegistry registry) {
        POSTGRES.start();
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.datasource.driver-class-name", POSTGRES::getDriverClassName);
        registry.add("spring.flyway.enabled", () -> true);
    }

    @AfterAll
    static void stop() {
        POSTGRES.stop();
    }

    @BeforeEach
    void fixture() {
        TestInfrastructure.resetPostgres(POSTGRES);
        agent = user("agent@example.test", "Anna Agent");
        colleague = user("colleague@example.test", "Kamil Kolega");
        customer = jdbc.queryForObject("INSERT INTO customers(name) VALUES ('Acme') RETURNING id", UUID.class);
    }

    private UsernamePasswordAuthenticationToken user(String email, String name) {
        UUID id = jdbc.queryForObject("INSERT INTO users(email,display_name,role,active) VALUES (?,?,'USER',TRUE) RETURNING id",
                UUID.class, email, name);
        return new UsernamePasswordAuthenticationToken(id.toString(), "", List.of(new SimpleGrantedAuthority("ROLE_USER")));
    }

    @Test
    void anyAgentWritesTheNoteAndEveryoneSeesWhoChangedIt() {
        assertThat(notes.get(customer).note()).isNull();
        var saved = notes.update(agent, customer, new CustomerNoteInput("  klient premium, eskalować do Ani  ", 0L));
        assertThat(saved.note()).isEqualTo("klient premium, eskalować do Ani");
        assertThat(saved.updatedBy()).isEqualTo("Anna Agent");
        assertThat(saved.updatedAt()).isNotNull();
        var seen = notes.get(customer);
        assertThat(seen.note()).isEqualTo(saved.note());
        assertThat(seen.version()).isEqualTo(1);

        var cleared = notes.update(colleague, customer, new CustomerNoteInput("   ", seen.version()));
        assertThat(cleared.note()).isNull();
        assertThat(cleared.updatedBy()).isEqualTo("Kamil Kolega");
    }

    @Test
    void staleVersionsTooLongNotesAndUnknownCustomersAreRejected() {
        notes.update(agent, customer, new CustomerNoteInput("pierwsza", 0L));
        assertThatThrownBy(() -> notes.update(colleague, customer, new CustomerNoteInput("druga", 0L)))
                .isInstanceOf(ApiProblemException.class).hasMessageContaining("changed by someone else");
        assertThatThrownBy(() -> notes.update(agent, customer, new CustomerNoteInput("x".repeat(2001), 1L)))
                .isInstanceOf(ApiProblemException.class).hasMessageContaining("2000");
        assertThatThrownBy(() -> notes.update(agent, UUID.randomUUID(), new CustomerNoteInput("x", null)))
                .isInstanceOf(ApiProblemException.class).hasMessageContaining("not found");
        assertThat(notes.get(customer).note()).isEqualTo("pierwsza");
    }

    @Test
    void auditRecordsTheChangeWithoutTheNoteText() {
        notes.update(agent, customer, new CustomerNoteInput("poufna uwaga", null));
        assertThat(jdbc.queryForList("SELECT action FROM audit_events WHERE entity_id = ?", String.class, customer))
                .containsExactly("CUSTOMER_NOTE_UPDATED");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_events WHERE metadata_json::text LIKE '%poufna%'", Integer.class)).isZero();
    }

    @Test
    void usageCountsActiveChannelsAndOpenCasesPerCustomerForAdministratorsOnly() {
        UUID other = jdbc.queryForObject("INSERT INTO customers(name) VALUES ('Globex') RETURNING id", UUID.class);
        UUID integration = jdbc.queryForObject("""
                INSERT INTO integrations (provider, display_name, status, health, workspace_external_id)
                VALUES ('SLACK', 'Support Slack', 'ENABLED', 'HEALTHY', 'usage') RETURNING id
                """, UUID.class);
        UUID active = channel(integration, "C1", customer, true);
        channel(integration, "C2", customer, true);
        channel(integration, "C3", customer, false);
        for (String conversation : List.of("open-1", "open-2", "resolved")) {
            jdbc.update("""
                    INSERT INTO cases (customer_id, integration_id, channel_id, provider, external_conversation_id)
                    VALUES (?, ?, ?, 'SLACK', ?)
                    """, customer, integration, active, conversation);
        }
        jdbc.update("UPDATE cases SET status = 'RESOLVED', resolved_at = now() WHERE external_conversation_id = 'resolved'");
        var admin = new UsernamePasswordAuthenticationToken("admin", "", List.of(new SimpleGrantedAuthority("manage_integrations")));

        assertThat(usage.list(admin)).containsExactlyInAnyOrder(
                new CustomerUsageService.CustomerUsage(customer, 2, 2),
                new CustomerUsageService.CustomerUsage(other, 0, 0));
        assertThatThrownBy(() -> usage.list(agent)).isInstanceOf(ApiProblemException.class);
    }

    private UUID channel(UUID integration, String external, UUID owner, boolean active) {
        return jdbc.queryForObject("""
                INSERT INTO channels (integration_id, external_channel_id, name, customer_id, ignored, grouping_strategy, active)
                VALUES (?, ?, ?, ?, FALSE, 'SLACK_ROOT_THREAD', ?) RETURNING id
                """, UUID.class, integration, external, "channel-" + external, owner, active);
    }
}
