package com.unifiedsupportinbox.messaging.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.unifiedsupportinbox.ApiProblemException;
import com.unifiedsupportinbox.IdempotencyResult;
import com.unifiedsupportinbox.messaging.MessageBodyFormat;
import com.unifiedsupportinbox.testing.TestInfrastructure;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.postgresql.PostgreSQLContainer;

@Tag("integration")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@ActiveProfiles("test")
class SupportSendMessageServiceIntegrationTests {

    private static final PostgreSQLContainer POSTGRES = TestInfrastructure.postgres();
    private static final String SHA256 = "a".repeat(64);

    @Autowired
    private SupportSendMessageService service;

    @Autowired
    private CaseInternalNoteService notes;

    @Autowired
    private MessageHistoryService history;

    @Autowired
    private JdbcTemplate jdbc;

    @DynamicPropertySource
    static void infrastructureProperties(DynamicPropertyRegistry registry) {
        POSTGRES.start();
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.datasource.driver-class-name", POSTGRES::getDriverClassName);
        registry.add("spring.flyway.enabled", () -> true);
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "validate");
        registry.add("usi.outbox.relay-enabled", () -> false);
        registry.add("usi.bootstrap-admin.enabled", () -> false);
    }

    @AfterAll
    static void stopInfrastructure() {
        POSTGRES.stop();
    }

    @BeforeEach
    void resetState() {
        TestInfrastructure.resetPostgres(POSTGRES);
    }

    @Test
    void currentOwnerCreatesQueuedMessageAndOutboxAtomically() {
        UUID ownerId = createUser("owner");
        UUID caseId = createCase(ownerId, "VERIFICATION");

        IdempotencyResult result = service.send(
                caseId,
                ownerId,
                "send-key-1",
                "Hello from support",
                MessageBodyFormat.PLAIN_TEXT,
                "corr-send-1");

        assertThat(result.status()).isEqualTo(202);
        assertThat(result.replayed()).isFalse();
        UUID messageId = UUID.fromString(result.body().get("messageId").asText());
        assertThat(result.body().get("deliveryStatus").asText()).isEqualTo("QUEUED");

        assertThat(jdbc.queryForObject("SELECT count(*) FROM messages", Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject(
                "SELECT delivery_status FROM messages WHERE id = ?", String.class, messageId))
                .isEqualTo("QUEUED");
        assertThat(jdbc.queryForObject(
                "SELECT author_user_id FROM messages WHERE id = ?", UUID.class, messageId))
                .isEqualTo(ownerId);
        assertThat(jdbc.queryForObject(
                "SELECT external_thread_key FROM messages WHERE id = ?", String.class, messageId))
                .isEqualTo("thread-1");
        assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM outbox_events WHERE type = 'message.send_requested' AND aggregate_id = ?",
                Integer.class,
                messageId)).isEqualTo(1);
    }

    @ParameterizedTest
    @ValueSource(strings = {"VERIFICATION", "WAITING_FOR_CUSTOMER"})
    void internalNoteIsIdempotentVisibleToEligibleViewersAndIsolatedFromPublicMessages(String status) {
        UUID owner = createUser("note-owner");
        UUID viewer = createUser("note-viewer");
        UUID caseId = createCase(owner, status);
        jdbc.update("DELETE FROM outbox_events WHERE aggregate_type = 'application'");
        var before = jdbc.queryForMap("SELECT status, version, last_activity_at FROM cases WHERE id = ?", caseId);

        var created = notes.add(caseId, owner, "note-key", "Internal diagnostics", "corr-note");
        assertThat(created.status()).isEqualTo(201);
        UUID noteId = UUID.fromString(created.body().get("noteId").asText());
        var replay = notes.add(caseId, owner, "note-key", "Internal diagnostics", "corr-replay");
        assertThat(replay.replayed()).isTrue();
        assertThat(replay.body()).isEqualTo(created.body());
        assertThatThrownBy(() -> notes.add(caseId, owner, "note-key", "Different text", "corr-conflict"))
                .isInstanceOf(ApiProblemException.class);
        assertThat(jdbc.queryForMap("SELECT status, version, last_activity_at FROM cases WHERE id = ?", caseId))
                .isEqualTo(before);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM messages WHERE case_id = ?", Integer.class, caseId))
                .isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM case_internal_notes WHERE case_id = ?", Integer.class, caseId))
                .isOne();
        assertThat(jdbc.queryForList("SELECT type FROM outbox_events", String.class))
                .containsExactly("case.internal_note_added");
        assertThat(jdbc.queryForObject("SELECT payload_json::text FROM outbox_events WHERE aggregate_id = ?", String.class, noteId))
                .contains(caseId.toString(), noteId.toString()).doesNotContain("Internal diagnostics");

        assertThat(history.history(caseId, null, 10, viewer).items()).isEmpty();
        var note = history.history(caseId, null, 10, viewer, true).items().getFirst();
        assertThat(note.id()).isEqualTo(noteId);
        assertThat(note.kind()).isEqualTo("INTERNAL_NOTE");
        assertThat(note.body()).isEqualTo("Internal diagnostics");
        assertThat(note.authorName()).isEqualTo(jdbc.queryForObject("SELECT display_name FROM users WHERE id = ?", String.class, owner));
        assertThat(note.createdAt()).isNotNull();
        assertThat(note.deliveryStatus()).isNull();
        assertThat(note.attachments()).isEmpty();

        // DEC-NOTE-ANY-VIEWER-001: any eligible viewer may leave a note without claiming the Case.
        assertThat(notes.add(caseId, viewer, "not-owner", "Hint from a colleague", "corr-viewer").status()).isEqualTo(201);
        jdbc.update("UPDATE users SET role = 'ADMIN' WHERE id = ?", viewer);
        assertThat(notes.add(caseId, viewer, "admin-not-owner", "Admin hint", "corr-admin").status()).isEqualTo(201);
        assertThat(jdbc.queryForObject("SELECT owner_user_id FROM cases WHERE id = ?", UUID.class, caseId)).isEqualTo(owner);
        assertThat(history.history(caseId, null, 10, viewer, true).items()).hasSize(3);
        jdbc.update("UPDATE users SET active = FALSE WHERE id = ?", viewer);
        assertThatThrownBy(() -> notes.add(caseId, viewer, "inactive", "Denied", "corr-inactive"))
                .isInstanceOf(ApiProblemException.class);
        assertThatThrownBy(() -> history.history(caseId, null, 10, viewer, true))
                .isInstanceOf(ApiProblemException.class);
        jdbc.update("UPDATE cases SET status = 'RESOLVED', waiting_until = NULL, resolved_at = now() WHERE id = ?", caseId);
        assertThat(notes.add(caseId, owner, "terminal", "Post-resolution context", "corr-terminal").status()).isEqualTo(201);
        assertThat(history.history(caseId, null, 10, owner, true).items()).hasSize(4);
    }

    @Test
    void internalNoteOnAnUnassignedCaseNeedsNoClaim() {
        UUID viewer = createUser("note-unassigned");
        UUID caseId = createCase(null, "NEW");
        assertThat(notes.add(caseId, viewer, "unassigned-note", "Looks like a duplicate of #12", "corr-unassigned").status())
                .isEqualTo(201);
        assertThat(jdbc.queryForObject("SELECT status FROM cases WHERE id = ?", String.class, caseId)).isEqualTo("NEW");
        assertThat(jdbc.queryForObject("SELECT owner_user_id FROM cases WHERE id = ?", UUID.class, caseId)).isNull();
        assertThatThrownBy(() -> notes.add(UUID.randomUUID(), viewer, "missing", "x", "corr-missing"))
                .isInstanceOf(ApiProblemException.class);
    }

    @Test
    void cleanCaseScopedAttachmentsAreAssociatedWithOutgoingMessage() {
        UUID ownerId = createUser("owner-attachments");
        UUID caseId = createCase(ownerId, "VERIFICATION");
        UUID first = createAttachment(caseId, "CLEAN", 1024);
        UUID second = createAttachment(caseId, "CLEAN", 2048);

        IdempotencyResult result = service.send(
                caseId,
                ownerId,
                "send-with-files",
                "Please see the files",
                MessageBodyFormat.PLAIN_TEXT,
                List.of(first, second),
                "corr-files");

        UUID messageId = UUID.fromString(result.body().get("messageId").asText());
        assertThat(jdbc.queryForList(
                "SELECT message_id FROM attachments WHERE id IN (?, ?) ORDER BY id", UUID.class, first, second))
                .containsOnly(messageId);
        assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM attachments WHERE message_id = ?", Integer.class, messageId))
                .isEqualTo(2);
    }

    @Test
    void personalTeamsAcceptsAnyFileAndDiscordAcceptsNone() {
        for (String provider : List.of("TEAMS_PERSONAL", "DISCORD")) {
            UUID ownerId = createUser("owner-" + provider.toLowerCase());
            UUID caseId = createCase(ownerId, "VERIFICATION");
            jdbc.update("UPDATE integrations SET provider = ? WHERE id = (SELECT integration_id FROM cases WHERE id = ?)", provider, caseId);
            List<UUID> document = List.of(createAttachment(caseId, "CLEAN", 1024));
            org.assertj.core.api.ThrowableAssert.ThrowingCallable send = () -> service.send(caseId, ownerId, "file-" + provider,
                    "Please see the file", MessageBodyFormat.PLAIN_TEXT, document, "corr-file");
            if ("DISCORD".equals(provider)) assertThatThrownBy(send).hasMessageContaining("Discord");
            else org.assertj.core.api.Assertions.assertThatCode(send).doesNotThrowAnyException();
        }
    }

    @Test
    void crossCaseAttachmentIsRejectedWithoutCreatingMessage() {
        UUID ownerId = createUser("owner-cross-case");
        UUID caseId = createCase(ownerId, "VERIFICATION");
        UUID otherCaseId = createCase(ownerId, "VERIFICATION");
        UUID attachmentId = createAttachment(otherCaseId, "CLEAN", 1024);

        assertThatThrownBy(() -> service.send(
                caseId,
                ownerId,
                "cross-case-file",
                "No cross case reuse",
                null,
                List.of(attachmentId),
                "corr-cross-case"))
                .isInstanceOfSatisfying(ApiProblemException.class,
                        problem -> assertThat(problem.status()).isEqualTo(HttpStatus.FORBIDDEN));

        assertThat(jdbc.queryForObject("SELECT count(*) FROM messages", Integer.class)).isZero();
        assertThat(jdbc.queryForObject(
                "SELECT message_id FROM attachments WHERE id = ?", UUID.class, attachmentId)).isNull();
    }

    @Test
    void nonCleanAttachmentIsRejectedWithoutCreatingMessage() {
        UUID ownerId = createUser("owner-pending-file");
        UUID caseId = createCase(ownerId, "VERIFICATION");
        UUID attachmentId = createAttachment(caseId, "PENDING", 1024);

        assertThatThrownBy(() -> service.send(
                caseId,
                ownerId,
                "pending-file",
                "Still scanning",
                null,
                List.of(attachmentId),
                "corr-pending"))
                .isInstanceOfSatisfying(ApiProblemException.class,
                        problem -> assertThat(problem.status()).isEqualTo(HttpStatus.BAD_REQUEST));

        assertThat(jdbc.queryForObject("SELECT count(*) FROM messages", Integer.class)).isZero();
    }

    @Test
    void attachmentCountAndAggregateSizeLimitsAreEnforced() {
        UUID ownerId = createUser("owner-file-limits");
        UUID caseId = createCase(ownerId, "VERIFICATION");
        List<UUID> eleven = java.util.stream.IntStream.range(0, 11)
                .mapToObj(index -> createAttachment(caseId, "CLEAN", 1))
                .toList();

        assertThatThrownBy(() -> service.send(
                caseId, ownerId, "too-many-files", "Too many", null, eleven, "corr-too-many"))
                .isInstanceOfSatisfying(ApiProblemException.class,
                        problem -> assertThat(problem.status()).isEqualTo(HttpStatus.BAD_REQUEST));

        UUID largeOne = createAttachment(caseId, "CLEAN", 25L * 1024L * 1024L);
        UUID largeTwo = createAttachment(caseId, "CLEAN", 25L * 1024L * 1024L);
        UUID extra = createAttachment(caseId, "CLEAN", 1);
        assertThatThrownBy(() -> service.send(
                caseId,
                ownerId,
                "too-large-total",
                "Too large",
                null,
                List.of(largeOne, largeTwo, extra),
                "corr-too-large"))
                .isInstanceOfSatisfying(ApiProblemException.class,
                        problem -> assertThat(problem.status()).isEqualTo(HttpStatus.BAD_REQUEST));

        assertThat(jdbc.queryForObject("SELECT count(*) FROM messages", Integer.class)).isZero();
    }

    @Test
    void duplicateClickReplaysSameMessageWithoutDuplicateOutbox() {
        UUID ownerId = createUser("owner-replay");
        UUID caseId = createCase(ownerId, "VERIFICATION");

        IdempotencyResult first = service.send(
                caseId, ownerId, "same-key", "Same reply", null, "corr-first");
        IdempotencyResult replay = service.send(
                caseId, ownerId, "same-key", "Same reply", null, "corr-replay");

        assertThat(first.replayed()).isFalse();
        assertThat(replay.replayed()).isTrue();
        assertThat(replay.body()).isEqualTo(first.body());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM messages", Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM outbox_events WHERE type = 'message.send_requested'", Integer.class))
                .isEqualTo(1);
    }

    @ParameterizedTest
    @ValueSource(strings = {"VERIFICATION", "WAITING_FOR_CUSTOMER"})
    void nonOwnerCannotSend(String status) {
        UUID ownerId = createUser("owner-denied");
        UUID anotherUser = createUser("other-denied");
        UUID caseId = createCase(ownerId, status);

        assertThatThrownBy(() -> service.send(
                caseId, anotherUser, "denied-key", "Nope", null, "corr-denied"))
                .isInstanceOfSatisfying(ApiProblemException.class, problem ->
                        assertThat(problem.status()).isEqualTo(HttpStatus.FORBIDDEN));

        assertThat(jdbc.queryForObject("SELECT count(*) FROM messages", Integer.class)).isZero();
        assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM outbox_events WHERE type = 'message.send_requested'", Integer.class))
                .isZero();
    }

    @Test
    void ownerCannotSendAfterResolution() {
        UUID ownerId = createUser("owner-resolved");
        UUID caseId = createCase(ownerId, "RESOLVED");

        assertThatThrownBy(() -> service.send(
                caseId, ownerId, "resolved-key", "Nope", null, "corr-resolved"))
                .isInstanceOfSatisfying(ApiProblemException.class, problem ->
                        assertThat(problem.status()).isEqualTo(HttpStatus.CONFLICT));

        assertThat(jdbc.queryForObject("SELECT count(*) FROM messages", Integer.class)).isZero();
    }

    @Test
    void sendIsRejectedForUnclaimedWaitingAndTerminalCases() {
        UUID userId = createUser("owner-invalid-state");
        for (String status : new String[] {"NEW", "WAITING_FOR_CUSTOMER", "IGNORED", "RESOLVED"}) {
            UUID caseId = createCase(
                    status.equals("RESOLVED") ? userId : null,
                    status);
            assertThatThrownBy(() -> service.send(
                    caseId, userId, "invalid-state-" + status, "Nope", null, "corr-" + status))
                    .isInstanceOfSatisfying(ApiProblemException.class,
                            problem -> assertThat(problem.status()).isEqualTo(HttpStatus.CONFLICT));
        }
        assertThat(jdbc.queryForObject("SELECT count(*) FROM messages", Integer.class)).isZero();
        assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM outbox_events WHERE type = 'message.send_requested'", Integer.class)).isZero();
    }

    @Test
    void slackReplyTargetsTheSelectedMessagesThreadAndHistoryExposesOnlyDeliverableTargets() {
        UUID owner = createUser("owner-slack-reply");
        UUID caseId = createCase(owner, "VERIFICATION");
        UUID selected = createMessage(caseId, "CUSTOMER", "1700000000.000200", "1700000000.000100", null);
        UUID queued = createMessage(caseId, "SUPPORT", null, "1700000000.000100", "QUEUED");
        UUID deleted = createMessage(caseId, "CUSTOMER", "1700000000.000300", "1700000000.000100", null);
        jdbc.update("UPDATE messages SET deleted_at=CURRENT_TIMESTAMP WHERE id=?", deleted);

        assertThat(history.history(caseId, null, 10, owner).items())
                .filteredOn(MessageHistoryService.MessageHistoryItem::replyable)
                .extracting(MessageHistoryService.MessageHistoryItem::id).containsExactly(selected);
        var sent = service.send(caseId, owner, "slack-reply", "Threaded answer", null, List.of(), selected, "corr-reply");
        UUID reply = UUID.fromString(sent.body().get("messageId").asText());
        assertThat(jdbc.queryForObject("SELECT external_thread_key FROM messages WHERE id=?", String.class, reply))
                .isEqualTo("1700000000.000100");

        UUID otherCase = createCase(owner, "VERIFICATION");
        for (UUID rejected : List.of(queued, deleted, UUID.randomUUID())) {
            assertThatThrownBy(() -> service.send(caseId, owner, "rejected-" + rejected, "No", null, List.of(), rejected, "corr"))
                    .isInstanceOfSatisfying(ApiProblemException.class,
                            problem -> assertThat(problem.status()).isEqualTo(HttpStatus.BAD_REQUEST));
        }
        assertThatThrownBy(() -> service.send(otherCase, owner, "cross-case", "No", null, List.of(), selected, "corr"))
                .isInstanceOf(ApiProblemException.class);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM messages WHERE case_id=?", Integer.class, otherCase)).isZero();
    }

    @ParameterizedTest
    @ValueSource(strings = {"standardChannel", "groupChat"})
    void teamsReplyPersistsTheQuotedActivityAndTheThreadItBelongsTo(String context) {
        UUID owner = createUser("owner-teams-reply");
        UUID caseId = createCase(owner, "VERIFICATION");
        jdbc.update("UPDATE integrations SET provider='TEAMS' WHERE id=(SELECT integration_id FROM cases WHERE id=?)", caseId);
        jdbc.update("""
                UPDATE channels SET metadata_json=jsonb_build_object('teamsContextType', ?::text)
                WHERE id=(SELECT channel_id FROM cases WHERE id=?)
                """, context, caseId);
        jdbc.update("UPDATE cases SET provider='TEAMS', external_thread_key=NULL WHERE id=?", caseId);
        UUID selected = createMessage(caseId, "CUSTOMER", "1772050244572",
                context.equals("groupChat") ? null : "1772050244000", null);

        var sent = service.send(caseId, owner, "teams-reply", "Quoted answer", null, List.of(), selected, "corr-reply");
        UUID reply = UUID.fromString(sent.body().get("messageId").asText());

        assertThat(jdbc.queryForObject("SELECT provider_message_ref FROM message_reply_targets WHERE message_id=?",
                String.class, reply)).isEqualTo("1772050244572");
        assertThat(jdbc.queryForObject("SELECT external_thread_key FROM messages WHERE id=?", String.class, reply))
                .isEqualTo(context.equals("groupChat") ? null : "1772050244000");
    }

    private UUID createMessage(UUID caseId, String kind, String externalId, String thread, String delivery) {
        boolean inbound = kind.equals("CUSTOMER");
        return jdbc.queryForObject("""
                INSERT INTO messages (case_id, external_message_id, external_thread_key, kind, author_user_id,
                    author_external_id, author_name, body, body_format, inbound, delivery_status, correlation_id,
                    provider_created_at)
                VALUES (?, ?, ?, ?, (SELECT CASE WHEN ? THEN NULL ELSE owner_user_id END FROM cases WHERE id = ?),
                    ?, 'Author', 'Body', 'PLAIN_TEXT', ?, ?, 'synthetic', CURRENT_TIMESTAMP)
                RETURNING id
                """, UUID.class, caseId, externalId, thread, kind, inbound, caseId,
                inbound ? "customer" : null, inbound, delivery);
    }

    private UUID createAttachment(UUID caseId, String scanStatus, long sizeBytes) {
        UUID id = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO attachments (
                    id, case_id, message_id, storage_key, original_filename, content_type,
                    detected_content_type, size_bytes, sha256, scan_status, scan_error, provider_file_id
                ) VALUES (?, ?, NULL, ?, 'file.txt', 'text/plain', 'text/plain', ?, ?, ?, NULL, NULL)
                """,
                id,
                caseId,
                "attachments/aa/" + id,
                sizeBytes,
                SHA256,
                scanStatus);
        return id;
    }

    private UUID createUser(String prefix) {
        return jdbc.queryForObject("""
                INSERT INTO users (email, display_name, role, active)
                VALUES (?, ?, 'USER', TRUE)
                RETURNING id
                """, UUID.class,
                prefix + "-" + UUID.randomUUID() + "@example.com",
                prefix);
    }

    private UUID createCase(UUID ownerId, String status) {
        UUID customerId = jdbc.queryForObject(
                "INSERT INTO customers (name, external_ref) VALUES (?, ?) RETURNING id",
                UUID.class,
                "Customer " + UUID.randomUUID(),
                "customer-" + UUID.randomUUID());
        UUID integrationId = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO integrations (
                    id, provider, display_name, status, health, workspace_external_id
                ) VALUES (?, 'SLACK', 'Test Slack', 'ENABLED', 'HEALTHY', ?)
                """, integrationId, "T-" + integrationId);
        UUID channelId = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO channels (
                    id, integration_id, external_channel_id, name, customer_id, ignored,
                    grouping_strategy, active
                ) VALUES (?, ?, 'C-support', 'support', ?, FALSE, 'SLACK_ROOT_THREAD', TRUE)
                """, channelId, integrationId, customerId);

        return jdbc.queryForObject("""
                INSERT INTO cases (
                    customer_id, integration_id, channel_id, provider,
                    external_conversation_id, external_thread_key, status,
                    owner_user_id, claimed_at, waiting_until, resolved_at, ignored_at
                ) VALUES (
                    ?, ?, ?, 'SLACK', 'C-support', 'thread-1', ?, ?, CURRENT_TIMESTAMP,
                    CASE WHEN ? = 'WAITING_FOR_CUSTOMER' THEN CURRENT_TIMESTAMP + INTERVAL '1 hour' ELSE NULL END,
                    CASE WHEN ? = 'RESOLVED' THEN CURRENT_TIMESTAMP ELSE NULL END,
                    CASE WHEN ? = 'IGNORED' THEN CURRENT_TIMESTAMP ELSE NULL END
                )
                RETURNING id
                """, UUID.class,
                customerId,
                integrationId,
                channelId,
                status,
                ownerId,
                status,
                status,
                status);
    }
}
