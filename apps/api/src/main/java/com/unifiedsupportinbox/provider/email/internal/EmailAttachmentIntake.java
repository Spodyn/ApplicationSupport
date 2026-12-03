package com.unifiedsupportinbox.provider.email.internal;

import com.unifiedsupportinbox.OutboxEventStore;
import com.unifiedsupportinbox.messaging.InboundMessageCommandHandler.Result;
import com.unifiedsupportinbox.provider.ProviderAttachmentGateway;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

/**
 * Registers an e-mail's attachments with the Message in the inbound transaction. Bytes are not trusted or
 * stored yet: {@link EmailAttachmentWorker} fetches each section into quarantine and the malware/file policy
 * scan decides whether it ever becomes downloadable.
 */
@Component
class EmailAttachmentIntake {

    record Part(String path, String filename, String contentType, long sizeBytes) {}

    private final JdbcTemplate jdbc;
    private final OutboxEventStore outbox;
    private final ObjectMapper json;

    EmailAttachmentIntake(JdbcTemplate jdbc, OutboxEventStore outbox, ObjectMapper json) {
        this.jdbc = jdbc;
        this.outbox = outbox;
        this.json = json;
    }

    void enqueue(UUID integrationId, long uidValidity, long uid, Result result, String correlationId, List<Part> parts) {
        boolean added = false;
        for (Part part : parts) {
            if (!part.path().matches("[0-9]+(\\.[0-9]+)*") || part.path().length() > 64) continue;
            UUID attachmentId = UUID.nameUUIDFromBytes((result.messageId() + ":email:" + part.path())
                    .getBytes(StandardCharsets.UTF_8));
            String filename = part.filename() == null || part.filename().isBlank() ? "attachment" : part.filename();
            if (jdbc.update("""
                    INSERT INTO attachments(id, message_id, case_id, original_filename, content_type, size_bytes, provider_file_id)
                    VALUES (?, ?, ?, ?, ?, 0, ?) ON CONFLICT (id) DO NOTHING
                    """, attachmentId, result.messageId(), result.caseId(), truncate(filename, 255),
                    truncate(part.contentType(), 200), truncate("email:" + uidValidity + ":" + uid + ":" + part.path(), 255)) != 1) {
                continue;
            }
            added = true;
            if (part.sizeBytes() > ProviderAttachmentGateway.MAX_FILE_BYTES) {
                // Declared larger than policy allows: keep it visible as blocked, never transfer the bytes.
                jdbc.update("UPDATE attachments SET scan_status = 'ERROR', scan_error = 'POLICY_ATTACHMENT_SIZE' WHERE id = ?",
                        attachmentId);
                continue;
            }
            jdbc.update("""
                    INSERT INTO email_attachment_jobs(attachment_id, integration_id, uid_validity, uid, part_path, due_at)
                    VALUES (?, ?, ?, ?, ?, clock_timestamp())
                    """, attachmentId, integrationId, uidValidity, uid, part.path());
        }
        if (added && !result.created()) {
            outbox.append("message.updated", "message", result.messageId(), json.createObjectNode()
                    .put("messageId", result.messageId().toString()).put("caseId", result.caseId().toString())
                    .toString(), correlationId);
        }
    }

    private static String truncate(String value, int max) {
        return value == null || value.length() <= max ? value : value.substring(0, max);
    }
}
