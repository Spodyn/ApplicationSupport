package com.unifiedsupportinbox.integration.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.unifiedsupportinbox.UsiApiApplication;
import com.unifiedsupportinbox.integration.IntegrationHealth;
import com.unifiedsupportinbox.integration.IntegrationConnectionTester;
import com.unifiedsupportinbox.integration.IntegrationProvider;
import com.unifiedsupportinbox.integration.IntegrationStatus;
import com.unifiedsupportinbox.testing.TestInfrastructure;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.LoggerFactory;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.HttpCookie;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.testcontainers.postgresql.PostgreSQLContainer;

@Tag("integration")
class IntegrationIntegrationTests {

    private static final PostgreSQLContainer POSTGRES = TestInfrastructure.postgres();
    private static ConfigurableApplicationContext context;
    private static JdbcTemplate jdbc;
    private static PasswordEncoder encoder;
    private static IntegrationRepository integrations;
    private static FakeConnectionTester connectionTester;
    private static URI baseUri;

    // Synthetic fake OAuth provider; it starts with the class, before the application reads its properties.
    private static final String SLACK_USER_TOKEN = "xoxp" + "-synthetic-support-account-token";
    private static final String SLACK_RENEWED_TOKEN = "xoxp" + "-synthetic-renewed-account-token";
    private static final String TEAMS_ACCESS_TOKEN = "test-only-graph-access-token";
    private static final String TEAMS_REFRESH_TOKEN = "test-only-graph-refresh-token";
    private static final String CLIENT_SECRET = "test-only-oauth-client-secret";
    private static final String SLACK_WORKSPACE = "T0OAUTH1";
    private static final String TEAMS_TENANT = "tenant-oauth-1";
    private static final List<String> providerRequests = new CopyOnWriteArrayList<>();
    private static volatile String slackReturnedTeam = SLACK_WORKSPACE;
    private static volatile String slackReturnedAccess = SLACK_USER_TOKEN;
    private static volatile String teamsReturnedTenant = TEAMS_TENANT;
    // Scenario switch of the fake Teams token endpoint: "DEFAULT" returns an id_token signed by the in-memory key,
    // "UNTRUSTED" returns an explicitly unverifiable one (alg "none", no signature) with the expected tenant.
    private static volatile String teamsIdTokenScenario = "DEFAULT";
    private static final String TEAMS_KEY_ID = "synthetic-teams-key-1";
    private static final java.security.KeyPair TEAMS_SIGNING_KEYS = generateSigningKeys();
    private static final HttpServer OAUTH_PROVIDER = startOauthProvider();

    @BeforeAll
    static void startApplication() {
        POSTGRES.start();
        context = new SpringApplicationBuilder(UsiApiApplication.class, FakeConnectionTesterConfiguration.class)
                .profiles("test")
                .run(
                        "--server.port=0",
                        "--spring.datasource.url=" + POSTGRES.getJdbcUrl(),
                        "--spring.datasource.username=" + POSTGRES.getUsername(),
                        "--spring.datasource.password=" + POSTGRES.getPassword(),
                        "--spring.datasource.driver-class-name=" + POSTGRES.getDriverClassName(),
                        "--spring.flyway.enabled=true",
                        "--spring.jpa.hibernate.ddl-auto=validate",
                        "--spring.session.jdbc.initialize-schema=never",
                        "--usi.bootstrap-admin.enabled=false",
                        // The fake takes the place of the real Telegram tester.
                        "--spring.main.allow-bean-definition-overriding=true");
        jdbc = context.getBean(JdbcTemplate.class);
        encoder = context.getBean("bootstrapAdminPasswordEncoder", PasswordEncoder.class);
        integrations = context.getBean(IntegrationRepository.class);
        connectionTester = context.getBean(FakeConnectionTester.class);
        Integer port = context.getEnvironment().getProperty("local.server.port", Integer.class);
        baseUri = URI.create("http://127.0.0.1:" + port);
    }

    @AfterAll
    static void stopApplication() {
        if (context != null) context.close();
        POSTGRES.stop();
    }

    @BeforeEach
    void resetState() {
        jdbc.update("DELETE FROM integrations");
        jdbc.update("DELETE FROM user_permissions");
        jdbc.update("DELETE FROM spring_session_attributes");
        jdbc.update("DELETE FROM spring_session");
        jdbc.update("DELETE FROM idempotency_keys");
        jdbc.update("UPDATE bootstrap_admin_state SET consumed = FALSE, consumed_at = NULL, admin_user_id = NULL WHERE id = 1");
        jdbc.update("DELETE FROM users");
        connectionTester.reset();
    }

    @Test
    void adminListAndDetailExposeCommonModelWithoutSecretMaterial() throws Exception {
        UUID integrationId = integrations.create(
                IntegrationProvider.SLACK,
                "Acme Slack",
                IntegrationStatus.ENABLED,
                IntegrationHealth.HEALTHY,
                "T12345",
                "Acme Workspace",
                "vault://integrations/slack/acme",
                "{\"scope\":\"support\"}")
                .id();

        createUser("admin@example.com", "ADMIN");
        CookieManager cookies = login("admin@example.com");

        HttpResponse<String> listed = get(client(cookies), "/api/v1/admin/integrations");
        assertThat(listed.statusCode()).isEqualTo(200);
        assertThat(listed.body())
                .contains("\"provider\":\"SLACK\"")
                .contains("\"status\":\"ENABLED\"")
                .contains("\"health\":\"HEALTHY\"")
                .contains("\"workspaceExternalId\":\"T12345\"")
                .contains("\"secretConfigured\":true")
                .doesNotContain("vault://integrations/slack/acme")
                .doesNotContain("secretRef")
                .doesNotContain("configJson");

        HttpResponse<String> detail = get(client(cookies), "/api/v1/admin/integrations/" + integrationId);
        assertThat(detail.statusCode()).isEqualTo(200);
        assertThat(detail.body())
                .contains("\"id\":\"" + integrationId + "\"")
                .contains("\"workspaceName\":\"Acme Workspace\"")
                .doesNotContain("vault://integrations/slack/acme");
    }

    @Test
    void activeWorkspaceMappingIsUniqueAndProviderIsValidated() {
        integrations.create(
                IntegrationProvider.SLACK,
                "Primary Teams",
                IntegrationStatus.ENABLED,
                IntegrationHealth.UNKNOWN,
                "tenant-42",
                "Acme Tenant",
                null,
                "{}");

        assertThatThrownBy(() -> integrations.create(
                IntegrationProvider.SLACK,
                "Duplicate Teams",
                IntegrationStatus.CONFIGURING,
                IntegrationHealth.UNKNOWN,
                "tenant-42",
                "Duplicate",
                null,
                "{}"))
                .isInstanceOf(DataIntegrityViolationException.class);

        IntegrationRecord disabled = integrations.create(
                IntegrationProvider.SLACK,
                "Historical Teams",
                IntegrationStatus.DISABLED,
                IntegrationHealth.UNAVAILABLE,
                "tenant-42",
                "Historical",
                null,
                "{}");
        assertThat(disabled.status()).isEqualTo(IntegrationStatus.DISABLED);
        assertThatThrownBy(() -> integrations.updateStatus(disabled.id(), IntegrationStatus.ENABLED))
                .isInstanceOf(DataIntegrityViolationException.class);

        assertThatThrownBy(() -> jdbc.update("""
                INSERT INTO integrations (provider, display_name, status, health, config_json)
                VALUES ('SMS', 'Unsupported', 'CONFIGURING', 'UNKNOWN', '{}'::jsonb)
                """))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void statusAndHealthTransitionsStayIndependent() {
        IntegrationRecord created = integrations.create(
                IntegrationProvider.TELEGRAM,
                "Support Bot",
                IntegrationStatus.CONFIGURING,
                IntegrationHealth.UNKNOWN,
                "bot-123",
                "@support_bot",
                "config://telegram/support",
                "{}");

        IntegrationRecord enabled = integrations.updateStatus(created.id(), IntegrationStatus.ENABLED);
        assertThat(enabled.status()).isEqualTo(IntegrationStatus.ENABLED);
        assertThat(enabled.health()).isEqualTo(IntegrationHealth.UNKNOWN);

        Instant eventAt = Instant.parse("2026-08-29T05:00:00Z");
        IntegrationRecord healthy = integrations.updateHealth(
                created.id(), IntegrationHealth.HEALTHY, eventAt, null);
        assertThat(healthy.status()).isEqualTo(IntegrationStatus.ENABLED);
        assertThat(healthy.health()).isEqualTo(IntegrationHealth.HEALTHY);
        assertThat(healthy.lastEventAt()).isEqualTo(eventAt);

        IntegrationRecord disabled = integrations.updateStatus(created.id(), IntegrationStatus.DISABLED);
        assertThat(disabled.health()).isEqualTo(IntegrationHealth.HEALTHY);
    }

    @Test
    void adminCanEnableAndDisableIntegrationThroughCommonStatusEndpoint() throws Exception {
        IntegrationRecord integration = integrations.create(
                IntegrationProvider.SLACK,
                "Acme Slack",
                IntegrationStatus.CONFIGURING,
                IntegrationHealth.UNKNOWN,
                "T-status",
                "Acme",
                "configured-secret-ref",
                "{}");
        createUser("status-admin@example.com", "ADMIN");
        CookieManager cookies = login("status-admin@example.com");

        HttpResponse<String> enabled = mutate(
                cookies,
                "PATCH",
                "/api/v1/admin/integrations/" + integration.id() + "/status",
                "{\"status\":\"ENABLED\"}");
        assertThat(enabled.statusCode()).isEqualTo(200);
        assertThat(enabled.body())
                .contains("\"status\":\"ENABLED\"")
                .contains("\"secretConfigured\":true")
                .doesNotContain("configured-secret-ref");

        HttpResponse<String> disabled = mutate(
                cookies,
                "PATCH",
                "/api/v1/admin/integrations/" + integration.id() + "/status",
                "{\"status\":\"DISABLED\"}");
        assertThat(disabled.statusCode()).isEqualTo(200);
        assertThat(disabled.body()).contains("\"status\":\"DISABLED\"");

        HttpResponse<String> configuring = mutate(
                cookies,
                "PATCH",
                "/api/v1/admin/integrations/" + integration.id() + "/status",
                "{\"status\":\"CONFIGURING\"}");
        assertThat(configuring.statusCode()).isEqualTo(400);
        assertThat(integrations.findById(integration.id()).orElseThrow().status())
                .isEqualTo(IntegrationStatus.DISABLED);
    }

    @Test
    void integrationStatusMutationRequiresManageIntegrationsPermission() throws Exception {
        IntegrationRecord integration = integrations.create(
                IntegrationProvider.TELEGRAM,
                "Telegram",
                IntegrationStatus.CONFIGURING,
                IntegrationHealth.UNKNOWN,
                "bot-status",
                "@bot",
                "configured-secret-ref",
                "{}");
        createUser("status-user@example.com", "USER");
        CookieManager plainUser = login("status-user@example.com");

        HttpResponse<String> denied = mutate(
                plainUser,
                "PATCH",
                "/api/v1/admin/integrations/" + integration.id() + "/status",
                "{\"status\":\"ENABLED\"}");
        assertThat(denied.statusCode()).isEqualTo(403);
        assertThat(integrations.findById(integration.id()).orElseThrow().status())
                .isEqualTo(IntegrationStatus.CONFIGURING);

        UUID delegatedUserId = createUser("delegated-status-user@example.com", "USER");
        jdbc.update(
                "INSERT INTO user_permissions (user_id, permission_code) VALUES (?, 'manage_integrations')",
                delegatedUserId);
        CookieManager delegatedUser = login("delegated-status-user@example.com");

        HttpResponse<String> delegatedDenied = mutate(
                delegatedUser,
                "PATCH",
                "/api/v1/admin/integrations/" + integration.id() + "/status",
                "{\"status\":\"ENABLED\"}");
        assertThat(delegatedDenied.statusCode()).isEqualTo(403);
        assertThat(integrations.findById(integration.id()).orElseThrow().status())
                .isEqualTo(IntegrationStatus.CONFIGURING);
    }

    @Test
    void integrationCannotBeEnabledBeforeCredentialsAreConfigured() throws Exception {
        IntegrationRecord integration = integrations.create(
                IntegrationProvider.TEAMS,
                "Teams without credentials",
                IntegrationStatus.CONFIGURING,
                IntegrationHealth.UNKNOWN,
                "tenant-without-credentials",
                "Acme",
                null,
                "{}");
        createUser("credential-admin@example.com", "ADMIN");
        CookieManager cookies = login("credential-admin@example.com");

        HttpResponse<String> response = mutate(
                cookies,
                "PATCH",
                "/api/v1/admin/integrations/" + integration.id() + "/status",
                "{\"status\":\"ENABLED\"}");

        assertThat(response.statusCode()).isEqualTo(400);
        assertThat(response.body()).contains("credentials must be configured");
        assertThat(integrations.findById(integration.id()).orElseThrow().status())
                .isEqualTo(IntegrationStatus.CONFIGURING);
    }

    @Test
    void integrationReadRoutesRequireAdminRoleAndManageIntegrationsPermission() throws Exception {
        integrations.create(
                IntegrationProvider.SLACK,
                "Acme Slack",
                IntegrationStatus.ENABLED,
                IntegrationHealth.HEALTHY,
                "T123",
                "Acme",
                null,
                "{}");

        CookieManager anonymous = new CookieManager(null, CookiePolicy.ACCEPT_ALL);
        primeCsrf(client(anonymous), anonymous);
        assertThat(get(client(anonymous), "/api/v1/admin/integrations").statusCode()).isEqualTo(401);

        createUser("plain-user@example.com", "USER");
        CookieManager plainUser = login("plain-user@example.com");
        HttpResponse<String> denied = get(client(plainUser), "/api/v1/admin/integrations");
        assertThat(denied.statusCode()).isEqualTo(403);
        assertThat(denied.body()).contains("\"code\":\"ACCESS_DENIED\"");

        UUID restrictedAdmin = createUser("delegated@example.com", "CUSTOM");
        jdbc.update("DELETE FROM user_permissions WHERE user_id = ?", restrictedAdmin);
        CookieManager delegated = login("delegated@example.com");
        assertThat(get(client(delegated), "/api/v1/admin/integrations").statusCode()).isEqualTo(403);

        createUser("admin@example.com", "ADMIN");
        CookieManager admin = login("admin@example.com");
        assertThat(get(client(admin), "/api/v1/admin/integrations").statusCode()).isEqualTo(200);
    }

    @Test
    void testConnectionUpdatesOnlySanitizedHealthAndPreservesLastEvent() throws Exception {
        Instant eventAt = Instant.parse("2026-09-24T20:00:00Z");
        IntegrationRecord integration = integrations.create(
                IntegrationProvider.TELEGRAM, "Acme Telegram", IntegrationStatus.ENABLED, IntegrationHealth.UNKNOWN,
                "T123", "Acme", "test-secret", "{}");
        integrations.updateHealth(integration.id(), IntegrationHealth.DEGRADED, eventAt, "OLD_ERROR");
        createUser("admin@example.com", "ADMIN");
        CookieManager cookies = login("admin@example.com");

        connectionTester.result(IntegrationConnectionTester.Result.success());
        HttpResponse<String> success = mutate(cookies, "POST", "/api/v1/admin/integrations/" + integration.id() + "/test", null);
        assertThat(success.statusCode()).isEqualTo(200);
        assertThat(success.body()).contains("\"outcome\":\"SUCCESS\"").contains("\"health\":\"HEALTHY\"");
        assertThat(connectionTester.calledInsideTransaction()).isFalse();
        assertThat(integrations.findById(integration.id()).orElseThrow().lastEventAt()).isEqualTo(eventAt);

        connectionTester.result(IntegrationConnectionTester.Result.timeout());
        assertThat(mutate(cookies, "POST", "/api/v1/admin/integrations/" + integration.id() + "/test", null).body())
                .contains("\"outcome\":\"TIMEOUT\"").contains("\"health\":\"DEGRADED\"")
                .contains("TEST_CONNECTION_TIMEOUT");

        connectionTester.result(IntegrationConnectionTester.Result.unauthorized());
        assertThat(mutate(cookies, "POST", "/api/v1/admin/integrations/" + integration.id() + "/test", null).body())
                .contains("\"outcome\":\"UNAUTHORIZED\"").contains("\"health\":\"UNAVAILABLE\"")
                .contains("PROVIDER_UNAUTHORIZED").doesNotContain("test-secret");

        connectionTester.result(new IntegrationConnectionTester.Result(
                IntegrationConnectionTester.Outcome.UNAVAILABLE, "token-should-not-persist"));
        assertThat(mutate(cookies, "POST", "/api/v1/admin/integrations/" + integration.id() + "/test", null).body())
                .contains("\"outcome\":\"UNAVAILABLE\"").contains("PROVIDER_UNAVAILABLE")
                .doesNotContain("token-should-not-persist");
    }

    @Test
    void senderModeDefaultsToBotForSlackAndTeamsWithoutSecretsOrChannelFields() throws Exception {
        integrations.create(
                IntegrationProvider.SLACK, "Acme Slack", IntegrationStatus.ENABLED, IntegrationHealth.HEALTHY,
                "T12345", "Acme Workspace", "vault://integrations/slack/acme", "{\"scope\":\"support\"}");
        integrations.create(IntegrationProvider.TEAMS, "Acme Teams", IntegrationStatus.ENABLED, IntegrationHealth.HEALTHY,
                "tenant-42", "Acme Tenant", "vault://integrations/teams/acme", "{}");
        createUser("sender-1@example.com", "ADMIN");
        CookieManager admin = login("sender-1@example.com");

        for (String provider : new String[] {"SLACK", "TEAMS"}) {
            assertThat(get(client(admin), "/api/v1/admin/integrations/sender-mode/" + provider).body())
                    .contains("\"provider\":\"" + provider + "\"").contains("\"mode\":\"BOT\"");
            HttpResponse<String> response = get(client(admin), senderModePath(provider));

            assertThat(response.statusCode()).as(provider).isEqualTo(200);
            assertThat(response.body())
                    .contains("\"provider\":\"" + provider + "\"")
                    .contains("\"mode\":\"BOT\"")
                    .containsPattern("\"version\":\\d+")
                    .contains("\"supportAccountReady\":false")
                    .doesNotContain("vault://integrations/slack/acme")
                    .doesNotContain("secretRef")
                    .doesNotContain("token")
                    .doesNotContain("channel")
                    .doesNotContain("customerId");
        }
    }

    @Test
    void senderModeReadRequiresAdminRoleAndManageIntegrationsAndRejectsOtherProviders() throws Exception {
        CookieManager anonymous = new CookieManager(null, CookiePolicy.ACCEPT_ALL);
        primeCsrf(client(anonymous), anonymous);
        assertThat(get(client(anonymous), "/api/v1/admin/integrations/sender-mode/SLACK").statusCode()).isEqualTo(401);

        createUser("plain-user@example.com", "USER");
        HttpResponse<String> plain = get(client(login("plain-user@example.com")),
                "/api/v1/admin/integrations/sender-mode/SLACK");
        assertThat(plain.statusCode()).isEqualTo(403);
        assertThat(plain.body()).contains("\"code\":\"ACCESS_DENIED\"").doesNotContain("\"mode\"");

        UUID delegatedUser = createUser("delegated-user@example.com", "USER");
        jdbc.update("INSERT INTO user_permissions (user_id, permission_code) VALUES (?, 'manage_integrations')",
                delegatedUser);
        assertThat(get(client(login("delegated-user@example.com")),
                "/api/v1/admin/integrations/sender-mode/TEAMS").statusCode()).isEqualTo(403);

        UUID restrictedAdmin = createUser("restricted-admin@example.com", "CUSTOM");
        jdbc.update("DELETE FROM user_permissions WHERE user_id = ?", restrictedAdmin);
        assertThat(get(client(login("restricted-admin@example.com")),
                "/api/v1/admin/integrations/sender-mode/TEAMS").statusCode()).isEqualTo(403);

        createUser("sender-2@example.com", "ADMIN");
        CookieManager admin = login("sender-2@example.com");
        assertThat(get(client(admin), "/api/v1/admin/integrations/sender-mode/TELEGRAM").statusCode()).isEqualTo(400);
        assertThat(get(client(admin), "/api/v1/admin/integrations/sender-mode/SMS").statusCode()).isEqualTo(400);
    }

    @Test
    void senderModeStoresPerProviderConfigurationWithoutChannelOrCustomerAndKeepsExistingIntegrationApi() throws Exception {
        IntegrationRecord bot = integrations.create(
                IntegrationProvider.TEAMS, "Acme Teams", IntegrationStatus.ENABLED, IntegrationHealth.HEALTHY,
                "tenant-42", "Acme Tenant", "vault://integrations/teams/acme", "{}");
        createUser("sender-3@example.com", "ADMIN");
        CookieManager admin = login("sender-3@example.com");

        HttpResponse<String> senderMode = get(client(admin), senderModePath("TEAMS"));
        assertThat(senderMode.statusCode()).isEqualTo(200);

        java.util.List<String> columns = jdbc.queryForList("""
                SELECT column_name FROM information_schema.columns
                WHERE table_schema = current_schema() AND table_name = 'integration_senders'
                """, String.class);
        assertThat(columns).contains("integration_id", "mode", "version")
                .doesNotContain("channel_id", "customer_id");

        IntegrationRecord unchanged = integrations.findById(bot.id()).orElseThrow();
        assertThat(unchanged.status()).isEqualTo(IntegrationStatus.ENABLED);
        assertThat(unchanged.health()).isEqualTo(IntegrationHealth.HEALTHY);
        HttpResponse<String> detail = get(client(admin), "/api/v1/admin/integrations/" + bot.id());
        assertThat(detail.statusCode()).isEqualTo(200);
        assertThat(detail.body()).contains("\"provider\":\"TEAMS\"").contains("\"secretConfigured\":true");
    }

    @Test
    void slackSupportAccountStartUsesUserScopeWithoutPkceAndExposesNoSecret() throws Exception {
        prepareOauthFixture();
        integrations.create(IntegrationProvider.SLACK, "Acme Slack", IntegrationStatus.ENABLED,
                IntegrationHealth.HEALTHY, SLACK_WORKSPACE, "Acme", "bot-secret-ref", "{}");
        createUser("oauth-slack-start@example.com", "ADMIN");
        CookieManager admin = login("oauth-slack-start@example.com");

        HttpResponse<String> start = mutate(admin, "POST", oauthPath("SLACK", "/oauth/start"), null);

        assertThat(start.statusCode()).isEqualTo(200);
        URI authorize = URI.create(jsonString(start.body(), "authorizeUrl"));
        assertThat(authorize.getHost()).isEqualTo("slack.com");
        assertThat(queryParam(authorize, "user_scope")).isEqualTo("chat:write,files:write");
        assertThat(queryParam(authorize, "client_id")).isEqualTo("1111.2222");
        assertThat(queryParam(authorize, "redirect_uri")).isEqualTo("https://usi.example.test"
                + "/api/v1/admin/integrations/sender-mode/SLACK/support-account/oauth/callback");
        assertThat(queryParam(authorize, "state")).hasSizeGreaterThanOrEqualTo(32);
        assertThat(authorize.getRawQuery()).doesNotContain("code_challenge");
        assertThat(start.body()).doesNotContain(CLIENT_SECRET).doesNotContain("bot-secret-ref");
    }

    @Test
    void slackCallbackStoresEncryptedUserTokenKeepsBotUntouchedAndLogsNoSecret() throws Exception {
        prepareOauthFixture();
        IntegrationRecord bot = integrations.create(IntegrationProvider.SLACK, "Acme Slack", IntegrationStatus.ENABLED,
                IntegrationHealth.HEALTHY, SLACK_WORKSPACE, "Acme", "bot-secret-ref", "{}");
        createUser("oauth-slack-connect@example.com", "ADMIN");
        CookieManager admin = login("oauth-slack-connect@example.com");
        Logger root = (Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
        ListAppender<ILoggingEvent> logs = new ListAppender<>();
        logs.start();
        root.addAppender(logs);
        try {
            String state = queryParam(startAuthorizeUri(admin, "SLACK"), "state");

            HttpResponse<String> callback = callback(admin, "SLACK", "synthetic-code", state);

            assertThat(callback.statusCode()).isIn(302, 303);
            assertThat(callback.headers().firstValue("Location").orElse("")).contains("connected");
            assertThat(providerRequests).singleElement().asString().contains("code=synthetic-code");
            assertThat(storedCredentials()).hasSize(1).allSatisfy(ciphertext ->
                    assertThat(ciphertext).doesNotContain(SLACK_USER_TOKEN).doesNotContain(CLIENT_SECRET));
            HttpResponse<String> mode = get(client(admin), senderModePath("SLACK"));
            assertThat(mode.body()).contains("\"mode\":\"BOT\"").contains("\"supportAccountReady\":true")
                    .doesNotContain(SLACK_USER_TOKEN).doesNotContain("synthetic-code");
            IntegrationRecord unchanged = integrations.findById(bot.id()).orElseThrow();
            assertThat(jdbc.queryForObject("SELECT secret_ref FROM integrations WHERE id = ?", String.class, bot.id()))
                    .isEqualTo("bot-secret-ref");
            assertThat(unchanged.status()).isEqualTo(IntegrationStatus.ENABLED);
            assertThat(get(client(admin), "/api/v1/admin/integrations/" + bot.id()).body())
                    .doesNotContain(SLACK_USER_TOKEN);
        } finally {
            root.detachAppender(logs);
        }
        assertThat(logs.list).extracting(ILoggingEvent::getFormattedMessage)
                .noneMatch(message -> message.contains(SLACK_USER_TOKEN) || message.contains(CLIENT_SECRET)
                        || message.contains("synthetic-code"));
    }

    @Test
    void oauthStateIsSingleUseBoundToSessionAndPlatformAndStoresNothingOnMismatch() throws Exception {
        prepareOauthFixture();
        integrations.create(IntegrationProvider.SLACK, "Acme Slack", IntegrationStatus.ENABLED,
                IntegrationHealth.HEALTHY, SLACK_WORKSPACE, "Acme", "bot-secret-ref", "{}");
        integrations.create(IntegrationProvider.TEAMS, "Acme Teams", IntegrationStatus.ENABLED,
                IntegrationHealth.HEALTHY, TEAMS_TENANT, "Acme", null, "{}");
        createUser("oauth-state-1@example.com", "ADMIN");
        createUser("oauth-state-2@example.com", "ADMIN");
        CookieManager first = login("oauth-state-1@example.com");
        CookieManager second = login("oauth-state-2@example.com");

        String slackState = queryParam(startAuthorizeUri(first, "SLACK"), "state");
        assertThat(callback(second, "SLACK", "synthetic-code", slackState).headers().firstValue("Location").orElse(""))
                .contains("reason=STATE_MISMATCH");
        assertThat(callback(first, "TEAMS", "synthetic-code", slackState).headers().firstValue("Location").orElse(""))
                .contains("reason=STATE_MISMATCH");
        assertThat(callback(first, "SLACK", "synthetic-code", "forged-state").headers().firstValue("Location").orElse(""))
                .contains("reason=STATE_MISMATCH");
        assertThat(providerRequests).isEmpty();
        assertThat(storedCredentials()).isEmpty();

        assertThat(callback(first, "SLACK", "synthetic-code", slackState).headers().firstValue("Location").orElse(""))
                .contains("connected");
        assertThat(callback(first, "SLACK", "synthetic-code", slackState).headers().firstValue("Location").orElse(""))
                .contains("reason=STATE_MISMATCH");
        assertThat(providerRequests).hasSize(1);
        assertThat(storedCredentials()).hasSize(1);
    }

    @Test
    void slackWorkspaceMismatchProviderErrorAndConsentDenialStoreNoCredential() throws Exception {
        prepareOauthFixture();
        integrations.create(IntegrationProvider.SLACK, "Acme Slack", IntegrationStatus.ENABLED,
                IntegrationHealth.HEALTHY, SLACK_WORKSPACE, "Acme", "bot-secret-ref", "{}");
        createUser("oauth-slack-reject@example.com", "ADMIN");
        CookieManager admin = login("oauth-slack-reject@example.com");

        slackReturnedTeam = "T0OTHER9";
        String foreign = queryParam(startAuthorizeUri(admin, "SLACK"), "state");
        assertThat(callback(admin, "SLACK", "synthetic-code", foreign).headers().firstValue("Location").orElse(""))
                .contains("reason=WORKSPACE_MISMATCH");

        String rejected = queryParam(startAuthorizeUri(admin, "SLACK"), "state");
        assertThat(callback(admin, "SLACK", "rejected-code", rejected).headers().firstValue("Location").orElse(""))
                .contains("error");

        String denied = queryParam(startAuthorizeUri(admin, "SLACK"), "state");
        assertThat(get(client(admin), callbackPath("SLACK") + "?error=access_denied&state=" + denied)
                .headers().firstValue("Location").orElse("")).contains("reason=ACCESS_DENIED");

        assertThat(storedCredentials()).isEmpty();
        assertThat(get(client(admin), senderModePath("SLACK")).body())
                .contains("\"supportAccountReady\":false");
    }

    @Test
    void teamsSupportAccountUsesPkceDelegatedScopeAndValidatesTenant() throws Exception {
        prepareOauthFixture();
        integrations.create(IntegrationProvider.TEAMS, "Acme Teams", IntegrationStatus.ENABLED,
                IntegrationHealth.HEALTHY, TEAMS_TENANT, "Acme", null, "{}");
        createUser("oauth-teams-connect@example.com", "ADMIN");
        CookieManager admin = login("oauth-teams-connect@example.com");

        URI authorize = startAuthorizeUri(admin, "TEAMS");
        assertThat(authorize.getHost()).isEqualTo("login.microsoftonline.com");
        // Microsoft puts the user id (oid) in the id_token only when "profile" is requested.
        assertThat(queryParam(authorize, "scope")).contains("ChannelMessage.Send").contains("ChannelMessage.ReadWrite").contains("openid profile");
        assertThat(queryParam(authorize, "code_challenge_method")).isEqualTo("S256");
        String challenge = queryParam(authorize, "code_challenge");
        HttpResponse<String> callback = callback(admin, "TEAMS", "synthetic-teams-code", queryParam(authorize, "state"));

        assertThat(callback.headers().firstValue("Location").orElse("")).contains("connected");
        String tokenRequest = providerRequests.getFirst();
        assertThat(tokenRequest).contains("code=synthetic-teams-code");
        assertThat(sha256Base64Url(formField(tokenRequest, "code_verifier"))).isEqualTo(challenge);
        assertThat(storedCredentials()).hasSize(1).allSatisfy(ciphertext ->
                assertThat(ciphertext).doesNotContain(TEAMS_ACCESS_TOKEN).doesNotContain(TEAMS_REFRESH_TOKEN));
        assertThat(get(client(admin), senderModePath("TEAMS")).body())
                .contains("\"supportAccountReady\":true").doesNotContain(TEAMS_ACCESS_TOKEN);

        jdbc.update("DELETE FROM provider_installed_secrets");
        teamsReturnedTenant = "tenant-other";
        String foreignTenant = queryParam(startAuthorizeUri(admin, "TEAMS"), "state");
        assertThat(callback(admin, "TEAMS", "synthetic-teams-code", foreignTenant).headers().firstValue("Location")
                .orElse("")).contains("reason=TENANT_MISMATCH");
        assertThat(storedCredentials()).isEmpty();
    }

    @Test
    void teamsSupportAccountRejectsUntrustedIdTokenEvenWithExpectedTenant() throws Exception {
        prepareOauthFixture();
        integrations.create(IntegrationProvider.TEAMS, "Acme Teams", IntegrationStatus.ENABLED,
                IntegrationHealth.HEALTHY, TEAMS_TENANT, "Acme", null, "{}");
        createUser("oauth-teams-untrusted@example.com", "ADMIN");
        CookieManager admin = login("oauth-teams-untrusted@example.com");

        teamsIdTokenScenario = "UNTRUSTED";
        String state = queryParam(startAuthorizeUri(admin, "TEAMS"), "state");
        String location = callback(admin, "TEAMS", "synthetic-teams-code", state).headers().firstValue("Location")
                .orElse("");

        assertThat(location).contains("reason=EXCHANGE_FAILED").doesNotContain("connected");
        assertThat(storedCredentials()).isEmpty();
        assertThat(get(client(admin), senderModePath("TEAMS")).body())
                .contains("\"supportAccountReady\":false");
    }

    @Test
    void supportAccountRoutesRequireAdminRoleAndManageIntegrationsAndRejectOtherProviders()throws Exception {
        prepareOauthFixture();
        integrations.create(IntegrationProvider.SLACK, "Acme Slack", IntegrationStatus.ENABLED,
                IntegrationHealth.HEALTHY, SLACK_WORKSPACE, "Acme", "bot-secret-ref", "{}");
        CookieManager anonymous = new CookieManager(null, CookiePolicy.ACCEPT_ALL);
        primeCsrf(client(anonymous), anonymous);
        assertThat(mutate(anonymous, "POST", oauthPath("SLACK", "/oauth/start"), null).statusCode()).isEqualTo(401);
        assertThat(mutate(anonymous, "DELETE", supportAccountPath("SLACK"), null).statusCode()).isEqualTo(401);

        createUser("oauth-plain@example.com", "USER");
        UUID delegatedUser = createUser("oauth-delegated@example.com", "USER");
        jdbc.update("INSERT INTO user_permissions (user_id, permission_code) VALUES (?, 'manage_integrations')",
                delegatedUser);
        UUID restrictedAdmin = createUser("oauth-restricted@example.com", "CUSTOM");
        jdbc.update("DELETE FROM user_permissions WHERE user_id = ?", restrictedAdmin);
        for (String email : new String[] {"oauth-plain@example.com", "oauth-delegated@example.com",
                "oauth-restricted@example.com"}) {
            CookieManager denied = login(email);
            assertThat(mutate(denied, "POST", oauthPath("SLACK", "/oauth/start"), null).statusCode()).as(email).isEqualTo(403);
            assertThat(mutate(denied, "DELETE", supportAccountPath("SLACK"), null).statusCode()).as(email).isEqualTo(403);
            assertThat(callback(denied, "SLACK", "synthetic-code", "any-state").statusCode()).as(email).isEqualTo(403);
        }

        integrations.create(IntegrationProvider.TELEGRAM, "Telegram", IntegrationStatus.ENABLED,
                IntegrationHealth.HEALTHY, "telegram-1", "Telegram", "bot-secret-ref", "{}");
        createUser("oauth-admin@example.com", "ADMIN");
        CookieManager admin = login("oauth-admin@example.com");
        assertThat(mutate(admin, "POST", oauthPath("TELEGRAM", "/oauth/start"), null).statusCode()).isEqualTo(400);
        assertThat(providerRequests).isEmpty();
    }

    @Test
    void disconnectRemovesOnlySupportAccountCredentialAndIsIdempotent() throws Exception {
        prepareOauthFixture();
        IntegrationRecord bot = integrations.create(IntegrationProvider.SLACK, "Acme Slack", IntegrationStatus.ENABLED,
                IntegrationHealth.HEALTHY, SLACK_WORKSPACE, "Acme", "bot-secret-ref", "{}");
        createUser("oauth-disconnect@example.com", "ADMIN");
        CookieManager admin = login("oauth-disconnect@example.com");
        String state = queryParam(startAuthorizeUri(admin, "SLACK"), "state");
        callback(admin, "SLACK", "synthetic-code", state);
        assertThat(storedCredentials()).hasSize(1);

        HttpResponse<String> first = mutate(admin, "DELETE", supportAccountPath("SLACK"), null);
        HttpResponse<String> again = mutate(admin, "DELETE", supportAccountPath("SLACK"), null);

        assertThat(first.statusCode()).isIn(200, 204);
        assertThat(again.statusCode()).isEqualTo(first.statusCode());
        assertThat(storedCredentials()).isEmpty();
        assertThat(get(client(admin), senderModePath("SLACK")).body())
                .contains("\"mode\":\"BOT\"").contains("\"supportAccountReady\":false");
        assertThat(jdbc.queryForObject("SELECT secret_ref FROM integrations WHERE id = ?", String.class, bot.id()))
                .isEqualTo("bot-secret-ref");
        assertThat(integrations.findById(bot.id()).orElseThrow().status()).isEqualTo(IntegrationStatus.ENABLED);
    }

    @Test
    void renewalReplacesTheSingleSharedCredentialInsteadOfAddingAnother() throws Exception {
        prepareOauthFixture();
        integrations.create(IntegrationProvider.SLACK, "Acme Slack", IntegrationStatus.ENABLED,
                IntegrationHealth.HEALTHY, SLACK_WORKSPACE, "Acme", "bot-secret-ref", "{}");
        createUser("oauth-renew@example.com", "ADMIN");
        CookieManager admin = login("oauth-renew@example.com");
        callback(admin, "SLACK", "synthetic-code", queryParam(startAuthorizeUri(admin, "SLACK"), "state"));
        List<String> before = storedCredentials();

        slackReturnedAccess = SLACK_RENEWED_TOKEN;
        HttpResponse<String> renewed = callback(admin, "SLACK", "synthetic-code",
                queryParam(startAuthorizeUri(admin, "SLACK"), "state"));

        assertThat(renewed.headers().firstValue("Location").orElse("")).contains("connected");
        List<String> after = storedCredentials();
        assertThat(after).hasSize(1).isNotEqualTo(before);
        assertThat(after.getFirst()).doesNotContain(SLACK_USER_TOKEN).doesNotContain(SLACK_RENEWED_TOKEN);
        assertThat(get(client(admin), senderModePath("SLACK")).body())
                .contains("\"supportAccountReady\":true");
    }

    @Test
    void connectingAnAccountWhileItIsTheSenderRaisesTheVersionSoQueuedRepliesDoNotChangeAuthor() throws Exception {
        prepareOauthFixture();
        createSlackIntegration();
        createUser("oauth-swap@example.com", "ADMIN");
        CookieManager admin = login("oauth-swap@example.com");
        storeSenderMode("SLACK", "SUPPORT_ACCOUNT", 1);

        callback(admin, "SLACK", "synthetic-code", queryParam(startAuthorizeUri(admin, "SLACK"), "state"));

        assertThat(storedSenderMode("SLACK")).isEqualTo("SUPPORT_ACCOUNT:2");
    }

    @org.junit.jupiter.api.AfterEach
    void restoreSenderModes() {
        jdbc.update("DELETE FROM channels");
        jdbc.update("DELETE FROM provider_installed_secrets");
        jdbc.update("UPDATE integration_sender_modes SET mode = 'BOT', version = 1, planned_mode = NULL");
    }

    @Test
    void lostSupportAccountKeepsModeUntilAdminChoosesBotWithNewVersionAuditAndUntouchedDiscovery() throws Exception {
        prepareOauthFixture();
        IntegrationRecord integration = createSlackIntegration();
        jdbc.update("INSERT INTO channels (integration_id, external_channel_id, name, grouping_strategy) "
                + "VALUES (?, 'C0SENDER1', 'support', 'SLACK_ROOT_THREAD')", integration.id());
        UUID adminId = createUser("mode-bot@example.com", "ADMIN");
        CookieManager admin = login("mode-bot@example.com");
        callback(admin, "SLACK", "synthetic-code", queryParam(startAuthorizeUri(admin, "SLACK"), "state"));
        storeSenderMode("SLACK", "SUPPORT_ACCOUNT", 1);
        mutate(admin, "DELETE", supportAccountPath("SLACK"), null);
        assertThat(storedSenderMode("SLACK")).isEqualTo("SUPPORT_ACCOUNT:1");
        String discoveryBefore = discoverySnapshot(integration.id());

        HttpResponse<String> changed = changeSenderMode(admin, "SLACK", "BOT", 1);

        assertThat(changed.statusCode()).isEqualTo(200);
        assertThat(changed.body()).contains("\"mode\":\"BOT\"").contains("\"version\":2")
                .contains("\"supportAccountReady\":false");
        assertThat(storedSenderMode("SLACK")).isEqualTo("BOT:2");
        assertThat(senderModeAudits(integration.id())).singleElement().asString()
                .startsWith(adminId + "|").contains("SLACK").contains("BOT").doesNotContain(SLACK_USER_TOKEN);
        assertThat(discoverySnapshot(integration.id())).isEqualTo(discoveryBefore);
    }

    @Test
    void staleSenderModeVersionIsAConflictThatChangesAndAuditsNothing() throws Exception {
        IntegrationRecord integration = createSlackIntegration();
        createUser("mode-stale@example.com", "ADMIN");
        CookieManager admin = login("mode-stale@example.com");
        storeSenderMode("SLACK", "SUPPORT_ACCOUNT", 2);

        HttpResponse<String> stale = changeSenderMode(admin, "SLACK", "BOT", 1);

        assertThat(stale.statusCode()).isEqualTo(409);
        assertThat(storedSenderMode("SLACK")).isEqualTo("SUPPORT_ACCOUNT:2");
        assertThat(senderModeAudits(integration.id())).isEmpty();
    }

    @Test
    void senderModeChangeRequiresAdminRoleAndManageIntegrations() throws Exception {
        IntegrationRecord integration = createSlackIntegration();
        storeSenderMode("SLACK", "SUPPORT_ACCOUNT", 1);
        createUser("mode-plain@example.com", "USER");
        UUID delegatedUser = createUser("mode-delegated@example.com", "USER");
        jdbc.update("INSERT INTO user_permissions (user_id, permission_code) VALUES (?, 'manage_integrations')",
                delegatedUser);
        UUID restrictedAdmin = createUser("mode-restricted@example.com", "CUSTOM");
        jdbc.update("DELETE FROM user_permissions WHERE user_id = ?", restrictedAdmin);

        for (String email : new String[] {"mode-plain@example.com", "mode-delegated@example.com",
                "mode-restricted@example.com"}) {
            assertThat(changeSenderMode(login(email), "SLACK", "BOT", 1).statusCode()).as(email).isEqualTo(403);
        }
        assertThat(storedSenderMode("SLACK")).isEqualTo("SUPPORT_ACCOUNT:1");
        assertThat(senderModeAudits(integration.id())).isEmpty();

        jdbc.update("INSERT INTO user_permissions (user_id, permission_code) VALUES (?, 'manage_integrations')", restrictedAdmin);
        CookieManager custom = login("mode-restricted@example.com");
        assertThat(get(client(custom), "/api/v1/admin/integrations/sender-mode/SLACK").statusCode())
                .as("a custom account with this one permission").isEqualTo(200);

        createUser("mode-admin@example.com", "ADMIN");
        assertThat(changeSenderMode(login("mode-admin@example.com"), "SLACK", "BOT", 1).statusCode()).isEqualTo(200);
    }

    @Test
    void supportAccountModeIsRefusedWithoutAccountAndEnabledForTeamsWithAMatchingAccount() throws Exception {
        prepareOauthFixture();
        IntegrationRecord slack = createSlackIntegration();
        IntegrationRecord teams = integrations.create(IntegrationProvider.TEAMS, "Acme Teams",
                IntegrationStatus.ENABLED, IntegrationHealth.HEALTHY, TEAMS_TENANT, "Acme", null, "{}");
        createUser("mode-unready@example.com", "ADMIN");
        CookieManager admin = login("mode-unready@example.com");

        assertThat(changeSenderMode(admin, "SLACK", "SUPPORT_ACCOUNT", 1).statusCode()).isEqualTo(400);
        callback(admin, "TEAMS", "synthetic-teams-code",
                queryParam(startAuthorizeUri(admin, "TEAMS"), "state"));
        assertThat(storedCredentials()).hasSize(1);
        assertThat(changeSenderMode(admin, "TEAMS", "SUPPORT_ACCOUNT", 1).statusCode()).isEqualTo(200);

        assertThat(storedSenderMode("SLACK")).isEqualTo("BOT:1");
        assertThat(storedSenderMode("TEAMS")).isEqualTo("SUPPORT_ACCOUNT:2");
        assertThat(senderModeAudits(slack.id())).isEmpty();
        assertThat(senderModeAudits(teams.id())).singleElement().asString()
                .contains("SUPPORT_ACCOUNT").doesNotContain(TEAMS_ACCESS_TOKEN);
    }

    @Test
    void slackSupportAccountModeIsEnabledAndAuditedWithAMatchingAccount() throws Exception {
        prepareOauthFixture();
        IntegrationRecord slack = createSlackIntegration();
        createUser("mode-account@example.com", "ADMIN");
        CookieManager admin = login("mode-account@example.com");
        callback(admin, "SLACK", "synthetic-code", queryParam(startAuthorizeUri(admin, "SLACK"), "state"));

        assertThat(changeSenderMode(admin, "SLACK", "SUPPORT_ACCOUNT", 1).statusCode()).isEqualTo(200);

        assertThat(storedSenderMode("SLACK")).isEqualTo("SUPPORT_ACCOUNT:2");
        assertThat(senderModeAudits(slack.id())).singleElement().asString()
                .contains("SUPPORT_ACCOUNT").doesNotContain(SLACK_USER_TOKEN);
    }

    @Test
    void aSenderChosenBeforeConnectingStartsWorkingOnlyWhenTheAccountIsAuthorised() throws Exception {
        prepareOauthFixture();
        createUser("mode-planned@example.com", "ADMIN");
        createUser("mode-planner@example.com", "USER");
        CookieManager admin = login("mode-planned@example.com");
        String next = "/api/v1/admin/integrations/sender-mode/SLACK";
        String account = "{\"mode\":\"SUPPORT_ACCOUNT\"}";
        assertThat(mutate(login("mode-planner@example.com"), "PUT", next, account).statusCode()).isEqualTo(403);

        HttpResponse<String> planned = mutate(admin, "PUT", next, account);
        assertThat(planned.statusCode()).as(planned.body()).isEqualTo(200);

        IntegrationRecord slack = createSlackIntegration();
        assertThat(storedSenderMode("SLACK")).as("the bot still sends").isEqualTo("BOT:1");
        assertThat(get(client(admin), senderModePath("SLACK")).body())
                .contains("\"mode\":\"BOT\"").contains("\"plannedMode\":\"SUPPORT_ACCOUNT\"");
        callback(admin, "SLACK", "synthetic-code", queryParam(startAuthorizeUri(admin, "SLACK"), "state"));
        assertThat(storedSenderMode("SLACK")).isEqualTo("SUPPORT_ACCOUNT:2");
        assertThat(senderModeAudits(slack.id())).singleElement().asString().contains("SUPPORT_ACCOUNT");
        assertThat(get(client(admin), senderModePath("SLACK")).body())
                .contains("\"mode\":\"SUPPORT_ACCOUNT\"").contains("\"plannedMode\":\"SUPPORT_ACCOUNT\"");
        assertThat(changeSenderMode(admin, "SLACK", "BOT", 2).body()).contains("\"plannedMode\":\"BOT\"");
    }

    @Test
    void everyConnectionHasItsOwnSenderAndItsOwnAccount() throws Exception {
        prepareOauthFixture();
        IntegrationRecord first = createSlackIntegration();
        IntegrationRecord second = integrations.create(IntegrationProvider.SLACK, "Beta Slack", IntegrationStatus.ENABLED,
                IntegrationHealth.HEALTHY, "T0SECOND1", "Beta", "beta-secret-ref", "{}");
        createUser("mode-two@example.com", "ADMIN");
        CookieManager admin = login("mode-two@example.com");
        String base = "/api/v1/admin/integrations/";

        slackReturnedTeam = "T0SECOND1";
        URI authorize = URI.create(jsonString(mutate(admin, "POST", base + second.id() + "/support-account/oauth/start", null)
                .body(), "authorizeUrl"));
        assertThat(callback(admin, "SLACK", "synthetic-code", queryParam(authorize, "state"))
                .headers().firstValue("Location").orElse("")).contains("connected");
        assertThat(mutate(admin, "PUT", base + second.id() + "/sender-mode", "{\"mode\":\"SUPPORT_ACCOUNT\",\"version\":1}")
                .statusCode()).isEqualTo(200);

        assertThat(get(client(admin), base + second.id() + "/sender-mode").body())
                .contains("\"mode\":\"SUPPORT_ACCOUNT\"").contains("\"supportAccountReady\":true").contains("\"accountName\":\"U");
        assertThat(get(client(admin), base + first.id() + "/sender-mode").body())
                .contains("\"mode\":\"BOT\"").contains("\"supportAccountReady\":false");
        assertThat(mutate(admin, "DELETE", base + first.id() + "/support-account", null).statusCode()).isEqualTo(204);
        assertThat(get(client(admin), base + second.id() + "/sender-mode").body()).contains("\"supportAccountReady\":true");
    }

    @Test
    void aWithdrawnChoiceLeavesTheBotSendingAfterTheAccountIsConnected() throws Exception {
        prepareOauthFixture();
        createSlackIntegration();
        createUser("mode-withdrawn@example.com", "ADMIN");
        CookieManager admin = login("mode-withdrawn@example.com");
        planSenderMode(admin, "SLACK", "SUPPORT_ACCOUNT");
        assertThat(planSenderMode(admin, "SLACK", "BOT").body()).contains("\"plannedMode\":\"BOT\"");
        callback(admin, "SLACK", "synthetic-code", queryParam(startAuthorizeUri(admin, "SLACK"), "state"));
        assertThat(storedSenderMode("SLACK")).isEqualTo("BOT:1");
    }

    private static HttpResponse<String> planSenderMode(CookieManager user, String provider, String mode) throws Exception {
        return mutate(user, "PUT", senderModePath(provider) + "/plan", "{\"mode\":\"" + mode + "\"}");
    }

    @Test
    void supportAccountModeIsRefusedWhenAccountBelongsToAnotherOrganization() throws Exception {
        prepareOauthFixture();
        IntegrationRecord integration = createSlackIntegration();
        createUser("mode-foreign@example.com", "ADMIN");
        CookieManager admin = login("mode-foreign@example.com");
        callback(admin, "SLACK", "synthetic-code", queryParam(startAuthorizeUri(admin, "SLACK"), "state"));
        assertThat(storedCredentials()).hasSize(1);
        jdbc.update("UPDATE integrations SET workspace_external_id = 'T0OTHER9' WHERE id = ?", integration.id());

        HttpResponse<String> refused = changeSenderMode(admin, "SLACK", "SUPPORT_ACCOUNT", 1);

        assertThat(refused.statusCode()).isEqualTo(400);
        assertThat(storedSenderMode("SLACK")).isEqualTo("BOT:1");
        assertThat(senderModeAudits(integration.id())).isEmpty();
    }

    private static IntegrationRecord createSlackIntegration() {
        return integrations.create(IntegrationProvider.SLACK, "Acme Slack", IntegrationStatus.ENABLED,
                IntegrationHealth.HEALTHY, SLACK_WORKSPACE, "Acme", "bot-secret-ref", "{}");
    }

    private static HttpResponse<String> changeSenderMode(CookieManager user, String provider, String mode, long version)
            throws Exception {
        return mutate(user, "PUT", senderModePath(provider),
                "{\"mode\":\"" + mode + "\",\"version\":" + version + "}");
    }

    private static void storeSenderMode(String provider, String mode, long version) {
        jdbc.update("UPDATE integration_senders SET mode = ?, version = ? WHERE integration_id = (SELECT id FROM integrations WHERE provider = ?)",
                mode, version, provider);
    }

    private static String storedSenderMode(String provider) {
        return jdbc.queryForObject("SELECT s.mode || ':' || s.version FROM integration_senders s JOIN integrations i ON i.id = s.integration_id WHERE i.provider = ?",
                String.class, provider);
    }

    private static List<String> senderModeAudits(UUID integrationId) {
        return jdbc.queryForList("SELECT actor_user_id::text || '|' || metadata_json::text FROM audit_events "
                + "WHERE entity_id = ? AND action = 'SENDER_MODE_CHANGED'", String.class, integrationId);
    }

    /** Integration, channel discovery and history-window settings as stored, to prove a mode change resets none. */
    private static String discoverySnapshot(UUID integrationId) {
        return jdbc.queryForObject("""
                SELECT concat_ws('|',
                    (SELECT to_jsonb(i)::text FROM integrations i WHERE i.id = ?),
                    (SELECT jsonb_agg(to_jsonb(c))::text FROM channels c WHERE c.integration_id = ?),
                    (SELECT to_jsonb(s)::text FROM integration_resync_settings s WHERE s.integration_id = ?))
                """, String.class, integrationId, integrationId, integrationId);
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class FakeConnectionTesterConfiguration {
        @Bean("telegramConnectionTester")
        FakeConnectionTester fakeConnectionTester() { return new FakeConnectionTester(); }
    }

    static final class FakeConnectionTester implements IntegrationConnectionTester {
        private final AtomicReference<Result> result = new AtomicReference<>(Result.success());
        private final AtomicBoolean calledInsideTransaction = new AtomicBoolean();

        void reset() {
            result.set(Result.success());
            calledInsideTransaction.set(false);
        }
        void result(Result value) { result.set(value); }
        boolean calledInsideTransaction() { return calledInsideTransaction.get(); }
        @Override public boolean supports(IntegrationProvider provider) { return true; }
        @Override public Result test(Request request) {
            calledInsideTransaction.set(TransactionSynchronizationManager.isActualTransactionActive());
            return result.get();
        }
    }

    private static HttpServer startOauthProvider() {
        try {
            Path secrets = Files.createTempDirectory("usi-support-account-secrets-");
            Files.writeString(Files.createDirectories(secrets.resolve("slack/oauth-test"))
                    .resolve("slack-client-secret"), CLIENT_SECRET);
            Files.writeString(Files.createDirectories(secrets.resolve("teams/oauth-test"))
                    .resolve("teams-client-secret"), CLIENT_SECRET);
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/slack/oauth.v2.access", exchange -> {
                String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                providerRequests.add(body);
                reply(exchange, body.contains("rejected-code") ? "{\"ok\":false,\"error\":\"invalid_code\"}"
                        : "{\"ok\":true,\"team\":{\"id\":\"" + slackReturnedTeam + "\"},\"authed_user\":{\"id\":\"U0OAUTH1\","
                                + "\"scope\":\"chat:write\",\"token_type\":\"user\",\"access_token\":\""
                                + slackReturnedAccess + "\"}}");
            });
            server.createContext("/teams/token", exchange -> {
                providerRequests.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                String idToken = "UNTRUSTED".equals(teamsIdTokenScenario)
                        ? unsignedIdToken(teamsReturnedTenant) : signedIdToken(teamsReturnedTenant);
                reply(exchange, "{\"token_type\":\"Bearer\",\"scope\":\"ChannelMessage.Send\",\"expires_in\":3600,"
                        + "\"access_token\":\"" + TEAMS_ACCESS_TOKEN + "\",\"refresh_token\":\"" + TEAMS_REFRESH_TOKEN
                        + "\",\"id_token\":\"" + idToken + "\"}");
            });
            server.createContext("/teams/keys", exchange -> {
                java.security.interfaces.RSAPublicKey key = (java.security.interfaces.RSAPublicKey) TEAMS_SIGNING_KEYS.getPublic();
                Base64.Encoder url = Base64.getUrlEncoder().withoutPadding();
                reply(exchange, "{\"keys\":[{\"kty\":\"RSA\",\"use\":\"sig\",\"alg\":\"RS256\",\"kid\":\"" + TEAMS_KEY_ID
                        + "\",\"n\":\"" + url.encodeToString(unsigned(key.getModulus().toByteArray()))
                        + "\",\"e\":\"" + url.encodeToString(unsigned(key.getPublicExponent().toByteArray())) + "\"}]}");
            });
            server.start();
            String origin = "http://127.0.0.1:" + server.getAddress().getPort();
            System.setProperty("usi.integration-secrets.backend", "filesystem");
            System.setProperty("usi.integration-secrets.directory", secrets.toAbsolutePath().toString());
            System.setProperty("usi.public-base-url", "https://usi.example.test");
            System.setProperty("usi.providers.slack.client-id", "1111.2222");
            System.setProperty("usi.providers.slack.default-secret-ref", "slack/oauth-test");
            System.setProperty("usi.providers.slack.oauth-access-url", origin + "/slack/oauth.v2.access");
            System.setProperty("usi.providers.teams.client-id", "synthetic-teams-client");
            System.setProperty("usi.providers.teams.default-secret-ref", "teams/oauth-test");
            System.setProperty("usi.providers.teams.oauth-token-url", origin + "/teams/token");
            System.setProperty("usi.providers.teams.oauth-jwks-url", origin + "/teams/keys");
            return server;
        } catch (IOException failure) {
            throw new IllegalStateException(failure);
        }
    }

    private static java.security.KeyPair generateSigningKeys() {
        try {
            java.security.KeyPairGenerator generator = java.security.KeyPairGenerator.getInstance("RSA");
            generator.initialize(2048);
            return generator.generateKeyPair();
        } catch (java.security.GeneralSecurityException failure) {
            throw new IllegalStateException(failure);
        }
    }

    private static byte[] unsigned(byte[] magnitude) {
        return magnitude.length > 1 && magnitude[0] == 0 ? java.util.Arrays.copyOfRange(magnitude, 1, magnitude.length)
                : magnitude;
    }

    private static String segment(String json) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(json.getBytes(StandardCharsets.UTF_8));
    }

    /** Synthetic id_token signed with the in-memory test key, as Microsoft v2.0 would issue it for {@code tenant}. */
    private static String signedIdToken(String tenant) {
        long now = Instant.now().getEpochSecond();
        String signingInput = segment("{\"alg\":\"RS256\",\"typ\":\"JWT\",\"kid\":\"" + TEAMS_KEY_ID + "\"}") + "."
                + segment("{\"iss\":\"https://login.microsoftonline.com/" + tenant + "/v2.0\",\"aud\":\"synthetic-teams-client\","
                        + "\"iat\":" + now + ",\"nbf\":" + (now - 60) + ",\"exp\":" + (now + 3600)
                        + ",\"tid\":\"" + tenant + "\",\"oid\":\"user-oauth-1\"}");
        try {
            java.security.Signature signature = java.security.Signature.getInstance("SHA256withRSA");
            signature.initSign(TEAMS_SIGNING_KEYS.getPrivate());
            signature.update(signingInput.getBytes(StandardCharsets.US_ASCII));
            return signingInput + "." + Base64.getUrlEncoder().withoutPadding().encodeToString(signature.sign());
        } catch (java.security.GeneralSecurityException failure) {
            throw new IllegalStateException(failure);
        }
    }

    /** Explicitly unverifiable stand-in: alg "none" with the expected tenant and a placeholder signature. */
    private static String unsignedIdToken(String tenant) {
        return segment("{\"alg\":\"none\",\"typ\":\"JWT\"}") + "."
                + segment("{\"tid\":\"" + tenant + "\",\"oid\":\"user-oauth-1\"}") + ".c2ln";
    }

    private static void reply(com.sun.net.httpserver.HttpExchange exchange, String json) throws IOException {
        byte[] body = json.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(200, body.length);
        exchange.getResponseBody().write(body);
        exchange.close();
    }

    @AfterAll
    static void stopOauthProvider() {
        OAUTH_PROVIDER.stop(0);
        for (String name : System.getProperties().stringPropertyNames()) {
            if (name.startsWith("usi.providers.") || name.startsWith("usi.integration-secrets.")
                    || name.equals("usi.public-base-url")) System.clearProperty(name);
        }
    }

    private static void prepareOauthFixture() {
        jdbc.update("DELETE FROM provider_installed_secrets");
        providerRequests.clear();
        slackReturnedTeam = SLACK_WORKSPACE;
        slackReturnedAccess = SLACK_USER_TOKEN;
        teamsReturnedTenant = TEAMS_TENANT;
        teamsIdTokenScenario = "DEFAULT";
    }

    private static List<String> storedCredentials() {
        return jdbc.queryForList("SELECT ciphertext FROM provider_installed_secrets", byte[].class).stream()
                .map(bytes -> new String(bytes, StandardCharsets.ISO_8859_1)).toList();
    }

    private static String supportAccountPath(String provider) {
        return "/api/v1/admin/integrations/" + integrationOf(provider) + "/support-account";
    }

    private static String senderModePath(String provider) {
        return "/api/v1/admin/integrations/" + integrationOf(provider) + "/sender-mode";
    }

    private static UUID integrationOf(String provider) {
        return jdbc.queryForObject("SELECT id FROM integrations WHERE provider = ?", UUID.class, provider);
    }

    private static String callbackPath(String provider) {
        return "/api/v1/admin/integrations/sender-mode/" + provider + "/support-account/oauth/callback";
    }

    private static String oauthPath(String provider, String suffix) {
        return supportAccountPath(provider) + suffix;
    }

    private static URI startAuthorizeUri(CookieManager admin, String provider) throws Exception {
        HttpResponse<String> start = mutate(admin, "POST", oauthPath(provider, "/oauth/start"), null);
        assertThat(start.statusCode()).isEqualTo(200);
        return URI.create(jsonString(start.body(), "authorizeUrl"));
    }

    private static HttpResponse<String> callback(CookieManager admin, String provider, String code, String state)
            throws Exception {
        return get(client(admin), callbackPath(provider) + "?code=" + code + "&state=" + state);
    }

    private static String jsonString(String json, String field) {
        Matcher matcher = Pattern.compile("\"" + field + "\":\"([^\"]+)\"").matcher(json);
        assertThat(matcher.find()).as(field + " in " + json).isTrue();
        return matcher.group(1);
    }

    private static String queryParam(URI uri, String name) {
        return formField(uri.getRawQuery(), name);
    }

    private static String formField(String form, String name) {
        for (String part : form.split("&")) {
            String[] pair = part.split("=", 2);
            if (pair[0].equals(name) && pair.length == 2) return URLDecoder.decode(pair[1], StandardCharsets.UTF_8);
        }
        throw new AssertionError("missing " + name + " in " + form);
    }

    private static String sha256Base64Url(String value) throws Exception {
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.US_ASCII));
        return Base64.getUrlEncoder().withoutPadding().encodeToString(digest);
    }

    private static UUID createUser(String email, String role) {
        UUID userId = jdbc.queryForObject(
                "INSERT INTO users (email, display_name, password_hash, role, active) VALUES (?, ?, ?, ?, TRUE) RETURNING id",
                UUID.class,
                email,
                email,
                encoder.encode(testCredential()),
                role);
        if ("ADMIN".equals(role)) {
            jdbc.update("INSERT INTO user_permissions (user_id, permission_code) VALUES (?, 'manage_integrations')", userId);
        }
        return userId;
    }

    private static CookieManager login(String email) throws Exception {
        CookieManager cookies = new CookieManager(null, CookiePolicy.ACCEPT_ALL);
        HttpClient http = client(cookies);
        primeCsrf(http, cookies);
        HttpResponse<String> response = mutate(cookies, "POST", "/api/v1/auth/login",
                "{\"email\":\"" + email + "\",\"password\":\"" + testCredential() + "\"}");
        assertThat(response.statusCode()).isEqualTo(200);
        return cookies;
    }

    private static void primeCsrf(HttpClient http, CookieManager cookies) throws Exception {
        HttpResponse<String> response = get(http, "/api/v1/auth/me");
        assertThat(response.statusCode()).isEqualTo(401);
        assertThat(csrfToken(cookies)).isNotBlank();
    }

    private static HttpResponse<String> mutate(
            CookieManager cookies,
            String method,
            String path,
            String body) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(baseUri.resolve(path))
                .header("Accept", "application/json")
                .header("X-XSRF-TOKEN", csrfToken(cookies));
        if (body != null) builder.header("Content-Type", "application/json");
        HttpRequest.BodyPublisher publisher = body == null
                ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofString(body);
        builder.method(method, publisher);
        return client(cookies).send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static String csrfToken(CookieManager cookies) {
        return cookies.getCookieStore().getCookies().stream()
                .filter(cookie -> "XSRF-TOKEN".equals(cookie.getName()))
                .map(HttpCookie::getValue)
                .findFirst()
                .orElse("");
    }

    private static HttpClient client(CookieManager cookies) {
        return HttpClient.newBuilder().cookieHandler(cookies).build();
    }

    private static HttpResponse<String> get(HttpClient client, String path) throws Exception {
        return client.send(
                HttpRequest.newBuilder(baseUri.resolve(path))
                        .header("Accept", "application/json")
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private static String testCredential() {
        return String.join("-", "test", "only", "integration", "credential");
    }
}
