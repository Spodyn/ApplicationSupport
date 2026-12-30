package com.unifiedsupportinbox.provider.telegram.internal;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import com.unifiedsupportinbox.UsiApiApplication;
import com.unifiedsupportinbox.integration.IntegrationProvider;
import com.unifiedsupportinbox.messaging.MessageBodyFormat;
import com.unifiedsupportinbox.messaging.MessageDeliveryProvider;
import com.unifiedsupportinbox.messaging.MessageDeliveryProvider.DeliveryCommand;
import com.unifiedsupportinbox.messaging.MessageDeliveryProvider.DeliveryResult;
import com.unifiedsupportinbox.messaging.MessageDeliveryProvider.MutationCommand;
import com.unifiedsupportinbox.messaging.MessageDeliveryProvider.MutationOutcome;
import com.unifiedsupportinbox.messaging.MessageDeliveryProvider.MutationTarget;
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
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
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
 * DEC-PROVIDER-TELEGRAM-001 end to end against a synthetic Bot API: an administrator connects a bot with a write-only
 * token, Telegram's updates open Cases of the default customer, and replies, edits and deletions go out as the bot.
 */
@Tag("integration")
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class TelegramBotChannelIntegrationTests {

    private static final PostgreSQLContainer POSTGRES = TestInfrastructure.postgres();
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final long BOT_ID = 700100200L;
    private static final String TOKEN = BOT_ID + ":test-only-telegram-bot-token-aaaa";
    private static final String OTHER_TOKEN = 700100999L + ":test-only-telegram-bot-token-bbbb";
    private static final String ADMIN_EMAIL = "tg-admin@example.test";
    private static final String ADMIN_CREDENTIAL = "test-only-tg-admin-credential";
    private static final String USER_EMAIL = "tg-user@example.test";
    private static final String USER_CREDENTIAL = "test-only-tg-user-credential";
    private static final String WEBHOOK = "/api/v1/provider-callbacks/telegram";
    private static final long PRIVATE_CHAT = 5550001L;
    private static final long FORUM = -1009990001L;

    private record Sent(String method, JsonNode body) {}

    private static final List<Sent> CALLS = new CopyOnWriteArrayList<>();
    /** Answers for the next send, edit or delete calls; empty means success. */
    private static final Deque<String> ANSWERS = new ArrayDeque<>();
    private static final AtomicReference<String> WEBHOOK_SECRET = new AtomicReference<>();

    private static HttpServer telegram;
    private static ConfigurableApplicationContext context;
    private static JdbcTemplate jdbc;
    private static URI origin;
    private static UUID customerId;
    private static UUID integrationId;
    private static long updates = 1000;

    @BeforeAll
    static void start() throws Exception {
        telegram = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        telegram.createContext("/", TelegramBotChannelIntegrationTests::telegram);
        telegram.start();
        POSTGRES.start();
        context = new SpringApplicationBuilder(UsiApiApplication.class).profiles("test").run(
                "--server.port=0", "--server.address=127.0.0.1",
                "--spring.datasource.url=" + POSTGRES.getJdbcUrl(), "--spring.datasource.username=" + POSTGRES.getUsername(),
                "--spring.datasource.password=" + POSTGRES.getPassword(), "--spring.datasource.driver-class-name=" + POSTGRES.getDriverClassName(),
                "--spring.flyway.enabled=true", "--spring.jpa.hibernate.ddl-auto=validate",
                "--spring.session.jdbc.initialize-schema=never", "--usi.bootstrap-admin.enabled=false",
                "--usi.object-storage.access-key=test-only-access", "--usi.object-storage.secret-key=test-only-secret",
                "--usi.object-storage.endpoint=http://127.0.0.1:9", "--management.otlp.metrics.export.enabled=false",
                "--usi.provider-callbacks.telegram=https://usi.example.test" + WEBHOOK,
                "--usi.providers.telegram.bot-api-base-url=http://127.0.0.1:" + telegram.getAddress().getPort());
        jdbc = context.getBean(JdbcTemplate.class);
        origin = URI.create("http://127.0.0.1:" + context.getEnvironment().getProperty("local.server.port"));
        PasswordEncoder encoder = context.getBean(PasswordEncoder.class);
        UUID admin = jdbc.queryForObject("INSERT INTO users (email, display_name, password_hash, role, active) VALUES (?, 'TG Admin', ?, 'ADMIN', TRUE) RETURNING id",
                UUID.class, ADMIN_EMAIL, encoder.encode(ADMIN_CREDENTIAL));
        jdbc.update("INSERT INTO user_permissions (user_id, permission_code) VALUES (?, 'manage_integrations') ON CONFLICT DO NOTHING", admin);
        jdbc.update("INSERT INTO users (email, display_name, password_hash, role, active) VALUES (?, 'Agent', ?, 'USER', TRUE)",
                USER_EMAIL, encoder.encode(USER_CREDENTIAL));
        customerId = jdbc.queryForObject("INSERT INTO customers (name) VALUES ('Telegram customers') RETURNING id", UUID.class);
    }

    @AfterAll
    static void stop() {
        if (context != null) context.close();
        if (telegram != null) telegram.stop(0);
        POSTGRES.stop();
    }

    @Test
    @Order(1)
    void onlyAnAdministratorConnectsAVerifiedBotAndItsTokenIsWriteOnly() throws Exception {
        String path = "/api/v1/admin/integrations/telegram-bot";
        assertThat(login(USER_EMAIL, USER_CREDENTIAL).send("POST", path, body(TOKEN)).statusCode()).isEqualTo(403);
        var admin = login(ADMIN_EMAIL, ADMIN_CREDENTIAL);
        String wrong = BOT_ID + ":test-only-telegram-wrong-token-x";
        var rejected = admin.send("POST", path, body(wrong));
        assertThat(rejected.statusCode()).isEqualTo(400);
        assertThat(rejected.body()).contains("TELEGRAM_BOT_TOKEN_INVALID").doesNotContain(wrong);
        assertThat(admin.send("POST", path, body("not a token")).body()).contains("TELEGRAM_BOT_TOKEN_INVALID");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM integrations", Integer.class)).isZero();

        var created = admin.send("POST", path, body(TOKEN));
        assertThat(created.statusCode()).as(created.body()).isEqualTo(201);
        assertThat(created.body()).doesNotContain(TOKEN).doesNotContain(WEBHOOK_SECRET.get());
        JsonNode view = JSON.readTree(created.body());
        integrationId = UUID.fromString(view.path("integrationId").asText());
        assertThat(view.path("status").asText()).isEqualTo("ENABLED");
        // Telegram dates have whole seconds; without this the test would write in the very second of connecting.
        jdbc.update("UPDATE integrations SET telegram_enabled_since = now() - interval '1 minute' WHERE id = ?", integrationId);
        assertThat(view.path("username").asText()).isEqualTo("usi_support_bot");
        assertThat(view.path("botTokenConfigured").asBoolean()).isTrue();
        assertThat(view.path("readsAllGroupMessages").asBoolean()).isFalse();
        JsonNode webhook = lastCall("setWebhook");
        assertThat(webhook.path("url").asText()).isEqualTo("https://usi.example.test" + WEBHOOK);
        assertThat(webhook.path("secret_token").asText()).matches("[A-Za-z0-9_-]{43}");
        assertThat(webhook.path("allowed_updates").toString()).contains("message", "edited_message", "my_chat_member");

        List<byte[]> stored = jdbc.queryForList("SELECT ciphertext FROM provider_installed_secrets WHERE secret_ref = ?",
                byte[].class, "installed/telegram/" + BOT_ID);
        assertThat(stored).hasSize(2);
        stored.forEach(ciphertext -> assertThat(new String(ciphertext, StandardCharsets.ISO_8859_1)).doesNotContain(TOKEN));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_events WHERE action = 'TELEGRAM_BOT_CONNECTED'", Integer.class)).isOne();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_events WHERE metadata_json::text LIKE ?", Integer.class,
                "%telegram-bot-token%")).isZero();
        assertThat(admin.send("POST", path, body(TOKEN)).statusCode()).isEqualTo(409);

        var tested = admin.send("POST", "/api/v1/admin/integrations/" + integrationId + "/test", "");
        assertThat(JSON.readTree(tested.body()).path("outcome").asText()).as(tested.body()).isEqualTo("SUCCESS");
    }

    @Test
    @Order(2)
    void theFirstPrivateMessageOpensACaseOfTheDefaultCustomerAndStartDoesNot() throws Exception {
        assertThat(update("message", message(1, PRIVATE_CHAT, "private", "\"text\":\"Halo\""), "wrong-secret")).isEqualTo(401);
        assertThat(update("message", message(1, PRIVATE_CHAT, "private", "\"text\":\"/start\""))).isEqualTo(200);
        process();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM cases", Integer.class)).isZero();
        assertThat(update("message", message(2, PRIVATE_CHAT, "private", "\"text\":\"Nie działa logowanie\""))).isEqualTo(200);
        assertThat(update("message", message(3, PRIVATE_CHAT, "private",
                "\"caption\":\"zrzut ekranu\",\"photo\":[{\"file_id\":\"small\"},{\"file_id\":\"large\"}]"))).isEqualTo(200);
        assertThat(update("message", message(4, PRIVATE_CHAT, "private", "\"pinned_message\":{\"message_id\":2}"))).isEqualTo(200);
        process();

        var created = jdbc.queryForMap("SELECT c.id, c.customer_id, ch.name, ch.ignored FROM cases c JOIN channels ch ON ch.id = c.channel_id");
        assertThat(created.get("customer_id")).isEqualTo(customerId);
        assertThat(created.get("name")).isEqualTo("Anna Nowak");
        assertThat(jdbc.queryForList("SELECT body FROM messages ORDER BY external_message_id", String.class))
                .containsExactly("Nie działa logowanie", "zrzut ekranu");
        assertThat(jdbc.queryForMap("SELECT provider_file_id, original_filename FROM attachments"))
                .containsEntry("provider_file_id", "large").containsEntry("original_filename", "photo.jpg");
        assertThat(jdbc.queryForObject("SELECT health = 'HEALTHY' AND last_event_at IS NOT NULL FROM integrations WHERE provider = 'TELEGRAM'", Boolean.class))
                .as("a received message shows in the connection's state").isTrue();

        String edit = message(2, PRIVATE_CHAT, "private", "\"edit_date\":" + (now() + 1) + ",\"text\":\"Nie działa logowanie do panelu\"");
        assertThat(update("edited_message", edit)).isEqualTo(200);
        process();
        assertThat(jdbc.queryForObject("SELECT body FROM messages WHERE external_message_id = '2'", String.class))
                .isEqualTo("Nie działa logowanie do panelu");
    }

    @Test
    @Order(3)
    void aGroupIsFoundWhenTheBotIsAddedFollowsItsNameAndSeparatesTopics() throws Exception {
        String chat = "\"chat\":{\"id\":" + FORUM + ",\"type\":\"supergroup\",\"is_forum\":true,\"title\":\"%s\"}";
        assertThat(update("my_chat_member", "{" + chat.formatted("Klienci") + ",\"date\":" + now()
                + ",\"from\":{\"id\":9},\"new_chat_member\":{\"status\":\"member\"}}")).isEqualTo(200);
        assertThat(jdbc.queryForMap("SELECT name, grouping_strategy, active FROM channels WHERE external_channel_id = ?", "" + FORUM))
                .containsEntry("name", "Klienci").containsEntry("grouping_strategy", "TELEGRAM_TOPIC").containsEntry("active", true);
        String text = "{\"message_id\":%d,\"date\":" + now() + "," + chat.formatted("Klienci VIP")
                + ",\"from\":{\"id\":77,\"is_bot\":false,\"first_name\":\"Jan\"}%s,\"text\":\"%s\"}";
        assertThat(update("message", text.formatted(20, ",\"is_topic_message\":true,\"message_thread_id\":15", "Faktura"))).isEqualTo(200);
        // A reply in "General" carries a thread id that is not a topic.
        assertThat(update("message", text.formatted(21, ",\"message_thread_id\":20", "Ogólne"))).isEqualTo(200);
        process();
        assertThat(jdbc.queryForObject("SELECT name FROM channels WHERE external_channel_id = ?", String.class, "" + FORUM)).isEqualTo("Klienci VIP");
        assertThat(jdbc.queryForList("SELECT external_thread_key FROM cases WHERE external_conversation_id = ? ORDER BY 1", String.class, "" + FORUM))
                .containsExactly("1", "15");

        assertThat(update("my_chat_member", "{" + chat.formatted("Klienci VIP") + ",\"date\":" + now()
                + ",\"from\":{\"id\":9},\"new_chat_member\":{\"status\":\"kicked\"}}")).isEqualTo(200);
        assertThat(jdbc.queryForObject("SELECT active FROM channels WHERE external_channel_id = ?", Boolean.class, "" + FORUM)).isFalse();
        assertThat(update("my_chat_member", "{" + chat.formatted("Klienci VIP") + ",\"date\":" + now()
                + ",\"from\":{\"id\":9},\"new_chat_member\":{\"status\":\"administrator\"}}")).isEqualTo(200);
        assertThat(jdbc.queryForObject("SELECT active FROM channels WHERE external_channel_id = ?", Boolean.class, "" + FORUM)).isTrue();
    }

    @Test
    @Order(4)
    void anAgentRepliesAsTheBotAndCanCorrectOrRemoveTheReply() throws Exception {
        UUID caseId = caseOf(PRIVATE_CHAT, null);
        var agent = login(USER_EMAIL, USER_CREDENTIAL);
        assertThat(agent.send("POST", "/api/v1/cases/" + caseId + "/claim", "{}", UUID.randomUUID().toString()).statusCode()).isBetween(200, 299);
        UUID question = jdbc.queryForObject("SELECT id FROM messages WHERE external_message_id = '2'", UUID.class);
        var queued = agent.send("POST", "/api/v1/cases/" + caseId + "/messages",
                "{\"body\":\"Sprawdzamy.\",\"bodyFormat\":\"PLAIN_TEXT\",\"replyToMessageId\":\"" + question + "\"}", UUID.randomUUID().toString());
        assertThat(queued.statusCode()).as(queued.body()).isEqualTo(202);
        UUID message = UUID.fromString(JSON.readTree(queued.body()).path("messageId").asText());

        AtomicReference<String> accepted = new AtomicReference<>();
        AtomicReference<MutationTarget> target = new AtomicReference<>();
        var first = deliver(message, caseId, PRIVATE_CHAT, null, "Sprawdzamy.", accepted, target);
        assertThat(first.outcome()).as(first.errorCode()).isEqualTo(Outcome.SENT);
        JsonNode sent = lastCall("sendMessage");
        assertThat(sent.path("chat_id").asLong()).isEqualTo(PRIVATE_CHAT);
        assertThat(sent.path("text").asText()).isEqualTo("Sprawdzamy.");
        assertThat(sent.path("reply_parameters").path("message_id").asLong()).isEqualTo(2);
        assertThat(sent.has("message_thread_id")).isFalse();
        int before = CALLS.size();
        assertThat(deliver(message, caseId, PRIVATE_CHAT, null, "Sprawdzamy.", accepted, target).providerMessageRef())
                .as("a repeated delivery does not send twice").isEqualTo(first.providerMessageRef());
        assertThat(CALLS).hasSize(before);

        var provider = provider();
        assertThat(provider.mutationCapability(target.get(), false, true).canEdit()).isTrue();
        assertThat(provider.mutate(mutation(message, "EDIT", "Poprawione.", target.get())).outcome()).isEqualTo(MutationOutcome.CONFIRMED);
        assertThat(lastCall("editMessageText").path("text").asText()).isEqualTo("Poprawione.");
        assertThat(provider.mutate(mutation(message, "DELETE", null, target.get())).outcome()).isEqualTo(MutationOutcome.CONFIRMED);
        ANSWERS.add("400 {\"ok\":false,\"description\":\"Bad Request: message to delete not found\"}");
        assertThat(provider.mutate(mutation(message, "DELETE", null, target.get())).outcome()).isEqualTo(MutationOutcome.CONFIRMED);
        ANSWERS.add("400 {\"ok\":false,\"description\":\"Bad Request: message can't be deleted\"}");
        assertThat(provider.mutate(mutation(message, "DELETE", null, target.get())).errorCode()).isEqualTo("TELEGRAM_MUTATION_REJECTED");
    }

    @Test
    @Order(5)
    void topicsLimitsBlocksAndMovedGroupsAreHandled() throws Exception {
        UUID topicCase = caseOf(FORUM, "15");
        assertThat(deliver(queued(topicCase), topicCase, FORUM, "15", "W temacie").outcome()).isEqualTo(Outcome.SENT);
        assertThat(lastCall("sendMessage").path("message_thread_id").asLong()).isEqualTo(15);
        UUID generalCase = caseOf(FORUM, "1");
        assertThat(deliver(queued(generalCase), generalCase, FORUM, "1", "W ogólnym").outcome()).isEqualTo(Outcome.SENT);
        assertThat(lastCall("sendMessage").has("message_thread_id")).as("Telegram refuses topic 1").isFalse();

        UUID limited = queued(topicCase);
        ANSWERS.add("429 {\"ok\":false,\"description\":\"Too Many Requests\",\"parameters\":{\"retry_after\":7}}");
        var wait = deliver(limited, topicCase, FORUM, "15", "Za szybko");
        assertThat(wait.outcome()).isEqualTo(Outcome.TRANSIENT_FAILURE);
        assertThat(wait.retryAfter()).hasSeconds(7);
        assertThat(deliver(limited, topicCase, FORUM, "15", "Za szybko").outcome()).as("the retry is sent").isEqualTo(Outcome.SENT);

        ANSWERS.add("403 {\"ok\":false,\"description\":\"Forbidden: bot was blocked by the user\"}");
        assertThat(deliver(queued(topicCase), topicCase, FORUM, "15", "x").errorCode()).isEqualTo("TELEGRAM_BOT_BLOCKED");
        ANSWERS.add("400 {\"ok\":false,\"description\":\"group chat was upgraded\",\"parameters\":{\"migrate_to_chat_id\":-1007770001}}");
        assertThat(deliver(queued(topicCase), topicCase, FORUM, "15", "Po zmianie grupy").outcome()).isEqualTo(Outcome.SENT);
        assertThat(lastCall("sendMessage").path("chat_id").asLong()).isEqualTo(-1007770001L);

        UUID lost = queued(topicCase);
        ANSWERS.add("200 not-json");
        assertThat(deliver(lost, topicCase, FORUM, "15", "?").errorCode()).isEqualTo("TELEGRAM_DELIVERY_UNCERTAIN");
        int before = CALLS.size();
        assertThat(deliver(lost, topicCase, FORUM, "15", "?").errorCode()).isEqualTo("TELEGRAM_DELIVERY_UNCERTAIN");
        assertThat(CALLS).as("an unconfirmed message is never sent again").hasSize(before);
    }

    @Test
    @Order(6)
    void aGroupTelegramTurnedIntoASupergroupStaysOneChannelAndOneCase() throws Exception {
        long old = -5550077L;
        long moved = -1005550077L;
        String from = ",\"from\":{\"id\":78,\"is_bot\":false,\"first_name\":\"Ewa\"}";
        String text = "{\"message_id\":%d,\"date\":" + now() + ",\"chat\":{\"id\":%d,\"type\":\"%s\",\"title\":\"Biuro\"}" + from + ",%s}";
        assertThat(update("message", text.formatted(10, old, "group", "\"text\":\"Przed\""))).isEqualTo(200);
        process();
        UUID channel = jdbc.queryForObject("SELECT id FROM channels WHERE external_channel_id = ?", UUID.class, "" + old);
        UUID caseId = caseOf(old, null);
        // Received but not processed yet when the group moves.
        assertThat(update("message", text.formatted(11, old, "group", "\"text\":\"W kolejce\""))).isEqualTo(200);

        // Telegram may introduce the supergroup before it says what it replaces, and says so in both chats.
        assertThat(update("my_chat_member", "{\"chat\":{\"id\":" + moved + ",\"type\":\"supergroup\",\"title\":\"Biuro\"},\"date\":" + now()
                + ",\"from\":{\"id\":9},\"new_chat_member\":{\"status\":\"member\"}}")).isEqualTo(200);
        assertThat(update("message", text.formatted(12, old, "group", "\"migrate_to_chat_id\":" + moved))).isEqualTo(200);
        assertThat(update("message", text.formatted(1, moved, "supergroup", "\"migrate_from_chat_id\":" + old))).isEqualTo(200);
        assertThat(update("my_chat_member", "{\"chat\":{\"id\":" + old + ",\"type\":\"group\",\"title\":\"Biuro\"},\"date\":" + now()
                + ",\"from\":{\"id\":9},\"new_chat_member\":{\"status\":\"left\"}}")).isEqualTo(200);
        // The supergroup numbers its messages from the start again, so 10 is a new message.
        assertThat(update("message", text.formatted(10, moved, "supergroup", "\"text\":\"Po\""))).isEqualTo(200);
        process();

        assertThat(jdbc.queryForList("SELECT id FROM channels WHERE external_channel_id IN (?, ?) AND active", UUID.class, "" + old, "" + moved))
                .containsExactly(channel);
        assertThat(caseOf(moved, null)).isEqualTo(caseId);
        assertThat(jdbc.queryForList("SELECT body FROM messages WHERE case_id = ? ORDER BY created_at, id", String.class, caseId))
                .containsExactlyInAnyOrder("Przed", "W kolejce", "Po");
    }

    @Test
    @Order(7)
    void theTokenCanBeRenewedOnlyForTheSameBotAndADisabledBotStoresNothing() throws Exception {
        var admin = login(ADMIN_EMAIL, ADMIN_CREDENTIAL);
        String path = "/api/v1/admin/integrations/" + integrationId + "/telegram-bot";
        String secret = WEBHOOK_SECRET.get();
        var other = admin.send("PUT", path, body(OTHER_TOKEN));
        assertThat(other.statusCode()).isEqualTo(400);
        assertThat(other.body()).contains("TELEGRAM_BOT_MISMATCH");
        var saved = admin.send("PUT", path, "{\"displayName\":\"Nowa nazwa\",\"defaultCustomerId\":\"" + customerId + "\"}");
        assertThat(saved.statusCode()).as(saved.body()).isEqualTo(200);
        assertThat(JSON.readTree(saved.body()).path("displayName").asText()).isEqualTo("Nowa nazwa");
        assertThat(WEBHOOK_SECRET.get()).as("updates in flight stay valid").isEqualTo(secret);

        jdbc.update("UPDATE integrations SET status = 'DISABLED' WHERE id = ?", integrationId);
        int events = jdbc.queryForObject("SELECT count(*) FROM inbound_events", Integer.class);
        assertThat(update("message", message(50, 6660001, "private", "\"text\":\"Halo\""))).isEqualTo(401);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM inbound_events", Integer.class)).isEqualTo(events);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM channels WHERE external_channel_id = '6660001'", Integer.class)).isZero();
    }

    private static MessageDeliveryProvider provider() {
        return context.getBean(TelegramMessageDeliveryProvider.class);
    }

    private static DeliveryResult deliver(UUID message, UUID caseId, long chat, String thread, String text) {
        return deliver(message, caseId, chat, thread, text, new AtomicReference<>(), new AtomicReference<>());
    }

    private static DeliveryResult deliver(UUID message, UUID caseId, long chat, String thread, String text,
            AtomicReference<String> accepted, AtomicReference<MutationTarget> target) {
        return provider().deliver(new DeliveryCommand(message, "delivery-" + message, caseId, IntegrationProvider.TELEGRAM, integrationId,
                Long.toString(chat), thread, text, MessageBodyFormat.PLAIN_TEXT, UUID.randomUUID().toString(), null,
                accepted::set, target::set, MessageDeliveryProvider.Sender.BOT));
    }

    private static MutationCommand mutation(UUID message, String action, String body, MutationTarget target) {
        return new MutationCommand(UUID.randomUUID(), message, integrationId, IntegrationProvider.TELEGRAM, Long.toString(PRIVATE_CHAT),
                action, body, MessageBodyFormat.PLAIN_TEXT, target);
    }

    private static UUID caseOf(long chat, String thread) {
        return jdbc.queryForObject("SELECT id FROM cases WHERE external_conversation_id = ? AND (CAST(? AS text) IS NULL OR external_thread_key = ?)",
                UUID.class, Long.toString(chat), thread, thread);
    }

    private static UUID queued(UUID caseId) {
        return jdbc.queryForObject("INSERT INTO messages (case_id, inbound, body, body_format, kind, correlation_id, delivery_status, author_user_id) SELECT ?, FALSE, 'x', 'PLAIN_TEXT', 'SUPPORT', 'test', 'QUEUED', id FROM users WHERE role = 'USER' RETURNING id",
                UUID.class, caseId);
    }

    private static void process() {
        var worker = context.getBean(TelegramInboundWorker.class);
        jdbc.queryForList("SELECT id FROM inbound_events WHERE status = 'RECEIVED' ORDER BY external_event_id", UUID.class).forEach(worker::process);
    }

    private static long now() {
        return Instant.now().getEpochSecond();
    }

    private static String message(long id, long chat, String type, String content) {
        return "{\"message_id\":" + id + ",\"date\":" + now() + ",\"chat\":{\"id\":" + chat + ",\"type\":\"" + type
                + "\",\"first_name\":\"Anna\",\"last_name\":\"Nowak\"},\"from\":{\"id\":" + chat
                + ",\"is_bot\":false,\"first_name\":\"Anna\",\"last_name\":\"Nowak\"}," + content + "}";
    }

    private static int update(String type, String content) throws Exception {
        return update(type, content, WEBHOOK_SECRET.get());
    }

    private static int update(String type, String content, String secret) throws Exception {
        return HttpClient.newHttpClient().send(HttpRequest.newBuilder(origin.resolve(WEBHOOK)).header("Content-Type", "application/json")
                .header("X-Telegram-Bot-Api-Secret-Token", secret)
                .POST(HttpRequest.BodyPublishers.ofString("{\"update_id\":" + ++updates + ",\"" + type + "\":" + content + "}", StandardCharsets.UTF_8)).build(),
                HttpResponse.BodyHandlers.ofString()).statusCode();
    }

    private static JsonNode lastCall(String method) {
        return CALLS.stream().filter(call -> call.method().equals(method)).reduce((first, second) -> second).orElseThrow().body();
    }

    private static String body(String token) {
        return "{\"displayName\":\"Bot wsparcia\",\"defaultCustomerId\":\"" + customerId + "\",\"botToken\":\"" + token + "\"}";
    }

    private static void telegram(HttpExchange exchange) throws java.io.IOException {
        String path = exchange.getRequestURI().getPath();
        String method = path.substring(path.lastIndexOf('/') + 1);
        String raw = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        String answer;
        if (!path.startsWith("/bot" + TOKEN + "/") && !path.startsWith("/bot" + OTHER_TOKEN + "/")) {
            answer = "401 {\"ok\":false,\"error_code\":401,\"description\":\"Unauthorized\"}";
        } else if ("getFile".equals(method)) {
            answer = "400 {\"ok\":false,\"description\":\"Bad Request: invalid file_id\"}";
        } else {
            JsonNode body = JSON.readTree(raw);
            CALLS.add(new Sent(method, body));
            answer = switch (method) {
                case "getMe" -> "200 {\"ok\":true,\"result\":{\"id\":" + (path.contains(OTHER_TOKEN) ? 700100999L : BOT_ID)
                        + ",\"is_bot\":true,\"username\":\"usi_support_bot\",\"can_read_all_group_messages\":false}}";
                case "getWebhookInfo" -> "200 {\"ok\":true,\"result\":{\"url\":\"https://usi.example.test" + WEBHOOK + "\"}}";
                case "setWebhook" -> {
                    WEBHOOK_SECRET.set(body.path("secret_token").asText());
                    yield "200 {\"ok\":true,\"result\":true}";
                }
                default -> ANSWERS.isEmpty() ? "200 {\"ok\":true,\"result\":{\"message_id\":" + (900 + CALLS.size()) + "}}" : ANSWERS.remove();
            };
        }
        byte[] bytes = answer.substring(4).getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(Integer.parseInt(answer.substring(0, 3)), bytes.length);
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
                    .header("X-XSRF-TOKEN", csrf)
                    .method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
            if (idempotencyKey != null) request.header("Idempotency-Key", idempotencyKey);
            return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
        }
    }
}
