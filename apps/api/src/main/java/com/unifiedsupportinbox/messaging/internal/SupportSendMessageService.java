package com.unifiedsupportinbox.messaging.internal;

import com.unifiedsupportinbox.ApiProblemException;
import com.unifiedsupportinbox.IdempotencyResponse;
import com.unifiedsupportinbox.IdempotencyResult;
import com.unifiedsupportinbox.IdempotentCommandExecutor;
import com.unifiedsupportinbox.OutboxEventStore;
import com.unifiedsupportinbox.audit.AuditActorType;
import com.unifiedsupportinbox.audit.AuditEventStore;
import com.unifiedsupportinbox.cases.CaseStatus;
import com.unifiedsupportinbox.messaging.MessageBodyFormat;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

@Service
class SupportSendMessageService {

    static final String OUTBOX_TYPE = "message.send_requested";
    private static final String AGGREGATE_TYPE = "message";
    private static final String COMMAND_SCOPE = "case.send-message";
    private static final int MAX_ATTACHMENTS = 10;
    private static final long MAX_ATTACHMENT_BYTES = 50L * 1024L * 1024L;

    private final JdbcTemplate jdbc;
    private final OutboxEventStore outbox;
    private final IdempotentCommandExecutor idempotency;
    private final ObjectMapper json;
    private final MessageCreatedOutboxPublisher messageCreated;
    private final AuditEventStore audit;

    SupportSendMessageService(
            JdbcTemplate jdbc,
            OutboxEventStore outbox,
            IdempotentCommandExecutor idempotency,
            ObjectMapper json,
            MessageCreatedOutboxPublisher messageCreated,
            AuditEventStore audit) {
        this.audit = audit;
        this.jdbc = jdbc;
        this.outbox = outbox;
        this.idempotency = idempotency;
        this.json = json;
        this.messageCreated = messageCreated;
    }

    IdempotencyResult send(
            UUID caseId,
            UUID userId,
            String idempotencyKey,
            String body,
            MessageBodyFormat bodyFormat,
            String correlationId) {
        return send(caseId, userId, idempotencyKey, body, bodyFormat, List.of(), correlationId);
    }

    IdempotencyResult send(
            UUID caseId,
            UUID userId,
            String idempotencyKey,
            String body,
            MessageBodyFormat bodyFormat,
            List<UUID> attachmentIds,
            String correlationId) {
        return send(caseId, userId, idempotencyKey, body, bodyFormat, attachmentIds, null, correlationId);
    }

    IdempotencyResult send(UUID caseId, UUID userId, String idempotencyKey, String body,
            MessageBodyFormat bodyFormat, List<UUID> attachmentIds, UUID replyToMessageId, String correlationId) {
        Objects.requireNonNull(caseId, "caseId");
        Objects.requireNonNull(userId, "userId");
        String normalizedBody = body == null || body.isBlank() ? "" : body;
        MessageBodyFormat normalizedFormat = bodyFormat == null ? MessageBodyFormat.PLAIN_TEXT : bodyFormat;
        List<UUID> normalizedAttachments = normalizeAttachmentIds(attachmentIds);
        if (normalizedBody.isEmpty() && normalizedAttachments.isEmpty()) {
            throw ApiProblemException.validationFailed("A Message requires text or a CLEAN attachment.");
        }
        String normalizedCorrelationId = requireText(correlationId, "correlationId", 128);

        var canonicalRequest = new java.util.LinkedHashMap<String,Object>(Map.of(
                "caseId", caseId.toString(),
                "body", normalizedBody,
                "bodyFormat", normalizedFormat.name(),
                "attachmentIds", normalizedAttachments.stream().map(UUID::toString).toList()));
        if (replyToMessageId != null) canonicalRequest.put("replyToMessageId", replyToMessageId.toString());

        return idempotency.execute(
                userId,
                COMMAND_SCOPE + ":" + caseId,
                idempotencyKey,
                canonicalRequest,
                () -> executeSend(
                        caseId,
                        userId,
                        normalizedBody,
                        normalizedFormat,
                        normalizedAttachments,
                        replyToMessageId,
                        normalizedCorrelationId));
    }

    IdempotencyResponse executeSend(
            UUID caseId,
            UUID userId,
            String body,
            MessageBodyFormat bodyFormat,
            List<UUID> attachmentIds,
            String correlationId) {
        return executeSend(caseId, userId, body, bodyFormat, attachmentIds, null, correlationId);
    }

    private IdempotencyResponse executeSend(UUID caseId, UUID userId, String text, MessageBodyFormat format,
            List<UUID> attachmentIds, UUID replyToMessageId, String correlationId) {
        var content = com.unifiedsupportinbox.messaging.RichText.canonical(text, format);
        String body = content.text();
        MessageBodyFormat bodyFormat = content.format();
        requireEligibleUser(userId);
        CaseSendContext context = jdbc.query("""
                SELECT owner_user_id, status, external_thread_key, version,
                       EXISTS (SELECT 1 FROM case_ignore_votes WHERE case_id = cases.id AND user_id = ?) AS voted
                FROM cases
                WHERE id = ?
                FOR UPDATE
                """, (rs, rowNum) -> new CaseSendContext(
                rs.getObject("owner_user_id", UUID.class),
                CaseStatus.valueOf(rs.getString("status")),
                rs.getString("external_thread_key"), rs.getLong("version"), rs.getBoolean("voted")), userId, caseId)
                .stream()
                .findFirst()
                .orElseThrow(() -> ApiProblemException.notFound("Case was not found."));

        if (!context.status().acceptsOwnerWork() || context.ownerUserId() == null) {
            throw ApiProblemException.conflict("Messages require an owned Case that is open or waiting for the customer.");
        }
        if (!userId.equals(context.ownerUserId())) {
            throw ApiProblemException.accessDenied();
        }
        if (context.lifetimeIgnoreVoter()) {
            throw ApiProblemException.conflict("A user who has voted Ignore cannot reply to this Case.");
        }

        ProviderReplyRules.require(jdbc, caseId, body, attachmentIds);
        MessageReplyTargets.Target reply = replyToMessageId == null ? null
                : MessageReplyTargets.find(
                        new org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate(jdbc), caseId, replyToMessageId).orElseThrow(() ->
                        ApiProblemException.validationFailed("The selected message cannot be replied to."));
        String threadKey = reply == null ? context.externalThreadKey() : reply.threadKey();
        lockAndValidateAttachments(caseId, attachmentIds);
        SenderSnapshot sender = senderSnapshot(caseId);

        UUID messageId = jdbc.queryForObject("""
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
                    edited_at,
                    deleted_at,
                    correlation_id, created_at, reply_wait_case_version,
                    sender_mode, sender_version, sender_identity_ref
                ) VALUES (?, NULL, ?, 'SUPPORT', ?, NULL, (SELECT display_name FROM users WHERE id = ?), ?, ?, FALSE, 'QUEUED', NULL, NULL, NULL, ?, statement_timestamp(), ?, ?, ?, ?)
                RETURNING id
                """, UUID.class,
                caseId,
                threadKey,
                userId,
                userId,
                body,
                bodyFormat.name(),
                correlationId, context.version(),
                sender == null ? "BOT" : sender.mode(), sender == null ? null : sender.version(),
                sender == null ? null : sender.identityRef());

        if (messageId == null) {
            throw new IllegalStateException("Support Message insert returned no id.");
        }
        if (sender != null) auditSender(userId, caseId, messageId, sender);

        // A message from before the group became a supergroup cannot be quoted in the new chat.
        if (reply != null && "TELEGRAM".equals(reply.provider()) && reply.externalMessageId().matches("\\d+")) {
            jdbc.update("INSERT INTO telegram_account_reply_targets(message_id, external_message_id) VALUES (?,?)",
                    messageId, Long.parseLong(reply.externalMessageId()));
        } else if (reply != null && ("TEAMS".equals(reply.provider()) || "WHATSAPP".equals(reply.provider())
                || "DISCORD".equals(reply.provider()))) {
            jdbc.update("INSERT INTO message_reply_targets(message_id, provider_message_ref) VALUES (?,?)",
                    messageId, reply.externalMessageId());
        }
        associateAttachments(messageId, caseId, attachmentIds);
        messageCreated.publish(messageId, caseId, correlationId);
        outbox.append(
                OUTBOX_TYPE,
                AGGREGATE_TYPE,
                messageId,
                deliveryPayload(messageId, caseId, threadKey),
                correlationId);

        ObjectNode response = json.createObjectNode();
        response.put("messageId", messageId.toString());
        response.put("deliveryStatus", "QUEUED");
        return new IdempotencyResponse(202, response);
    }

    /** Shares the connection's sender row so a concurrent mode change cannot slip between snapshot and insert. */
    private SenderSnapshot senderSnapshot(UUID caseId) {
        return jdbc.query("""
                SELECT s.mode, s.version, c.integration_id
                FROM cases c JOIN integration_senders s ON s.integration_id = c.integration_id
                WHERE c.id = ?
                FOR SHARE OF s
                """, (rs, rowNum) -> new SenderSnapshot(
                rs.getString("mode"), rs.getLong("version"),
                "SUPPORT_ACCOUNT".equals(rs.getString("mode")) ? null
                        : "integration:" + rs.getObject("integration_id", UUID.class)), caseId)
                .stream().findFirst().orElse(null);
    }

    private void auditSender(UUID userId, UUID caseId, UUID messageId, SenderSnapshot sender) {
        Map<String, Object> metadata = new java.util.LinkedHashMap<>();
        metadata.put("senderMode", sender.mode());
        metadata.put("senderVersion", sender.version());
        if (sender.identityRef() != null) metadata.put("senderIdentityRef", sender.identityRef());
        audit.append(AuditActorType.USER, userId, "CASE_REPLY_SENDER", "message", messageId, caseId, metadata);
    }

    private void requireEligibleUser(UUID userId) {
        Integer count = jdbc.queryForObject("""
                SELECT count(*) FROM users
                WHERE id = ? AND active = TRUE
                  AND role IN ('USER', 'ADMIN')
                  AND (valid_from IS NULL OR valid_from <= CURRENT_TIMESTAMP)
                  AND (valid_until IS NULL OR valid_until > CURRENT_TIMESTAMP)
                """, Integer.class, userId);
        if (count == null || count != 1) throw ApiProblemException.accessDenied();
    }

    private void lockAndValidateAttachments(UUID caseId, List<UUID> attachmentIds) {
        if (attachmentIds.isEmpty()) return;
        String placeholders = attachmentIds.stream().map(ignored -> "?").collect(Collectors.joining(", "));
        Object[] args = attachmentIds.toArray();
        List<AttachmentCandidate> rows = jdbc.query("""
                SELECT id, case_id, message_id, size_bytes, scan_status
                FROM attachments
                WHERE id IN (%s)
                FOR UPDATE
                """.formatted(placeholders), (rs, rowNum) -> new AttachmentCandidate(
                rs.getObject("id", UUID.class),
                rs.getObject("case_id", UUID.class),
                rs.getObject("message_id", UUID.class),
                rs.getLong("size_bytes"),
                rs.getString("scan_status")), args);

        if (rows.size() != attachmentIds.size()) {
            throw ApiProblemException.validationFailed("One or more attachments do not exist.");
        }
        long totalBytes = 0;
        for (AttachmentCandidate attachment : rows) {
            if (!caseId.equals(attachment.caseId())) {
                throw ApiProblemException.accessDenied();
            }
            if (attachment.messageId() != null) {
                throw ApiProblemException.conflict("An attachment is already associated with a Message.");
            }
            if (!"CLEAN".equals(attachment.scanStatus())) {
                throw ApiProblemException.validationFailed("Only CLEAN attachments may be sent.");
            }
            totalBytes = Math.addExact(totalBytes, attachment.sizeBytes());
            if (totalBytes > MAX_ATTACHMENT_BYTES) {
                throw ApiProblemException.validationFailed("Attachments exceed the 50 MiB per-message limit.");
            }
        }
    }

    private void associateAttachments(UUID messageId, UUID caseId, List<UUID> attachmentIds) {
        if (attachmentIds.isEmpty()) return;
        String placeholders = attachmentIds.stream().map(ignored -> "?").collect(Collectors.joining(", "));
        Object[] args = new Object[attachmentIds.size() + 2];
        args[0] = messageId;
        args[1] = caseId;
        for (int index = 0; index < attachmentIds.size(); index++) {
            args[index + 2] = attachmentIds.get(index);
        }
        int updated = jdbc.update("""
                UPDATE attachments
                SET message_id = ?
                WHERE case_id = ?
                  AND message_id IS NULL
                  AND scan_status = 'CLEAN'
                  AND id IN (%s)
                """.formatted(placeholders), args);
        if (updated != attachmentIds.size()) {
            throw new IllegalStateException("Attachment association changed concurrently.");
        }
    }

    private String deliveryPayload(UUID messageId, UUID caseId, String externalThreadKey) {
        ObjectNode payload = json.createObjectNode();
        payload.put("messageId", messageId.toString());
        payload.put("caseId", caseId.toString());
        if (externalThreadKey != null) {
            payload.put("externalThreadKey", externalThreadKey);
        }
        return payload.toString();
    }

    private static List<UUID> normalizeAttachmentIds(List<UUID> values) {
        if (values == null || values.isEmpty()) return List.of();
        if (values.size() > MAX_ATTACHMENTS) {
            throw ApiProblemException.validationFailed("A Message may contain at most 10 attachments.");
        }
        if (values.stream().anyMatch(Objects::isNull)) {
            throw ApiProblemException.validationFailed("attachmentIds must not contain null values.");
        }
        Set<UUID> distinct = new HashSet<>(values);
        if (distinct.size() != values.size()) {
            throw ApiProblemException.validationFailed("attachmentIds must not contain duplicates.");
        }
        return List.copyOf(values);
    }

    private static String requireText(String value, String field, int maxLength) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank.");
        }
        String normalized = value.strip();
        if (normalized.length() > maxLength) {
            throw new IllegalArgumentException(field + " exceeds max length " + maxLength + ".");
        }
        return normalized;
    }

    private record SenderSnapshot(String mode, long version, String identityRef) {
    }

    private record CaseSendContext(UUID ownerUserId, CaseStatus status, String externalThreadKey, long version,
                                   boolean lifetimeIgnoreVoter) {
    }

    private record AttachmentCandidate(
            UUID id,
            UUID caseId,
            UUID messageId,
            long sizeBytes,
            String scanStatus) {
    }
}
