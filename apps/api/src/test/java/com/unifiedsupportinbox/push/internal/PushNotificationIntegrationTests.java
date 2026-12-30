package com.unifiedsupportinbox.push.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.unifiedsupportinbox.ApiProblemException;
import com.unifiedsupportinbox.InboundEventStore;
import com.unifiedsupportinbox.integration.IntegrationProvider;
import com.unifiedsupportinbox.messaging.InboundMessageCommandHandler;
import com.unifiedsupportinbox.testing.TestInfrastructure;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import javax.crypto.Cipher;
import javax.crypto.KeyAgreement;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** DEC-WEB-PUSH-001: Case events become encrypted pushes for subscribed people who kept the event type on. */
@Tag("integration")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@ActiveProfiles("test")
@Import(PushNotificationIntegrationTests.FakePushConfiguration.class)
class PushNotificationIntegrationTests {

    private static final PostgreSQLContainer POSTGRES = TestInfrastructure.postgres();
    private static final KeyPair VAPID = keyPair();
    private static final String ENDPOINT = "https://fcm.googleapis.com/fcm/send/";

    @Autowired private JdbcTemplate jdbc;
    @Autowired private InboundEventStore inboundEvents;
    @Autowired private InboundMessageCommandHandler inboundMessages;
    @Autowired private PushSubscriptionController subscriptions;
    @Autowired private PushEventProjector projector;
    @Autowired private PushDeliveryWorker worker;
    @Autowired private FakePushTransport transport;

    private UUID integrationId;
    private UUID channelId;
    private int sequence;

    @DynamicPropertySource
    static void infrastructureProperties(DynamicPropertyRegistry registry) {
        POSTGRES.start();
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.datasource.driver-class-name", POSTGRES::getDriverClassName);
        registry.add("spring.flyway.enabled", () -> true);
        registry.add("usi.outbox.relay-enabled", () -> false);
        registry.add("usi.messages.delivery-worker.enabled", () -> false);
        registry.add("usi.bootstrap-admin.enabled", () -> false);
        registry.add("usi.push.vapid-public-key", () -> WebPushCrypto.encode(WebPushCrypto.rawPublic((ECPublicKey) VAPID.getPublic())));
        registry.add("usi.push.vapid-private-key", () -> WebPushCrypto.encode(unsigned32(((java.security.interfaces.ECPrivateKey) VAPID.getPrivate()).getS())));
        registry.add("usi.push.vapid-subject", () -> "mailto:push-test@example.test");
    }

    @AfterAll
    static void stopInfrastructure() {
        POSTGRES.stop();
    }

    @BeforeEach
    void reset() {
        TestInfrastructure.resetPostgres(POSTGRES);
        transport.reset();
        UUID customerId = jdbc.queryForObject("INSERT INTO customers (name, external_ref) VALUES ('Acme', ?) RETURNING id", UUID.class,
                "push-" + UUID.randomUUID());
        integrationId = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO integrations (id, provider, display_name, status, health, workspace_external_id)
                VALUES (?, 'SLACK', 'Synthetic push', 'ENABLED', 'HEALTHY', ?)
                """, integrationId, "T-" + integrationId);
        channelId = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO channels (id, integration_id, external_channel_id, name, customer_id, ignored, grouping_strategy, active, metadata_json)
                VALUES (?, ?, 'C-push', 'support', ?, FALSE, 'SLACK_ROOT_THREAD', TRUE, '{}'::jsonb)
                """, channelId, integrationId, customerId);
    }

    @Test
    void aNewCaseNotifiesSubscribedPeopleWithAnEncryptedMetadataOnlyMessage() throws Exception {
        UUID anna = user("Anna");
        UUID optedOut = user("Opted out");
        user("No browser");
        Browser browser = subscribe(anna, "anna");
        subscribe(optedOut, "opted-out");
        subscriptions.savePreferences(auth(optedOut), new PushSubscriptionController.Preferences(false, true, true, true));

        UUID caseId = intake("thread-1", "Hasło do panelu: tajne123");
        assertThat(projector.caseCreated(caseId)).isEqualTo(1);
        assertThat(projector.caseCreated(caseId)).isZero();
        assertThat(worker.runOnce()).isEqualTo(1);

        assertThat(transport.sent).hasSize(1);
        FakePushTransport.Sent sent = transport.sent.getFirst();
        assertThat(sent.endpoint()).isEqualTo(URI.create(ENDPOINT + "anna"));
        assertThat(sent.headers()).containsEntry("Content-Encoding", "aes128gcm").containsEntry("TTL", "86400");
        assertThat(sent.headers().get("Authorization")).startsWith("vapid t=");
        JsonNode message = JsonMapper.builder().build().readTree(browser.decrypt(sent.body()));
        String reference = jdbc.queryForObject("SELECT reference FROM cases WHERE id = ?", String.class, caseId);
        assertThat(message.get("title").asString()).isEqualTo("Nowa sprawa od Acme (Slack)");
        assertThat(message.get("body").asString()).isEqualTo(reference + " · #support");
        assertThat(message.get("url").asString()).isEqualTo("/cases?caseId=" + caseId);
        assertThat(message.toString()).doesNotContain("tajne123");
        assertThat(jdbc.queryForObject("SELECT status FROM push_deliveries", String.class)).isEqualTo("SENT");
    }

    @Test
    void assignmentAndLaterCustomerRepliesNotifyOnlyTheOwner() throws Exception {
        UUID owner = user("Owner");
        UUID admin = user("Admin");
        jdbc.update("UPDATE users SET role = 'ADMIN' WHERE id = ?", admin);
        subscribe(owner, "owner");
        subscribe(admin, "admin");
        subscriptions.savePreferences(auth(admin), new PushSubscriptionController.Preferences(false, true, true, true));
        jdbc.update("""
                INSERT INTO assignment_rules (position, name, channel_ids, customer_ids, phrases, target_type, target_user_ids)
                VALUES (0, 'All', '{}', '{}', '{}', 'USER', ARRAY[?]::uuid[])
                """, owner);

        UUID caseId = intake("thread-2", "Pierwsza");
        assertThat(projector.caseCreated(caseId)).as("an assigned new Case is left to the assignment push").isZero();
        assertThat(projector.caseUpdated(caseId)).isEqualTo(1);
        assertThat(projector.caseUpdated(caseId)).isZero();
        intake("thread-2", "Druga wiadomość");
        UUID reply = jdbc.queryForObject("SELECT id FROM messages WHERE case_id = ? AND body = 'Druga wiadomość'", UUID.class, caseId);
        UUID first = jdbc.queryForObject("SELECT id FROM messages WHERE case_id = ? AND body = 'Pierwsza'", UUID.class, caseId);
        assertThat(projector.messageCreated(first)).isZero();
        assertThat(projector.messageCreated(reply)).isEqualTo(1);
        assertThat(jdbc.queryForList("SELECT kind || ':' || title FROM push_deliveries WHERE user_id = ? ORDER BY created_at", String.class, owner))
                .containsExactly("ASSIGNED:Przypisano Ci sprawę " + reference(caseId), "CUSTOMER_REPLY:Nowa odpowiedź klienta — " + reference(caseId));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM push_deliveries WHERE user_id = ?", Integer.class, admin)).isZero();
    }

    @Test
    void aReplyInACaseOfADeactivatedOwnerReachesEveryoneElse() throws Exception {
        UUID owner = user("Former");
        UUID first = user("First");
        UUID second = user("Second");
        subscribe(owner, "former");
        subscribe(first, "first");
        subscribe(second, "second");
        UUID caseId = intake("thread-former", "Pierwsza");
        jdbc.update("UPDATE cases SET status = 'VERIFICATION', owner_user_id = ?, claimed_at = now() WHERE id = ?", owner, caseId);
        jdbc.update("UPDATE users SET active = FALSE WHERE id = ?", owner);
        intake("thread-former", "Czy ktoś tam jest?");
        UUID reply = jdbc.queryForObject("SELECT id FROM messages WHERE case_id = ? AND body = 'Czy ktoś tam jest?'", UUID.class, caseId);

        assertThat(projector.messageCreated(reply)).isEqualTo(2);
        assertThat(projector.messageCreated(reply)).isZero();
        assertThat(jdbc.queryForList("SELECT user_id FROM push_deliveries WHERE kind = 'CUSTOMER_REPLY'", UUID.class))
                .containsExactlyInAnyOrder(first, second);
    }

    @Test
    void slaWarningsReachTheOwnerOnceBeforeTheDeadline() {
        UUID owner = user("Owner");
        subscribe(owner, "owner");
        UUID caseId = intake("thread-3", "SLA");
        jdbc.update("UPDATE cases SET status = 'VERIFICATION', owner_user_id = ?, claimed_at = now() WHERE id = ?", owner, caseId);
        // Intake may already have opened the first-response deadline; move it (or open one) into its warning window.
        int moved = jdbc.update("""
                UPDATE case_operational_deadlines SET started_at = now() - interval '20 minutes',
                    warning_at = now() - interval '1 minute', due_at = now() + interval '10 minutes'
                WHERE case_id = ? AND ended_at IS NULL
                """, caseId);
        if (moved == 0) jdbc.update("""
                INSERT INTO case_operational_deadlines (case_id, kind, started_at, warning_at, due_at, schedule)
                VALUES (?, 'FRT', now() - interval '20 minutes', now() - interval '1 minute', now() + interval '10 minutes', '{}'::jsonb)
                """, caseId);
        assertThat(projector.slaWarnings(Instant.now())).isEqualTo(1);
        assertThat(projector.slaWarnings(Instant.now())).isZero();
        assertThat(jdbc.queryForObject("SELECT title FROM push_deliveries WHERE kind = 'SLA_WARNING'", String.class))
                .matches("SLA za (9|10) min — " + reference(caseId));
    }

    @Test
    void goneBrowsersAreRemovedAndServerErrorsRetry() {
        UUID person = user("Person");
        subscribe(person, "gone");
        UUID caseId = intake("thread-4", "x");
        projector.caseCreated(caseId);
        transport.status.set(410);
        worker.runOnce();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM push_subscriptions", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT status || ':' || last_error_code FROM push_deliveries", String.class)).isEqualTo("FAILED:PUSH_REJECTED");

        subscribe(person, "busy");
        UUID second = intake("thread-5", "y");
        projector.caseCreated(second);
        transport.status.set(503);
        worker.runOnce();
        assertThat(jdbc.queryForObject("""
                SELECT status || ':' || attempts || ':' || (next_attempt_at > now()) FROM push_deliveries WHERE case_id = ?
                """, String.class, second)).isEqualTo("PENDING:1:true");
    }

    @Test
    void subscriptionsAcceptOnlyPushServicesAndValidKeysAndMoveWithTheSignedInAccount() {
        UUID first = user("First");
        UUID second = user("Second");
        Browser browser = new Browser();
        assertThatThrownBy(() -> subscriptions.subscribe(auth(first), new PushSubscriptionController.SubscriptionInput(
                "https://attacker.example/collect", new PushSubscriptionController.Keys(browser.publicKey(), browser.auth()))))
                .isInstanceOf(ApiProblemException.class);
        assertThatThrownBy(() -> subscriptions.subscribe(auth(first), new PushSubscriptionController.SubscriptionInput(
                ENDPOINT + "x", new PushSubscriptionController.Keys("AAAA", browser.auth())))).isInstanceOf(ApiProblemException.class);
        subscriptions.subscribe(auth(first), new PushSubscriptionController.SubscriptionInput(ENDPOINT + "shared",
                new PushSubscriptionController.Keys(browser.publicKey(), browser.auth())));
        subscriptions.subscribe(auth(second), new PushSubscriptionController.SubscriptionInput(ENDPOINT + "shared",
                new PushSubscriptionController.Keys(browser.publicKey(), browser.auth())));
        assertThat(jdbc.queryForObject("SELECT user_id FROM push_subscriptions", UUID.class)).isEqualTo(second);
        var status = subscriptions.status(auth(second)).getBody();
        assertThat(status.enabled()).isTrue();
        assertThat(status.subscriptionCount()).isEqualTo(1);
        assertThat(status.publicKey()).isNotBlank();
        subscriptions.unsubscribe(auth(first), new PushSubscriptionController.RemoveInput(ENDPOINT + "shared"));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM push_subscriptions", Integer.class)).isEqualTo(1);
        subscriptions.unsubscribe(auth(second), new PushSubscriptionController.RemoveInput(ENDPOINT + "shared"));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM push_subscriptions", Integer.class)).isZero();
        for (int i = 0; i < 12; i++) subscribe(first, "many-" + i);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM push_subscriptions WHERE user_id = ?", Integer.class, first))
                .isEqualTo(PushSubscriptionController.MAX_SUBSCRIPTIONS);
    }

    private Browser subscribe(UUID user, String id) {
        Browser browser = new Browser();
        subscriptions.subscribe(auth(user), new PushSubscriptionController.SubscriptionInput(ENDPOINT + id,
                new PushSubscriptionController.Keys(browser.publicKey(), browser.auth())));
        return browser;
    }

    private UUID intake(String thread, String body) {
        String key = "push-" + (++sequence);
        var event = inboundEvents.persistAuthenticated("SLACK", integrationId, "event-" + key, "{}", "push-test");
        return inboundMessages.handle(new InboundMessageCommandHandler.Command(event.id(), integrationId, channelId,
                IntegrationProvider.SLACK, "event-" + key, "C-push", key, thread, "customer", body,
                InboundMessageCommandHandler.Mutation.CREATE, Instant.now(), "push-" + key)).caseId();
    }

    private String reference(UUID caseId) {
        return jdbc.queryForObject("SELECT reference FROM cases WHERE id = ?", String.class, caseId);
    }

    private UUID user(String name) {
        return jdbc.queryForObject("INSERT INTO users (email, display_name, role, active) VALUES (?, ?, 'USER', TRUE) RETURNING id",
                UUID.class, "push-" + UUID.randomUUID() + "@example.test", name);
    }

    private static Authentication auth(UUID id) {
        return UsernamePasswordAuthenticationToken.authenticated(id.toString(), null, List.of(new SimpleGrantedAuthority("ROLE_USER")));
    }

    private static KeyPair keyPair() {
        try {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
            generator.initialize(new ECGenParameterSpec("secp256r1"));
            return generator.generateKeyPair();
        } catch (java.security.GeneralSecurityException exception) {
            throw new IllegalStateException(exception);
        }
    }

    private static byte[] unsigned32(java.math.BigInteger value) {
        byte[] bytes = value.toByteArray();
        byte[] out = new byte[32];
        int length = Math.min(bytes.length, 32);
        System.arraycopy(bytes, bytes.length - length, out, 32 - length, length);
        return out;
    }

    /** A browser's side of RFC 8291: its key pair, auth secret and the decryption a user agent performs. */
    private static final class Browser {
        private final KeyPair keys = keyPair();
        private final byte[] auth = new byte[16];

        Browser() {
            new java.security.SecureRandom().nextBytes(auth);
        }

        String publicKey() {
            return WebPushCrypto.encode(WebPushCrypto.rawPublic((ECPublicKey) keys.getPublic()));
        }

        String auth() {
            return WebPushCrypto.encode(auth);
        }

        byte[] decrypt(byte[] message) throws Exception {
            ByteBuffer buffer = ByteBuffer.wrap(message);
            byte[] salt = new byte[16];
            buffer.get(salt);
            assertThat(buffer.getInt()).isEqualTo(WebPushCrypto.RECORD_SIZE);
            byte[] asPublic = new byte[buffer.get()];
            buffer.get(asPublic);
            byte[] ciphertext = new byte[buffer.remaining()];
            buffer.get(ciphertext);
            KeyAgreement agreement = KeyAgreement.getInstance("ECDH");
            agreement.init(keys.getPrivate());
            agreement.doPhase(WebPushCrypto.publicKey(asPublic), true);
            byte[] uaPublic = WebPushCrypto.rawPublic((ECPublicKey) keys.getPublic());
            byte[] keyInfo = concat("WebPush: info".getBytes(StandardCharsets.US_ASCII), new byte[] {0}, uaPublic, asPublic);
            byte[] ikm = WebPushCrypto.expand(WebPushCrypto.extract(auth, agreement.generateSecret()), keyInfo, 32);
            byte[] prk = WebPushCrypto.extract(salt, ikm);
            byte[] cek = WebPushCrypto.expand(prk, concat("Content-Encoding: aes128gcm".getBytes(StandardCharsets.US_ASCII), new byte[] {0}), 16);
            byte[] nonce = WebPushCrypto.expand(prk, concat("Content-Encoding: nonce".getBytes(StandardCharsets.US_ASCII), new byte[] {0}), 12);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(cek, "AES"), new GCMParameterSpec(128, nonce));
            byte[] padded = cipher.doFinal(ciphertext);
            assertThat(padded[padded.length - 1]).isEqualTo((byte) 2);
            return Arrays.copyOf(padded, padded.length - 1);
        }

        private static byte[] concat(byte[]... parts) {
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            for (byte[] part : parts) out.writeBytes(part);
            return out.toByteArray();
        }
    }

    static final class FakePushTransport implements PushTransport {
        record Sent(URI endpoint, Map<String, String> headers, byte[] body) {}

        final List<Sent> sent = new ArrayList<>();
        final AtomicInteger status = new AtomicInteger(201);

        void reset() {
            sent.clear();
            status.set(201);
        }

        @Override
        public synchronized int send(URI endpoint, Map<String, String> headers, byte[] body) {
            sent.add(new Sent(endpoint, headers, body));
            return status.get();
        }
    }

    @TestConfiguration
    static class FakePushConfiguration {
        @Bean
        @Primary
        FakePushTransport fakePushTransport() {
            return new FakePushTransport();
        }
    }
}
