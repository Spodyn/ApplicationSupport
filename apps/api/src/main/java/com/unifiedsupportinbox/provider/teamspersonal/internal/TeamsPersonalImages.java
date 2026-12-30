package com.unifiedsupportinbox.provider.teamspersonal.internal;

import com.unifiedsupportinbox.OutboxEventStore;
import com.unifiedsupportinbox.provider.ProviderAttachmentGateway;
import com.unifiedsupportinbox.storage.AttachmentObjectStorage;
import com.unifiedsupportinbox.storage.AttachmentScanStatus;
import com.unifiedsupportinbox.storage.AttachmentSecurityService;
import com.unifiedsupportinbox.storage.AttachmentStorageKey;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

/** Downloads images of chats that are turned on into quarantine and has them scanned (DEC-TEAMS-PERSONAL-001). */
@Component
class TeamsPersonalImages {

    private final TeamsPersonalAccounts accounts;
    private final TeamsPersonalRepository repository;
    private final ObjectProvider<AttachmentObjectStorage> objects;
    private final ObjectProvider<AttachmentSecurityService> scanner;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final OutboxEventStore outbox;
    private final ObjectMapper json;

    TeamsPersonalImages(TeamsPersonalAccounts accounts, TeamsPersonalRepository repository,
            ObjectProvider<AttachmentObjectStorage> objects, ObjectProvider<AttachmentSecurityService> scanner,
            JdbcTemplate jdbc, PlatformTransactionManager transactions, OutboxEventStore outbox, ObjectMapper json) {
        this.accounts = accounts;
        this.repository = repository;
        this.objects = objects;
        this.scanner = scanner;
        this.jdbc = jdbc;
        this.tx = new TransactionTemplate(transactions);
        this.outbox = outbox;
        this.json = json;
    }

    /** Handles one due image; false when none was due. */
    boolean processNext() {
        UUID lease = UUID.randomUUID();
        Job job = jdbc.query("""
                WITH due AS (
                    SELECT attachment_id FROM teams_personal_attachment_jobs
                    WHERE due_at <= CURRENT_TIMESTAMP AND (lease_until IS NULL OR lease_until <= CURRENT_TIMESTAMP)
                    ORDER BY due_at, attachment_id LIMIT 1 FOR UPDATE SKIP LOCKED
                ), claimed AS (
                    UPDATE teams_personal_attachment_jobs j SET lease_token = ?, lease_until = CURRENT_TIMESTAMP + interval '3 minutes'
                    FROM due WHERE j.attachment_id = due.attachment_id RETURNING j.*
                )
                SELECT a.id, a.message_id, a.case_id, a.original_filename, a.provider_file_id, a.storage_key,
                       c.integration_id, c.external_conversation_id, m.correlation_id, m.deleted_at IS NOT NULL AS deleted
                FROM claimed j JOIN attachments a ON a.id = j.attachment_id
                JOIN messages m ON m.id = a.message_id JOIN cases c ON c.id = m.case_id
                """, (row, index) -> new Job(row.getObject("id", UUID.class), row.getObject("message_id", UUID.class),
                row.getObject("case_id", UUID.class), row.getObject("integration_id", UUID.class),
                row.getString("external_conversation_id"), row.getString("provider_file_id"), row.getString("original_filename"),
                row.getString("storage_key"), row.getString("correlation_id"), row.getBoolean("deleted")), lease)
                .stream().findFirst().orElse(null);
        if (job == null) return false;
        if (job.deleted() || !repository.approved(job.integration(), job.chat())) {
            finish(job, lease, "TEAMS_PERSONAL_IMAGE_UNAVAILABLE", false);
            return true;
        }
        var store = objects.getIfUnique();
        var security = scanner.getIfUnique();
        if (store == null || security == null) {
            finish(job, lease, "ATTACHMENT_STORAGE_UNAVAILABLE", true);
            return true;
        }
        try {
            if (job.storageKey() == null) download(job, lease, store);
            var scanned = security.scan(job.id());
            boolean retry = scanned.scanStatus() == AttachmentScanStatus.SCANNING
                    || scanned.scanStatus() == AttachmentScanStatus.ERROR
                       && (scanned.scanError() == null || !scanned.scanError().startsWith("POLICY_"));
            finish(job, lease, retry ? "TEAMS_PERSONAL_IMAGE_SCAN_UNAVAILABLE" : null, retry);
        } catch (Rejected rejected) {
            finish(job, lease, rejected.getMessage(), false);
        } catch (IOException | RuntimeException unavailable) {
            finish(job, lease, "TEAMS_PERSONAL_IMAGE_TRANSFER_UNAVAILABLE", true);
        }
        return true;
    }

    private void download(Job job, UUID lease, AttachmentObjectStorage store) throws IOException {
        Path file = Files.createTempFile("usi-teams-in-", ".bin");
        try {
            var answer = accounts.fetch(job.integration(), job.chat(), job.image(), file);
            if (!answer.path("ok").asBoolean()) {
                switch (answer.path("error").asText("")) {
                    case "CHAT_NOT_APPROVED", "FORBIDDEN", "NOT_FOUND", "REJECTED" -> throw new Rejected("TEAMS_PERSONAL_IMAGE_UNAVAILABLE");
                    default -> throw new TeamsPersonalBridge.Unavailable();
                }
            }
            long length = Files.size(file);
            if (length > ProviderAttachmentGateway.MAX_FILE_BYTES) throw new Rejected("POLICY_ATTACHMENT_SIZE");
            if (length == 0) throw new TeamsPersonalBridge.Unavailable();
            String extension = extension(file);
            if (extension == null) throw new Rejected("TEAMS_PERSONAL_IMAGE_TYPE");
            String type = "image/" + ("jpg".equals(extension) ? "jpeg" : extension);
            String key = AttachmentStorageKey.generate();
            boolean linked = false;
            try (var content = new DigestInputStream(Files.newInputStream(file), sha256())) {
                store.put(key, content, length, type);
                String digest = HexFormat.of().formatHex(content.getMessageDigest().digest());
                linked = Boolean.TRUE.equals(tx.execute(status -> repository.approved(job.integration(), job.chat()) && jdbc.update("""
                        UPDATE attachments a SET storage_key = ?, sha256 = ?, size_bytes = ?, content_type = ?, original_filename = ?,
                               scan_status = 'PENDING', scan_error = NULL
                        FROM teams_personal_attachment_jobs j
                        WHERE a.id = j.attachment_id AND a.id = ? AND j.lease_token = ? AND a.storage_key IS NULL
                          AND EXISTS (SELECT 1 FROM messages m WHERE m.id = a.message_id AND m.deleted_at IS NULL)
                        """, key, digest, length, type, fileName(job.filename(), extension), job.id(), lease) == 1));
            } finally {
                if (!linked) store.delete(key);
            }
            if (!linked) throw new Rejected("TEAMS_PERSONAL_IMAGE_UNAVAILABLE");
        } finally {
            Files.deleteIfExists(file);
        }
    }

    /** Teams states no reliable type or name, so the content decides. */
    private static String extension(Path file) throws IOException {
        byte[] head;
        try (InputStream input = Files.newInputStream(file)) {
            head = input.readNBytes(12);
        }
        String text = new String(head, java.nio.charset.StandardCharsets.ISO_8859_1);
        if (text.startsWith("\u0089PNG\r\n")) return "png";
        if (text.startsWith("\u00ff\u00d8\u00ff")) return "jpg";
        if (text.startsWith("GIF8")) return "gif";
        return text.startsWith("RIFF") && text.endsWith("WEBP") ? "webp" : null;
    }

    static String fileName(String name, String extension) {
        String base = name.replaceFirst("(?i)[.](png|jpe?g|gif|webp|bmp|heic)$", "").replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", " ").strip();
        return (base.isEmpty() ? "image" : base.length() > 120 ? base.substring(0, 120) : base) + "." + extension;
    }

    private void finish(Job job, UUID lease, String error, boolean retry) {
        tx.executeWithoutResult(status -> {
            boolean again = retry && Boolean.TRUE.equals(jdbc.queryForObject("""
                    SELECT attempts < 7 AND created_at + interval '24 hours' > clock_timestamp()
                    FROM teams_personal_attachment_jobs WHERE attachment_id = ?
                    """, Boolean.class, job.id()));
            if (jdbc.update("""
                    UPDATE teams_personal_attachment_jobs
                    SET attempts = attempts + 1, lease_token = NULL, lease_until = NULL,
                        due_at = CASE WHEN ? THEN clock_timestamp() + (4 << attempts) * interval '1 second' END
                    WHERE attachment_id = ? AND lease_token = ?
                    """, again, job.id(), lease) != 1) return;
            if (error != null) {
                jdbc.update("UPDATE attachments SET scan_status = 'ERROR', scan_error = ? WHERE id = ? AND scan_status NOT IN ('CLEAN', 'INFECTED')",
                        error, job.id());
            }
            outbox.append("message.updated", "message", job.message(), json.createObjectNode()
                    .put("messageId", job.message().toString()).put("caseId", job.caseId().toString()).toString(), job.correlation());
        });
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private record Job(UUID id, UUID message, UUID caseId, UUID integration, String chat, String image, String filename,
            String storageKey, String correlation, boolean deleted) {}

    private static final class Rejected extends RuntimeException {
        Rejected(String code) {
            super(code);
        }
    }
}
