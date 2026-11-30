package com.unifiedsupportinbox.provider.teams.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.unifiedsupportinbox.InboundEventStore;
import com.unifiedsupportinbox.UsiApiApplication;
import com.unifiedsupportinbox.cases.CaseStatus;
import com.unifiedsupportinbox.identity.UserRole;
import com.unifiedsupportinbox.integration.IntegrationProvider;
import com.unifiedsupportinbox.messaging.InboundMessageCommandHandler;
import com.unifiedsupportinbox.messaging.InboundMessageCommandHandler.Command;
import com.unifiedsupportinbox.messaging.InboundMessageCommandHandler.Mutation;
import com.unifiedsupportinbox.messaging.InboundMessageMutationPendingException;
import com.unifiedsupportinbox.testing.PersistenceFixtures;
import com.unifiedsupportinbox.testing.TestInfrastructure;
import com.unifiedsupportinbox.workflow.CaseTransitionPolicy;
import com.unifiedsupportinbox.workflow.CaseWorkflowTransactions;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** Real PostgreSQL/domain tests; no provider credentials, provider HTTP or shared fixtures. */
@Tag("integration")
class TeamsConversationIsolationIntegrationTests {
    private static final PostgreSQLContainer POSTGRES = TestInfrastructure.postgres();
    private static ConfigurableApplicationContext context;
    private static JdbcTemplate jdbc;
    private static InboundMessageCommandHandler handler;
    private static InboundEventStore events;

    @BeforeAll
    static void start() {
        POSTGRES.start();
        startApplication();
    }

    private static void startApplication() {
        context = new SpringApplicationBuilder(UsiApiApplication.class).profiles("test").run(
                "--server.port=0",
                "--spring.datasource.url=" + POSTGRES.getJdbcUrl(),
                "--spring.datasource.username=" + POSTGRES.getUsername(),
                "--spring.datasource.password=" + POSTGRES.getPassword(),
                "--spring.datasource.driver-class-name=" + POSTGRES.getDriverClassName(),
                "--spring.flyway.enabled=true", "--spring.jpa.hibernate.ddl-auto=validate",
                "--spring.session.jdbc.initialize-schema=never", "--usi.bootstrap-admin.enabled=false",
                "--usi.outbox.relay-enabled=false", "--usi.readstate.snooze-worker.enabled=false",
                "--usi.cases.waiting-timeout.scheduler-enabled=false");
        jdbc = context.getBean(JdbcTemplate.class);
        handler = context.getBean(InboundMessageCommandHandler.class);
        events = context.getBean(InboundEventStore.class);
    }

    @AfterAll
    static void stop() {
        try {
            if (context != null) context.close();
        } finally {
            POSTGRES.stop();
        }
    }

    @BeforeEach
    void resetDatabase() {
        TestInfrastructure.resetPostgres(POSTGRES);
    }

    @Test
    void channelModeSeparatesTwoChannelsInEachOfTwoIntegrationsDespiteEqualProviderIdsAndNames() {
        Set<UUID> cases = new HashSet<>();
        for (int integrationIndex = 0; integrationIndex < 2; integrationIndex++) {
            UUID integration = integration("CHANNEL_BASED");
            UUID customer = new PersistenceFixtures(jdbc).customer().id();
            for (String externalChannel : List.of("same-channel-x", "same-channel-y")) {
                Scope scope = channel(integration, customer, externalChannel, null);
                var first = handler.handle(create(scope, "same-message-id", "same-root", Instant.now()));
                var second = handler.handle(create(scope, "same-follow-up-id", "another-root", Instant.now()));
                assertThat(second.caseId()).isEqualTo(first.caseId());
                assertThat(cases.add(first.caseId())).isTrue();
                assertThat(jdbc.queryForMap("SELECT integration_id,channel_id,customer_id FROM cases WHERE id=?", first.caseId()))
                        .containsEntry("integration_id", integration)
                        .containsEntry("channel_id", scope.channelId())
                        .containsEntry("customer_id", customer);
            }
        }
        assertThat(cases).hasSize(4);
        assertThat(count("SELECT count(*) FROM cases")).isEqualTo(4);
        assertThat(count("SELECT count(*) FROM messages")).isEqualTo(8);
    }

    @ParameterizedTest
    @ValueSource(strings = {"THREAD_BASED", "CHANNEL_BASED"})
    void customerEditsAndDeletesUseOriginalMessageThreadInBothModes(String mode) {
        Scope scope = scope(mode);
        Instant occurredAt = Instant.now();
        var original = handler.handle(create(scope, "editable", "root-one", occurredAt));
        var otherRoot = handler.handle(create(scope, "unrelated", "root-two", occurredAt));
        assertThat(original.caseId().equals(otherRoot.caseId())).isEqualTo(mode.equals("CHANNEL_BASED"));

        assertThatThrownBy(() -> handler.handle(mutation(scope, "editable", "wrong-thread", Mutation.EDIT,
                "must not be accepted", occurredAt.plusSeconds(1))))
                .isInstanceOf(InboundMessageMutationPendingException.class);
        assertThat(jdbc.queryForObject("SELECT body FROM messages WHERE id=?", String.class, original.messageId()))
                .isEqualTo("Synthetic customer message");

        var edit = handler.handle(mutation(scope, "editable", "root-one", Mutation.EDIT,
                "Accepted edit", occurredAt.plusSeconds(2)));
        assertThat(edit.messageId()).isEqualTo(original.messageId());
        assertThat(edit.caseId()).isEqualTo(original.caseId());
        handler.handle(mutation(scope, "editable", "root-one", Mutation.EDIT, "Stale edit", occurredAt.plusSeconds(1)));
        assertThat(jdbc.queryForObject("SELECT body FROM messages WHERE id=?", String.class, original.messageId()))
                .isEqualTo("Accepted edit");

        var delete = mutation(scope, "editable", "root-one", Mutation.DELETE, null, occurredAt.plusSeconds(3));
        assertThat(handler.handle(delete).caseId()).isEqualTo(original.caseId());
        handler.handle(delete);
        assertThat(jdbc.queryForObject("SELECT deleted_at IS NOT NULL FROM messages WHERE id=?", Boolean.class, original.messageId()))
                .isTrue();
        assertThat(jdbc.queryForObject("SELECT body FROM messages WHERE id=?", String.class, original.messageId()))
                .isEqualTo("Accepted edit");
        assertThat(jdbc.queryForMap("SELECT body,deleted_at FROM messages WHERE id=?", otherRoot.messageId()))
                .containsEntry("body", "Synthetic customer message").containsEntry("deleted_at", null);
        assertThat(count("SELECT count(*) FROM messages")).isEqualTo(2);
        assertThat(count("SELECT count(*) FROM outbox_events WHERE type='message.updated'")).isEqualTo(2);
        assertThat(jdbc.queryForList("SELECT status FROM cases", String.class)).containsOnly("NEW");
    }

    @Test
    void ignoredChannelCaseStaysTerminalWhileFreshActivityLinksANewCaseAndLateActivityKeepsOriginal() {
        Scope scope = scope("CHANNEL_BASED");
        Command firstCommand = create(scope, "first-message", "first-root", Instant.now().minusSeconds(60));
        var first = handler.handle(firstCommand);
        UUID voter = new PersistenceFixtures(jdbc).user().id();
        var actor = new CaseTransitionPolicy.Actor(voter, true, UserRole.USER, Set.of(), false);
        var ignored = context.getBean(CaseWorkflowTransactions.class).execute(first.caseId(), 0,
                state -> new CaseWorkflowTransactions.Command(actor, CaseTransitionPolicy.Action.IGNORE,
                        new CaseTransitionPolicy.Input(null, 0, 2, false, false, null)),
                decision -> jdbc.update("INSERT INTO case_ignore_votes(case_id,user_id,weight,active) VALUES (?,?,2,true)", first.caseId(), voter));
        assertThat(ignored.state().status()).isEqualTo(CaseStatus.IGNORED);
        Instant ignoredAt = jdbc.queryForObject("SELECT ignored_at FROM cases WHERE id=?", Timestamp.class, first.caseId()).toInstant();

        var fresh = handler.handle(create(scope, "new-generation", "different-root", ignoredAt.plusSeconds(1)));
        assertThat(fresh.caseId()).isNotEqualTo(first.caseId());
        assertThat(jdbc.queryForObject("SELECT related_case_id FROM cases WHERE id=?", UUID.class, fresh.caseId()))
                .isEqualTo(first.caseId());
        int unreadBeforeLate = count("SELECT count(*) FROM outbox_events WHERE type='case.unread_changed'");
        int cyclesBeforeLate = count("SELECT count(*) FROM case_operational_deadlines WHERE case_id=?", first.caseId());

        Command lateCommand = create(scope, "late-old-message", "first-root", ignoredAt.minusSeconds(1));
        assertThat(handler.handle(lateCommand).caseId()).isEqualTo(first.caseId());
        assertThat(handler.handle(lateCommand).created()).isFalse();
        assertThat(handler.handle(firstCommand).messageId()).isEqualTo(first.messageId());
        assertThat(jdbc.queryForObject("SELECT status FROM cases WHERE id=?", String.class, first.caseId())).isEqualTo("IGNORED");
        assertThat(jdbc.queryForObject("SELECT status FROM cases WHERE id=?", String.class, fresh.caseId())).isEqualTo("NEW");
        assertThat(count("SELECT count(*) FROM cases")).isEqualTo(2);
        assertThat(count("SELECT count(*) FROM messages")).isEqualTo(3);
        assertThat(count("SELECT count(*) FROM outbox_events WHERE type='case.unread_changed'")).isEqualTo(unreadBeforeLate);
        assertThat(count("SELECT count(*) FROM case_operational_deadlines WHERE case_id=?", first.caseId())).isEqualTo(cyclesBeforeLate);
    }

    @Test
    void applicationRestartPreservesInheritedAndOverriddenRoutingAndDeduplication() {
        Scope inherited = scope("CHANNEL_BASED");
        Scope threadOverride = channel(inherited.integrationId(), inherited.customerId(), "second-channel", "THREAD_BASED");
        Command originalCommand = create(inherited, "persisted-root", "root-one", Instant.now());
        var first = handler.handle(originalCommand);
        assertThat(handler.handle(create(inherited, "persisted-follow-up", "root-two", Instant.now())).caseId()).isEqualTo(first.caseId());
        var separateOne = handler.handle(create(threadOverride, "thread-message-one", "root-one", Instant.now()));
        var separateTwo = handler.handle(create(threadOverride, "thread-message-two", "root-two", Instant.now()));
        assertThat(separateTwo.caseId()).isNotEqualTo(separateOne.caseId());
        String firstResponseStart = jdbc.queryForObject("SELECT first_response_started_at::text FROM case_sla WHERE case_id=?", String.class, first.caseId());

        context.close();
        startApplication();

        assertThat(handler.handle(originalCommand).messageId()).isEqualTo(first.messageId());
        assertThat(handler.handle(create(inherited, "after-restart", "third-root", Instant.now())).caseId()).isEqualTo(first.caseId());
        assertThat(handler.handle(create(threadOverride, "thread-after-restart", "root-one", Instant.now())).caseId()).isEqualTo(separateOne.caseId());
        assertThat(count("SELECT count(*) FROM cases")).isEqualTo(3);
        assertThat(count("SELECT count(*) FROM messages")).isEqualTo(6);
        assertThat(jdbc.queryForObject("SELECT first_response_started_at::text FROM case_sla WHERE case_id=?", String.class, first.caseId()))
                .isEqualTo(firstResponseStart);
        assertThat(jdbc.queryForObject("SELECT teams_conversation_mode FROM cases WHERE id=?", String.class, first.caseId()))
                .isEqualTo("CHANNEL_BASED");
        assertThat(jdbc.queryForObject("SELECT config_json->>'teamsConversationMode' FROM integrations WHERE id=?", String.class, inherited.integrationId()))
                .isEqualTo("CHANNEL_BASED");
        assertThat(jdbc.queryForObject("SELECT metadata_json->>'teamsConversationMode' FROM channels WHERE id=?", String.class, threadOverride.channelId()))
                .isEqualTo("THREAD_BASED");
    }

    private static Scope scope(String mode) {
        return channel(integration(mode), new PersistenceFixtures(jdbc).customer().id(), "same-channel", null);
    }

    private static UUID integration(String mode) {
        return jdbc.queryForObject("""
                INSERT INTO integrations(provider,display_name,status,health,config_json)
                VALUES ('TEAMS','Same visible integration name','ENABLED','HEALTHY',jsonb_build_object('teamsConversationMode',?::text)) RETURNING id
                """, UUID.class, mode);
    }

    private static Scope channel(UUID integration, UUID customer, String external, String override) {
        UUID channelId = jdbc.queryForObject("""
                INSERT INTO channels(integration_id,customer_id,external_channel_id,name,grouping_strategy,active,metadata_json)
                VALUES (?,?,?,'Same visible channel name','TEAMS_ROOT_REPLIES',true,'{"teamsContextType":"standardChannel"}'::jsonb) RETURNING id
                """, UUID.class, integration, customer, external);
        if (override != null) jdbc.update("UPDATE channels SET metadata_json=metadata_json||jsonb_build_object('teamsConversationMode',?::text) WHERE id=?", override, channelId);
        return new Scope(integration, channelId, customer, external);
    }

    private static Command create(Scope scope, String messageId, String thread, Instant occurredAt) {
        return mutation(scope, messageId, thread, Mutation.CREATE, "Synthetic customer message", occurredAt);
    }

    private static Command mutation(Scope scope, String messageId, String thread, Mutation mutation, String body, Instant occurredAt) {
        String eventKey = UUID.randomUUID().toString();
        UUID event = events.persistAuthenticated("TEAMS", scope.integrationId(), eventKey, "{}", "teams-isolation-test").id();
        return new Command(event, scope.integrationId(), scope.channelId(), IntegrationProvider.TEAMS,
                eventKey, scope.externalChannelId(), messageId, thread, "same-human-provider-id", body,
                mutation, occurredAt, "teams-isolation-test");
    }

    private static int count(String sql, Object... arguments) {
        return jdbc.queryForObject(sql, Integer.class, arguments);
    }

    private record Scope(UUID integrationId, UUID channelId, UUID customerId, String externalChannelId) {}
}
