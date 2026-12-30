package com.unifiedsupportinbox.mail.internal;

import static org.assertj.core.api.Assertions.assertThat;

import com.unifiedsupportinbox.UsiApiApplication;
import com.unifiedsupportinbox.notification.NotificationDeliveryQueue;
import com.unifiedsupportinbox.notification.NotificationDeliveryQueue.NotificationIntent;
import com.unifiedsupportinbox.testing.TestInfrastructure;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** DEC-SYSTEM-MAIL-001 end-to-end: admin SMTP settings, test send, e-mailed reset link, SLA e-mail. */
@Tag("integration")
class SystemMailIntegrationTests {

    private static final PostgreSQLContainer POSTGRES = TestInfrastructure.postgres();
    private static final GenericContainer<?> MAILPIT = TestInfrastructure.mailpit();
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String ADMIN_EMAIL = "mail-admin@example.test";
    private static final String USER_EMAIL = "mail-user@example.test";
    private static final String ADMIN_CREDENTIAL = "test-only-mail-admin-credential";
    private static final String USER_CREDENTIAL = "test-only-mail-user-credential";
    private static final String SMTP_CREDENTIAL = "test-only-smtp-credential";

    private static ConfigurableApplicationContext context;
    private static JdbcTemplate jdbc;
    private static URI origin;
    private static URI mailpitApi;
    private static final HttpClient PLAIN = HttpClient.newHttpClient();

    @BeforeAll
    static void start() {
        POSTGRES.start();
        MAILPIT.start();
        context = new SpringApplicationBuilder(UsiApiApplication.class).profiles("test").run(
                "--server.port=0", "--server.address=127.0.0.1",
                "--spring.datasource.url=" + POSTGRES.getJdbcUrl(), "--spring.datasource.username=" + POSTGRES.getUsername(),
                "--spring.datasource.password=" + POSTGRES.getPassword(), "--spring.datasource.driver-class-name=" + POSTGRES.getDriverClassName(),
                "--spring.flyway.enabled=true", "--spring.jpa.hibernate.ddl-auto=validate",
                "--spring.session.jdbc.initialize-schema=never", "--usi.outbound.allow-private-addresses=true", "--usi.bootstrap-admin.enabled=false",
                "--usi.object-storage.access-key=test-only-access", "--usi.object-storage.secret-key=test-only-secret",
                "--usi.object-storage.endpoint=http://127.0.0.1:9", "--management.otlp.metrics.export.enabled=false");
        jdbc = context.getBean(JdbcTemplate.class);
        origin = URI.create("http://127.0.0.1:" + context.getEnvironment().getProperty("local.server.port"));
        mailpitApi = URI.create("http://" + MAILPIT.getHost() + ":" + MAILPIT.getMappedPort(8025));
        PasswordEncoder encoder = context.getBean(PasswordEncoder.class);
        jdbc.update("INSERT INTO users (email, display_name, password_hash, role, active) VALUES (?, 'Mail Admin', ?, 'ADMIN', TRUE)",
                ADMIN_EMAIL, encoder.encode(ADMIN_CREDENTIAL));
        jdbc.update("INSERT INTO users (email, display_name, password_hash, role, active) VALUES (?, 'Ola <b>Agent</b>', ?, 'USER', TRUE)",
                USER_EMAIL, encoder.encode(USER_CREDENTIAL));
    }

    @AfterAll
    static void stop() {
        if (context != null) context.close();
        MAILPIT.stop();
        POSTGRES.stop();
    }

    @BeforeEach
    void reset() throws Exception {
        // Every test signs in again; without this the account budget runs out when the suite is quick.
        jdbc.update("DELETE FROM authentication_abuse_budgets");
        jdbc.update("DELETE FROM mail_deliveries");
        jdbc.update("DELETE FROM mail_notification_rules");
        jdbc.update("UPDATE mail_settings SET enabled = FALSE, host = NULL, username = NULL, password_ciphertext = NULL, from_address = NULL, provided_version = NULL");
        PLAIN.send(HttpRequest.newBuilder(mailpitApi.resolve("/api/v1/messages")).DELETE().build(), HttpResponse.BodyHandlers.discarding());
    }

    @Test
    void settingsAreAdministratorOnlyAndTheSmtpPasswordIsWriteOnlyAndEncrypted() throws Exception {
        Session user = login(USER_EMAIL, USER_CREDENTIAL);
        assertThat(user.get("/api/v1/admin/mail/settings").statusCode()).isEqualTo(403);

        Session admin = login(ADMIN_EMAIL, ADMIN_CREDENTIAL);
        JsonNode current = JSON.readTree(admin.get("/api/v1/admin/mail/settings").body());
        var saved = admin.send("PUT", "/api/v1/admin/mail/settings", """
                {"enabled":false,"host":"smtp.example.test","port":587,"security":"STARTTLS","username":"robot@example.test",
                 "password":"%s","fromAddress":"Support@Example.test","fromName":"USI","version":%d}
                """.formatted(SMTP_CREDENTIAL, current.path("version").asLong()));
        assertThat(saved.statusCode()).isEqualTo(200);
        assertThat(saved.body()).doesNotContain(SMTP_CREDENTIAL).contains("\"passwordConfigured\":true")
                .contains("\"fromAddress\":\"support@example.test\"");
        byte[] stored = jdbc.queryForObject("SELECT password_ciphertext FROM mail_settings WHERE id = 1", byte[].class);
        assertThat(new String(stored, StandardCharsets.ISO_8859_1)).doesNotContain(SMTP_CREDENTIAL);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_events WHERE action = 'MAIL_SETTINGS_UPDATED'"
                + " AND metadata_json::text LIKE '%passwordChanged%'", Integer.class)).isPositive();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_events WHERE metadata_json::text LIKE ?",
                Integer.class, "%" + SMTP_CREDENTIAL + "%")).isZero();

        long version = JSON.readTree(saved.body()).path("version").asLong();
        var plaintextCredentials = admin.send("PUT", "/api/v1/admin/mail/settings", """
                {"enabled":false,"host":"smtp.example.test","port":25,"security":"NONE","username":"robot@example.test",
                 "fromAddress":"support@example.test","version":%d}
                """.formatted(version));
        assertThat(plaintextCredentials.statusCode()).isEqualTo(400);
        var stale = admin.send("PUT", "/api/v1/admin/mail/settings", """
                {"enabled":false,"host":"smtp.example.test","fromAddress":"support@example.test","version":%d}
                """.formatted(version - 1));
        assertThat(stale.statusCode()).isEqualTo(409);
        var injected = admin.send("PUT", "/api/v1/admin/mail/settings", """
                {"enabled":false,"host":"smtp.example.test","fromAddress":"support@example.test\\r\\nBcc: x@evil.test","version":%d}
                """.formatted(version));
        assertThat(injected.statusCode()).isEqualTo(400);
    }

    @Test
    void testSendReachesTheSmtpServerAndRecordsTheOutcome() throws Exception {
        Session admin = login(ADMIN_EMAIL, ADMIN_CREDENTIAL);
        enableMailpit(admin);
        var result = admin.send("POST", "/api/v1/admin/mail/test", "{}");
        assertThat(result.statusCode()).isEqualTo(200);
        assertThat(JSON.readTree(result.body()).path("outcome").asString()).isEqualTo("SENT");
        JsonNode message = onlyMessage();
        assertThat(message.path("To").get(0).path("Address").asString()).isEqualTo(ADMIN_EMAIL);
        JsonNode headers = JSON.readTree(PLAIN.send(HttpRequest.newBuilder(mailpitApi.resolve(
                "/api/v1/message/" + message.path("ID").asString() + "/headers")).build(), HttpResponse.BodyHandlers.ofString()).body());
        assertThat(headers.path("Auto-Submitted").get(0).asString()).isEqualTo("auto-generated");
        assertThat(UUID.fromString(headers.path("X-Entity-Ref-Id").path(0).asString(headers.path("X-Entity-Ref-ID").path(0).asString("")))).isNotNull();
        assertThat(jdbc.queryForObject("SELECT last_test_outcome FROM mail_settings WHERE id = 1", String.class)).isEqualTo("SENT");
    }

    @Test
    void selfServiceResetEmailsAOneTimeLinkThatSetsTheNewPasswordAndIsThenErased() throws Exception {
        Session anonymous = anonymous();
        // Mail disabled: the neutral response is unchanged and no usable token is created.
        assertThat(anonymous.send("POST", "/api/v1/auth/password-reset/request", "{\"email\":\"" + USER_EMAIL + "\"}").statusCode()).isEqualTo(202);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM mail_deliveries", Integer.class)).isZero();

        enableMailpit(login(ADMIN_EMAIL, ADMIN_CREDENTIAL));
        assertThat(anonymous.send("POST", "/api/v1/auth/password-reset/request", "{\"email\":\"unknown@example.test\"}").statusCode()).isEqualTo(202);
        assertThat(anonymous.send("POST", "/api/v1/auth/password-reset/request", "{\"email\":\"" + USER_EMAIL + "\"}").statusCode()).isEqualTo(202);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM mail_deliveries WHERE status = 'PENDING'", Integer.class)).isEqualTo(1);

        assertThat(context.getBean(MailDeliveryWorker.class).runOnce()).isEqualTo(1);
        JsonNode message = onlyMessage();
        assertThat(message.path("To").get(0).path("Address").asString()).isEqualTo(USER_EMAIL);
        JsonNode body = JSON.readTree(PLAIN.send(HttpRequest.newBuilder(mailpitApi.resolve(
                "/api/v1/message/" + message.path("ID").asString())).build(), HttpResponse.BodyHandlers.ofString()).body());
        String html = body.path("HTML").asString();
        assertThat(html).contains("Ola &lt;b&gt;Agent&lt;/b&gt;").doesNotContain("<b>Agent</b>");
        Matcher link = Pattern.compile("http://localhost:3000/activate#reset=([A-Za-z0-9_-]{43})").matcher(body.path("Text").asString());
        assertThat(link.find()).isTrue();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM mail_deliveries WHERE status = 'SENT' AND payload_ciphertext IS NULL",
                Integer.class)).isEqualTo(1);

        var completed = anonymous.send("POST", "/api/v1/auth/password-reset/complete",
                "{\"token\":\"" + link.group(1) + "\",\"password\":\"test-only-new-credential-1\"}");
        assertThat(completed.statusCode()).isEqualTo(204);
        assertThat(login(USER_EMAIL, "test-only-new-credential-1")).isNotNull();
        jdbc.update("UPDATE users SET password_hash = ? WHERE email = ?",
                context.getBean(PasswordEncoder.class).encode(USER_CREDENTIAL), USER_EMAIL);
    }

    @Test
    void slaBreachIsEmailedOncePerRecipientWithMetadataOnly() throws Exception {
        Session admin = login(ADMIN_EMAIL, ADMIN_CREDENTIAL);
        enableMailpit(admin);
        var rules = admin.send("PUT", "/api/v1/admin/mail/notification-rules", """
                [{"name":"SLA","eventTypes":["sla_breached"],"recipients":[{"type":"ADMINS"},{"type":"ADDRESS","value":"Ops@Example.test"},
                  {"type":"ADDRESS","value":"%s"}]}]
                """.formatted(ADMIN_EMAIL));
        assertThat(rules.statusCode()).isEqualTo(200);
        assertThat(admin.send("PUT", "/api/v1/admin/mail/notification-rules",
                "[{\"name\":\"Bad\",\"eventTypes\":[\"anything\"],\"recipients\":[{\"type\":\"ADMINS\"}]}]").statusCode()).isEqualTo(400);

        NotificationDeliveryQueue queue = context.getBean(NotificationDeliveryQueue.class);
        TransactionTemplate tx = context.getBean(TransactionTemplate.class);
        String intentKey = "sla_breached:" + UUID.randomUUID();
        for (int repeat = 0; repeat < 2; repeat++) {
            tx.executeWithoutResult(status -> queue.enqueue(new NotificationIntent(intentKey, "sla_breached", "critical",
                    "{\"reference\":\"C-1\"}", "corr-" + UUID.randomUUID())));
        }
        tx.executeWithoutResult(status -> queue.enqueue(new NotificationIntent("sla_warning:" + UUID.randomUUID(), "sla_warning",
                "warning", "{}", "corr-" + UUID.randomUUID())));
        assertThat(jdbc.queryForList("SELECT recipient FROM mail_deliveries ORDER BY recipient", String.class))
                .containsExactly(ADMIN_EMAIL, "ops@example.test");

        assertThat(context.getBean(MailDeliveryWorker.class).runOnce()).isEqualTo(2);
        JsonNode list = JSON.readTree(PLAIN.send(HttpRequest.newBuilder(mailpitApi.resolve("/api/v1/messages")).build(),
                HttpResponse.BodyHandlers.ofString()).body());
        assertThat(list.path("messages").size()).isEqualTo(2);
        assertThat(list.path("messages").get(0).path("Subject").asString()).contains("SLA breached");
    }

    @Test
    void unreachableServerIsRetriedThenFailsWithoutLosingTheQueue() throws Exception {
        Session admin = login(ADMIN_EMAIL, ADMIN_CREDENTIAL);
        enableMailpit(admin);
        jdbc.update("UPDATE mail_settings SET port = 9");
        var account = context.getBean(com.unifiedsupportinbox.mail.AccountMailer.class);
        UUID userId = jdbc.queryForObject("SELECT id FROM users WHERE email = ?", UUID.class, USER_EMAIL);
        context.getBean(TransactionTemplate.class).executeWithoutResult(status -> account.queue(new com.unifiedsupportinbox.mail.AccountMailer.AccountEmail(
                com.unifiedsupportinbox.mail.AccountMailer.Kind.INVITATION, userId, USER_EMAIL, "Ola", "test-only-token",
                java.time.Instant.now().plusSeconds(3600))));
        assertThat(context.getBean(MailDeliveryWorker.class).runOnce()).isZero();
        assertThat(jdbc.queryForMap("SELECT status, attempts, last_error_code FROM mail_deliveries"))
                .containsEntry("status", "PENDING").containsEntry("attempts", 1);
        jdbc.update("UPDATE mail_deliveries SET attempts = ?, next_attempt_at = now()", MailDeliveryWorker.MAX_ATTEMPTS - 1);
        context.getBean(MailDeliveryWorker.class).runOnce();
        assertThat(jdbc.queryForMap("SELECT status, last_error_code, payload_ciphertext FROM mail_deliveries"))
                .containsEntry("status", "FAILED").containsEntry("last_error_code", "ATTEMPTS_EXHAUSTED")
                .containsEntry("payload_ciphertext", null);
    }

    /** DEC-PLATFORM-MAIL-001: the owner's codes leave through the owner's server even when the company's is broken. */
    @Test
    void theOwnersMailAndTheCompanysMailNeverUseEachOthersServer() throws Exception {
        jdbc.update("UPDATE mail_settings SET enabled = TRUE, host = ?, port = ?, security = 'NONE', from_address = 'no-reply@owner.test' WHERE id = 2",
                MAILPIT.getHost(), MAILPIT.getMappedPort(1025));
        jdbc.update("UPDATE mail_settings SET enabled = TRUE, host = ?, port = 9, security = 'NONE', from_address = 'company@example.test' WHERE id = 1",
                MAILPIT.getHost());
        var account = context.getBean(com.unifiedsupportinbox.mail.AccountMailer.class);
        UUID userId = jdbc.queryForObject("SELECT id FROM users WHERE email = ?", UUID.class, USER_EMAIL);
        for (var kind : List.of(com.unifiedsupportinbox.mail.AccountMailer.Kind.INVITATION,
                com.unifiedsupportinbox.mail.AccountMailer.Kind.COMPANY_DELETION_CODE)) {
            context.getBean(TransactionTemplate.class).executeWithoutResult(status -> account.queue(
                    new com.unifiedsupportinbox.mail.AccountMailer.AccountEmail(kind, userId, USER_EMAIL, "Firma", "123456",
                            java.time.Instant.now().plusSeconds(300))));
        }
        assertThat(context.getBean(MailDeliveryWorker.class).runOnce()).isEqualTo(1);
        assertThat(onlyMessage().path("From").path("Address").asString()).isEqualTo("no-reply@owner.test");
        assertThat(jdbc.queryForObject("SELECT status FROM mail_deliveries WHERE category = 'PLATFORM'", String.class)).isEqualTo("SENT");
        assertThat(jdbc.queryForObject("SELECT status FROM mail_deliveries WHERE category = 'ACCOUNT'", String.class)).isEqualTo("PENDING");
    }

    /** DEC-SHARED-MAIL-001: a company without its own server uses the provided one, up to a daily number of notifications. */
    @Test
    void theProvidedServerSendsForACompanyUntilItsDailyLimitButNeverHoldsUpLinks() throws Exception {
        jdbc.update("UPDATE mail_settings SET enabled = TRUE, host = ?, port = ?, security = 'NONE', from_address = 'no-reply@owner.test', provided_version = 'v1' WHERE id = 2",
                MAILPIT.getHost(), MAILPIT.getMappedPort(1025));
        Session admin = login(ADMIN_EMAIL, ADMIN_CREDENTIAL);
        assertThat(admin.send("PUT", "/api/v1/admin/mail/notification-rules",
                "[{\"name\":\"SLA\",\"eventTypes\":[\"sla_breached\"],\"recipients\":[{\"type\":\"ADMINS\"}]}]").statusCode()).isEqualTo(200);
        jdbc.update("""
                INSERT INTO mail_deliveries (deduplication_key, category, template, recipient, locale, status, sent_at, expires_at)
                SELECT 'earlier-' || n, 'NOTIFICATION', 'NOTIFICATION', 'x@example.test', 'en', 'SENT', now() - interval '1 hour', now() + interval '1 hour'
                FROM generate_series(1, ?) n
                """, MailDeliveryWorker.PROVIDED_DAILY_NOTIFICATIONS);
        TransactionTemplate tx = context.getBean(TransactionTemplate.class);
        tx.executeWithoutResult(status -> context.getBean(NotificationDeliveryQueue.class).enqueue(new NotificationIntent(
                "sla_breached:" + UUID.randomUUID(), "sla_breached", "critical", "{\"reference\":\"C-1\"}", "corr-" + UUID.randomUUID())));
        UUID userId = jdbc.queryForObject("SELECT id FROM users WHERE email = ?", UUID.class, USER_EMAIL);
        tx.executeWithoutResult(status -> assertThat(context.getBean(com.unifiedsupportinbox.mail.AccountMailer.class).queue(
                new com.unifiedsupportinbox.mail.AccountMailer.AccountEmail(com.unifiedsupportinbox.mail.AccountMailer.Kind.INVITATION,
                        userId, USER_EMAIL, "Ola", "test-only-token", java.time.Instant.now().plusSeconds(3600)))).isTrue());

        MailDeliveryWorker worker = context.getBean(MailDeliveryWorker.class);
        assertThat(worker.runOnce()).as("only the invitation").isEqualTo(1);
        assertThat(onlyMessage().path("From").path("Address").asString()).isEqualTo("no-reply@owner.test");
        jdbc.update("UPDATE mail_deliveries SET sent_at = now() - interval '25 hours' WHERE deduplication_key LIKE 'earlier-%'");
        assertThat(worker.runOnce()).as("a new day").isEqualTo(1);
    }

    private static void enableMailpit(Session admin) throws Exception {
        long version = JSON.readTree(admin.get("/api/v1/admin/mail/settings").body()).path("version").asLong();
        var saved = admin.send("PUT", "/api/v1/admin/mail/settings", """
                {"enabled":true,"host":"%s","port":%d,"security":"NONE","fromAddress":"support@example.test","fromName":"USI Support","version":%d}
                """.formatted(MAILPIT.getHost(), MAILPIT.getMappedPort(1025), version));
        assertThat(saved.statusCode()).as(saved.body()).isEqualTo(200);
    }

    private static JsonNode onlyMessage() throws Exception {
        JsonNode list = JSON.readTree(PLAIN.send(HttpRequest.newBuilder(mailpitApi.resolve("/api/v1/messages")).build(),
                HttpResponse.BodyHandlers.ofString()).body());
        assertThat(list.path("messages").size()).isEqualTo(1);
        return list.path("messages").get(0);
    }

    private static Session anonymous() throws Exception {
        var cookies = new CookieManager(null, CookiePolicy.ACCEPT_ALL);
        var client = HttpClient.newBuilder().cookieHandler(cookies).build();
        client.send(HttpRequest.newBuilder(origin.resolve("/api/v1/auth/me")).GET().build(), HttpResponse.BodyHandlers.discarding());
        return new Session(client, cookies);
    }

    private static Session login(String email, String password) throws Exception {
        Session session = anonymous();
        var response = session.send("POST", "/api/v1/auth/login",
                "{\"email\":\"" + email + "\",\"password\":\"" + password + "\"}");
        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        return session;
    }

    private record Session(HttpClient client, CookieManager cookies) {
        HttpResponse<String> get(String path) throws Exception {
            return client.send(HttpRequest.newBuilder(origin.resolve(path)).GET().build(), HttpResponse.BodyHandlers.ofString());
        }

        HttpResponse<String> send(String method, String path, String body) throws Exception {
            String csrf = cookies.getCookieStore().getCookies().stream().filter(cookie -> cookie.getName().equals("XSRF-TOKEN"))
                    .findFirst().map(java.net.HttpCookie::getValue).orElse("");
            return client.send(HttpRequest.newBuilder(origin.resolve(path)).header("Content-Type", "application/json")
                    .header("X-XSRF-TOKEN", csrf).method(method, HttpRequest.BodyPublishers.ofString(body)).build(),
                    HttpResponse.BodyHandlers.ofString());
        }
    }
}
