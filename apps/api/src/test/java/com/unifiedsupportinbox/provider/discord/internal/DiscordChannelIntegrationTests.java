package com.unifiedsupportinbox.provider.discord.internal;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.unifiedsupportinbox.UsiApiApplication;
import com.unifiedsupportinbox.integration.IntegrationProvider;
import com.unifiedsupportinbox.messaging.MessageBodyFormat;
import com.unifiedsupportinbox.messaging.MessageDeliveryProvider.DeliveryCommand;
import com.unifiedsupportinbox.messaging.MessageDeliveryProvider.Outcome;
import com.unifiedsupportinbox.testing.TestInfrastructure;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * DEC-DISCORD-CHANNEL-001 end to end against a synthetic Discord REST API: an administrator connects a server with a
 * write-only bot token, channels are discovered switched off, a channel turned on turns root messages into Cases,
 * replies and thread messages join them, and agent replies go into the thread or answer the first message.
 */
@Tag("integration")
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class DiscordChannelIntegrationTests {

    private static final PostgreSQLContainer POSTGRES = TestInfrastructure.postgres();
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String GUILD = "111111111111111111";
    private static final String APPLICATION = "222222222222222222";
    private static final String SUPPORT_CHANNEL = "333333333333333333";
    private static final String VOICE_CHANNEL = "333333333333333334";
    private static final String CUSTOMER = "555555555555555555";
    private static final String BOT_TOKEN = "test-only-discord-bot-token";
    private static final String ADMIN_EMAIL = "discord-admin@example.test";
    private static final String ADMIN_CREDENTIAL = "test-only-discord-admin-credential";
    private static final String USER_EMAIL = "discord-user@example.test";
    private static final String USER_CREDENTIAL = "test-only-discord-user-credential";
    private static final List<String> POSTED = new CopyOnWriteArrayList<>();
    private static final AtomicReference<String> POST_RESPONSE = new AtomicReference<>("200 {\"id\":\"777777777777777771\"}");

    private static HttpServer discord;
    private static ConfigurableApplicationContext context;
    private static JdbcTemplate jdbc;
    private static URI origin;
    private static UUID customerId;
    private static UUID integrationId;

    @BeforeAll
    static void start() throws Exception {
        discord = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        discord.createContext("/api/v10/", DiscordChannelIntegrationTests::discord);
        discord.start();
        POSTGRES.start();
        context = new SpringApplicationBuilder(UsiApiApplication.class).profiles("test").run(
                "--server.port=0", "--server.address=127.0.0.1",
                "--spring.datasource.url=" + POSTGRES.getJdbcUrl(), "--spring.datasource.username=" + POSTGRES.getUsername(),
                "--spring.datasource.password=" + POSTGRES.getPassword(), "--spring.datasource.driver-class-name=" + POSTGRES.getDriverClassName(),
                "--spring.flyway.enabled=true", "--spring.jpa.hibernate.ddl-auto=validate",
                "--spring.session.jdbc.initialize-schema=never", "--usi.bootstrap-admin.enabled=false",
                "--usi.object-storage.access-key=test-only-access", "--usi.object-storage.secret-key=test-only-secret",
                "--usi.object-storage.endpoint=http://127.0.0.1:9", "--management.otlp.metrics.export.enabled=false",
                "--usi.providers.discord.api-base-url=http://127.0.0.1:" + discord.getAddress().getPort() + "/api/v10");
        jdbc = context.getBean(JdbcTemplate.class);
        origin = URI.create("http://127.0.0.1:" + context.getEnvironment().getProperty("local.server.port"));
        PasswordEncoder encoder = context.getBean(PasswordEncoder.class);
        UUID admin = jdbc.queryForObject("INSERT INTO users (email, display_name, password_hash, role, active) VALUES (?, 'Discord Admin', ?, 'ADMIN', TRUE) RETURNING id",
                UUID.class, ADMIN_EMAIL, encoder.encode(ADMIN_CREDENTIAL));
        jdbc.update("INSERT INTO user_permissions (user_id, permission_code) VALUES (?, 'manage_integrations') ON CONFLICT DO NOTHING", admin);
        jdbc.update("INSERT INTO users (email, display_name, password_hash, role, active) VALUES (?, 'Agent', ?, 'USER', TRUE)",
                USER_EMAIL, encoder.encode(USER_CREDENTIAL));
        customerId = jdbc.queryForObject("INSERT INTO customers (name) VALUES ('Discord community') RETURNING id", UUID.class);
    }

    @AfterAll
    static void stop() {
        if (context != null) context.close();
        if (discord != null) discord.stop(0);
        POSTGRES.stop();
    }

    @Test
    @Order(1)
    void onlyAnAdministratorConnectsAServerAndChannelsAreDiscoveredSwitchedOff() throws Exception {
        var user = login(USER_EMAIL, USER_CREDENTIAL);
        assertThat(user.send("POST", "/api/v1/admin/integrations/discord", body(BOT_TOKEN)).statusCode()).isEqualTo(403);

        var admin = login(ADMIN_EMAIL, ADMIN_CREDENTIAL);
        var rejected = admin.send("POST", "/api/v1/admin/integrations/discord", body("test-only-wrong-token"));
        assertThat(rejected.statusCode()).isEqualTo(400);
        assertThat(rejected.body()).contains("DISCORD_TOKEN_INVALID").doesNotContain("test-only-wrong-token");

        var created = admin.send("POST", "/api/v1/admin/integrations/discord", body(BOT_TOKEN));
        assertThat(created.statusCode()).as(created.body()).isEqualTo(201);
        assertThat(created.body()).doesNotContain(BOT_TOKEN);
        JsonNode view = JSON.readTree(created.body());
        integrationId = UUID.fromString(view.path("integrationId").asText());
        assertThat(view.path("guildName").asText()).isEqualTo("ACME Community");
        assertThat(view.path("botTokenConfigured").asBoolean()).isTrue();
        assertThat(view.path("installUrl").asText()).startsWith("https://discord.com/oauth2/authorize?client_id=" + APPLICATION)
                .contains("scope=bot").contains("guild_id=" + GUILD).contains("permissions=274877975552");

        var channels = jdbc.queryForList("SELECT external_channel_id, name, ignored, customer_id FROM channels WHERE integration_id = ?", integrationId);
        assertThat(channels).hasSize(1);
        assertThat(channels.getFirst().get("external_channel_id")).isEqualTo(SUPPORT_CHANNEL);
        assertThat(channels.getFirst().get("name")).isEqualTo("#wsparcie");
        assertThat(channels.getFirst().get("ignored")).as("a new Discord channel is read only after it is turned on").isEqualTo(true);
        assertThat(channels.getFirst().get("customer_id")).isEqualTo(customerId);

        byte[] stored = jdbc.queryForObject("SELECT ciphertext FROM provider_installed_secrets WHERE secret_ref = ?", byte[].class,
                "installed/discord/" + GUILD);
        assertThat(new String(stored, StandardCharsets.ISO_8859_1)).doesNotContain(BOT_TOKEN);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_events WHERE metadata_json::text LIKE ?", Integer.class,
                "%" + BOT_TOKEN + "%")).isZero();
        assertThat(admin.send("POST", "/api/v1/admin/integrations/discord", body(BOT_TOKEN)).statusCode()).isEqualTo(409);

        var tested = admin.send("POST", "/api/v1/admin/integrations/" + integrationId + "/test", "");
        assertThat(tested.statusCode()).as(tested.body()).isEqualTo(200);
        assertThat(JSON.readTree(tested.body()).path("outcome").asText()).isEqualTo("SUCCESS");
    }

    @Test
    @Order(2)
    void rootMessagesOpenCasesAndRepliesAndThreadMessagesJoinThem() throws Exception {
        dispatch("MESSAGE_CREATE", message("444444444444444440", SUPPORT_CHANNEL, 0, "Before the channel was turned on", null, false));
        drain();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM cases WHERE provider = 'DISCORD'", Integer.class)).isZero();

        UUID channelId = jdbc.queryForObject("SELECT id FROM channels WHERE integration_id = ?", UUID.class, integrationId);
        var admin = login(ADMIN_EMAIL, ADMIN_CREDENTIAL);
        assertThat(admin.send("PATCH", "/api/v1/admin/channels/" + channelId, "{\"ignored\":false}").statusCode()).isEqualTo(200);

        dispatch("MESSAGE_CREATE", message("444444444444444441", SUPPORT_CHANNEL, 0, "Bot nie odpowiada na komendy", null, false));
        dispatch("MESSAGE_CREATE", message("444444444444444442", SUPPORT_CHANNEL, 19, "Nadal nie działa", "444444444444444441", false));
        dispatch("MESSAGE_CREATE", message("444444444444444443", SUPPORT_CHANNEL, 0, "Automatyczny komunikat", null, true));
        dispatch("MESSAGE_CREATE", message("444444444444444444", SUPPORT_CHANNEL, 0, "Inne pytanie: role na serwerze", null, false));
        drain();
        dispatch("THREAD_CREATE", JSON.readTree("""
                {"id":"444444444444444441","guild_id":"%s","parent_id":"%s","type":11,"name":"Bot nie odpowiada"}
                """.formatted(GUILD, SUPPORT_CHANNEL)));
        dispatch("MESSAGE_CREATE", message("444444444444444445", "444444444444444441", 0, "Szczegóły w wątku", null, false));
        drain();

        List<String> threads = jdbc.queryForList("SELECT external_thread_key FROM cases WHERE provider = 'DISCORD' ORDER BY created_at", String.class);
        assertThat(threads).containsExactly("444444444444444441", "444444444444444444");
        UUID first = jdbc.queryForObject("SELECT id FROM cases WHERE external_thread_key = '444444444444444441'", UUID.class);
        assertThat(jdbc.queryForList("SELECT body FROM messages WHERE case_id = ? ORDER BY created_at, id", String.class, first))
                .containsExactly("Bot nie odpowiada na komendy", "Nadal nie działa", "Szczegóły w wątku");
        assertThat(jdbc.queryForObject("SELECT health = 'HEALTHY' AND last_event_at IS NOT NULL FROM integrations WHERE id = ?", Boolean.class, integrationId))
                .as("a received message shows in the connection's state").isTrue();
        assertThat(jdbc.queryForObject("SELECT author_name FROM messages WHERE case_id = ? ORDER BY created_at LIMIT 1", String.class, first))
                .isEqualTo("Kasia");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM messages WHERE body = 'Automatyczny komunikat'", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT external_conversation_id FROM cases WHERE id = ?", String.class, first)).isEqualTo(SUPPORT_CHANNEL);
    }

    @Test
    @Order(3)
    void agentRepliesGoIntoTheThreadOrAnswerTheFirstMessageWithoutPinging() throws Exception {
        var provider = context.getBean(DiscordMessageDeliveryProvider.class);
        UUID threaded = jdbc.queryForObject("SELECT id FROM cases WHERE external_thread_key = '444444444444444441'", UUID.class);
        AtomicReference<String> accepted = new AtomicReference<>();
        var result = provider.deliver(new DeliveryCommand(UUID.randomUUID(), "delivery-1", threaded, IntegrationProvider.DISCORD,
                integrationId, SUPPORT_CHANNEL, "444444444444444441", "Sprawdzamy @everyone", MessageBodyFormat.PLAIN_TEXT,
                UUID.randomUUID().toString(), null, accepted::set));
        assertThat(result.outcome()).isEqualTo(Outcome.SENT);
        assertThat(accepted.get()).isEqualTo("777777777777777771");
        String request = POSTED.getLast();
        assertThat(request).startsWith("Bot " + BOT_TOKEN + " /api/v10/channels/444444444444444441/messages\n");
        JsonNode body = JSON.readTree(request.substring(request.indexOf('\n') + 1));
        assertThat(body.path("content").asText()).isEqualTo("Sprawdzamy @everyone");
        assertThat(body.path("allowed_mentions").path("parse").isEmpty()).isTrue();
        assertThat(body.path("enforce_nonce").asBoolean()).isTrue();
        assertThat(body.path("nonce").asText()).hasSize(25).isEqualTo(DiscordMessageDeliveryProvider.nonce("delivery-1"));
        assertThat(body.has("message_reference")).isFalse();

        UUID root = jdbc.queryForObject("SELECT id FROM cases WHERE external_thread_key = '444444444444444444'", UUID.class);
        provider.deliver(new DeliveryCommand(UUID.randomUUID(), "delivery-2", root, IntegrationProvider.DISCORD, integrationId,
                SUPPORT_CHANNEL, "444444444444444444", "Role nadaje moderator.", MessageBodyFormat.PLAIN_TEXT, UUID.randomUUID().toString()));
        request = POSTED.getLast();
        assertThat(request).contains(" /api/v10/channels/" + SUPPORT_CHANNEL + "/messages\n");
        assertThat(JSON.readTree(request.substring(request.indexOf('\n') + 1)).path("message_reference").path("message_id").asText())
                .isEqualTo("444444444444444444");

        POST_RESPONSE.set("429 {\"message\":\"You are being rate limited.\",\"retry_after\":1.5,\"global\":false}");
        var limited = provider.deliver(new DeliveryCommand(UUID.randomUUID(), "delivery-3", root, IntegrationProvider.DISCORD,
                integrationId, SUPPORT_CHANNEL, "444444444444444444", "Jeszcze raz", MessageBodyFormat.PLAIN_TEXT, UUID.randomUUID().toString()));
        assertThat(limited.outcome()).isEqualTo(Outcome.TRANSIENT_FAILURE);
        assertThat(limited.retryAfter()).isEqualTo(Duration.ofMillis(1500));
        POST_RESPONSE.set("200 {\"id\":\"777777777777777772\"}");

        var agent = login(USER_EMAIL, USER_CREDENTIAL);
        assertThat(agent.send("POST", "/api/v1/cases/" + root + "/claim", "{}", UUID.randomUUID().toString()).statusCode()).isBetween(200, 299);
        var tooLong = agent.send("POST", "/api/v1/cases/" + root + "/messages",
                "{\"body\":\"" + "x".repeat(2001) + "\",\"bodyFormat\":\"PLAIN_TEXT\"}", UUID.randomUUID().toString());
        assertThat(tooLong.statusCode()).isEqualTo(400);
        assertThat(tooLong.body()).contains("2000");
    }

    private static void dispatch(String type, JsonNode data) {
        var server = context.getBean(DiscordServerRepository.class).find(integrationId).orElseThrow();
        context.getBean(DiscordInboundIntake.class).dispatch(server, type, data);
    }

    private static void drain() {
        context.getBean(DiscordInboundWorker.class).drain();
    }

    private static JsonNode message(String id, String channel, int type, String content, String reference, boolean bot) {
        String ref = reference == null ? "" : ",\"message_reference\":{\"message_id\":\"" + reference + "\",\"channel_id\":\"" + channel + "\"}";
        return JSON.readTree("""
                {"id":"%s","channel_id":"%s","guild_id":"%s","type":%d,"content":"%s","timestamp":"%s",
                 "author":{"id":"%s","username":"kasia_k","global_name":"Kasia","bot":%s},"attachments":[]%s}
                """.formatted(id, channel, GUILD, type, content, Instant.now(), CUSTOMER, bot, ref));
    }

    private static String body(String token) {
        return """
                {"applicationId":"%s","guildId":"%s","defaultCustomerId":"%s","botToken":"%s"}
                """.formatted(APPLICATION, GUILD, customerId, token);
    }

    private static void discord(HttpExchange exchange) throws java.io.IOException {
        String auth = exchange.getRequestHeaders().getFirst("Authorization");
        String path = exchange.getRequestURI().getPath();
        boolean authorized = ("Bot " + BOT_TOKEN).equals(auth);
        int status;
        String response;
        if (!authorized) {
            status = 401;
            response = "{\"message\":\"401: Unauthorized\",\"code\":0}";
        } else if (path.equals("/api/v10/guilds/" + GUILD)) {
            status = 200;
            response = "{\"id\":\"" + GUILD + "\",\"name\":\"ACME Community\"}";
        } else if (path.equals("/api/v10/guilds/" + GUILD + "/channels")) {
            status = 200;
            response = "[{\"id\":\"" + SUPPORT_CHANNEL + "\",\"type\":0,\"name\":\"wsparcie\"},{\"id\":\"" + VOICE_CHANNEL + "\",\"type\":2,\"name\":\"Głosowy\"}]";
        } else if (path.equals("/api/v10/guilds/" + GUILD + "/threads/active")) {
            status = 200;
            response = "{\"threads\":[],\"members\":[]}";
        } else if ("POST".equals(exchange.getRequestMethod()) && path.matches("/api/v10/channels/[0-9]+/messages")) {
            POSTED.add(auth + " " + path + "\n" + new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            String configured = POST_RESPONSE.get();
            status = Integer.parseInt(configured.substring(0, 3));
            response = configured.substring(4);
        } else {
            status = 404;
            response = "{\"message\":\"Unknown\",\"code\":10003}";
        }
        byte[] bytes = response.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }

    private static HttpSession login(String email, String password) throws Exception {
        var cookies = new CookieManager(null, CookiePolicy.ACCEPT_ALL);
        var client = HttpClient.newBuilder().cookieHandler(cookies).build();
        client.send(HttpRequest.newBuilder(origin.resolve("/api/v1/auth/me")).GET().build(), HttpResponse.BodyHandlers.discarding());
        var session = new HttpSession(client, cookies);
        var response = session.send("POST", "/api/v1/auth/login", "{\"email\":\"" + email + "\",\"password\":\"" + password + "\"}");
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        return session;
    }

    private record HttpSession(HttpClient client, CookieManager cookies) {
        HttpResponse<String> send(String method, String path, String body) throws Exception {
            return send(method, path, body, null);
        }

        HttpResponse<String> send(String method, String path, String body, String idempotencyKey) throws Exception {
            String csrf = cookies.getCookieStore().getCookies().stream().filter(cookie -> cookie.getName().equals("XSRF-TOKEN"))
                    .findFirst().map(java.net.HttpCookie::getValue).orElse("");
            var request = HttpRequest.newBuilder(origin.resolve(path)).header("Content-Type", "application/json")
                    .header("X-XSRF-TOKEN", csrf).method(method, HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
            if (idempotencyKey != null) request.header("Idempotency-Key", idempotencyKey);
            return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
        }
    }
}
