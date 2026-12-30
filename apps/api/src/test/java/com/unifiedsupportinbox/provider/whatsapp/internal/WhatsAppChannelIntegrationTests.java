package com.unifiedsupportinbox.provider.whatsapp.internal;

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
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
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
 * DEC-WHATSAPP-CHANNEL-001 end to end against a synthetic Graph API: an administrator connects a verified number with
 * write-only credentials, Meta's verification and signed webhooks are enforced, a contact's messages open and join one
 * Case, replies go out as text, and the 24-hour window blocks replies once it has closed.
 */
@Tag("integration")
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class WhatsAppChannelIntegrationTests {

    private static final PostgreSQLContainer POSTGRES = TestInfrastructure.postgres();
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String PHONE_NUMBER_ID = "1234567890123";
    private static final String CONTACT = "48555123456";
    private static final String ACCESS_TOKEN = "test-only-whatsapp-access-token";
    private static final String APP_SECRET = "test-only-whatsapp-app-secret";
    private static final String ADMIN_EMAIL = "wa-admin@example.test";
    private static final String ADMIN_CREDENTIAL = "test-only-wa-admin-credential";
    private static final String USER_EMAIL = "wa-user@example.test";
    private static final String USER_CREDENTIAL = "test-only-wa-user-credential";
    private static final String ACCOUNT_ID = "9988776655";
    private static final String APP_ID = "5544332211";
    private static final List<String> SETUP = new CopyOnWriteArrayList<>();
    private static final List<String> SENT = new CopyOnWriteArrayList<>();
    private static final AtomicReference<String> SEND_RESPONSE = new AtomicReference<>();

    private static HttpServer graph;
    private static ConfigurableApplicationContext context;
    private static JdbcTemplate jdbc;
    private static URI origin;
    private static UUID customerId;
    private static UUID integrationId;
    private static String verifyToken;

    @BeforeAll
    static void start() throws Exception {
        graph = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        graph.createContext("/v23.0/", WhatsAppChannelIntegrationTests::graph);
        graph.start();
        POSTGRES.start();
        context = new SpringApplicationBuilder(UsiApiApplication.class).profiles("test").run(
                "--server.port=0", "--server.address=127.0.0.1",
                "--spring.datasource.url=" + POSTGRES.getJdbcUrl(), "--spring.datasource.username=" + POSTGRES.getUsername(),
                "--spring.datasource.password=" + POSTGRES.getPassword(), "--spring.datasource.driver-class-name=" + POSTGRES.getDriverClassName(),
                "--spring.flyway.enabled=true", "--spring.jpa.hibernate.ddl-auto=validate",
                "--spring.session.jdbc.initialize-schema=never", "--usi.bootstrap-admin.enabled=false",
                "--usi.object-storage.access-key=test-only-access", "--usi.object-storage.secret-key=test-only-secret",
                "--usi.object-storage.endpoint=http://127.0.0.1:9", "--management.otlp.metrics.export.enabled=false",
                "--usi.provider-callbacks.whatsapp=https://hooks.example.test/api/v1/provider-callbacks/whatsapp",
                "--usi.providers.whatsapp.graph-base-url=http://127.0.0.1:" + graph.getAddress().getPort() + "/v23.0");
        jdbc = context.getBean(JdbcTemplate.class);
        origin = URI.create("http://127.0.0.1:" + context.getEnvironment().getProperty("local.server.port"));
        PasswordEncoder encoder = context.getBean(PasswordEncoder.class);
        UUID admin = jdbc.queryForObject("INSERT INTO users (email, display_name, password_hash, role, active) VALUES (?, 'WA Admin', ?, 'ADMIN', TRUE) RETURNING id",
                UUID.class, ADMIN_EMAIL, encoder.encode(ADMIN_CREDENTIAL));
        jdbc.update("INSERT INTO user_permissions (user_id, permission_code) VALUES (?, 'manage_integrations') ON CONFLICT DO NOTHING", admin);
        jdbc.update("INSERT INTO users (email, display_name, password_hash, role, active) VALUES (?, 'Agent', ?, 'USER', TRUE)",
                USER_EMAIL, encoder.encode(USER_CREDENTIAL));
        customerId = jdbc.queryForObject("INSERT INTO customers (name) VALUES ('WhatsApp customers') RETURNING id", UUID.class);
    }

    @AfterAll
    static void stop() {
        if (context != null) context.close();
        if (graph != null) graph.stop(0);
        POSTGRES.stop();
    }

    @Test
    @Order(1)
    void onlyAnAdministratorConnectsAVerifiedNumberAndTheCredentialsAreWriteOnly() throws Exception {
        var user = login(USER_EMAIL, USER_CREDENTIAL);
        assertThat(user.send("POST", "/api/v1/admin/integrations/whatsapp", body(ACCESS_TOKEN)).statusCode()).isEqualTo(403);

        var admin = login(ADMIN_EMAIL, ADMIN_CREDENTIAL);
        var rejected = admin.send("POST", "/api/v1/admin/integrations/whatsapp", body("test-only-wrong-token"));
        assertThat(rejected.statusCode()).isEqualTo(400);
        assertThat(rejected.body()).contains("WHATSAPP_TOKEN_INVALID").doesNotContain("test-only-wrong-token");

        var created = admin.send("POST", "/api/v1/admin/integrations/whatsapp", body(ACCESS_TOKEN));
        assertThat(created.statusCode()).as(created.body()).isEqualTo(201);
        assertThat(created.body()).doesNotContain(ACCESS_TOKEN).doesNotContain(APP_SECRET);
        JsonNode view = JSON.readTree(created.body());
        integrationId = UUID.fromString(view.path("integrationId").asText());
        verifyToken = view.path("verifyToken").asText();
        assertThat(view.path("status").asText()).isEqualTo("ENABLED");
        assertThat(view.path("displayPhoneNumber").asText()).isEqualTo("+48 555 000 111");
        assertThat(view.path("accessTokenConfigured").asBoolean()).isTrue();
        assertThat(view.path("appSecretConfigured").asBoolean()).isTrue();
        assertThat(view.path("webhookUrl").asText()).endsWith("/api/v1/provider-callbacks/whatsapp/" + integrationId);
        assertThat(verifyToken).hasSizeGreaterThanOrEqualTo(32);
        assertThat(view.path("webhookRegistered").asBoolean()).as("no business account ID, so the steps stay manual").isFalse();
        assertThat(SETUP).isEmpty();

        List<byte[]> stored = jdbc.queryForList("SELECT ciphertext FROM provider_installed_secrets WHERE secret_ref = ?",
                byte[].class, "installed/whatsapp/" + PHONE_NUMBER_ID);
        assertThat(stored).hasSize(3);
        stored.forEach(ciphertext -> assertThat(new String(ciphertext, StandardCharsets.ISO_8859_1))
                .doesNotContain(ACCESS_TOKEN).doesNotContain(APP_SECRET));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_events WHERE action = 'WHATSAPP_NUMBER_CONNECTED'", Integer.class)).isOne();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_events WHERE metadata_json::text LIKE ? OR metadata_json::text LIKE ?",
                Integer.class, "%" + ACCESS_TOKEN + "%", "%" + APP_SECRET + "%")).isZero();

        assertThat(admin.send("POST", "/api/v1/admin/integrations/whatsapp", body(ACCESS_TOKEN)).statusCode()).isEqualTo(409);

        var tested = admin.send("POST", "/api/v1/admin/integrations/" + integrationId + "/test", "");
        assertThat(tested.statusCode()).as(tested.body()).isEqualTo(200);
        assertThat(JSON.readTree(tested.body()).path("outcome").asText()).isEqualTo("SUCCESS");
    }

    @Test
    @Order(2)
    void theWebhookAndTheNumberAreSetUpInMetaWithoutManualSteps() throws Exception {
        var admin = login(ADMIN_EMAIL, ADMIN_CREDENTIAL);
        String path = "/api/v1/admin/integrations/" + integrationId + "/whatsapp-number";
        String settings = "{\"defaultCustomerId\":\"" + customerId + "\",\"businessAccountId\":\"%s\",\"registrationPin\":\"%s\"}";
        assertThat(admin.send("PUT", path, settings.formatted("abc", "")).statusCode()).isEqualTo(400);
        assertThat(admin.send("PUT", path, settings.formatted(ACCOUNT_ID, "12")).statusCode()).isEqualTo(400);
        var refused = admin.send("PUT", path, settings.formatted(ACCOUNT_ID, "000000"));
        assertThat(refused.statusCode()).isEqualTo(400);
        assertThat(refused.body()).contains("WHATSAPP_REGISTRATION_REJECTED").doesNotContain("000000");
        SETUP.clear();

        var saved = admin.send("PUT", path, settings.formatted(ACCOUNT_ID, "123456"));
        assertThat(saved.statusCode()).as(saved.body()).isEqualTo(200);
        JsonNode view = JSON.readTree(saved.body());
        assertThat(view.path("webhookRegistered").asBoolean()).isTrue();
        assertThat(view.path("businessAccountId").asText()).isEqualTo(ACCOUNT_ID);
        assertThat(view.path("status").asText()).as("saving settings does not stop receiving messages").isEqualTo("ENABLED");
        String callback = "https://hooks.example.test/api/v1/provider-callbacks/whatsapp/" + integrationId;
        assertThat(view.path("webhookUrl").asText()).isEqualTo(callback);
        assertThat(SETUP).hasSize(4);
        assertThat(SETUP.get(0)).startsWith("Bearer " + ACCESS_TOKEN + " /v23.0/" + PHONE_NUMBER_ID + "/register").contains("\"pin\":\"123456\"");
        assertThat(SETUP.get(1)).startsWith("Bearer " + APP_ID + "|" + APP_SECRET + " /v23.0/" + APP_ID + "/subscriptions")
                .contains(callback).contains(verifyToken).contains("\"fields\":\"messages\"");
        assertThat(SETUP.get(2)).startsWith("Bearer " + ACCESS_TOKEN + " /v23.0/" + ACCOUNT_ID + "/subscribed_apps");
        assertThat(SETUP.get(3)).startsWith("Bearer " + ACCESS_TOKEN + " /v23.0/" + PHONE_NUMBER_ID + " ").contains("override_callback_uri").contains(callback);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_events WHERE metadata_json::text LIKE '%123456\"%' AND action = 'WHATSAPP_NUMBER_UPDATED' AND metadata_json::text LIKE '%pin%'", Integer.class)).isZero();
    }

    @Test
    @Order(3)
    void metaVerificationAndSignedWebhooksAreEnforced() throws Exception {
        String path = "/api/v1/provider-callbacks/whatsapp/" + integrationId;
        assertThat(get(path + "?hub.mode=subscribe&hub.verify_token=wrong&hub.challenge=123").statusCode()).isEqualTo(403);
        var verified = get(path + "?hub.mode=subscribe&hub.verify_token=" + URLEncoder.encode(verifyToken, StandardCharsets.UTF_8)
                + "&hub.challenge=1158201444");
        assertThat(verified.statusCode()).isEqualTo(200);
        assertThat(verified.body()).isEqualTo("1158201444");

        String payload = webhook(CONTACT, "wamid.IN1", "text", "{\"body\":\"Dzień dobry, faktura się nie zgadza\"}");
        assertThat(post(path, payload, null).statusCode()).isEqualTo(401);
        assertThat(post(path, payload, "sha256=" + "0".repeat(64)).statusCode()).isEqualTo(401);
        assertThat(post(path, payload.replace("faktura", "rachunek"), sign(payload)).statusCode())
                .as("a signature over a different body is rejected").isEqualTo(401);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM inbound_events WHERE provider = 'WHATSAPP'", Integer.class)).isZero();
    }

    @Test
    @Order(4)
    void aContactsMessagesOpenAndJoinOneCaseMappedToTheDefaultCustomer() throws Exception {
        String path = "/api/v1/provider-callbacks/whatsapp/" + integrationId;
        String first = webhook(CONTACT, "wamid.IN1", "text", "{\"body\":\"Dzień dobry, faktura się nie zgadza\"}");
        assertThat(post(path, first, sign(first)).statusCode()).isEqualTo(200);
        assertThat(jdbc.queryForObject("SELECT health = 'HEALTHY' AND last_event_at IS NOT NULL FROM integrations WHERE id = ?", Boolean.class, integrationId))
                .as("a received message shows in the connection's state").isTrue();
        assertThat(post(path, first, sign(first)).statusCode()).as("a redelivered webhook is idempotent").isEqualTo(200);
        String image = webhook(CONTACT, "wamid.IN2", "image", "{\"id\":\"media-1\",\"caption\":\"zdjęcie faktury\",\"mime_type\":\"image/jpeg\"}");
        assertThat(post(path, image, sign(image)).statusCode()).isEqualTo(200);
        String status = """
                {"object":"whatsapp_business_account","entry":[{"id":"waba","changes":[{"field":"messages","value":{
                 "messaging_product":"whatsapp","metadata":{"display_phone_number":"48555000111","phone_number_id":"%s"},
                 "statuses":[{"id":"wamid.OUT0","status":"delivered","timestamp":"1700000000","recipient_id":"%s"}]}}]}]}
                """.formatted(PHONE_NUMBER_ID, CONTACT);
        assertThat(post(path, status, sign(status)).statusCode()).isEqualTo(200);
        drain();

        var created = jdbc.queryForMap("""
                SELECT c.id, c.customer_id, c.external_conversation_id, ch.name, ch.grouping_strategy
                FROM cases c JOIN channels ch ON ch.id = c.channel_id WHERE c.provider = 'WHATSAPP'
                """);
        assertThat(created.get("customer_id")).isEqualTo(customerId);
        assertThat(created.get("external_conversation_id")).isEqualTo(CONTACT);
        assertThat(created.get("name")).isEqualTo("Kasia (+" + CONTACT + ")");
        assertThat(created.get("grouping_strategy")).isEqualTo("WHATSAPP_CONTACT");
        List<String> bodies = jdbc.queryForList("SELECT body FROM messages WHERE case_id = ? ORDER BY created_at, id", String.class, created.get("id"));
        assertThat(bodies).containsExactly("Dzień dobry, faktura się nie zgadza",
                "[Image — attachments are not imported from WhatsApp]\nzdjęcie faktury");
    }

    @Test
    @Order(5)
    void anAgentReplyGoesOutAsTextWithinTheWindow() throws Exception {
        UUID caseId = jdbc.queryForObject("SELECT id FROM cases WHERE provider = 'WHATSAPP'", UUID.class);
        var agent = login(USER_EMAIL, USER_CREDENTIAL);
        assertThat(agent.send("POST", "/api/v1/cases/" + caseId + "/claim", "{}", UUID.randomUUID().toString()).statusCode()).isBetween(200, 299);
        JsonNode detail = JSON.readTree(agent.send("GET", "/api/v1/cases/" + caseId, null, null).body());
        assertThat(detail.path("availableActions").toString()).contains("REPLY");
        assertThat(detail.path("replyWindowClosesAt").asText()).isNotBlank();

        var tooLong = agent.send("POST", "/api/v1/cases/" + caseId + "/messages",
                "{\"body\":\"" + "x".repeat(4097) + "\",\"bodyFormat\":\"PLAIN_TEXT\"}", UUID.randomUUID().toString());
        assertThat(tooLong.statusCode()).isEqualTo(400);
        var queued = agent.send("POST", "/api/v1/cases/" + caseId + "/messages",
                "{\"body\":\"Sprawdzamy fakturę.\",\"bodyFormat\":\"PLAIN_TEXT\"}", UUID.randomUUID().toString());
        assertThat(queued.statusCode()).as(queued.body()).isEqualTo(202);

        SEND_RESPONSE.set("200 {\"messaging_product\":\"whatsapp\",\"messages\":[{\"id\":\"wamid.OUT1\"}]}");
        AtomicReference<String> accepted = new AtomicReference<>();
        var provider = context.getBean(WhatsAppMessageDeliveryProvider.class);
        var result = provider.deliver(new DeliveryCommand(UUID.randomUUID(), "delivery-1", caseId, IntegrationProvider.WHATSAPP,
                integrationId, CONTACT, null, "Sprawdzamy fakturę.", MessageBodyFormat.PLAIN_TEXT, UUID.randomUUID().toString(),
                null, accepted::set));
        assertThat(result.outcome()).isEqualTo(Outcome.SENT);
        assertThat(result.providerMessageRef()).isEqualTo("wamid.OUT1");
        assertThat(accepted.get()).isEqualTo("wamid.OUT1");
        JsonNode request = JSON.readTree(SENT.getLast().substring(SENT.getLast().indexOf('\n') + 1));
        assertThat(SENT.getLast()).startsWith("Bearer " + ACCESS_TOKEN + "\n");
        assertThat(request.path("to").asText()).isEqualTo(CONTACT);
        assertThat(request.path("type").asText()).isEqualTo("text");
        assertThat(request.path("text").path("body").asText()).isEqualTo("Sprawdzamy fakturę.");

        SEND_RESPONSE.set("400 {\"error\":{\"message\":\"Re-engagement message\",\"code\":131047}}");
        var closed = provider.deliver(new DeliveryCommand(UUID.randomUUID(), "delivery-2", caseId, IntegrationProvider.WHATSAPP,
                integrationId, CONTACT, null, "Druga odpowiedź", MessageBodyFormat.PLAIN_TEXT, UUID.randomUUID().toString()));
        assertThat(closed.outcome()).isEqualTo(Outcome.PERMANENT_FAILURE);
        assertThat(closed.errorCode()).isEqualTo("WHATSAPP_WINDOW_CLOSED");
    }

    @Test
    @Order(6)
    void afterTwentyFourHoursWithoutACustomerMessageNoReplyIsOfferedOrAccepted() throws Exception {
        UUID caseId = jdbc.queryForObject("SELECT id FROM cases WHERE provider = 'WHATSAPP'", UUID.class);
        jdbc.update("UPDATE messages SET provider_created_at = now() - interval '25 hours', created_at = now() - interval '25 hours'"
                + " WHERE case_id = ? AND inbound", caseId);
        var agent = login(USER_EMAIL, USER_CREDENTIAL);
        JsonNode detail = JSON.readTree(agent.send("GET", "/api/v1/cases/" + caseId, null, null).body());
        assertThat(detail.path("availableActions").toString()).doesNotContain("REPLY");
        var refused = agent.send("POST", "/api/v1/cases/" + caseId + "/messages",
                "{\"body\":\"Halo?\",\"bodyFormat\":\"PLAIN_TEXT\"}", UUID.randomUUID().toString());
        assertThat(refused.statusCode()).isEqualTo(409);

        String path = "/api/v1/provider-callbacks/whatsapp/" + integrationId;
        String again = webhook(CONTACT, "wamid.IN3", "text", "{\"body\":\"Jestem z powrotem\"}");
        assertThat(post(path, again, sign(again)).statusCode()).isEqualTo(200);
        drain();
        detail = JSON.readTree(agent.send("GET", "/api/v1/cases/" + caseId, null, null).body());
        assertThat(detail.path("availableActions").toString()).as("a new customer message reopens the window").contains("REPLY");
    }

    private static void drain() {
        context.getBean(WhatsAppInboundWorker.class).drain();
    }

    private static String webhook(String from, String id, String type, String content) {
        return """
                {"object":"whatsapp_business_account","entry":[{"id":"waba","changes":[{"field":"messages","value":{
                 "messaging_product":"whatsapp","metadata":{"display_phone_number":"48555000111","phone_number_id":"%s"},
                 "contacts":[{"profile":{"name":"Kasia"},"wa_id":"%s"}],
                 "messages":[{"from":"%s","id":"%s","timestamp":"%d","type":"%s","%s":%s}]}}]}]}
                """.formatted(PHONE_NUMBER_ID, from, from, id, java.time.Instant.now().getEpochSecond(), type, type, content);
    }

    private static String sign(String body) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(APP_SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        return "sha256=" + HexFormat.of().formatHex(mac.doFinal(body.getBytes(StandardCharsets.UTF_8)));
    }

    private static String body(String token) {
        return """
                {"displayName":"Infolinia WhatsApp","phoneNumberId":"%s","defaultCustomerId":"%s","accessToken":"%s","appSecret":"%s"}
                """.formatted(PHONE_NUMBER_ID, customerId, token, APP_SECRET);
    }

    private static void graph(HttpExchange exchange) throws java.io.IOException {
        String auth = exchange.getRequestHeaders().getFirst("Authorization");
        String path = exchange.getRequestURI().getPath();
        int status;
        String response;
        if ("GET".equals(exchange.getRequestMethod()) && path.equals("/v23.0/" + PHONE_NUMBER_ID)) {
            boolean ok = ("Bearer " + ACCESS_TOKEN).equals(auth);
            status = ok ? 200 : 401;
            response = ok ? "{\"display_phone_number\":\"+48 555 000 111\",\"verified_name\":\"ACME\",\"id\":\"" + PHONE_NUMBER_ID + "\"}"
                    : "{\"error\":{\"message\":\"Invalid OAuth access token.\",\"code\":190}}";
        } else if ("POST".equals(exchange.getRequestMethod()) && path.equals("/v23.0/" + PHONE_NUMBER_ID + "/messages")) {
            SENT.add(auth + "\n" + new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            String configured = SEND_RESPONSE.get();
            status = Integer.parseInt(configured.substring(0, 3));
            response = configured.substring(4);
        } else if ("GET".equals(exchange.getRequestMethod()) && path.equals("/v23.0/app")) {
            status = 200;
            response = "{\"id\":\"" + APP_ID + "\"}";
        } else if ("POST".equals(exchange.getRequestMethod())) {
            String sent = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            SETUP.add(auth + " " + path + " " + sent);
            status = sent.contains("\"pin\":\"000000\"") ? 400 : 200;
            response = status == 200 ? "{\"success\":true}" : "{\"error\":{\"code\":133005}}";
        } else {
            status = 404;
            response = "{}";
        }
        byte[] bytes = response.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }

    private static HttpResponse<String> get(String path) throws Exception {
        return HttpClient.newHttpClient().send(HttpRequest.newBuilder(origin.resolve(path)).GET().build(), HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> post(String path, String body, String signature) throws Exception {
        var request = HttpRequest.newBuilder(origin.resolve(path)).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
        if (signature != null) request.header("X-Hub-Signature-256", signature);
        return HttpClient.newHttpClient().send(request.build(), HttpResponse.BodyHandlers.ofString());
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
                    .header("X-XSRF-TOKEN", csrf)
                    .method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
            if (idempotencyKey != null) request.header("Idempotency-Key", idempotencyKey);
            return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
        }
    }
}
