package com.unifiedsupportinbox.provider.telegram.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import com.unifiedsupportinbox.ApiProblemException;
import com.unifiedsupportinbox.integration.IntegrationProvider;
import com.unifiedsupportinbox.integration.TelegramAccountRuntime;
import com.unifiedsupportinbox.messaging.MessageBodyFormat;
import com.unifiedsupportinbox.messaging.MessageDeliveryProvider.DeliveryCommand;
import com.unifiedsupportinbox.messaging.MessageDeliveryProvider.MutationCommand;
import com.unifiedsupportinbox.messaging.MessageDeliveryProvider.MutationOutcome;
import com.unifiedsupportinbox.messaging.MessageDeliveryProvider.MutationTarget;
import com.unifiedsupportinbox.messaging.MessageDeliveryProvider.Outcome;
import com.unifiedsupportinbox.testing.TestInfrastructure;
import com.unifiedsupportinbox.storage.AttachmentMetadata;
import com.unifiedsupportinbox.storage.AttachmentMetadataCatalog;
import com.unifiedsupportinbox.storage.AttachmentObjectStorage;
import com.unifiedsupportinbox.storage.AttachmentScanStatus;
import com.unifiedsupportinbox.storage.AttachmentSecurityService;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.postgresql.PostgreSQLContainer;

@Tag("integration")
@ActiveProfiles("test")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
class TdlibAccountIntegrationTests {
    private static final PostgreSQLContainer POSTGRES = TestInfrastructure.postgres();
    private static final Path FILES = fixtureDirectory();
    private static final boolean POSIX_VAULT = FILES.getFileSystem().supportedFileAttributeViews().contains("posix");

    @Autowired private JdbcTemplate jdbc;
    @Autowired private TdlibAccount account;
    @Autowired private TdlibAccountController controller;
    @Autowired private TdlibMessageDeliveryProvider delivery;
    @Autowired private TelegramInboundWorker inbound;
    @Autowired private AttachmentMetadataCatalog attachmentCatalog;
    @MockitoBean private AttachmentObjectStorage objects;
    @MockitoBean private AttachmentSecurityService scanner;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        POSTGRES.start();
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.datasource.driver-class-name", POSTGRES::getDriverClassName);
        registry.add("spring.flyway.enabled", () -> true);
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "validate");
        registry.add("usi.bootstrap-admin.enabled", () -> false);
        registry.add("usi.outbox.relay-enabled", () -> false);
        registry.add("usi.providers.telegram.account.enabled", () -> true);
        registry.add("usi.providers.telegram.account.test-dc", () -> true);
        registry.add("usi.integration-secrets.backend", () -> "filesystem");
        registry.add("usi.integration-secrets.directory", () -> FILES.resolve("credentials").toString());
        registry.add("usi.providers.telegram.account.python", TdlibAccountIntegrationTests::python);
        registry.add("usi.providers.telegram.account.bridge", () -> FILES.resolve("fixture.py").toString());
        registry.add("usi.providers.telegram.account.library", () -> FILES.resolve("fixture.py").toString());
        registry.add("usi.providers.telegram.account.storage", () -> FILES.resolve("sessions").toString());
    }

    @AfterAll
    static void closeDatabase() {
        POSTGRES.stop();
    }

    @AfterEach
    void closeAccount() { account.shutdown(); }

    @Test
    void authorizesDiscoversFiltersConfirmsDeliveryAndRestoresSession() throws Exception {
        if (POSIX_VAULT) account.provision(1, "0".repeat(32));
        UUID integration = jdbc.queryForObject("""
                INSERT INTO integrations(provider,display_name,status,workspace_external_id,secret_ref)
                VALUES ('TELEGRAM','Synthetic Telegram','CONFIGURING',?,?) RETURNING id
                """, UUID.class, TelegramAccountRuntime.WORKSPACE, TelegramAccountRuntime.SECRET_REF);
        var delegatedUser = UsernamePasswordAuthenticationToken.authenticated("synthetic-user", null,
                List.of(new SimpleGrantedAuthority("ROLE_USER"), new SimpleGrantedAuthority("manage_integrations")));
        var administrator = UsernamePasswordAuthenticationToken.authenticated("synthetic-admin", null,
                List.of(new SimpleGrantedAuthority("ROLE_ADMIN"), new SimpleGrantedAuthority("manage_integrations")));
        assertThatThrownBy(() -> controller.view(delegatedUser, integration)).isInstanceOf(ApiProblemException.class);
        await().atMost(Duration.ofSeconds(15)).until(() -> "WAIT_LOGIN".equals(account.view(integration).state()));
        account.authorize(integration, "phone", "+9996610000");
        await().atMost(Duration.ofSeconds(5)).until(() -> "WAIT_CODE".equals(account.view(integration).state())
                && !account.view(integration).authorizing());
        assertThat(account.view(integration).codeDelivery()).isEqualTo("TELEGRAM");
        assertThat(account.view(integration).resendInSeconds()).isZero();
        account.authorize(integration, "resend", null);
        await().atMost(Duration.ofSeconds(5)).until(() -> "SMS".equals(account.view(integration).codeDelivery())
                && !account.view(integration).authorizing());
        assertThat(account.view(integration).resendInSeconds()).isNull();
        assertThatThrownBy(() -> account.authorize(integration, "resend", null)).isInstanceOf(ApiProblemException.class);
        account.authorize(integration, "code", "00000");
        await().atMost(Duration.ofSeconds(5)).until(() -> "INVALID_CODE".equals(account.view(integration).authorizationIssue())
                && !account.view(integration).authorizing());
        assertThat(account.view(integration).state()).isEqualTo("WAIT_CODE");
        assertThat(controller.authorize(administrator, integration,
                new TdlibAccountController.AuthorizationRequest("code", "12345")).getStatusCode().value()).isEqualTo(200);
        assertThat(account.view(integration).state()).isEqualTo("WAIT_CODE");
        assertThat(account.view(integration).authorizing()).isTrue();
        assertThatThrownBy(() -> account.authorize(integration, "restart", null)).isInstanceOf(ApiProblemException.class);
        await().atMost(Duration.ofSeconds(5)).until(() -> Files.exists(session(integration).resolve("pending-code")));
        inject(integration, "{\"kind\":\"finishCode\"}");
        await().atMost(Duration.ofSeconds(5)).until(() -> "WAIT_PASSWORD".equals(account.view(integration).state())
                && !account.view(integration).authorizing());
        account.authorize(integration, "restart", null);
        await().atMost(Duration.ofSeconds(15)).until(() -> "WAIT_LOGIN".equals(account.view(integration).state()));
        assertThat(controller.authorize(administrator, integration,
                new TdlibAccountController.AuthorizationRequest("qr", null)).getStatusCode().value()).isEqualTo(200);
        await().atMost(Duration.ofSeconds(5)).until(() -> "WAIT_PASSWORD".equals(account.view(integration).state()));
        account.authorize(integration, "password", "synthetic-passphrase");

        await().atMost(Duration.ofSeconds(12)).until(() -> account.view(integration).discoveredAt() != null);
        assertThat(account.view(integration).state()).isEqualTo("READY");
        assertThatThrownBy(() -> account.provision(2, "1".repeat(32))).isInstanceOf(ApiProblemException.class);
        // A second account runs beside the first one, but nobody can sign in with the same account twice.
        assertThat(account.signedIn(integration)).isTrue();
        UUID another = jdbc.queryForObject("""
                INSERT INTO integrations(provider,display_name,status,workspace_external_id,secret_ref)
                VALUES ('TELEGRAM','Second Telegram','CONFIGURING',?,?) RETURNING id
                """, UUID.class, TelegramAccountRuntime.WORKSPACE + ":second", TelegramAccountRuntime.SECRET_REF);
        await().atMost(Duration.ofSeconds(15)).until(() -> "WAIT_LOGIN".equals(account.view(another).state()));
        assertThat(account.view(integration).state()).isEqualTo("READY");
        account.authorize(another, "qr", null);
        await().atMost(Duration.ofSeconds(5)).until(() -> "WAIT_PASSWORD".equals(account.view(another).state()));
        account.authorize(another, "password", "synthetic-passphrase");
        await().atMost(Duration.ofSeconds(20)).until(() -> java.util.Set.of("ACCOUNT_IN_USE", "WAIT_LOGIN")
                .contains(account.view(another).state()));
        assertThat(account.signedIn(another)).isFalse();
        assertThat(account.view(integration).connected()).isTrue();
        jdbc.update("UPDATE integrations SET status='DISABLED' WHERE id=?", another);
        assertThat(jdbc.queryForObject("SELECT name FROM channels WHERE integration_id = ?", String.class, integration))
                .isEqualTo("Synthetic support");
        assertThat(jdbc.queryForObject("SELECT ignored FROM channels WHERE integration_id = ?", Boolean.class, integration))
                .isTrue();
        jdbc.update("UPDATE integrations SET status='ENABLED' WHERE id=?", integration);
        // Freeze fixture time at a known cutoff independent of the Docker VM's clock.
        jdbc.update("UPDATE integrations SET telegram_enabled_since=to_timestamp(1600000000) WHERE id=?", integration);
        inject(integration, message(500, "must not persist", false), connection("connectionStateConnecting"));
        await().atMost(Duration.ofSeconds(5)).until(() -> !account.view(integration).connected());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM inbound_events WHERE integration_id=?", Integer.class, integration)).isZero();

        UUID customer = jdbc.queryForObject("INSERT INTO customers(name) VALUES ('Synthetic customer') RETURNING id", UUID.class);
        jdbc.update("UPDATE channels SET ignored=FALSE, customer_id=? WHERE integration_id=?", customer, integration);
        jdbc.update("UPDATE channels SET monitoring_since=to_timestamp(1600000000) WHERE integration_id=?", integration);
        inject(integration, connection("connectionStateReady"), message(502, "accepted synthetic text", false), message(503, "outgoing echo", true));
        await().atMost(Duration.ofSeconds(6)).until(() -> jdbc.queryForObject("SELECT count(*) FROM inbound_events WHERE integration_id=?",
                Integer.class, integration) == 1);
        UUID event = jdbc.queryForObject("SELECT id FROM inbound_events WHERE integration_id=?", UUID.class, integration);
        inbound.process(event);
        UUID caseId = jdbc.queryForObject("SELECT id FROM cases WHERE integration_id=?", UUID.class, integration);
        UUID message = jdbc.queryForObject("SELECT id FROM messages WHERE case_id=?", UUID.class, caseId);
        assertThat(jdbc.queryForObject("SELECT body FROM messages WHERE id=?", String.class, message)).isEqualTo("accepted synthetic text");
        var target = new java.util.concurrent.atomic.AtomicReference<MutationTarget>();
        var first = new DeliveryCommand(message, "synthetic-delivery", caseId, IntegrationProvider.TELEGRAM,
                integration, "700", null, "Synthetic answer", MessageBodyFormat.PLAIN_TEXT, "synthetic-correlation",
                null, ignored -> {}, target::set);
        var sent = delivery.deliver(first);
        assertThat(sent.outcome()).isEqualTo(Outcome.SENT);
        assertThat(delivery.deliver(first).providerMessageRef()).isEqualTo(sent.providerMessageRef());
        assertThat(target.get().providerMessageRef()).isEqualTo(sent.providerMessageRef());
        assertThat(delivery.mutate(new MutationCommand(UUID.randomUUID(), message, integration, IntegrationProvider.TELEGRAM,
                "700", "EDIT", "Edited synthetic text", MessageBodyFormat.PLAIN_TEXT, target.get())).outcome())
                .isEqualTo(MutationOutcome.CONFIRMED);
        assertThat(delivery.mutate(new MutationCommand(UUID.randomUUID(), message, integration, IntegrationProvider.TELEGRAM,
                "700", "DELETE", null, MessageBodyFormat.PLAIN_TEXT, target.get())).outcome())
                .isEqualTo(MutationOutcome.CONFIRMED);

        UUID author = jdbc.queryForObject("""
                INSERT INTO users(email,display_name,role,active)
                VALUES ('synthetic-author@example.com','Synthetic author','USER',TRUE) RETURNING id
                """, UUID.class);
        UUID documentMessage = jdbc.queryForObject("""
                INSERT INTO messages(case_id,kind,inbound,author_user_id,body,body_format,delivery_status,correlation_id)
                VALUES (?,'SUPPORT',FALSE,?,'','PLAIN_TEXT','SENDING','synthetic-correlation') RETURNING id
                """, UUID.class, caseId, author);
        UUID upload = jdbc.queryForObject("""
                INSERT INTO attachments(id,message_id,case_id,original_filename,content_type,size_bytes,
                    storage_key,sha256,scan_status)
                VALUES (uuidv7(),?,?,'outgoing.txt','text/plain',18,'synthetic-outbound',repeat('0',64),'CLEAN') RETURNING id
                """, UUID.class, documentMessage, caseId);
        org.mockito.Mockito.when(scanner.requireClean(upload)).thenReturn(attachmentCatalog.findById(upload).orElseThrow());
        org.mockito.Mockito.when(objects.open("synthetic-outbound")).thenAnswer(invocation ->
                new java.io.ByteArrayInputStream("synthetic outbound".getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        var documentTarget = new java.util.concurrent.atomic.AtomicReference<MutationTarget>();
        var acceptedDocument = new java.util.concurrent.atomic.AtomicReference<String>();
        var withFile = delivery.deliver(new DeliveryCommand(documentMessage, "synthetic-attachment", caseId, IntegrationProvider.TELEGRAM,
                integration, "700", null, "", MessageBodyFormat.PLAIN_TEXT, "synthetic-correlation",
                null, acceptedDocument::set, documentTarget::set));
        assertThat(withFile.outcome()).isEqualTo(Outcome.SENT);
        assertThat(attachmentCatalog.findById(upload).orElseThrow().providerFileId()).isEqualTo(withFile.providerMessageRef());
        assertThat(documentTarget.get()).isNotNull();
        assertThat(acceptedDocument.get()).isEqualTo(documentTarget.get().providerMessageRef());
        assertThat(delivery.mutationCapability(documentTarget.get(), true, false).canEdit()).isTrue();
        assertThat(delivery.mutationCapability(documentTarget.get(), true, false).canDelete()).isTrue();
        assertThat(delivery.mutate(new MutationCommand(UUID.randomUUID(), documentMessage, integration, IntegrationProvider.TELEGRAM,
                "700", "EDIT", "Edited synthetic caption", MessageBodyFormat.PLAIN_TEXT, documentTarget.get())).outcome())
                .isEqualTo(MutationOutcome.CONFIRMED);
        assertThat(delivery.mutate(new MutationCommand(UUID.randomUUID(), documentMessage, integration, IntegrationProvider.TELEGRAM,
                "700", "DELETE", null, MessageBodyFormat.PLAIN_TEXT, documentTarget.get())).outcome())
                .isEqualTo(MutationOutcome.CONFIRMED);
        jdbc.update("UPDATE messages SET delivery_status='SENT',external_message_id=? WHERE id=?",
                withFile.providerMessageRef(), documentMessage);
        new org.springframework.jdbc.datasource.init.ResourceDatabasePopulator(new org.springframework.core.io.ClassPathResource(
                "db/migration/V65__telegram_document_mutation_targets.sql")).execute(jdbc.getDataSource());
        assertThat(jdbc.queryForObject("""
                SELECT provider_message_ref FROM message_mutation_targets WHERE message_id=?
                """, String.class, documentMessage)).isEqualTo(withFile.providerMessageRef());

        // Changes made to the account's own message directly in Telegram reach the saved USI message.
        inject(integration, """
                {"kind":"updateMessageEdited","chat_id":700,"message_id":202}
                """);
        await().atMost(Duration.ofSeconds(6)).until(() -> "Caption changed in Telegram".equals(jdbc.queryForObject(
                "SELECT body FROM messages WHERE id=?", String.class, documentMessage)));
        inject(integration, """
                {"kind":"updateDeleteMessages","chat_id":700,"message_ids":[202],"is_permanent":true,"from_cache":false}
                """);
        await().atMost(Duration.ofSeconds(6)).until(() -> jdbc.queryForObject(
                "SELECT deleted_at IS NOT NULL FROM messages WHERE id=?", Boolean.class, documentMessage));

        org.mockito.Mockito.doAnswer(invocation -> {
            try (var contents = invocation.<java.io.InputStream>getArgument(1)) {
                assertThat(contents.readAllBytes()).isEqualTo("fixture bytes".getBytes(java.nio.charset.StandardCharsets.UTF_8));
            }
            return null;
        }).when(objects).put(org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.eq(13L), org.mockito.ArgumentMatchers.eq("text/plain"));
        org.mockito.Mockito.when(scanner.scan(org.mockito.ArgumentMatchers.any())).thenAnswer(invocation -> {
            UUID id = invocation.getArgument(0);
            jdbc.update("UPDATE attachments SET scan_status='CLEAN' WHERE id=? AND storage_key IS NOT NULL", id);
            var scanned = org.mockito.Mockito.mock(AttachmentMetadata.class);
            org.mockito.Mockito.when(scanned.scanStatus()).thenReturn(AttachmentScanStatus.CLEAN);
            return scanned;
        });
        inject(integration, """
                {"kind":"updateNewMessage","message":{"id":504,"chat_id":700,"date":1700000000,
                  "sender_id":{"@type":"messageSenderUser","user_id":700},
                  "content":{"@type":"messageDocument","document":{"file_name":"sample.txt","mime_type":"text/plain",
                    "document":{"id":801,"remote":{"unique_id":"synthetic-provider-file"}}},
                    "caption":{"text":"synthetic document"}}}}
                """);
        String attachmentEvent = "account:700:504:create";
        await().atMost(Duration.ofSeconds(6)).until(() -> jdbc.queryForObject("""
                SELECT count(*) FROM inbound_events WHERE integration_id=? AND external_event_id=?
                """, Integer.class, integration, attachmentEvent) == 1);
        inbound.process(jdbc.queryForObject("SELECT id FROM inbound_events WHERE integration_id=? AND external_event_id=?",
                UUID.class, integration, attachmentEvent));
        await().atMost(Duration.ofSeconds(10)).until(() -> jdbc.queryForObject("""
                SELECT count(*) FROM attachments WHERE case_id=? AND scan_status='CLEAN' AND size_bytes=13
                """, Integer.class, caseId) == 1);
        org.mockito.Mockito.verify(objects).put(org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.eq(13L), org.mockito.ArgumentMatchers.eq("text/plain"));

        var previous = account.requireReady(integration);
        previous.transport.close();
        await().atMost(Duration.ofSeconds(15)).ignoreException(TdlibProcess.Unavailable.class)
                .until(() -> account.requireReady(integration) != previous && account.view(integration).discoveredAt() != null);
        assertThat(jdbc.queryForObject("SELECT ignored FROM channels WHERE integration_id=?", Boolean.class, integration)).isFalse();
        assertThat(jdbc.queryForObject("""
                SELECT active AND monitoring_since = to_timestamp(1600000000) AND customer_id = ?
                FROM channels WHERE integration_id=?
                """, Boolean.class, customer, integration)).isTrue();
        inject(integration, message(505, "message after reconnect", false));
        await().atMost(Duration.ofSeconds(6)).until(() -> jdbc.queryForObject("""
                SELECT count(*) FROM inbound_events WHERE integration_id=? AND external_event_id='account:700:505:create'
                """, Integer.class, integration) == 1);

        Files.createFile(session(integration).resolve("reject-logout"));
        assertThatThrownBy(() -> account.disconnect(integration)).isInstanceOf(ApiProblemException.class);
        assertThat(account.view(integration).state()).isEqualTo("READY");
        assertThat(account.requireReady(integration)).isNotNull();
        assertThat(controller.disconnect(administrator, integration).getStatusCode().value()).isEqualTo(200);
        assertThat(controller.disconnect(administrator, integration).getStatusCode().value()).isEqualTo(200);
        await().atMost(Duration.ofSeconds(15)).until(() -> "WAIT_LOGIN".equals(account.view(integration).state()));
        assertThat(Files.exists(session(integration).resolve("authorized"))).isFalse();
        assertThat(jdbc.queryForList("SELECT action FROM audit_events WHERE entity_id = ?", String.class, integration))
                .containsExactlyInAnyOrder("TELEGRAM_AUTHORIZATION_SUBMITTED", "TELEGRAM_AUTHORIZATION_SUBMITTED",
                        "TELEGRAM_SESSION_REVOCATION_REQUESTED");
        if (POSIX_VAULT) {
            account.provision(2, "1".repeat(32));
            await().atMost(Duration.ofSeconds(15)).until(() -> "WAIT_LOGIN".equals(account.view(integration).state()));
            assertThat(Files.readString(session(integration).resolve("application-id"))).isEqualTo("2");
            account.authorize(integration, "qr", null);
            await().atMost(Duration.ofSeconds(5)).until(() -> "WAIT_PASSWORD".equals(account.view(integration).state()));
            account.authorize(integration, "password", "synthetic-passphrase");
            await().atMost(Duration.ofSeconds(15)).until(() -> "READY".equals(account.view(integration).state()));
            assertThat(jdbc.queryForObject("SELECT ignored FROM channels WHERE integration_id=?", Boolean.class, integration)).isFalse();
        }
    }

    private static Path session(UUID integration) {
        return FILES.resolve("sessions").resolve(integration.toString());
    }

    private static void inject(UUID integration, String... updates) throws IOException {
        Path directory = session(integration);
        Path temporary = Files.createTempFile(directory, "events-", ".json");
        Files.writeString(temporary, "[" + String.join(",", updates) + "]");
        Files.move(temporary, directory.resolve("events.json"), StandardCopyOption.ATOMIC_MOVE);
    }

    private static String connection(String state) {
        return """
                {"kind":"updateConnectionState","state":{"@type":"%s"}}
                """.formatted(state);
    }

    private static String message(long id, String body, boolean outgoing) {
        return """
                {"kind":"updateNewMessage","message":{"id":%d,"chat_id":700,"date":1700000000,"is_outgoing":%s,
                "sender_id":{"@type":"messageSenderUser","user_id":700},
                "content":{"@type":"messageText","text":{"text":"%s"}}}}
                """.formatted(id, outgoing, body);
    }

    private static Path fixtureDirectory() {
        try {
            Path root = Files.createTempDirectory("usi-telegram-account-test-");
            try (var source = TdlibAccountIntegrationTests.class.getResourceAsStream("/telegram/tdlib_fixture.py")) {
                Files.copy(java.util.Objects.requireNonNull(source), root.resolve("fixture.py"));
            }
            Files.createDirectory(root.resolve("sessions"));
            if (!root.getFileSystem().supportedFileAttributeViews().contains("posix")) {
                Path credentials = Files.createDirectories(root.resolve("credentials").resolve(TelegramAccountRuntime.SECRET_REF));
                Files.writeString(credentials.resolve("telegram-api-id"), "1");
                Files.writeString(credentials.resolve("telegram-api-hash"), "0".repeat(32));
                Files.writeString(credentials.resolve("telegram-session-key"), Base64.getEncoder().encodeToString(new byte[32]));
            }
            return root;
        } catch (IOException failure) {
            throw new IllegalStateException(failure);
        }
    }

    private static String python() {
        return System.getProperty("usi.test.python", "/usr/bin/python3");
    }
}
