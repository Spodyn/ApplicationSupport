package com.unifiedsupportinbox.messaging.internal;

import com.unifiedsupportinbox.cases.CaseCreationService;
import com.unifiedsupportinbox.cases.CaseStatus;
import com.unifiedsupportinbox.integration.IntegrationProvider;
import com.unifiedsupportinbox.messaging.InboundMessageCommandHandler;
import com.unifiedsupportinbox.messaging.InboundMessageMutationPendingException;
import com.unifiedsupportinbox.readstate.CustomerMessageUnreadService;
import com.unifiedsupportinbox.ooo.OutOfOfficeResponder;
import com.unifiedsupportinbox.sla.CaseResponseCycles;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import com.unifiedsupportinbox.routing.NewCaseRouting;
import java.util.Objects;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Provider-neutral inbound customer-message consumer. Provider adapters supply their canonical
 * conversation/thread identity so CaseCreationService can route activity to the current Case
 * generation. A null thread key represents single-active-Case contexts such as Telegram chats
 * without forum topics.
 */
@Service
class InboundRootMessageCommandService implements InboundMessageCommandHandler {

    private final CaseCreationService cases;
    private final InboundMessageMutationService mutations;
    private final CustomerMessageUnreadService unread;
    private final OutOfOfficeResponder outOfOffice;
    private final CustomerReplyWaitingService waitingReplies;
    private final JdbcTemplate jdbc;
    private final MessageCreatedOutboxPublisher messageCreated;
    private final CaseResponseCycles responseCycles;
    private final NewCaseRouting routing;

    InboundRootMessageCommandService(
            CaseCreationService cases,
            InboundMessageMutationService mutations,
            CustomerMessageUnreadService unread,
            OutOfOfficeResponder outOfOffice,
            CustomerReplyWaitingService waitingReplies,
            JdbcTemplate jdbc,
            MessageCreatedOutboxPublisher messageCreated, CaseResponseCycles responseCycles, NewCaseRouting routing) {
        this.cases = cases;
        this.mutations = mutations;
        this.unread = unread;
        this.outOfOffice = outOfOffice;
        this.waitingReplies = waitingReplies;
        this.jdbc = jdbc;
        this.messageCreated = messageCreated;
        this.responseCycles = responseCycles;
        this.routing = routing;
    }

    @Override
    @Transactional
    public Result handle(Command command) {
        Objects.requireNonNull(command, "command");
        validateInboundCreate(command);
        if (command.mutation() != Mutation.CREATE) return mutations.apply(command);

        if (command.provider() == IntegrationProvider.SLACK || command.provider() == IntegrationProvider.TEAMS) {
            Result existing = findProviderMessage(command);
            if (existing != null) return existing;
            if (command.provider() == IntegrationProvider.TEAMS && supportReplyInFlight(command)) {
                throw new InboundMessageMutationPendingException();
            }
        }

        var recovery = jdbc.query("""
                SELECT r.source,e.resync_task_id FROM inbound_events e
                JOIN integration_resync_tasks t ON t.id=e.resync_task_id
                JOIN integration_resync_runs r ON r.id=t.run_id WHERE e.id=?
                """, (rs,n) -> new Recovery(rs.getString(1),rs.getObject(2,UUID.class)),command.inboundEventId())
                .stream().findFirst().orElse(null);

        CaseCreationService.Result caseResult = cases.create(new CaseCreationService.Command(
                command.inboundEventId(),
                command.integrationId(),
                command.channelId(),
                command.provider(),
                command.externalChannelId(),
                command.externalThreadKey(),
                command.correlationId(), recovery == null ? command.providerOccurredAt() : null, command.providerOccurredAt()));

        List<PersistedMessage> insertedMessages = jdbc.query("""
                INSERT INTO messages (
                    case_id,
                    external_message_id,
                    external_thread_key,
                    kind,
                    author_user_id,
                    author_external_id,
                    author_name,
                    body,
                    body_format,
                    inbound,
                    delivery_status,
                    provider_created_at,
                    created_at,
                    correlation_id, recovery_source, resync_task_id
                )
                VALUES (?, ?, ?, 'CUSTOMER', NULL, ?, ?, ?, ?, TRUE, NULL, ?, %s, ?, ?, ?)
                ON CONFLICT (case_id, external_message_id)
                    WHERE external_message_id IS NOT NULL
                DO NOTHING
                RETURNING id, created_at
                """.formatted(recovery == null ? "statement_timestamp()" : "transaction_timestamp()"),
                preparedStatement -> {
                    preparedStatement.setObject(1, caseResult.caseId());
                    preparedStatement.setString(2, command.externalMessageId());
                    preparedStatement.setString(3, command.externalThreadKey());
                    preparedStatement.setString(4, command.authorExternalId());
                    preparedStatement.setString(5, command.authorName());
                    preparedStatement.setString(6, command.body());
                    preparedStatement.setString(7, command.bodyFormat().name());
                    preparedStatement.setObject(8, utc(command.providerOccurredAt()));
                    preparedStatement.setString(9, command.correlationId());
                    preparedStatement.setString(10, recovery == null ? null : recovery.source());
                    preparedStatement.setObject(11, recovery == null ? null : recovery.task());
                },
                (resultSet, rowNumber) -> new PersistedMessage(resultSet.getObject("id", UUID.class),
                        resultSet.getObject("created_at", OffsetDateTime.class).toInstant()));

        if (insertedMessages.isEmpty()) {
            UUID existingMessageId = existingMessageId(caseResult.caseId(), command.externalMessageId());
            if (existingMessageId == null) {
                throw new IllegalStateException("Inbound Message insert conflicted but no persisted Message exists.");
            }
            return new Result(existingMessageId, caseResult.caseId(), false);
        }

        if (insertedMessages.size() != 1) {
            throw new IllegalStateException("Inbound Message insert returned an unexpected number of rows.");
        }

        PersistedMessage message = insertedMessages.getFirst();
        UUID messageId = message.id();
        if (caseResult.status() == CaseStatus.RESOLVED || caseResult.status() == CaseStatus.IGNORED) {
            messageCreated.publish(messageId, caseResult.caseId(), command.correlationId());
            return new Result(messageId, caseResult.caseId(), true);
        }
        if (recovery != null && caseResult.status() == CaseStatus.VERIFICATION) {
            // A recovery transaction can start before the reply was queued and take the
            // Case lock afterward. Advance the revision in the order intake acquires the lock.
            jdbc.update("""
                    UPDATE cases SET version = version + 1, updated_at = statement_timestamp() WHERE id = ?
                    """, caseResult.caseId());
        }
        waitingReplies.customerReplied(
                caseResult.caseId(),
                messageId,
                message.receivedAt(),
                command.correlationId());
        responseCycles.customerMessage(caseResult.caseId(), messageId, message.receivedAt());
        messageCreated.publish(messageId, caseResult.caseId(), command.correlationId());
        unread.customerMessageCreated(caseResult.caseId(), messageId, command.correlationId());
        if (caseResult.created() && caseResult.status() == CaseStatus.NEW) {
            // DEC-ROUTING-RULES-001: rules give a brand-new Case its owner; a follow-up message never re-routes.
            routing.route(new NewCaseRouting.NewCase(caseResult.caseId(), caseResult.channelId(), caseResult.customerId(),
                    com.unifiedsupportinbox.messaging.RichText.words(command.body(), command.bodyFormat()), null, command.correlationId()));
        }
        outOfOffice.customerMessageReceived(caseResult.caseId(), null, command.correlationId());
        return new Result(messageId, caseResult.caseId(), true);
    }

    /** A customer Message, or our own SUPPORT_ACCOUNT reply coming back from a webhook or history. */
    private Result findProviderMessage(Command command) {
        // Serialize equivalent callbacks even if their Case is resolved between deliveries.
        String identity = command.integrationId() + ":" + command.channelId() + ":" + command.externalMessageId();
        jdbc.query("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))", rs -> { }, identity);
        return jdbc.query("""
                SELECT m.id, m.case_id
                FROM cases c JOIN messages m ON m.case_id = c.id
                WHERE c.integration_id = ? AND c.channel_id = ? AND m.external_message_id = ?
                  AND ((m.inbound AND m.kind = 'CUSTOMER')
                    OR (m.kind = 'SUPPORT' AND m.sender_mode = 'SUPPORT_ACCOUNT'))
                ORDER BY m.created_at, m.id
                LIMIT 1
                """, (rs, row) -> new Result(rs.getObject("id", UUID.class),
                rs.getObject("case_id", UUID.class), false),
                command.integrationId(), command.channelId(), command.externalMessageId()).stream().findFirst().orElse(null);
    }

    /**
     * Graph returns a reply's id only with the send result and accepts no client id, so an early echo cannot be
     * told from a customer message. Intake of the channel waits (the event is retried) until the result is stored.
     */
    private boolean supportReplyInFlight(Command command) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM cases c JOIN messages m ON m.case_id = c.id
                    WHERE c.integration_id = ? AND c.channel_id = ? AND m.kind = 'SUPPORT'
                      AND m.sender_mode = 'SUPPORT_ACCOUNT' AND m.delivery_status = 'SENDING'
                      AND m.external_message_id IS NULL)
                """, Boolean.class, command.integrationId(), command.channelId()));
    }

    private UUID existingMessageId(UUID caseId, String externalMessageId) {
        List<UUID> ids = jdbc.query(
                "SELECT id FROM messages WHERE case_id = ? AND external_message_id = ?",
                (resultSet, rowNumber) -> resultSet.getObject("id", UUID.class),
                caseId,
                externalMessageId);
        if (ids.size() > 1) {
            throw new IllegalStateException("Multiple persisted Messages share the same provider identity.");
        }
        return ids.isEmpty() ? null : ids.getFirst();
    }

    private static void validateInboundCreate(Command command) {
        Objects.requireNonNull(command.inboundEventId(), "inboundEventId");
        Objects.requireNonNull(command.integrationId(), "integrationId");
        Objects.requireNonNull(command.channelId(), "channelId");
        IntegrationProvider provider = Objects.requireNonNull(command.provider(), "provider");
        requiredText(command.externalMessageId(), "externalMessageId", 255);
        if (provider == IntegrationProvider.SLACK || command.externalThreadKey() != null) {
            requiredText(command.externalThreadKey(), "externalThreadKey", 255);
        }
        requiredText(command.externalChannelId(), "externalChannelId", 255);
        requiredText(command.authorExternalId(), "authorExternalId", 255);
        if (command.mutation() != Mutation.DELETE) Objects.requireNonNull(command.body(), "body");
        Objects.requireNonNull(command.providerOccurredAt(), "providerOccurredAt");
        requiredText(command.correlationId(), "correlationId", 128);

        Objects.requireNonNull(command.mutation(), "mutation");
    }

    private static IllegalStateException notReady(String message) {
        return new IllegalStateException(message);
    }

    private static String requiredText(String value, String field, int maxLength) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank.");
        }
        String normalized = value.strip();
        if (normalized.length() > maxLength) {
            throw new IllegalArgumentException(field + " exceeds max length " + maxLength + ".");
        }
        return normalized;
    }

    private record Recovery(String source, UUID task) {}

    private record PersistedMessage(UUID id, Instant receivedAt) {}

    private static OffsetDateTime utc(Instant instant) {
        return OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
    }
}
