package com.unifiedsupportinbox.provider.teamspersonal.internal;

import static org.assertj.core.api.Assertions.assertThat;

import com.unifiedsupportinbox.UsiApiApplication;
import com.unifiedsupportinbox.integration.IntegrationProvider;
import com.unifiedsupportinbox.messaging.MessageBodyFormat;
import com.unifiedsupportinbox.messaging.MessageDeliveryProvider.DeliveryCommand;
import com.unifiedsupportinbox.messaging.MessageDeliveryProvider.DeliveryResult;
import com.unifiedsupportinbox.messaging.MessageDeliveryProvider.MutationCommand;
import com.unifiedsupportinbox.messaging.MessageDeliveryProvider.MutationOutcome;
import com.unifiedsupportinbox.messaging.MessageDeliveryProvider.MutationTarget;
import com.unifiedsupportinbox.messaging.MessageDeliveryProvider.Outcome;
import com.unifiedsupportinbox.storage.AttachmentMalwareScanner;
import com.unifiedsupportinbox.storage.AttachmentObjectStorage;
import com.unifiedsupportinbox.testing.TestInfrastructure;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * DEC-TEAMS-PERSONAL-001 end to end against a synthetic bridge program: device-code sign-in, an encrypted session,
 * chats that stay unread until they are turned on, one active Case per chat, replies, edits, and withdrawn approval.
 */
@Tag("integration")
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class TeamsPersonalIntegrationTests {

    private static final PostgreSQLContainer POSTGRES = TestInfrastructure.postgres();
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String ACCOUNT = "8:live:.cid.support";
    private static final String CLIENT = "8:live:.cid.client";
    private static final String CHAT = "19:uni01_client@thread.v2";
    private static final String FAMILY = "19:family@thread.v2";
    private static final String TOKEN = "test-only-refresh-token";
    private static final String ADMIN_EMAIL = "teams-personal-admin@example.test";
    private static final String ADMIN_CREDENTIAL = "test-only-teams-personal-admin-credential";
    private static final String USER_EMAIL = "teams-personal-user@example.test";
    private static final String USER_CREDENTIAL = "test-only-teams-personal-user-credential";

    @TempDir
    static Path root;
    private static ConfigurableApplicationContext context;
    private static JdbcTemplate jdbc;
    private static URI origin;
    private static UUID customerId;
    private static UUID integrationId;

    @BeforeAll
    static void start() throws Exception {
        Path fixture = root.resolve("fixture.py");
        try (var source = TeamsPersonalIntegrationTests.class.getResourceAsStream("/teams-personal/bridge_fixture.py")) {
            Files.copy(java.util.Objects.requireNonNull(source), fixture);
        }
        POSTGRES.start();
        context = new SpringApplicationBuilder(UsiApiApplication.class, MemoryFiles.class).profiles("test").run(
                "--server.port=0", "--server.address=127.0.0.1",
                "--spring.datasource.url=" + POSTGRES.getJdbcUrl(), "--spring.datasource.username=" + POSTGRES.getUsername(),
                "--spring.datasource.password=" + POSTGRES.getPassword(), "--spring.datasource.driver-class-name=" + POSTGRES.getDriverClassName(),
                "--spring.flyway.enabled=true", "--spring.jpa.hibernate.ddl-auto=validate",
                "--spring.session.jdbc.initialize-schema=never", "--usi.bootstrap-admin.enabled=false",
                "--usi.object-storage.access-key=test-only-access", "--usi.object-storage.secret-key=test-only-secret",
                "--usi.object-storage.endpoint=http://127.0.0.1:9", "--management.otlp.metrics.export.enabled=false",
                "--usi.providers.teams-personal.bridge=" + System.getProperty("usi.test.python", "/usr/bin/python3"),
                "--usi.providers.teams-personal.bridge-arguments=-I," + fixture + "," + root);
        jdbc = context.getBean(JdbcTemplate.class);
        origin = URI.create("http://127.0.0.1:" + context.getEnvironment().getProperty("local.server.port"));
        PasswordEncoder encoder = context.getBean(PasswordEncoder.class);
        UUID admin = jdbc.queryForObject("INSERT INTO users (email, display_name, password_hash, role, active) VALUES (?, 'Teams Admin', ?, 'ADMIN', TRUE) RETURNING id",
                UUID.class, ADMIN_EMAIL, encoder.encode(ADMIN_CREDENTIAL));
        jdbc.update("INSERT INTO user_permissions (user_id, permission_code) VALUES (?, 'manage_integrations') ON CONFLICT DO NOTHING", admin);
        jdbc.update("INSERT INTO users (email, display_name, password_hash, role, active) VALUES (?, 'Agent', ?, 'USER', TRUE)",
                USER_EMAIL, encoder.encode(USER_CREDENTIAL));
        customerId = jdbc.queryForObject("INSERT INTO customers (name) VALUES ('Personal Teams customer') RETURNING id", UUID.class);
    }

    @AfterAll
    static void stop() {
        if (context != null) context.close();
        POSTGRES.stop();
    }

    @Test
    @Order(1)
    void onlyAnAdministratorSignsInAndTheSessionStaysEncrypted() throws Exception {
        String base = "/api/v1/admin/integrations";
        assertThat(login(USER_EMAIL, USER_CREDENTIAL).send("POST", base + "/teams-personal", body(true)).statusCode()).isEqualTo(403);
        var admin = login(ADMIN_EMAIL, ADMIN_CREDENTIAL);
        assertThat(admin.send("POST", base + "/teams-personal", body(false)).statusCode()).as("the unofficial interface must be acknowledged").isEqualTo(400);
        var created = admin.send("POST", base + "/teams-personal", body(true));
        assertThat(created.statusCode()).as(created.body()).isEqualTo(201);
        integrationId = UUID.fromString(JSON.readTree(created.body()).path("integrationId").asText());
        String account = base + "/" + integrationId + "/teams-personal-account";
        assertThat(JSON.readTree(created.body()).path("state").asText()).isEqualTo("SIGNED_OUT");
        assertThat(admin.send("POST", account + "/refresh-chats", "").statusCode()).isEqualTo(409);

        assertThat(admin.send("POST", account + "/login", "").statusCode()).isEqualTo(200);
        await(() -> "WAIT_CODE".equals(accounts().state(integrationId).state()));
        JsonNode waiting = JSON.readTree(admin.send("GET", account, null).body());
        assertThat(waiting.path("loginCode").asText()).isEqualTo("ABCD1234");
        assertThat(waiting.path("loginUrl").asText()).isEqualTo("https://www.microsoft.com/link");

        Files.writeString(root.resolve("signed-in"), ACCOUNT);
        assertThat(admin.send("POST", account + "/login", "").statusCode()).isEqualTo(200);
        await(() -> accounts().ready(integrationId));
        var ready = admin.send("GET", account, null);
        assertThat(JSON.readTree(ready.body()).path("accountName").asText()).isEqualTo("Wsparcie");
        assertThat(ready.body()).doesNotContain(TOKEN).doesNotContain("ABCD1234");
        byte[] stored = jdbc.queryForObject("SELECT ciphertext FROM provider_installed_secrets WHERE credential_key = 'session'", byte[].class);
        assertThat(new String(stored, StandardCharsets.ISO_8859_1)).doesNotContain(TOKEN);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_events WHERE metadata_json::text LIKE ?", Integer.class, "%" + TOKEN + "%")).isZero();
        assertThat(JSON.readTree(admin.send("POST", base + "/" + integrationId + "/test", "").body()).path("outcome").asText()).isEqualTo("SUCCESS");
    }

    @Test
    @Order(2)
    void nothingOfAChatThatIsNotTurnedOnIsStored() throws Exception {
        emit("""
                {"event":"chats","complete":true,"chats":[{"id":"%s","type":"oneOnOne","name":"Kasia"},{"id":"%s","type":"group","name":""}]}
                """.formatted(CHAT, FAMILY));
        await(() -> count("SELECT count(*) FROM channels WHERE integration_id = '" + integrationId + "'") == 2);
        assertThat(jdbc.queryForList("SELECT ignored FROM channels WHERE integration_id = ?", Boolean.class, integrationId)).containsOnly(true);
        assertThat(jdbc.queryForObject("SELECT name FROM channels WHERE external_channel_id = ?", String.class, FAMILY)).startsWith("Group chat ");

        message("new", FAMILY, "1700000000001", "Prywatna rozmowa", 0);
        message("new", CHAT, "1700000000002", "Przed zgodą", 0);
        settle();
        assertThat(count("SELECT count(*) FROM inbound_events WHERE provider = 'TEAMS_PERSONAL'")).isZero();
        assertThat(count("SELECT count(*) FROM integrations WHERE provider = 'TEAMS_PERSONAL' AND last_event_at IS NOT NULL")).isZero();
        accounts().tick();
        assertThat(commands("approve").getLast().path("chats").isEmpty()).isTrue();
    }

    @Test
    @Order(3)
    void messagesOfAnApprovedChatJoinOneActiveCaseOnceAndFollowEdits() throws Exception {
        UUID channelId = jdbc.queryForObject("SELECT id FROM channels WHERE external_channel_id = ?", UUID.class, CHAT);
        var admin = login(ADMIN_EMAIL, ADMIN_CREDENTIAL);
        assertThat(admin.send("PATCH", "/api/v1/admin/channels/" + channelId, "{\"ignored\":false}").statusCode()).isEqualTo(200);
        accounts().tick();
        await(() -> commands("approve").getLast().path("chats").size() == 1);
        assertThat(commands("approve").getLast().path("chats").path(0).path("id").asText()).isEqualTo(CHAT);

        message("new", CHAT, "1700000000003", "Dzień dobry", 0);
        message("new", CHAT, "1700000000003", "Dzień dobry", 0);
        message("new", CHAT, "1700000000004", "Zrzut ekranu", 1);
        message("new", FAMILY, "1700000000005", "Nadal prywatne", 0);
        settle();
        drain();
        UUID caseId = jdbc.queryForObject("SELECT id FROM cases WHERE provider = 'TEAMS_PERSONAL'", UUID.class);
        assertThat(bodies(caseId)).containsExactly("Dzień dobry",
                "Zrzut ekranu\n[Attachment — only images are imported from personal Teams]");
        assertThat(jdbc.queryForObject("SELECT author_name FROM messages WHERE case_id = ? LIMIT 1", String.class, caseId)).isEqualTo("Kasia");
        assertThat(count("SELECT count(*) FROM integrations WHERE provider = 'TEAMS_PERSONAL' AND last_event_at IS NOT NULL")).as("Integrations shows the last event").isOne();

        message("edit", CHAT, "1700000000003", "Dzień dobry, poprawka", 0);
        message("delete", CHAT, "1700000000004", null, 0);
        message("edit", CHAT, "1690000000000", "Wiadomość sprzed zgody", 0);
        settle();
        drain();
        assertThat(bodies(caseId)).contains("Dzień dobry, poprawka").doesNotContain("Wiadomość sprzed zgody");
        assertThat(count("SELECT count(*) FROM messages WHERE deleted_at IS NOT NULL")).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM inbound_events WHERE payload_json::text LIKE '%rywatn%'")).isZero();
        assertThat(count("SELECT count(*) FROM inbound_events WHERE status <> 'PROCESSED'")).isZero();

        // After a restart Teams may send a message before the sender's name is known again.
        emit("""
                {"event":"message","kind":"new","chat":"%s","messageId":"1700000000006","from":"%s","fromName":"","text":"Po awarii","at":"%s"}
                """.formatted(CHAT, CLIENT, Instant.now()));
        settle();
        drain();
        assertThat(jdbc.queryForObject("SELECT author_name FROM messages WHERE external_message_id = '1700000000006'", String.class)).isEqualTo("Kasia");
    }

    @Test
    @Order(4)
    void repliesGoToTheChatAndAnUnknownResultIsNeverResent() {
        UUID caseId = jdbc.queryForObject("SELECT id FROM cases WHERE provider = 'TEAMS_PERSONAL'", UUID.class);
        AtomicReference<MutationTarget> target = new AtomicReference<>();
        var sent = provider().deliver(new DeliveryCommand(UUID.randomUUID(), "delivery-1", caseId, IntegrationProvider.TEAMS_PERSONAL,
                integrationId, CHAT, null, "Już sprawdzam", MessageBodyFormat.PLAIN_TEXT, "c", null, ignored -> { }, target::set));
        assertThat(sent).isEqualTo(DeliveryResult.sent("1700000000999"));
        JsonNode command = commands("send").getLast();
        assertThat(command.path("chat").asText()).isEqualTo(CHAT);
        assertThat(command.path("text").asText()).isEqualTo("Już sprawdzam");
        assertThat(command.path("clientId").asText()).matches("[0-9]+").isEqualTo(TeamsPersonalMessageDeliveryProvider.clientId("delivery-1"));
        assertThat(target.get().conversationId()).isEqualTo(CHAT);
        assertThat(provider().mutationCapability(target.get(), false, true).canEdit()).isTrue();
        assertThat(provider().mutate(new MutationCommand(UUID.randomUUID(), UUID.randomUUID(), integrationId, IntegrationProvider.TEAMS_PERSONAL,
                CHAT, "EDIT", "Poprawka", MessageBodyFormat.PLAIN_TEXT, target.get())).outcome()).isEqualTo(MutationOutcome.CONFIRMED);
        assertThat(commands("edit").getLast().path("messageId").asText()).isEqualTo("1700000000999");

        assertThat(send(CHAT, "FAIL RATE_LIMITED").outcome()).isEqualTo(Outcome.TRANSIENT_FAILURE);
        assertThat(send(CHAT, "FAIL UNCERTAIN").errorCode()).isEqualTo("TEAMS_PERSONAL_DELIVERY_UNCERTAIN");
        int before = commands("send").size();
        assertThat(send(FAMILY, "Nie wysyłaj").errorCode()).isEqualTo("TEAMS_PERSONAL_CHAT_DISABLED");
        assertThat(commands("send")).hasSize(before);
    }

    @Test
    @Order(5)
    void renamedGroupsAreFollowedAndPlaceholdersAreCorrected() {
        emit("{\"event\":\"chats\",\"chats\":[{\"id\":\"" + FAMILY + "\",\"type\":\"group\",\"name\":\"Nowa nazwa\"}]}");
        await(() -> "Nowa nazwa".equals(jdbc.queryForObject("SELECT name FROM channels WHERE external_channel_id = ?", String.class, FAMILY)));
        String unnamed = "19:uni01_unnamed@thread.v2";
        emit("{\"event\":\"chats\",\"chats\":[{\"id\":\"" + unnamed + "\",\"type\":\"group\",\"name\":\"\"}]}");
        await(() -> count("SELECT count(*) FROM channels WHERE external_channel_id = '" + unnamed + "' AND name LIKE 'Group chat %'") == 1);
        emit("{\"event\":\"chats\",\"chats\":[{\"id\":\"" + unnamed + "\",\"type\":\"oneOnOne\",\"name\":\"\"},{\"id\":\"" + FAMILY + "\",\"type\":\"group\",\"name\":\"\"}]}");
        await(() -> count("SELECT count(*) FROM channels WHERE external_channel_id = '" + unnamed + "' AND name LIKE 'Private chat %'") == 1);
        settle();
        assertThat(jdbc.queryForObject("SELECT name FROM channels WHERE external_channel_id = ?", String.class, FAMILY)).isEqualTo("Nowa nazwa");
    }

    @Test
    @Order(6)
    void imagesAreScannedOnTheWayInAndSentWithTheTextInOneMessage() {
        UUID caseId = jdbc.queryForObject("SELECT id FROM cases WHERE provider = 'TEAMS_PERSONAL'", UUID.class);
        String host = "https://eu-prod.asyncgw.teams.microsoft.com/v1/objects/";
        String images = "[{\"ref\":\"" + host + "picture/views/imgo\",\"name\":\"zrzut.jpeg\"},{\"ref\":\"" + host + "missing/views/imgo\",\"name\":\"\"},"
                + "{\"ref\":\"" + host + "page/views/imgo\",\"name\":\"\"}]";
        String event = "{\"event\":\"message\",\"kind\":\"new\",\"chat\":\"%s\",\"messageId\":\"1700000000100\",\"from\":\"%s\",\"fromName\":\"Kasia\",\"at\":\"%s\",\"text\":\"\",\"images\":%s,\"attachments\":0}";
        emit(event.formatted(CHAT, CLIENT, Instant.now(), images));
        emit(event.formatted(FAMILY, CLIENT, Instant.now(), images));
        settle();
        drain();
        UUID message = jdbc.queryForObject("SELECT id FROM messages WHERE external_message_id = '1700000000100'", UUID.class);
        assertThat(count("SELECT count(*) FROM attachments WHERE scan_status = 'PENDING'")).isEqualTo(3);
        while (context.getBean(TeamsPersonalImages.class).processNext()) { }
        assertThat(jdbc.queryForList("SELECT original_filename || '|' || scan_status || '|' || COALESCE(scan_error, '') FROM attachments WHERE message_id = ? ORDER BY provider_file_id",
                String.class, message)).containsExactly("image.png|ERROR|TEAMS_PERSONAL_IMAGE_UNAVAILABLE", "image.png|ERROR|TEAMS_PERSONAL_IMAGE_TYPE", "zrzut.png|CLEAN|");
        assertThat(count("SELECT count(*) FROM teams_personal_attachment_jobs WHERE due_at IS NOT NULL")).isZero();

        UUID reply = supportMessage(caseId, null);
        String key = jdbc.queryForObject("SELECT storage_key FROM attachments WHERE scan_status = 'CLEAN'", String.class);
        jdbc.update("""
                INSERT INTO attachments(id, message_id, case_id, storage_key, original_filename, content_type, detected_content_type, size_bytes, sha256, scan_status)
                SELECT ?, ?, case_id, storage_key || '-out', 'wykres.png', 'image/png', 'image/png', size_bytes, sha256, 'CLEAN' FROM attachments WHERE storage_key = ?
                """, UUID.randomUUID(), reply, key);
        MemoryFiles.STORED.put(key + "-out", MemoryFiles.STORED.get(key));
        AtomicReference<MutationTarget> target = new AtomicReference<>();
        assertThat(provider().deliver(new DeliveryCommand(reply, "delivery-image", caseId, IntegrationProvider.TEAMS_PERSONAL,
                integrationId, CHAT, null, "Proszę", MessageBodyFormat.PLAIN_TEXT, "c", null, ignored -> { }, target::set)))
                .isEqualTo(DeliveryResult.sent("1700000000988"));
        JsonNode sent = commands("send").getLast();
        assertThat(sent.path("text").asText()).isEqualTo("Proszę");
        assertThat(sent.path("files").path(0).path("name").asText()).isEqualTo("wykres.png");
        assertThat(Path.of(sent.path("files").path(0).path("path").asText())).as("the temporary copy is removed").doesNotExist();
        assertThat(provider().mutationCapability(target.get(), true, true).canEdit()).isFalse();
        assertThat(provider().mutationCapability(target.get(), true, true).canDelete()).isTrue();
        MemoryFiles.STORED.put(key + "-out", "damaged".getBytes(StandardCharsets.UTF_8));
        assertThat(provider().deliver(new DeliveryCommand(reply, "delivery-image-2", caseId, IntegrationProvider.TEAMS_PERSONAL,
                integrationId, CHAT, null, "", MessageBodyFormat.PLAIN_TEXT, "c")).outcome()).as("nothing was sent").isEqualTo(Outcome.TRANSIENT_FAILURE);
        MemoryFiles.STORED.put(key + "-out", MemoryFiles.STORED.get(key));
        jdbc.update("UPDATE attachments SET detected_content_type = 'application/pdf', original_filename = 'umowa.pdf' WHERE message_id = ?", reply);
        assertThat(provider().deliver(new DeliveryCommand(reply, "delivery-pdf", caseId, IntegrationProvider.TEAMS_PERSONAL,
                integrationId, CHAT, null, "W załączniku", MessageBodyFormat.PLAIN_TEXT, "c", null, ignored -> { }, target::set)).outcome()).isEqualTo(Outcome.SENT);
        assertThat(commands("send").getLast().path("files").path(0).path("type").asText()).isEqualTo("application/pdf");
        int deleted = commands("delete").size();
        assertThat(provider().mutate(new MutationCommand(UUID.randomUUID(), UUID.randomUUID(), integrationId, IntegrationProvider.TEAMS_PERSONAL,
                CHAT, "DELETE", null, MessageBodyFormat.PLAIN_TEXT, target.get())).outcome()).isEqualTo(MutationOutcome.CONFIRMED);
        assertThat(commands("delete").stream().skip(deleted).map(row -> row.path("messageId").asText())).as("the document is removed with its text")
                .containsExactly("1700000000989", "1700000000988");
    }

    @Test
    @Order(7)
    void aFileSharedFromOneDriveIsShownWithItsNameAndLink() {
        emit("""
                {"event":"message","kind":"new","chat":"%s","messageId":"1700000000300","from":"%s","fromName":"Kasia","at":"%s","text":"Faktura",
                "images":[],"attachments":0,"files":[{"name":"faktura (1).pdf","url":"https://1drv.ms/b/s!abc?x=1&y=2"},{"name":"bez adresu.docx","url":"javascript:alert(1)"}]}
                """.replace("\n", "").formatted(CHAT, CLIENT, Instant.now()));
        settle();
        drain();
        String body = jdbc.queryForObject("SELECT body FROM messages WHERE external_message_id = '1700000000300'", String.class);
        assertThat(body).contains("Faktura", "(https://1drv.ms/b/s!abc?x=1&y=2)", "bez adresu.docx").doesNotContain("javascript");
    }

    @Test
    @Order(8)
    void reactionsFollowTheProviderAndOnlyTheCaseOwnerCanReact() throws Exception {
        UUID caseId = jdbc.queryForObject("SELECT id FROM cases WHERE provider = 'TEAMS_PERSONAL'", UUID.class);
        UUID message = supportMessage(caseId, "1700000000200");
        String event = "{\"event\":\"message\",\"kind\":\"reactions\",\"chat\":\"%s\",\"messageId\":\"1700000000200\",\"reactions\":%s}";
        String liked = "[{\"user\":\"" + CLIENT + "\",\"name\":\"Kasia\",\"emoji\":\"👍\",\"self\":false}]";
        emit(event.formatted(CHAT, liked));
        settle();
        drain();
        int stored = count("SELECT count(*) FROM inbound_events");
        emit(event.formatted(CHAT, liked));
        emit(event.formatted(FAMILY, liked));
        settle();
        assertThat(count("SELECT count(*) FROM inbound_events")).as("an unchanged state and a private chat are not stored").isEqualTo(stored);

        var user = login(USER_EMAIL, USER_CREDENTIAL);
        String path = "/api/v1/messages/" + message + "/reactions";
        JsonNode shown = message(user, caseId, message);
        assertThat(shown.path("reactions").path(0).path("emoji").asText()).isEqualTo("👍");
        assertThat(shown.path("reactions").path(0).path("authors").path(0).asText()).isEqualTo("Kasia");
        assertThat(shown.path("canReact").asBoolean()).isFalse();
        assertThat(user.send("PUT", path, "{\"emoji\":\"👍\",\"active\":true}").statusCode()).isEqualTo(409);

        jdbc.update("UPDATE cases SET status = 'VERIFICATION', claimed_at = now(), owner_user_id = (SELECT id FROM users WHERE email = ?) WHERE id = ?", USER_EMAIL, caseId);
        assertThat(message(user, caseId, message).path("canReact").asBoolean()).isTrue();
        assertThat(user.send("PUT", path, "{\"emoji\":\"🍕\",\"active\":true}").statusCode()).isEqualTo(400);
        var version = jdbc.queryForObject("SELECT version FROM cases WHERE id = ?", Long.class, caseId);
        var reacted = user.send("PUT", path, "{\"emoji\":\"❤️\",\"active\":true}");
        assertThat(reacted.statusCode()).as(reacted.body()).isEqualTo(204);
        assertThat(commands("react").getLast().path("messageId").asText()).isEqualTo("1700000000200");
        assertThat(commands("react").getLast().path("remove").asBoolean()).isFalse();
        assertThat(message(user, caseId, message).path("reactions").path(1).path("own").asBoolean()).isTrue();

        emit(event.formatted(CHAT, "[{\"user\":\"" + ACCOUNT + "\",\"name\":\"Wsparcie\",\"emoji\":\"❤️\",\"self\":true}]"));
        settle();
        drain();
        assertThat(message(user, caseId, message).path("reactions")).as("the provider's state wins").hasSize(1);
        assertThat(user.send("PUT", path, "{\"emoji\":\"❤️\",\"active\":false}").statusCode()).isEqualTo(204);
        assertThat(commands("react").getLast().path("remove").asBoolean()).isTrue();
        assertThat(message(user, caseId, message).path("reactions")).isEmpty();
        assertThat(jdbc.queryForObject("SELECT version FROM cases WHERE id = ?", Long.class, caseId)).as("a reaction changes no Case").isEqualTo(version);
        assertThat(count("SELECT count(*) FROM audit_events WHERE action LIKE 'MESSAGE_REACTION_%'")).isEqualTo(2);
    }

    private static UUID supportMessage(UUID caseId, String externalId) {
        return jdbc.queryForObject("""
                INSERT INTO messages(case_id, external_message_id, kind, author_user_id, body, body_format, inbound, delivery_status, correlation_id)
                VALUES (?, ?, 'SUPPORT', (SELECT id FROM users WHERE email = ?), 'Odpowiedź', 'PLAIN_TEXT', FALSE, ?, 'c') RETURNING id
                """, UUID.class, caseId, externalId, USER_EMAIL, externalId == null ? "SENDING" : "SENT");
    }

    private static JsonNode message(HttpSession session, UUID caseId, UUID messageId) throws Exception {
        for (JsonNode item : JSON.readTree(session.send("GET", "/api/v1/cases/" + caseId + "/messages", null).body()).path("items")) {
            if (messageId.toString().equals(item.path("id").asText())) return item;
        }
        throw new AssertionError("message is not in the history");
    }

    @Test
    @Order(9)
    void aStoppedProgramIsReportedAndTheStoredSessionReconnects() {
        assertThat(send(CHAT, "SILENT")).isEqualTo(DeliveryResult.permanentFailure("TEAMS_PERSONAL_DELIVERY_UNCERTAIN"));
        await(() -> !accounts().ready(integrationId));
        assertThat(send(CHAT, "Po awarii").outcome()).as("nothing was sent, so it is retried").isEqualTo(Outcome.TRANSIENT_FAILURE);
        var restarted = context.getAutowireCapableBeanFactory().createBean(TeamsPersonalAccounts.class);
        accounts().destroy();
        try {
            restarted.tick();
            await(() -> restarted.ready(integrationId));
            assertThat(commands("connect").getLast().path("session").path("refreshToken").asText()).isEqualTo(TOKEN);
            assertThat(commands("approve").getLast().path("chats").path(0).path("since").asText()).isNotBlank();
        } finally {
            restarted.destroy();
        }
    }

    @Test
    @Order(10)
    void anotherAccountIsRefusedAndSigningOutForgetsTheSession() throws Exception {
        var admin = login(ADMIN_EMAIL, ADMIN_CREDENTIAL);
        String account = "/api/v1/admin/integrations/" + integrationId + "/teams-personal-account";
        assertThat(admin.send("POST", account + "/logout", "").statusCode()).isEqualTo(200);
        assertThat(count("SELECT count(*) FROM provider_installed_secrets WHERE credential_key = 'session'")).isZero();
        Files.writeString(root.resolve("signed-in"), "8:live:.cid.other");
        assertThat(admin.send("POST", account + "/login", "").statusCode()).isEqualTo(200);
        await(() -> "ACCOUNT_REFUSED".equals(accounts().state(integrationId).state()));
        assertThat(JSON.readTree(admin.send("GET", account, null).body()).path("lastErrorCode").asText()).isEqualTo("TEAMS_PERSONAL_ACCOUNT_MISMATCH");
        assertThat(count("SELECT count(*) FROM provider_installed_secrets WHERE credential_key = 'session'")).isZero();
    }

    private static DeliveryResult send(String chat, String text) {
        return provider().deliver(new DeliveryCommand(UUID.randomUUID(), UUID.randomUUID().toString(), UUID.randomUUID(),
                IntegrationProvider.TEAMS_PERSONAL, integrationId, chat, null, text, MessageBodyFormat.PLAIN_TEXT, "c"));
    }

    private static TeamsPersonalAccounts accounts() {
        return context.getBean(TeamsPersonalAccounts.class);
    }

    private static TeamsPersonalMessageDeliveryProvider provider() {
        return context.getBean(TeamsPersonalMessageDeliveryProvider.class);
    }

    private static void drain() {
        while (context.getBean(TeamsPersonalInbound.class).drain() > 0) { }
    }

    private static int count(String sql) {
        return jdbc.queryForObject(sql, Integer.class);
    }

    private static List<String> bodies(UUID caseId) {
        return jdbc.queryForList("SELECT body FROM messages WHERE case_id = ? ORDER BY external_message_id", String.class, caseId);
    }

    private static void message(String kind, String chat, String id, String text, int attachments) {
        var event = JSON.createObjectNode().put("event", "message").put("kind", kind).put("chat", chat).put("messageId", id)
                .put("from", CLIENT).put("fromName", "Kasia").put("createdAt", Instant.now().toString())
                .put("at", ("new".equals(kind) ? Instant.now() : Instant.now().plusSeconds(5)).toString()).put("attachments", attachments);
        if (text != null) event.put("text", text);
        emit(event.toString());
    }

    private static int marker;

    /** Events are handled in order, so everything emitted before a later chat appears has been handled. */
    private static void settle() {
        String id = "19:marker" + marker++ + "@thread.v2";
        emit("{\"event\":\"chats\",\"chats\":[{\"id\":\"" + id + "\",\"type\":\"group\",\"name\":\"Marker\"}]}");
        await(() -> count("SELECT count(*) FROM channels WHERE external_channel_id = '" + id + "'") == 1);
    }

    private static void emit(String line) {
        try {
            Files.writeString(root.resolve("events.jsonl"), line.strip() + "\n", StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (java.io.IOException failure) {
            throw new java.io.UncheckedIOException(failure);
        }
    }

    private static List<JsonNode> commands(String name) {
        try {
            return Files.readAllLines(root.resolve("commands.jsonl")).stream().map(JSON::readTree)
                    .filter(command -> name.equals(command.path("cmd").asText())).toList();
        } catch (java.io.IOException failure) {
            throw new java.io.UncheckedIOException(failure);
        }
    }

    private static void await(BooleanSupplier condition) {
        Instant deadline = Instant.now().plus(Duration.ofSeconds(15));
        while (!condition.getAsBoolean()) {
            assertThat(Instant.now()).as("condition was not met in time").isBefore(deadline);
            try {
                Thread.sleep(50);
            } catch (InterruptedException interrupted) {
                throw new IllegalStateException(interrupted);
            }
        }
    }

    private static String body(boolean acknowledged) {
        return "{\"defaultCustomerId\":\"" + customerId + "\",\"unofficialAcknowledged\":" + acknowledged + "}";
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

    /** Object store and malware engine kept in memory; policy checks stay real. */
    @TestConfiguration
    static class MemoryFiles {
        static final Map<String, byte[]> STORED = new ConcurrentHashMap<>();

        @Bean
        @Primary
        AttachmentObjectStorage memoryStorage() {
            return new AttachmentObjectStorage() {
                @Override
                public void put(String key, InputStream content, long length, String type) {
                    try {
                        STORED.put(key, content.readAllBytes());
                    } catch (java.io.IOException failure) {
                        throw new java.io.UncheckedIOException(failure);
                    }
                }

                @Override
                public InputStream open(String key) {
                    return new ByteArrayInputStream(STORED.get(key));
                }

                @Override
                public boolean exists(String key) {
                    return STORED.containsKey(key);
                }

                @Override
                public void delete(String key) {
                    STORED.remove(key);
                }
            };
        }

        @Bean
        @Primary
        AttachmentMalwareScanner cleanScanner() {
            return content -> {
                try {
                    content.readAllBytes();
                } catch (java.io.IOException failure) {
                    throw new java.io.UncheckedIOException(failure);
                }
                return AttachmentMalwareScanner.ScanResult.CLEAN;
            };
        }
    }

    private record HttpSession(HttpClient client, CookieManager cookies) {
        HttpResponse<String> send(String method, String path, String body) throws Exception {
            return send(method, path, body, null);
        }

        HttpResponse<String> send(String method, String path, String body, String idempotencyKey) throws Exception {
            String csrf = cookies.getCookieStore().getCookies().stream().filter(cookie -> cookie.getName().equals("XSRF-TOKEN"))
                    .findFirst().map(java.net.HttpCookie::getValue).orElse("");
            var request = HttpRequest.newBuilder(origin.resolve(path)).header("Content-Type", "application/json")
                    .header("X-XSRF-TOKEN", csrf).method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                            : HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
            if (idempotencyKey != null) request.header("Idempotency-Key", idempotencyKey);
            return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
        }
    }
}
