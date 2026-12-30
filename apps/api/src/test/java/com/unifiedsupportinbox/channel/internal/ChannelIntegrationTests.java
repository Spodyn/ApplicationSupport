package com.unifiedsupportinbox.channel.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.unifiedsupportinbox.UsiApiApplication;
import com.unifiedsupportinbox.channel.ChannelDiscovery;
import com.unifiedsupportinbox.channel.ChannelGroupingStrategy;
import com.unifiedsupportinbox.channel.ChannelView;
import com.unifiedsupportinbox.channel.DiscoveredChannel;
import com.unifiedsupportinbox.testing.TestInfrastructure;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.HttpCookie;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.testcontainers.postgresql.PostgreSQLContainer;

@Tag("integration")
class ChannelIntegrationTests {

    private static final PostgreSQLContainer POSTGRES = TestInfrastructure.postgres();

    private static ConfigurableApplicationContext context;
    private static JdbcTemplate jdbc;
    private static PasswordEncoder encoder;
    private static ChannelDiscovery discovery;
    private static URI baseUri;

    @BeforeAll
    static void startApplication() {
        POSTGRES.start();
        context = new SpringApplicationBuilder(UsiApiApplication.class)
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
                        "--usi.bootstrap-admin.enabled=false");
        jdbc = context.getBean(JdbcTemplate.class);
        encoder = context.getBean("bootstrapAdminPasswordEncoder", PasswordEncoder.class);
        discovery = context.getBean(ChannelDiscovery.class);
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
        TestInfrastructure.resetPostgres(POSTGRES);
    }

    @Test
    void discoveryRenameRefreshesExistingCasesWithoutChangingProviderIdentityOrMapping() {
        for (String provider : java.util.List.of("SLACK", "TEAMS")) {
            UUID integration = createIntegration(provider, "Provider integration");
            UUID customer = createCustomer("Different " + provider + " customer");
            var strategy = provider.equals("SLACK") ? ChannelGroupingStrategy.SLACK_ROOT_THREAD : ChannelGroupingStrategy.TEAMS_ROOT_REPLIES;
            var channel = discovery.upsert(new DiscoveredChannel(integration, "source-id", "old-name", strategy, true, null, "{}"));
            jdbc.update("UPDATE channels SET customer_id = ? WHERE id = ?", customer, channel.id());
            UUID caseId = jdbc.queryForObject("""
                    INSERT INTO cases(integration_id, channel_id, customer_id, provider, external_conversation_id)
                    VALUES (?, ?, ?, ?, 'stable-provider-conversation') RETURNING id
                    """, UUID.class, integration, channel.id(), customer, provider);
            assertThatThrownBy(() -> context.getBean(com.unifiedsupportinbox.channel.ChannelDiscoveryCatalog.class).replace(integration, java.util.List.of(
                    new DiscoveredChannel(integration, "source-id", "rolled-back-name", strategy, true, null, "{}"),
                    new DiscoveredChannel(integration, "invalid", "invalid-customer", strategy, true, null, "{}", UUID.randomUUID()))))
                    .isInstanceOf(com.unifiedsupportinbox.ApiProblemException.class);
            assertThat(jdbc.queryForObject("SELECT name FROM channels WHERE id = ?", String.class, channel.id())).isEqualTo("old-name");
            assertThat(jdbc.queryForObject("SELECT count(*) FROM outbox_events WHERE type = 'case.updated' AND aggregate_id = ?", Integer.class, caseId))
                    .isZero();
            var renamed = discovery.upsert(new DiscoveredChannel(integration, "source-id", "new-name", strategy, true, null, "{}"));
            assertThat(renamed.id()).isEqualTo(channel.id());
            assertThat(renamed.customerId()).isEqualTo(customer);
            assertThat(jdbc.queryForMap("SELECT channel_id, customer_id, external_conversation_id FROM cases WHERE id = ?", caseId))
                    .containsEntry("channel_id", channel.id()).containsEntry("customer_id", customer)
                    .containsEntry("external_conversation_id", "stable-provider-conversation");
            assertThat(jdbc.queryForObject("SELECT count(*) FROM outbox_events WHERE type = 'case.updated' AND aggregate_id = ?", Integer.class, caseId))
                    .isOne();
            discovery.upsert(new DiscoveredChannel(integration, "source-id", "new-name", strategy, true, null, "{}"));
            assertThat(jdbc.queryForObject("SELECT count(*) FROM outbox_events WHERE type = 'case.updated' AND aggregate_id = ?", Integer.class, caseId))
                    .isOne();
        }
    }

    @Test
    void discoveryUpsertRenamesExistingChannelAndPreservesAdminMapping() {
        UUID integrationId = createIntegration("TELEGRAM", "Support Telegram");
        UUID customerId = createCustomer("Acme");
        Instant firstMessage = Instant.parse("2026-08-29T05:00:00Z");

        ChannelView created = discovery.upsert(new DiscoveredChannel(
                integrationId,
                "chat-42",
                "Old name",
                ChannelGroupingStrategy.TELEGRAM_TOPIC,
                true,
                firstMessage,
                "{\"kind\":\"forum\"}"));

        jdbc.update("""
                UPDATE channels
                SET customer_id = ?,
                    ignored = TRUE,
                    grouping_strategy = 'TELEGRAM_CHAT_ACTIVE_CASE'
                WHERE id = ?
                """, customerId, created.id());

        Instant newerMessage = Instant.parse("2026-08-29T06:00:00Z");
        ChannelView renamed = discovery.upsert(new DiscoveredChannel(
                integrationId,
                "chat-42",
                "Renamed by provider",
                ChannelGroupingStrategy.TELEGRAM_TOPIC,
                false,
                newerMessage,
                "{\"kind\":\"renamed\"}"));

        assertThat(renamed.id()).isEqualTo(created.id());
        assertThat(renamed.name()).isEqualTo("Renamed by provider");
        assertThat(renamed.active()).isFalse();
        assertThat(renamed.lastMessageAt()).isEqualTo(newerMessage);
        assertThat(renamed.customerId()).isEqualTo(customerId);
        assertThat(renamed.customerName()).isEqualTo("Acme");
        assertThat(renamed.ignored()).isTrue();
        assertThat(renamed.groupingStrategy()).isEqualTo(ChannelGroupingStrategy.TELEGRAM_CHAT_ACTIVE_CASE);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM channels", Integer.class)).isEqualTo(1);
    }

    @Test
    void uniqueProviderChannelIdentityAndCustomerForeignKeyAreEnforced() {
        UUID integrationId = createIntegration("SLACK", "Support Slack");
        ChannelView channel = discovery.upsert(new DiscoveredChannel(
                integrationId,
                "C123",
                "support",
                ChannelGroupingStrategy.SLACK_ROOT_THREAD,
                true,
                null,
                "{}"));

        assertThatThrownBy(() -> jdbc.update("""
                INSERT INTO channels (
                    integration_id, external_channel_id, name, grouping_strategy, metadata_json
                ) VALUES (?, 'C123', 'duplicate', 'SLACK_ROOT_THREAD', '{}'::jsonb)
                """, integrationId))
                .isInstanceOf(DataIntegrityViolationException.class);

        assertThatThrownBy(() -> jdbc.update(
                "UPDATE channels SET customer_id = ? WHERE id = ?",
                UUID.randomUUID(),
                channel.id()))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void discoveryDoesNotRegressLastMessageTimestamp() {
        UUID integrationId = createIntegration("TEAMS", "Support Teams");
        Instant newest = Instant.parse("2026-08-29T07:00:00Z");
        Instant stale = Instant.parse("2026-08-29T06:00:00Z");

        discovery.upsert(new DiscoveredChannel(
                integrationId,
                "19:channel",
                "General",
                ChannelGroupingStrategy.TEAMS_ROOT_REPLIES,
                true,
                newest,
                "{}"));
        ChannelView afterStaleSync = discovery.upsert(new DiscoveredChannel(
                integrationId,
                "19:channel",
                "General",
                ChannelGroupingStrategy.TEAMS_ROOT_REPLIES,
                true,
                stale,
                "{}"));

        assertThat(afterStaleSync.lastMessageAt()).isEqualTo(newest);
    }

    @Test
    void lastMessageTimeFollowsStoredCustomerAndSupportMessages() {
        UUID integrationId = createIntegration("TEAMS", "Support Teams");
        ChannelView quiet = discovery.upsert(new DiscoveredChannel(integrationId, "quiet", "quiet",
                ChannelGroupingStrategy.TEAMS_ROOT_REPLIES, true, null, "{}"));
        ChannelView channel = discovery.upsert(new DiscoveredChannel(integrationId, "busy", "busy",
                ChannelGroupingStrategy.TEAMS_ROOT_REPLIES, true, Instant.parse("2026-01-01T10:00:00Z"), "{}"));
        UUID customer = createCustomer("Last message customer");
        for (String time : java.util.List.of("2026-01-02T10:00:00Z", "2026-01-03T10:00:00Z")) {
            UUID caseId = jdbc.queryForObject("""
                    INSERT INTO cases(integration_id, channel_id, customer_id, provider, external_conversation_id)
                    VALUES (?, ?, ?, 'TEAMS', ?) RETURNING id
                    """, UUID.class, integrationId, channel.id(), customer, time);
            jdbc.update("""
                    INSERT INTO messages(case_id, kind, external_message_id, author_external_id, author_name, body, inbound, provider_created_at, created_at, correlation_id)
                    VALUES (?, 'CUSTOMER', gen_random_uuid()::text, 'customer', 'Customer', 'x', TRUE, ?::timestamptz, ?::timestamptz, 'last-message')
                    """, caseId, time, "2026-01-05T10:00:00Z");
        }

        ChannelRepository channels = context.getBean(ChannelRepository.class);
        assertThat(channels.findById(channel.id()).orElseThrow().lastMessageAt()).isEqualTo(Instant.parse("2026-01-03T10:00:00Z"));
        assertThat(channels.findById(quiet.id()).orElseThrow().lastMessageAt()).isNull();
    }

    @Test
    void adminCanListAndUpdateIgnoredStateWithManageIntegrations() throws Exception {
        UUID integrationId = createIntegration("SLACK", "Support Slack");
        ChannelView channel = discovery.upsert(new DiscoveredChannel(
                integrationId,
                "C789",
                "triage",
                ChannelGroupingStrategy.SLACK_ROOT_THREAD,
                true,
                Instant.parse("2026-08-29T06:30:00Z"),
                "{}"));

        UUID administratorId = createUser("channel-admin@example.com", "ADMIN");
        jdbc.update(
                "INSERT INTO user_permissions (user_id, permission_code) VALUES (?, 'manage_integrations') ON CONFLICT DO NOTHING",
                administratorId);
        CookieManager administrator = login("channel-admin@example.com");

        HttpResponse<String> listed = get(client(administrator), "/api/v1/admin/channels");
        assertThat(listed.statusCode()).isEqualTo(200);
        assertThat(listed.body())
                .contains("\"externalChannelId\":\"C789\"")
                .contains("\"provider\":\"SLACK\"")
                .contains("\"active\":true")
                .contains("\"ignored\":false")
                .doesNotContain("metadataJson");

        HttpResponse<String> updated = mutate(
                administrator,
                "PATCH",
                "/api/v1/admin/channels/" + channel.id(),
                "{\"ignored\":true}");
        assertThat(updated.statusCode()).isEqualTo(200);
        assertThat(updated.body())
                .contains("\"ignored\":true")
                .contains("\"active\":true");
    }

    @Test
    void adminCanChangeCustomerAndGroupingWithoutRewritingExistingCases() throws Exception {
        UUID integrationId = createIntegration("SLACK", "Support Slack");
        UUID originalCustomer = createCustomer("Original Customer");
        UUID targetCustomer = createCustomer("Target Customer");
        ChannelView channel = discovery.upsert(new DiscoveredChannel(
                integrationId,
                "C-map",
                "mapping",
                ChannelGroupingStrategy.SLACK_ROOT_THREAD,
                true,
                null,
                "{}"));
        jdbc.update("UPDATE channels SET customer_id = ? WHERE id = ?", originalCustomer, channel.id());
        UUID caseId = jdbc.queryForObject("""
                INSERT INTO cases (
                    customer_id, integration_id, channel_id, provider, external_conversation_id
                ) VALUES (?, ?, ?, 'SLACK', 'historic-thread') RETURNING id
                """, UUID.class, originalCustomer, integrationId, channel.id());

        UUID delegatedId = createUser("mapping-admin@example.com", "ADMIN");
        jdbc.update(
                "INSERT INTO user_permissions (user_id, permission_code) VALUES (?, 'manage_integrations') ON CONFLICT DO NOTHING",
                delegatedId);
        CookieManager delegated = login("mapping-admin@example.com");

        HttpResponse<String> updated = mutate(
                delegated,
                "PATCH",
                "/api/v1/admin/channels/" + channel.id(),
                "{\"customerId\":\"" + targetCustomer + "\",\"groupingStrategy\":\"SLACK_ROOT_THREAD\"}");

        assertThat(updated.statusCode()).isEqualTo(200);
        assertThat(updated.body())
                .contains("\"customerId\":\"" + targetCustomer + "\"")
                .contains("\"customerName\":\"Target Customer\"")
                .contains("\"groupingStrategy\":\"SLACK_ROOT_THREAD\"");
        assertThat(jdbc.queryForObject(
                "SELECT customer_id FROM cases WHERE id = ?",
                UUID.class,
                caseId)).isEqualTo(originalCustomer);

        jdbc.update("UPDATE channels SET ignored = TRUE WHERE id = ?", channel.id());
        HttpResponse<String> unassigned = mutate(delegated, "PATCH",
                "/api/v1/admin/channels/" + channel.id(), "{\"clearCustomer\":true}");
        assertThat(unassigned.statusCode()).isEqualTo(200);
        assertThat(jdbc.queryForObject("SELECT customer_id IS NULL AND ignored FROM channels WHERE id = ?",
                Boolean.class, channel.id())).isTrue();
        assertThat(jdbc.queryForObject("SELECT customer_id FROM cases WHERE id = ?",
                UUID.class, caseId)).isEqualTo(originalCustomer);
    }

    @Test
    void telegramMonitoringChangesOnlyExplicitSelectionsAndRequiresAdminPermission() throws Exception {
        UUID integration = createIntegration("TELEGRAM", "Telegram");
        UUID otherIntegration = createIntegration("TELEGRAM", "Other Telegram");
        UUID customer = createCustomer("Telegram customer");
        ChannelView selected = discoverTelegramChat(integration, "101", customer);
        ChannelView unselected = discoverTelegramChat(integration, "102", customer);
        ChannelView foreign = discoverTelegramChat(otherIntegration, "103", customer);
        assertThat(selected.ignored()).isTrue();
        jdbc.update("UPDATE channels SET ignored = FALSE WHERE integration_id IN (?, ?)", integration, otherIntegration);
        String path = "/api/v1/admin/channels/telegram/monitoring";
        String request = """
                {"integrationId":"%s","channelIds":["%s"],"monitored":false}
                """.formatted(integration, selected.id());

        UUID user = createUser("telegram-user@example.com", "USER");
        jdbc.update("INSERT INTO user_permissions (user_id, permission_code) VALUES (?, 'manage_integrations')", user);
        assertThat(mutate(login("telegram-user@example.com"), "PATCH", path, request).statusCode()).isEqualTo(403);

        createUser("telegram-admin@example.com", "ADMIN");
        CookieManager admin = login("telegram-admin@example.com");
        String mixedSelection = """
                {"integrationId":"%s","channelIds":["%s","%s"],"monitored":false}
                """.formatted(integration, selected.id(), foreign.id());
        assertThat(mutate(admin, "PATCH", path, mixedSelection).statusCode()).isEqualTo(404);
        assertThat(chatIgnored(selected.id())).isFalse();

        HttpResponse<String> updated = mutate(admin, "PATCH", path, request);
        assertThat(updated.statusCode()).isEqualTo(200);
        assertThat(updated.body()).contains("\"updatedCount\":1");
        assertThat(chatIgnored(selected.id())).isTrue();
        assertThat(chatIgnored(unselected.id())).isFalse();
        assertThat(chatIgnored(foreign.id())).isFalse();
        HttpResponse<String> replay = mutate(admin, "PATCH", path, request);
        assertThat(replay.statusCode()).isEqualTo(200);
        assertThat(replay.body()).contains("\"updatedCount\":0");
        assertThat(mutate(admin, "PATCH", path, request.replace("false", "true")).statusCode()).isEqualTo(200);
        assertThat(chatIgnored(selected.id())).isFalse();
    }

    private ChannelView discoverTelegramChat(UUID integration, String id, UUID customer) {
        return discovery.upsert(new DiscoveredChannel(integration, id, "Chat " + id,
                ChannelGroupingStrategy.TELEGRAM_CHAT_ACTIVE_CASE, true, null, "{}", customer));
    }

    private boolean chatIgnored(UUID channel) {
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT ignored FROM channels WHERE id = ?", Boolean.class, channel));
    }

    @Test
    void channelConfigurationRejectsInactiveCustomerAndInvalidProviderStrategy() throws Exception {
        UUID integrationId = createIntegration("SLACK", "Support Slack");
        UUID activeCustomer = createCustomer("Active Customer");
        UUID inactiveCustomer = jdbc.queryForObject(
                "INSERT INTO customers (name, active) VALUES ('Inactive Customer', FALSE) RETURNING id",
                UUID.class);
        ChannelView channel = discovery.upsert(new DiscoveredChannel(
                integrationId,
                "C-invalid",
                "invalid",
                ChannelGroupingStrategy.SLACK_ROOT_THREAD,
                true,
                null,
                "{}"));
        createUser("admin-channel-config@example.com", "ADMIN");
        CookieManager admin = login("admin-channel-config@example.com");

        HttpResponse<String> inactive = mutate(
                admin,
                "PATCH",
                "/api/v1/admin/channels/" + channel.id(),
                "{\"customerId\":\"" + inactiveCustomer + "\",\"groupingStrategy\":\"SLACK_ROOT_THREAD\"}");
        assertThat(inactive.statusCode()).isEqualTo(400);
        assertThat(inactive.body()).contains("\"code\":\"VALIDATION_FAILED\"");

        HttpResponse<String> invalidStrategy = mutate(
                admin,
                "PATCH",
                "/api/v1/admin/channels/" + channel.id(),
                "{\"customerId\":\"" + activeCustomer + "\",\"groupingStrategy\":\"TEAMS_ROOT_REPLIES\"}");
        assertThat(invalidStrategy.statusCode()).isEqualTo(400);
        assertThat(invalidStrategy.body()).contains("\"code\":\"VALIDATION_FAILED\"");
    }

    @Test
    void channelAdminRoutesRejectMissingPermission() throws Exception {
        UUID integrationId = createIntegration("SLACK", "Support Slack");
        discovery.upsert(new DiscoveredChannel(
                integrationId,
                "C999",
                "support",
                ChannelGroupingStrategy.SLACK_ROOT_THREAD,
                true,
                null,
                "{}"));

        CookieManager anonymous = new CookieManager(null, CookiePolicy.ACCEPT_ALL);
        primeCsrf(client(anonymous), anonymous);
        assertThat(get(client(anonymous), "/api/v1/admin/channels").statusCode()).isEqualTo(401);

        createUser("plain@example.com", "USER");
        CookieManager plain = login("plain@example.com");
        HttpResponse<String> denied = get(client(plain), "/api/v1/admin/channels");
        assertThat(denied.statusCode()).isEqualTo(403);
        assertThat(denied.body()).contains("\"code\":\"ACCESS_DENIED\"");
    }

    @Test
    void userWithManageIntegrationsCannotListOrUpdateChannels() throws Exception {
        UUID integrationId = createIntegration("SLACK", "Support Slack");
        ChannelView channel = discovery.upsert(new DiscoveredChannel(
                integrationId,
                "C789",
                "triage",
                ChannelGroupingStrategy.SLACK_ROOT_THREAD,
                true,
                null,
                "{}"));

        UUID userId = createUser("delegated@example.com", "USER");
        jdbc.update(
                "INSERT INTO user_permissions (user_id, permission_code) VALUES (?, 'manage_integrations')",
                userId);
        CookieManager delegated = login("delegated@example.com");

        HttpResponse<String> listed = get(client(delegated), "/api/v1/admin/channels");
        assertThat(listed.statusCode()).isEqualTo(403);
        assertThat(listed.body()).contains("\"code\":\"ACCESS_DENIED\"");

        HttpResponse<String> updated = mutate(
                delegated,
                "PATCH",
                "/api/v1/admin/channels/" + channel.id(),
                "{\"ignored\":true}");
        assertThat(updated.statusCode()).isEqualTo(403);
        assertThat(updated.body()).contains("\"code\":\"ACCESS_DENIED\"");
        assertThat(jdbc.queryForObject(
                "SELECT ignored FROM channels WHERE id = ?", Boolean.class, channel.id())).isFalse();
    }

    @Test
    void customAccountWithoutThePermissionCannotManageChannels() throws Exception {
        UUID integrationId = createIntegration("SLACK", "Support Slack");
        ChannelView channel = discovery.upsert(new DiscoveredChannel(
                integrationId,
                "C790",
                "triage",
                ChannelGroupingStrategy.SLACK_ROOT_THREAD,
                true,
                null,
                "{}"));

        UUID adminId = createUser("default-admin@example.com", "CUSTOM");
        jdbc.update("DELETE FROM user_permissions WHERE user_id = ?", adminId);
        assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM user_permissions WHERE user_id = ?", Integer.class, adminId)).isZero();
        CookieManager administrator = login("default-admin@example.com");

        assertThat(get(client(administrator), "/api/v1/admin/channels").statusCode()).isEqualTo(403);
        HttpResponse<String> updated = mutate(
                administrator,
                "PATCH",
                "/api/v1/admin/channels/" + channel.id(),
                "{\"ignored\":true}");
        assertThat(updated.statusCode()).isEqualTo(403);
        assertThat(jdbc.queryForObject(
                "SELECT ignored FROM channels WHERE id = ?", Boolean.class, channel.id())).isFalse();
    }

    private static UUID createIntegration(String provider, String name) {
        return jdbc.queryForObject("""
                INSERT INTO integrations (provider, display_name, status, health, config_json)
                VALUES (?, ?, 'ENABLED', 'HEALTHY', '{}'::jsonb)
                RETURNING id
                """, UUID.class, provider, name);
    }

    private static UUID createCustomer(String name) {
        return jdbc.queryForObject(
                "INSERT INTO customers (name, active) VALUES (?, TRUE) RETURNING id",
                UUID.class,
                name);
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
            jdbc.update("INSERT INTO user_permissions (user_id, permission_code) VALUES (?, 'manage_integrations') ON CONFLICT DO NOTHING", userId);
        }
        return userId;
    }

    private static CookieManager login(String email) throws Exception {
        CookieManager cookies = new CookieManager(null, CookiePolicy.ACCEPT_ALL);
        HttpClient http = client(cookies);
        primeCsrf(http, cookies);
        HttpResponse<String> response = mutate(
                cookies,
                "POST",
                "/api/v1/auth/login",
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
        return String.join("-", "test", "only", "channel", "credential");
    }
}
