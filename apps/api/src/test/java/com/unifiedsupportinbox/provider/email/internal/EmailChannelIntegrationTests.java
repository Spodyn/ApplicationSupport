package com.unifiedsupportinbox.provider.email.internal;

import static org.assertj.core.api.Assertions.assertThat;

import com.icegreen.greenmail.user.GreenMailUser;
import com.icegreen.greenmail.util.GreenMail;
import com.icegreen.greenmail.util.ServerSetup;
import com.icegreen.greenmail.util.ServerSetupTest;
import com.unifiedsupportinbox.UsiApiApplication;
import com.unifiedsupportinbox.integration.IntegrationProvider;
import com.unifiedsupportinbox.messaging.MessageBodyFormat;
import com.unifiedsupportinbox.messaging.MessageDeliveryProvider.DeliveryCommand;
import com.unifiedsupportinbox.messaging.MessageDeliveryProvider.Outcome;
import com.unifiedsupportinbox.testing.TestInfrastructure;
import jakarta.mail.Message;
import jakarta.mail.Session;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeBodyPart;
import jakarta.mail.internet.MimeMessage;
import jakarta.mail.internet.MimeMultipart;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * DEC-EMAIL-CHANNEL-001 end to end against an in-process IMAPS/SMTPS server: an administrator connects a
 * mailbox, a new e-mail opens a Case for the sender's channel, replies (including from a colleague and to an
 * agent's e-mail) join it, a new e-mail opens a new Case, automatic mail is ignored and agent replies thread.
 */
@Tag("integration")
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class EmailChannelIntegrationTests {

    private static final PostgreSQLContainer POSTGRES = TestInfrastructure.postgres();
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String SUPPORT = "support@example.test";
    private static final String MAILBOX_CREDENTIAL = "test-only-mailbox-credential";
    private static final String ADMIN_EMAIL = "email-admin@example.test";
    private static final String ADMIN_CREDENTIAL = "test-only-email-admin-credential";
    private static final String USER_EMAIL = "email-user@example.test";
    private static final String USER_CREDENTIAL = "test-only-email-user-credential";
    private static final GreenMail GREENMAIL = new GreenMail(new ServerSetup[] {
            ServerSetupTest.SMTPS.dynamicPort(), ServerSetupTest.IMAPS.dynamicPort()});

    private static ConfigurableApplicationContext context;
    private static JdbcTemplate jdbc;
    private static URI origin;
    private static UUID customerId;
    private static final AtomicReference<UUID> INTEGRATION = new AtomicReference<>();

    private static final Map<String, byte[]> OBJECTS = new java.util.concurrent.ConcurrentHashMap<>();

    @Configuration(proxyBeanMethods = false)
    static class TrustInProcessServer {
        @Bean
        @Primary
        com.unifiedsupportinbox.storage.AttachmentObjectStorage inMemoryObjects() {
            return new com.unifiedsupportinbox.storage.AttachmentObjectStorage() {
                @Override
                public void put(String key, java.io.InputStream content, long length, String contentType) {
                    try {
                        OBJECTS.put(key, content.readAllBytes());
                    } catch (java.io.IOException failure) {
                        throw new java.io.UncheckedIOException(failure);
                    }
                }

                @Override
                public java.io.InputStream open(String key) {
                    return new java.io.ByteArrayInputStream(OBJECTS.get(key));
                }

                @Override
                public boolean exists(String key) {
                    return OBJECTS.containsKey(key);
                }

                @Override
                public void delete(String key) {
                    OBJECTS.remove(key);
                }
            };
        }

        @Bean
        @Primary
        EmailTransportSecurity testTransportSecurity() {
            // Test only: GreenMail serves a self-signed certificate for localhost.
            return (protocol, properties) -> {
                properties.put("mail." + protocol + ".ssl.trust", "*");
                properties.put("mail." + protocol + ".ssl.checkserveridentity", "false");
            };
        }
    }

    @BeforeAll
    static void start() throws Exception {
        POSTGRES.start();
        GREENMAIL.start();
        GREENMAIL.setUser(SUPPORT, SUPPORT, MAILBOX_CREDENTIAL);
        context = new SpringApplicationBuilder(UsiApiApplication.class, TrustInProcessServer.class).profiles("test").run(
                "--server.port=0", "--server.address=127.0.0.1",
                "--spring.datasource.url=" + POSTGRES.getJdbcUrl(), "--spring.datasource.username=" + POSTGRES.getUsername(),
                "--spring.datasource.password=" + POSTGRES.getPassword(), "--spring.datasource.driver-class-name=" + POSTGRES.getDriverClassName(),
                "--spring.flyway.enabled=true", "--spring.jpa.hibernate.ddl-auto=validate",
                "--spring.session.jdbc.initialize-schema=never", "--usi.outbound.allow-private-addresses=true", "--usi.bootstrap-admin.enabled=false",
                "--usi.object-storage.access-key=test-only-access", "--usi.object-storage.secret-key=test-only-secret",
                "--usi.object-storage.endpoint=http://127.0.0.1:9", "--management.otlp.metrics.export.enabled=false");
        jdbc = context.getBean(JdbcTemplate.class);
        origin = URI.create("http://127.0.0.1:" + context.getEnvironment().getProperty("local.server.port"));
        PasswordEncoder encoder = context.getBean(PasswordEncoder.class);
        UUID admin = jdbc.queryForObject("INSERT INTO users (email, display_name, password_hash, role, active) VALUES (?, 'Mail Admin', ?, 'ADMIN', TRUE) RETURNING id",
                UUID.class, ADMIN_EMAIL, encoder.encode(ADMIN_CREDENTIAL));
        jdbc.update("INSERT INTO user_permissions (user_id, permission_code) VALUES (?, 'manage_integrations') ON CONFLICT DO NOTHING", admin);
        jdbc.update("INSERT INTO users (email, display_name, password_hash, role, active) VALUES (?, 'Agent', ?, 'USER', TRUE)",
                USER_EMAIL, encoder.encode(USER_CREDENTIAL));
        customerId = jdbc.queryForObject("INSERT INTO customers (name) VALUES ('Unassigned e-mail') RETURNING id", UUID.class);
    }

    @AfterAll
    static void stop() {
        if (context != null) context.close();
        GREENMAIL.stop();
        POSTGRES.stop();
    }

    @Test
    @Order(1)
    void onlyAnAdministratorConnectsAVerifiedMailboxAndThePasswordIsWriteOnly() throws Exception {
        deliver(message("old@acme.test", "Old history", "Sent before the mailbox was connected", null, null));

        var user = login(USER_EMAIL, USER_CREDENTIAL);
        assertThat(user.send("POST", "/api/v1/admin/integrations/email", body("wrong")).statusCode()).isEqualTo(403);

        var admin = login(ADMIN_EMAIL, ADMIN_CREDENTIAL);
        var rejected = admin.send("POST", "/api/v1/admin/integrations/email", body("test-only-wrong-credential"));
        assertThat(rejected.statusCode()).isEqualTo(400);
        assertThat(rejected.body()).contains("IMAP_AUTH_FAILED").doesNotContain("test-only-wrong-credential");

        var plaintext = admin.send("POST", "/api/v1/admin/integrations/email",
                body(MAILBOX_CREDENTIAL).replace("\"imapSecurity\":\"SSL_TLS\"", "\"imapSecurity\":\"NONE\""));
        assertThat(plaintext.statusCode()).isEqualTo(400);

        var created = admin.send("POST", "/api/v1/admin/integrations/email", body(MAILBOX_CREDENTIAL));
        assertThat(created.statusCode()).as(created.body()).isEqualTo(201);
        assertThat(created.body()).doesNotContain(MAILBOX_CREDENTIAL).contains("\"passwordConfigured\":true");
        JsonNode view = JSON.readTree(created.body());
        INTEGRATION.set(UUID.fromString(view.path("integrationId").asText()));
        assertThat(view.path("status").asText()).isEqualTo("ENABLED");

        byte[] stored = jdbc.queryForObject("SELECT password_ciphertext FROM email_mailboxes", byte[].class);
        assertThat(new String(stored, StandardCharsets.ISO_8859_1)).doesNotContain(MAILBOX_CREDENTIAL);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_events WHERE action = 'EMAIL_MAILBOX_CONNECTED'", Integer.class)).isOne();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM audit_events WHERE metadata_json::text LIKE ?", Integer.class,
                "%" + MAILBOX_CREDENTIAL + "%")).isZero();

        var duplicate = admin.send("POST", "/api/v1/admin/integrations/email", body(MAILBOX_CREDENTIAL));
        assertThat(duplicate.statusCode()).isEqualTo(409);

        poll();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM cases WHERE provider = 'EMAIL'", Integer.class))
                .as("history from before the connection is not imported").isZero();
    }

    @Test
    @Order(2)
    void aNewEmailOpensACaseAndRepliesFromTheSenderOrAColleagueJoinIt() throws Exception {
        MimeMessage first = message("jan@acme.test", "Printer is broken", "Hello,\nthe printer shows E42.", null, null);
        MimeBodyPart text = new MimeBodyPart();
        text.setText("Hello,\nthe printer shows E42.", "UTF-8");
        MimeBodyPart file = new MimeBodyPart();
        file.setContent("fake log line", "text/plain");
        file.setFileName("printer.log");
        file.setDisposition(MimeBodyPart.ATTACHMENT);
        first.setContent(new MimeMultipart(text, file));
        first.saveChanges();
        first.setHeader("Message-ID", "<first@acme.test>");
        deliver(first);
        poll();

        Map<String, Object> created = jdbc.queryForMap("""
                SELECT c.id, c.customer_id, c.external_conversation_id, c.external_thread_key, ch.name
                FROM cases c JOIN channels ch ON ch.id = c.channel_id WHERE c.provider = 'EMAIL'
                """);
        assertThat(created.get("customer_id")).isEqualTo(customerId);
        assertThat(created.get("external_conversation_id")).isEqualTo("jan@acme.test");
        assertThat(created.get("external_thread_key")).isEqualTo("first@acme.test");
        assertThat(created.get("name")).isEqualTo("Jan Customer <jan@acme.test>");
        UUID caseId = (UUID) created.get("id");
        assertThat(jdbc.queryForObject("SELECT body FROM messages WHERE case_id = ?", String.class, caseId))
                .isEqualTo("Printer is broken\n\nHello,\nthe printer shows E42.");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM attachments a JOIN email_attachment_jobs j ON j.attachment_id = a.id"
                + " WHERE a.case_id = ? AND a.original_filename = 'printer.log'", Integer.class, caseId)).isOne();

        deliver(message("jan@acme.test", "Re: Printer is broken", "Still broken.\n\nOn Monday Jan wrote:\n> the printer shows E42.",
                "<first@acme.test>", "<first@acme.test>"));
        deliver(message("anna@acme.test", "Re: Printer is broken", "I can confirm.", "<first@acme.test>", "<first@acme.test>"));
        poll();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM cases WHERE provider = 'EMAIL'", Integer.class)).isOne();
        List<String> bodies = jdbc.queryForList("SELECT body FROM messages WHERE case_id = ? ORDER BY created_at, id", String.class, caseId);
        assertThat(bodies).containsExactly("Printer is broken\n\nHello,\nthe printer shows E42.", "Still broken.", "I can confirm.");
        assertThat(jdbc.queryForObject("SELECT author_external_id FROM messages WHERE body = 'I can confirm.'", String.class))
                .isEqualTo("anna@acme.test");
    }

    @Test
    @Order(3)
    void aNewEmailWithoutReferencesOpensANewCaseAndAutomaticMailIsIgnored() throws Exception {
        deliver(message("jan@acme.test", "Another topic", "Can you also reset my password?", null, null));
        MimeMessage autoReply = message("jan@acme.test", "Out of office", "I am away.", "<first@acme.test>", null);
        autoReply.setHeader("Auto-Submitted", "auto-replied");
        deliver(autoReply);
        deliver(message("mailer-daemon@example.test", "Undelivered", "Bounce.", null, null));
        poll();
        assertThat(jdbc.queryForList("SELECT external_thread_key FROM cases WHERE provider = 'EMAIL' ORDER BY created_at", String.class))
                .hasSize(2);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM messages WHERE body LIKE '%away%' OR body LIKE '%Bounce%'", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM channels WHERE external_channel_id = 'mailer-daemon@example.test'", Integer.class)).isZero();
    }

    @Test
    @Order(4)
    void anAgentReplyIsThreadedAndTheCustomersAnswerToItJoinsTheSameCase() throws Exception {
        UUID caseId = jdbc.queryForObject("SELECT id FROM cases WHERE external_thread_key = 'first@acme.test'", UUID.class);
        AtomicReference<String> accepted = new AtomicReference<>();
        var provider = context.getBean(EmailMessageDeliveryProvider.class);
        var result = provider.deliver(new DeliveryCommand(UUID.randomUUID(), "delivery-" + UUID.randomUUID(), caseId,
                IntegrationProvider.EMAIL, INTEGRATION.get(), "jan@acme.test", "first@acme.test", "We are on it.",
                MessageBodyFormat.PLAIN_TEXT, UUID.randomUUID().toString(), null, accepted::set));
        assertThat(result.outcome()).isEqualTo(Outcome.SENT);
        assertThat(accepted.get()).isEqualTo(result.providerMessageRef()).endsWith("@example.test");

        MimeMessage sent = java.util.Arrays.stream(GREENMAIL.getReceivedMessages())
                .filter(candidate -> {
                    try {
                        return candidate.getAllRecipients()[0].toString().equals("jan@acme.test");
                    } catch (Exception failure) {
                        return false;
                    }
                }).findFirst().orElseThrow();
        assertThat(sent.getSubject()).isEqualTo("Re: Printer is broken");
        assertThat(sent.getHeader("In-Reply-To")[0]).startsWith("<");
        assertThat(sent.getHeader("References")[0]).contains("<first@acme.test>");
        assertThat(sent.getMessageID()).isEqualTo("<" + result.providerMessageRef() + ">");
        assertThat(((InternetAddress) sent.getFrom()[0]).getAddress()).isEqualTo(SUPPORT);

        var again = provider.deliver(new DeliveryCommand(UUID.randomUUID(), "unused", caseId, IntegrationProvider.EMAIL,
                INTEGRATION.get(), "jan@acme.test", "first@acme.test", "We are on it.", MessageBodyFormat.PLAIN_TEXT,
                UUID.randomUUID().toString(), result.providerMessageRef(), ignored -> { }));
        assertThat(again.providerMessageRef()).as("an accepted delivery is not sent twice").isEqualTo(result.providerMessageRef());

        deliver(message("jan@acme.test", "Re: Printer is broken", "Thanks!", "<" + result.providerMessageRef() + ">",
                "<first@acme.test> <" + result.providerMessageRef() + ">"));
        poll();
        assertThat(jdbc.queryForObject("SELECT case_id FROM messages WHERE body = 'Thanks!'", UUID.class)).isEqualTo(caseId);
    }

    @Test
    @Order(5)
    void anAttachmentIsCopiedFromTheMailboxIntoQuarantineAndScanned() throws Exception {
        UUID attachmentId = jdbc.queryForObject("SELECT id FROM attachments WHERE original_filename = 'printer.log'", UUID.class);
        var worker = context.getBean(EmailAttachmentWorker.class);
        assertThat(worker.processNext()).isTrue();
        Map<String, Object> stored = jdbc.queryForMap("SELECT storage_key, size_bytes, sha256, scan_status FROM attachments WHERE id = ?",
                attachmentId);
        assertThat(stored.get("storage_key")).isNotNull();
        assertThat(OBJECTS.get((String) stored.get("storage_key"))).isEqualTo("fake log line".getBytes(StandardCharsets.UTF_8));
        assertThat(stored.get("size_bytes")).isEqualTo(13L);
        assertThat(stored.get("sha256")).isEqualTo(java.util.HexFormat.of().formatHex(java.security.MessageDigest
                .getInstance("SHA-256").digest("fake log line".getBytes(StandardCharsets.UTF_8))));
        assertThat(stored.get("scan_status")).as("only the scanner can clear a file").isNotEqualTo("CLEAN");
        assertThat(jdbc.queryForObject("SELECT attempts FROM email_attachment_jobs WHERE attachment_id = ?", Integer.class, attachmentId))
                .isOne();
    }

    private static void poll() {
        var repository = context.getBean(EmailMailboxRepository.class);
        jdbc.update("UPDATE email_mailboxes SET next_poll_at = clock_timestamp()");
        var poller = new EmailMailboxPoller(repository, context.getBean(ImapGateway.class), context.getBean(EmailInboundIntake.class),
                context.getBean(MailboxSecrets.class), context.getBean(com.unifiedsupportinbox.integration.IntegrationHealthReporter.class),
                java.time.Duration.ofSeconds(60));
        poller.tick();
        context.getBean(EmailInboundWorker.class).drain();
    }

    private static void deliver(MimeMessage message) throws Exception {
        GreenMailUser support = GREENMAIL.getUserManager().getUser(SUPPORT);
        support.deliver(message);
    }

    private static MimeMessage message(String from, String subject, String text, String inReplyTo, String references)
            throws Exception {
        MimeMessage message = new MimeMessage(Session.getInstance(new Properties())) {
            @Override
            protected void updateMessageID() throws jakarta.mail.MessagingException {
                if (getHeader("Message-ID") == null) super.updateMessageID();
            }
        };
        message.setFrom(new InternetAddress(from, from.startsWith("jan") ? "Jan Customer" : null, "UTF-8"));
        message.setRecipient(Message.RecipientType.TO, new InternetAddress(SUPPORT));
        message.setSubject(subject, "UTF-8");
        message.setText(text, "UTF-8");
        message.saveChanges();
        message.setHeader("Message-ID", "<" + UUID.randomUUID() + "@acme.test>");
        if (inReplyTo != null) message.setHeader("In-Reply-To", inReplyTo);
        if (references != null) message.setHeader("References", references);
        return message;
    }

    private static String body(String password) {
        return """
                {"displayName":"Support","address":"%s","imapHost":"localhost","imapPort":%d,"imapSecurity":"SSL_TLS",
                 "smtpHost":"localhost","smtpPort":%d,"smtpSecurity":"SSL_TLS","username":"%s","password":"%s",
                 "defaultCustomerId":"%s"}
                """.formatted(SUPPORT, GREENMAIL.getImaps().getPort(), GREENMAIL.getSmtps().getPort(), SUPPORT, password, customerId);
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
            String csrf = cookies.getCookieStore().getCookies().stream().filter(cookie -> cookie.getName().equals("XSRF-TOKEN"))
                    .findFirst().map(java.net.HttpCookie::getValue).orElse("");
            return client.send(HttpRequest.newBuilder(origin.resolve(path)).header("Content-Type", "application/json")
                    .header("X-XSRF-TOKEN", csrf).method(method, HttpRequest.BodyPublishers.ofString(body)).build(),
                    HttpResponse.BodyHandlers.ofString());
        }
    }
}
