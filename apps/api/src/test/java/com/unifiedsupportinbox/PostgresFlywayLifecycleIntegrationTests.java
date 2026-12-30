package com.unifiedsupportinbox;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.Objects;

import com.unifiedsupportinbox.testing.TestInfrastructure;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.testcontainers.postgresql.PostgreSQLContainer;

@Tag("integration")
class PostgresFlywayLifecycleIntegrationTests {

    private static final PostgreSQLContainer POSTGRES = TestInfrastructure.postgres();

    @BeforeAll
    static void startPostgres() {
        POSTGRES.start();
    }

    @AfterAll
    static void stopPostgres() {
        POSTGRES.stop();
    }

    @Test
    void upgradesV53ToOptInRecoveryWithoutEnablingExistingIntegrations() throws SQLException {
        cleanDatabase();
        Flyway.configure().dataSource(POSTGRES.getJdbcUrl(),POSTGRES.getUsername(),POSTGRES.getPassword())
                .target("53").load().migrate();
        try (Connection connection=connection();var statement=connection.createStatement()) {
            statement.executeUpdate("INSERT INTO integrations(provider,display_name,status,health) VALUES ('SLACK','Existing integration','ENABLED','HEALTHY')");
        }
        Flyway current=Flyway.configure().dataSource(POSTGRES.getJdbcUrl(),POSTGRES.getUsername(),POSTGRES.getPassword()).load();
        assertThat(current.migrate().migrationsExecuted).isEqualTo(44);current.validate();
        assertThat(current.info().pending()).isEmpty();
        assertThat(queryInt("SELECT count(*) FROM integrations")).isEqualTo(1);
        assertThat(queryInt("SELECT count(*) FROM integration_resync_settings WHERE enabled OR automatic")).isZero();
        try(ConfigurableApplicationContext application=startApplication()) {
            assertThat(application.getEnvironment().getProperty("spring.jpa.hibernate.ddl-auto")).isEqualTo("validate");
        }
    }
    @Test void upgradesV59WithoutChangingThreadedHistoryOrEnablingChannelMode() throws SQLException {
        cleanDatabase();
        Flyway.configure().dataSource(POSTGRES.getJdbcUrl(),POSTGRES.getUsername(),POSTGRES.getPassword()).target("59").load().migrate();
        try(var connection=connection();var statement=connection.createStatement()) {
            statement.executeUpdate("INSERT INTO customers(name) VALUES ('Retained Teams customer')");
            statement.executeUpdate("INSERT INTO integrations(provider,display_name,status,health) VALUES ('TEAMS','Existing Teams','ENABLED','HEALTHY')");
            statement.executeUpdate("INSERT INTO channels(integration_id,external_channel_id,name,customer_id,grouping_strategy,metadata_json) SELECT i.id,'retained-channel','Retained',cu.id,'TEAMS_ROOT_REPLIES','{\"teamsContextType\":\"standardChannel\"}'::jsonb FROM integrations i,customers cu");
            statement.executeUpdate("INSERT INTO cases(customer_id,integration_id,channel_id,provider,external_conversation_id,external_thread_key) SELECT cu.id,i.id,ch.id,'TEAMS','retained-channel',roots.key FROM integrations i,customers cu,channels ch,(VALUES('root-a'),('root-b')) roots(key)");
        }
        String before=queryString("SELECT jsonb_agg(to_jsonb(c) ORDER BY id)::text FROM cases c");
        var current=Flyway.configure().dataSource(POSTGRES.getJdbcUrl(),POSTGRES.getUsername(),POSTGRES.getPassword()).load();
        assertThat(current.migrate().migrationsExecuted).isEqualTo(38);current.validate();
        assertThat(queryString("SELECT jsonb_agg(to_jsonb(c)-'teams_conversation_mode' ORDER BY id)::text FROM cases c")).isEqualTo(before);
        assertThat(queryInt("SELECT count(*) FROM cases WHERE teams_conversation_mode IS NULL")).isEqualTo(2);
        assertThat(queryInt("SELECT count(*) FROM integrations WHERE config_json ? 'teamsConversationMode'")).isZero();
        assertThat(queryInt("SELECT count(*) FROM channels WHERE metadata_json ? 'teamsConversationMode'")).isZero();
        assertThat(current.migrate().migrationsExecuted).isZero();
    }

    @Test void upgradesV54PreservingConnectionSecretsMappingAndMonitoringWhileInferringOneLegacyTeam() throws SQLException {
        cleanDatabase();
        Flyway.configure().dataSource(POSTGRES.getJdbcUrl(),POSTGRES.getUsername(),POSTGRES.getPassword()).target("54").load().migrate();
        try(Connection connection=connection();var statement=connection.createStatement()) {
            statement.executeUpdate("INSERT INTO customers(name) VALUES ('Legacy customer')");
            statement.executeUpdate("INSERT INTO integrations(provider,display_name,status,health,secret_ref) VALUES ('TEAMS','Legacy Teams','ENABLED','HEALTHY','legacy/retained'),('SLACK','Legacy Slack','ENABLED','HEALTHY','slack/retained')");
            statement.executeUpdate("INSERT INTO channels(integration_id,external_channel_id,name,customer_id,ignored,active,grouping_strategy,metadata_json) SELECT i.id,'legacy','Legacy',c.id,TRUE,TRUE,'TEAMS_ROOT_REPLIES','{\"teamsTeamId\":\"11111111-1111-4111-8111-111111111111\"}'::jsonb FROM integrations i CROSS JOIN customers c WHERE i.provider='TEAMS'");
        }
        var current=Flyway.configure().dataSource(POSTGRES.getJdbcUrl(),POSTGRES.getUsername(),POSTGRES.getPassword()).load();
        assertThat(current.migrate().migrationsExecuted).isEqualTo(43);current.validate();
        assertThat(queryString("SELECT secret_ref FROM integrations WHERE provider='TEAMS'")).isEqualTo("legacy/retained");
        assertThat(queryInt("SELECT count(*) FROM channels WHERE ignored AND active AND customer_id IS NOT NULL")).isEqualTo(1);
        assertThat(queryInt("SELECT count(*) FROM integration_connection_settings WHERE automatic_discovery IS NULL")).isEqualTo(2);
        assertThat(queryString("SELECT team_id::text FROM teams_instance_binding")).isEqualTo("11111111-1111-4111-8111-111111111111");
    }

    @Test void upgradesV88GivingEveryConnectionTheSenderAndAccountItsProviderHad() throws SQLException {
        cleanDatabase();
        Flyway.configure().dataSource(POSTGRES.getJdbcUrl(),POSTGRES.getUsername(),POSTGRES.getPassword()).target("88").load().migrate();
        try(var connection=connection();var statement=connection.createStatement()) {
            statement.executeUpdate("INSERT INTO integrations(provider,display_name,status,health,workspace_external_id) VALUES ('SLACK','Slack','ENABLED','HEALTHY','T1'),('TEAMS','Teams','ENABLED','HEALTHY','tenant'),('TEAMS','Old Teams','DISABLED','HEALTHY','tenant')");
            statement.executeUpdate("INSERT INTO teams_instance_binding(integration_id,team_id) SELECT id,'11111111-1111-4111-8111-111111111111' FROM integrations WHERE display_name='Teams'");
            statement.executeUpdate("UPDATE integration_sender_modes SET mode='SUPPORT_ACCOUNT',version=7 WHERE provider='TEAMS'");
            statement.executeUpdate("INSERT INTO provider_installed_secrets(secret_ref,credential_key,ciphertext) VALUES ('installed/support-account/teams','support-account','\\x01')");
        }
        var current=Flyway.configure().dataSource(POSTGRES.getJdbcUrl(),POSTGRES.getUsername(),POSTGRES.getPassword()).load();
        assertThat(current.migrate().migrationsExecuted).isEqualTo(11);current.validate();
        assertThat(queryString("SELECT string_agg(i.display_name||'='||s.mode||':'||s.version,',' ORDER BY i.display_name) FROM integration_senders s JOIN integrations i ON i.id=s.integration_id"))
                .isEqualTo("Old Teams=SUPPORT_ACCOUNT:7,Slack=BOT:1,Teams=SUPPORT_ACCOUNT:7");
        assertThat(queryString("SELECT i.display_name FROM provider_installed_secrets p JOIN integrations i ON p.secret_ref='installed/support-account/'||i.id")).isEqualTo("Teams");
        try(var connection=connection();var statement=connection.createStatement()) {
            statement.executeUpdate("INSERT INTO integrations(provider,display_name,status,health,workspace_external_id) VALUES ('TEAMS','Second Teams','ENABLED','HEALTHY','tenant'),('TELEGRAM','Bot','ENABLED','HEALTHY','1')");
        }
        assertThat(queryString("SELECT s.mode||':'||s.planned_mode FROM integration_senders s JOIN integrations i ON i.id=s.integration_id WHERE i.display_name='Second Teams'")).isEqualTo("BOT:SUPPORT_ACCOUNT");
        assertThat(queryInt("SELECT count(*) FROM integration_senders")).isEqualTo(4);
    }

    @Test void upgradesV91ToFourRolesAndGivesHiddenCompaniesTheWholePeriod() throws SQLException {
        cleanDatabase();
        Flyway.configure().dataSource(POSTGRES.getJdbcUrl(),POSTGRES.getUsername(),POSTGRES.getPassword()).target("91").load().migrate();
        try(var connection=connection();var statement=connection.createStatement()) {
            statement.executeUpdate("INSERT INTO users(email,display_name,role,active) VALUES ('owner@example.test','Owner','ADMIN',TRUE),('full@example.test','Full','ADMIN',TRUE),('bare@example.test','Bare','ADMIN',TRUE),('partial@example.test','Partial','ADMIN',TRUE),('user@example.test','User','USER',TRUE)");
            statement.executeUpdate("INSERT INTO user_permissions(user_id,permission_code) SELECT id,'manage_users' FROM users WHERE email='full@example.test' UNION ALL SELECT id,'manage_sla' FROM users WHERE email='partial@example.test'");
            statement.executeUpdate("INSERT INTO platform_operators(user_id) SELECT id FROM users WHERE email='owner@example.test'");
            statement.executeUpdate("INSERT INTO platform_environments(slug,name,port,public_url,state,archived_at) VALUES ('hidden','Hidden',8201,'http://hidden.localhost:8201','STOPPED',CURRENT_TIMESTAMP - INTERVAL '90 days'),('active','Active',8202,'http://active.localhost:8202','RUNNING',NULL)");
        }
        var current=Flyway.configure().dataSource(POSTGRES.getJdbcUrl(),POSTGRES.getUsername(),POSTGRES.getPassword()).load();
        current.migrate();current.validate();
        assertThat(queryString("SELECT string_agg(split_part(email,'@',1)||'='||role,',' ORDER BY email) FROM users"))
                .isEqualTo("bare=ADMIN,full=ADMIN,owner=SUPERADMIN,partial=CUSTOM,user=USER");
        assertThat(queryString("SELECT string_agg(p.permission_code,',') FROM user_permissions p JOIN users u ON u.id=p.user_id WHERE u.role='CUSTOM'")).isEqualTo("manage_sla");
        assertThat(queryInt("SELECT count(*) FROM user_permissions p JOIN users u ON u.id=p.user_id WHERE u.role IN ('ADMIN','SUPERADMIN')")).isEqualTo(27);
        assertThat(queryInt("SELECT count(*) FROM platform_environments WHERE slug='hidden' AND delete_at > CURRENT_TIMESTAMP + INTERVAL '29 days'")).isEqualTo(1);
        assertThat(queryInt("SELECT count(*) FROM platform_environments WHERE slug='active' AND delete_at IS NULL")).isEqualTo(1);
    }

    @Test void upgradesV58WithoutInventingTargetsOrChangingMessagesCasesAndPreferences() throws SQLException {
        cleanDatabase();
        Flyway.configure().dataSource(POSTGRES.getJdbcUrl(),POSTGRES.getUsername(),POSTGRES.getPassword()).target("58").load().migrate();
        try(var connection=connection();var statement=connection.createStatement()) {
            statement.executeUpdate("INSERT INTO users(email,display_name,role,active) VALUES ('mutation-upgrade@example.test','Retained author','USER',true)");
            statement.executeUpdate("INSERT INTO user_inbox_preferences(user_id,mode) SELECT id,'SEPARATE_BY_PLATFORM' FROM users");
            statement.executeUpdate("INSERT INTO customers(name) VALUES ('Retained customer')");
            statement.executeUpdate("INSERT INTO integrations(provider,display_name,status,health) VALUES ('TEAMS','Retained Teams','ENABLED','HEALTHY')");
            statement.executeUpdate("INSERT INTO channels(integration_id,external_channel_id,name,grouping_strategy) SELECT id,'channel','Retained channel','TEAMS_ROOT_REPLIES' FROM integrations");
            statement.executeUpdate("INSERT INTO cases(customer_id,integration_id,channel_id,provider,external_conversation_id) SELECT cu.id,i.id,ch.id,'TEAMS','channel' FROM customers cu,integrations i,channels ch");
            statement.executeUpdate("INSERT INTO messages(case_id,kind,author_user_id,body,inbound,delivery_status,correlation_id) SELECT c.id,'SUPPORT',u.id,'Accepted without provider ID',false,'SENT','upgrade-test' FROM cases c,users u");
        }
        String before=queryString("SELECT jsonb_build_object('message',to_jsonb(m),'case',to_jsonb(c))::text FROM messages m JOIN cases c ON c.id=m.case_id");
        var current=Flyway.configure().dataSource(POSTGRES.getJdbcUrl(),POSTGRES.getUsername(),POSTGRES.getPassword()).load();
        assertThat(current.migrate().migrationsExecuted).isEqualTo(39);current.validate();
        assertThat(queryString("SELECT jsonb_build_object('message',to_jsonb(m)-'words'-'mutation_revision'-'provider_mutated_at'-'sender_mode'-'sender_version'-'sender_identity_ref','case',to_jsonb(c)-'teams_conversation_mode')::text FROM messages m JOIN cases c ON c.id=m.case_id")).isEqualTo(before);
        assertThat(queryString("SELECT mode FROM user_inbox_preferences")).isEqualTo("SEPARATE_BY_PLATFORM");
        assertThat(queryInt("SELECT count(*) FROM message_mutation_targets")).isZero();
        assertThat(queryInt("SELECT count(*) FROM message_mutations")).isZero();
        assertThat(queryInt("SELECT count(*) FROM message_content_versions")).isZero();
        assertThat(queryInt("SELECT count(*) FROM messages WHERE mutation_revision=0 AND external_message_id IS NULL AND delivery_status='SENT'")).isEqualTo(1);
    }

    @Test
    void upgradesV61WithoutInventingAppearanceAndKeepsExistingPreferences() throws SQLException {
        cleanDatabase();
        Flyway.configure().dataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())
                .target("61").load().migrate();
        try (var connection = connection(); var statement = connection.createStatement()) {
            statement.executeUpdate("INSERT INTO users(email, display_name, role, active) VALUES ('appearance@example.test', 'Existing account', 'USER', TRUE)");
            statement.executeUpdate("INSERT INTO user_inbox_preferences(user_id, mode) SELECT id, 'SEPARATE_BY_PLATFORM' FROM users");
        }
        var current = Flyway.configure().dataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword()).load();
        assertThat(current.migrate().migrationsExecuted).isEqualTo(36);
        current.validate();
        assertThat(queryInt("SELECT count(*) FROM user_appearance_preferences")).isZero();
        assertThat(queryString("SELECT mode FROM user_inbox_preferences")).isEqualTo("SEPARATE_BY_PLATFORM");
        try (var connection = connection(); var statement = connection.createStatement()) {
            statement.executeUpdate("INSERT INTO user_appearance_preferences(user_id, look, mode) SELECT id, 'PRECISION', 'LIGHT' FROM users");
            statement.executeUpdate("DELETE FROM user_inbox_preferences");
            statement.executeUpdate("DELETE FROM users");
        }
        assertThat(queryInt("SELECT count(*) FROM user_appearance_preferences")).isZero();
    }

    @Test
    void upgradesV57WithUnifiedDefaultAndPreservesExistingAccountData() throws SQLException {
        cleanDatabase();
        Flyway.configure().dataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())
                .target("57").load().migrate();
        try (var connection = connection(); var statement = connection.createStatement()) {
            statement.executeUpdate("INSERT INTO users(email, display_name, role, active) VALUES ('existing@example.test', 'Existing account', 'USER', TRUE)");
        }
        var current = Flyway.configure().dataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword()).load();
        assertThat(current.migrate().migrationsExecuted).isEqualTo(40);
        current.validate();
        assertThat(queryString("SELECT display_name FROM users WHERE email='existing@example.test'")).isEqualTo("Existing account");
        assertThat(queryInt("SELECT count(*) FROM user_inbox_preferences")).isZero();
        try (var connection = connection(); var statement = connection.createStatement()) {
            statement.executeUpdate("INSERT INTO user_inbox_preferences(user_id, mode) SELECT id, 'SEPARATE_BY_PLATFORM' FROM users");
        }
        assertThat(queryInt("SELECT count(*) FROM outbox_events WHERE type='application.preferences_changed'")).isEqualTo(1);
    }

    @Test
    void upgradesV55AndSeedsOnlyCurrentDeadlinesWithoutRewritingSlaHistory() throws SQLException {
        cleanDatabase();
        var configuration = Flyway.configure().dataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        configuration.target("55").load().migrate();
        try (var connection = connection(); var statement = connection.createStatement()) {
            statement.executeUpdate("""
                    INSERT INTO integrations(provider, display_name, status, health)
                    VALUES ('SLACK', 'Existing integration', 'ENABLED', 'HEALTHY')
                    """);
            statement.executeUpdate("""
                    INSERT INTO channels(integration_id, external_channel_id, name, grouping_strategy)
                    SELECT id, 'C-backfill', 'Backfill', 'SLACK_ROOT_THREAD' FROM integrations
                    """);
            statement.executeUpdate("""
                    INSERT INTO cases(integration_id, channel_id, provider, external_conversation_id, external_thread_key,
                        status, waiting_until, resolved_at)
                    SELECT c.integration_id, c.id, 'SLACK', 'C-backfill', states.status, states.status, states.waiting, states.resolved
                    FROM channels c CROSS JOIN (VALUES
                        ('NEW', NULL::timestamptz, NULL::timestamptz),
                        ('WAITING_FOR_CUSTOMER', '2026-11-26T12:00:00Z'::timestamptz, NULL::timestamptz),
                        ('RESOLVED', NULL::timestamptz, '2026-11-26T11:00:00Z'::timestamptz)
                    ) states(status, waiting, resolved)
                    """);
            statement.executeUpdate("""
                    INSERT INTO case_sla(case_id, policy_id, first_response_started_at, first_response_due_at,
                        unclaimed_started_at, unclaimed_warning_at, unclaimed_breach_at, first_response_breached_at)
                    SELECT c.id, p.id, '2026-11-26T09:00:00Z', '2026-11-26T09:15:00Z',
                        '2026-11-26T09:00:00Z', '2026-11-26T09:05:00Z', '2026-11-26T09:15:00Z',
                        '2026-11-26T09:15:00Z'
                    FROM cases c CROSS JOIN sla_policies p WHERE p.active
                    """);
        }
        var current = Flyway.configure().dataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())
                .load();
        assertThat(current.migrate().migrationsExecuted).isEqualTo(42);
        current.validate();
        assertThat(queryInt("SELECT count(*) FROM case_operational_deadlines")).isEqualTo(2);
        assertThat(queryInt("SELECT count(*) FROM case_operational_deadlines WHERE kind = 'FRT' AND due_at = '2026-11-26T09:15:00Z'")).isOne();
        assertThat(queryInt("SELECT count(*) FROM case_operational_deadlines WHERE kind = 'FOLLOW_UP' AND due_at = '2026-11-26T12:00:00Z'")).isOne();
        assertThat(queryInt("SELECT count(*) FROM case_sla WHERE first_response_breached_at = first_response_due_at")).isEqualTo(3);
        assertThat(queryInt("SELECT customer_waiting_minutes FROM sla_policies WHERE active")).isEqualTo(1440);
    }

    @Test
    void upgradesV62PreservingExistingTelegramMappings() throws SQLException {
        cleanDatabase();
        var configuration = Flyway.configure()
                .dataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        configuration.target("62").load().migrate();
        try (var connection = connection(); var statement = connection.createStatement()) {
            statement.execute("""
                    WITH integration AS (
                        INSERT INTO integrations (provider, display_name, status)
                        VALUES ('TELEGRAM', 'Telegram legacy', 'ENABLED') RETURNING id
                    ), customer AS (
                        INSERT INTO customers (name) VALUES ('Legacy customer') RETURNING id
                    )
                    INSERT INTO channels (integration_id, external_channel_id, name, customer_id, grouping_strategy)
                    SELECT integration.id, '101', 'Legacy chat', customer.id, 'TELEGRAM_CHAT_ACTIVE_CASE'
                    FROM integration CROSS JOIN customer
                    """);
        }

        var current = configuration.target("63").load();
        assertThat(current.migrate().migrationsExecuted).isEqualTo(1);
        current.validate();
        assertThat(current.info().pending()).isEmpty();
        assertThat(queryBoolean("SELECT active AND NOT ignored AND monitoring_since IS NULL FROM channels")).isTrue();
    }

    @Test
    void upgradesV63WithoutCreatingOrAuthorizingTelegramAccounts() throws SQLException {
        cleanDatabase();
        var configuration = Flyway.configure()
                .dataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        configuration.target("63").load().migrate();
        var current = configuration.target("64").load();
        assertThat(current.migrate().migrationsExecuted).isEqualTo(1);
        current.validate();
        assertThat(current.info().pending()).isEmpty();
        assertThat(queryInt("SELECT count(*) FROM telegram_account_bindings")).isZero();
        assertThat(tableExists("telegram_account_delivery_parts")).isTrue();
        assertThat(tableExists("telegram_attachment_jobs")).isTrue();
    }

    @Test
    void upgradesV64AddingTelegramDocumentRecoveryAndReplyTargetsWithoutInventingData() throws SQLException {
        cleanDatabase();
        var configuration = Flyway.configure()
                .dataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        configuration.target("64").load().migrate();
        var current = configuration.target("66").load();
        assertThat(current.migrate().migrationsExecuted).isEqualTo(2);
        current.validate();
        assertThat(current.info().pending()).isEmpty();
        assertThat(queryInt("SELECT count(*) FROM message_mutation_targets")).isZero();
        assertThat(queryInt("SELECT count(*) FROM message_reply_targets")).isZero();
    }

    @Test
    void upgradesV66AddingTrigramMessageAndNoteSearchIndexes() throws SQLException {
        cleanDatabase();
        var configuration = Flyway.configure()
                .dataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        configuration.target("66").load().migrate();
        var current = configuration.target("67").load();
        assertThat(current.migrate().migrationsExecuted).isEqualTo(1);
        current.validate();
        assertThat(current.info().pending()).isEmpty();
        assertThat(queryInt("SELECT count(*) FROM pg_extension WHERE extname = 'pg_trgm'")).isEqualTo(1);
        assertThat(queryInt("SELECT count(*) FROM pg_indexes WHERE indexname IN "
                + "('idx_messages_body_search', 'idx_case_internal_notes_body_search')")).isEqualTo(2);
    }

    @Test
    void cleanDatabaseMigratesBeforeContextStartAndSecondStartIsIdempotent() throws Exception {
        cleanDatabase();
        assertThat(tableExists("flyway_schema_history")).isFalse();

        int historyRowsAfterFirstStart;
        try (ConfigurableApplicationContext first = startApplication()) {
            Flyway flyway = first.getBean(Flyway.class);

            flyway.validate();
            assertThat(first.getEnvironment().getProperty("spring.jpa.hibernate.ddl-auto"))
                    .isEqualTo("validate");
            assertThat(queryString("SHOW server_version")).startsWith("18.");
            assertThat(tableExists("flyway_schema_history")).isTrue();
            assertThat(queryInt("SELECT COUNT(*) FROM flyway_schema_history "
                    + "WHERE success AND version = '1'"))
                    .isEqualTo(1);
            historyRowsAfterFirstStart = queryInt(
                    "SELECT COUNT(*) FROM flyway_schema_history WHERE success");
            assertThat(historyRowsAfterFirstStart).isPositive();
            assertThat(flyway.info().pending()).isEmpty();
        }

        try (ConfigurableApplicationContext second = startApplication()) {
            Flyway flyway = second.getBean(Flyway.class);
            flyway.validate();
            assertThat(flyway.info().pending()).isEmpty();
        }

        assertThat(queryInt("SELECT COUNT(*) FROM flyway_schema_history WHERE success"))
                .isEqualTo(historyRowsAfterFirstStart);
    }

    @Test
    void upgradesAPreviousCommittedMigrationSnapshotWithoutChecksumOrPendingMigrations()
            throws Exception {
        cleanDatabase();
        Path snapshot = Files.createTempDirectory("usi-flyway-v1-snapshot-");
        try {
            Path baseline = Path.of(Objects.requireNonNull(
                    PostgresFlywayLifecycleIntegrationTests.class
                            .getClassLoader()
                            .getResource("db/migration/V1__baseline.sql"))
                    .toURI());
            Files.copy(baseline, snapshot.resolve("V1__baseline.sql"));

            Flyway.configure()
                    .dataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())
                    .locations("filesystem:" + snapshot.toAbsolutePath())
                    .load()
                    .migrate();
            assertThat(queryInt("SELECT COUNT(*) FROM flyway_schema_history "
                    + "WHERE success AND version = '1'"))
                    .isEqualTo(1);

            Flyway current = Flyway.configure()
                    .dataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())
                    .locations("classpath:db/migration")
                    .load();
            current.migrate();
            current.validate();

            assertThat(current.info().pending()).isEmpty();
            assertThat(queryInt("SELECT COUNT(*) FROM flyway_schema_history WHERE success"))
                    .isGreaterThan(1);
            assertThat(tableExists("inbound_events")).isTrue();
        } finally {
            deleteRecursively(snapshot);
        }
    }

    @Test
    void upgradesCaseAttachmentDeliveryFromV42() throws SQLException {
        cleanDatabase();
        Flyway.configure().dataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())
                .target("42").load().migrate();
        assertThat(tableExists("slack_outbound_uploads")).isFalse();
        Flyway current = Flyway.configure().dataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())
                .target("43").load();
        assertThat(current.migrate().migrationsExecuted).isEqualTo(1);
        current.validate();
        assertThat(tableExists("slack_outbound_uploads")).isTrue();
    }

    @Test
    void upgradesAttachmentQueueFromV43() throws SQLException {
        cleanDatabase();
        Flyway.configure().dataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())
                .target("43").load().migrate();
        Flyway current = Flyway.configure().dataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())
                .target("44").load();
        assertThat(current.migrate().migrationsExecuted).isEqualTo(1);
        current.validate();
        assertThat(queryInt("SELECT count(*) FROM information_schema.columns WHERE table_name = 'attachments'"
                + " AND column_name = 'slack_ingest_pending'")).isEqualTo(1);
    }

    @Test
    void upgradesFromV44WithPrivateSnoozeHistory() throws SQLException {
        cleanDatabase();
        Flyway.configure().dataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())
                .target("44").load().migrate();
        assertThat(tableExists("case_snooze_history")).isFalse();
        Flyway current = Flyway.configure().dataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())
                .target("45").load();
        assertThat(current.migrate().migrationsExecuted).isEqualTo(1);
        current.validate();
        assertThat(tableExists("case_snooze_history")).isTrue();
    }

    @Test
    void upgradesFromV45ToInternalNotesAndRetainsExistingUsers() throws SQLException {
        cleanDatabase();
        Flyway.configure().dataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())
                .target("45").load().migrate();
        assertThat(tableExists("case_internal_notes")).isFalse();
        try (Connection connection = connection(); var statement = connection.createStatement()) {
            statement.executeUpdate("""
                    INSERT INTO users (email, display_name, role, active)
                    VALUES ('note-upgrade@example.test', 'Existing user', 'USER', TRUE)
                    """);
        }

        Flyway current = Flyway.configure().dataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())
                .target("46").load();
        assertThat(current.migrate().migrationsExecuted).isEqualTo(1);
        current.validate();
        assertThat(tableExists("case_internal_notes")).isTrue();
        assertThat(queryBoolean("SELECT to_regclass('public.idx_case_internal_notes_history') IS NOT NULL")).isTrue();
        assertThat(queryString("SELECT display_name FROM users WHERE email = 'note-upgrade@example.test'"))
                .isEqualTo("Existing user");
    }

    @Test
    void addsCanonicalWorkflowProjectionToV46() throws SQLException {
        cleanDatabase();
        Flyway.configure().dataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())
                .target("46").load().migrate();
        Flyway current = Flyway.configure().dataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())
                .target("47").load();
        assertThat(current.migrate().migrationsExecuted).isEqualTo(1);
        current.validate();
        assertThat(queryString("""
                SELECT is_generated FROM information_schema.columns
                WHERE table_schema = 'public' AND table_name = 'cases' AND column_name = 'workflow_status'
                """)).isEqualTo("ALWAYS");
        assertThat(tableExists("case_internal_notes")).isTrue();
    }

    @Test
    void upgradesV47ForOwnedWaitingAndDurableReplyIntent() throws SQLException {
        cleanDatabase();
        Flyway.configure().dataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())
                .target("47").load().migrate();
        Flyway current = Flyway.configure().dataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())
                .target("48").load();
        assertThat(current.migrate().migrationsExecuted).isEqualTo(1);
        current.validate();
        assertThat(queryInt("""
                SELECT count(*) FROM information_schema.columns
                WHERE table_name = 'messages' AND column_name = 'reply_wait_case_version'
                """)).isEqualTo(1);
    }

    private static ConfigurableApplicationContext startApplication() {
        return new SpringApplicationBuilder(UsiApiApplication.class)
                .profiles("test")
                .run(
                        "--server.port=0",
                        "--spring.datasource.url=" + POSTGRES.getJdbcUrl(),
                        "--spring.datasource.username=" + POSTGRES.getUsername(),
                        "--spring.datasource.password=" + POSTGRES.getPassword(),
                        "--spring.datasource.driver-class-name=" + POSTGRES.getDriverClassName(),
                        "--spring.flyway.enabled=true",
                        "--spring.jpa.hibernate.ddl-auto=validate");
    }

    private static void cleanDatabase() {
        Flyway.configure()
                .dataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())
                .cleanDisabled(false)
                .load()
                .clean();
    }

    private static boolean tableExists(String tableName) throws SQLException {
        return queryBoolean("SELECT to_regclass('public." + tableName + "') IS NOT NULL");
    }

    private static boolean queryBoolean(String sql) throws SQLException {
        try (Connection connection = connection();
             var statement = connection.createStatement();
             ResultSet result = statement.executeQuery(sql)) {
            result.next();
            return result.getBoolean(1);
        }
    }

    private static int queryInt(String sql) throws SQLException {
        try (Connection connection = connection();
             var statement = connection.createStatement();
             ResultSet result = statement.executeQuery(sql)) {
            result.next();
            return result.getInt(1);
        }
    }

    private static String queryString(String sql) throws SQLException {
        try (Connection connection = connection();
             var statement = connection.createStatement();
             ResultSet result = statement.executeQuery(sql)) {
            result.next();
            return result.getString(1);
        }
    }

    private static Connection connection() throws SQLException {
        return DriverManager.getConnection(
                POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
    }

    private static void deleteRecursively(Path directory) throws Exception {
        try (var paths = Files.walk(directory)) {
            paths.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (Exception exception) {
                    throw new IllegalStateException(exception);
                }
            });
        }
    }
}
