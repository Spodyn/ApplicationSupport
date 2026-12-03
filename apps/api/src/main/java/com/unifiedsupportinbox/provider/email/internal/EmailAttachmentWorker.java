package com.unifiedsupportinbox.provider.email.internal;

import com.unifiedsupportinbox.OutboxEventStore;
import com.unifiedsupportinbox.provider.ProviderAttachmentGateway;
import com.unifiedsupportinbox.provider.email.internal.ImapGateway.ImapException;
import com.unifiedsupportinbox.provider.email.internal.ImapGateway.TooLarge;
import com.unifiedsupportinbox.storage.AttachmentObjectStorage;
import com.unifiedsupportinbox.storage.AttachmentScanStatus;
import com.unifiedsupportinbox.storage.AttachmentSecurityService;
import com.unifiedsupportinbox.storage.AttachmentStorageKey;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

/**
 * Transfers one inbound e-mail attachment at a time: IMAP section to a private temp file, then to the
 * quarantined object store, then through the malware and file-type policy scan. Only a CLEAN result makes the
 * file downloadable; every failure leaves a stable error code on the attachment and never the provider text.
 */
@Component
class EmailAttachmentWorker {

    private static final int MAX_ATTEMPTS = 7;
    private final EmailMailboxRepository mailboxes;
    private final MailboxSecrets secrets;
    private final ImapGateway imap;
    private final ObjectProvider<AttachmentObjectStorage> objects;
    private final ObjectProvider<AttachmentSecurityService> scanner;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final OutboxEventStore outbox;
    private final ObjectMapper json;

    EmailAttachmentWorker(EmailMailboxRepository mailboxes, MailboxSecrets secrets, ImapGateway imap,
            ObjectProvider<AttachmentObjectStorage> objects, ObjectProvider<AttachmentSecurityService> scanner,
            JdbcTemplate jdbc, PlatformTransactionManager transactions, OutboxEventStore outbox, ObjectMapper json) {
        this.mailboxes = mailboxes;
        this.secrets = secrets;
        this.imap = imap;
        this.objects = objects;
        this.scanner = scanner;
        this.jdbc = jdbc;
        this.tx = new TransactionTemplate(transactions);
        this.outbox = outbox;
        this.json = json;
    }

    /** Returns false when no job was due. */
    boolean processNext() {
        UUID lease = UUID.randomUUID();
        Job job = jdbc.query("""
                WITH due AS (
                    SELECT attachment_id FROM email_attachment_jobs
                    WHERE due_at <= clock_timestamp() AND (lease_until IS NULL OR lease_until <= clock_timestamp())
                    ORDER BY due_at, attachment_id LIMIT 1 FOR UPDATE SKIP LOCKED
                ), claimed AS (
                    UPDATE email_attachment_jobs j SET lease_token = ?, lease_until = clock_timestamp() + interval '5 minutes'
                    FROM due WHERE j.attachment_id = due.attachment_id RETURNING j.*
                )
                SELECT j.attachment_id, j.integration_id, j.uid_validity, j.uid, j.part_path, a.message_id, a.case_id,
                       a.content_type, a.storage_key, m.correlation_id, m.deleted_at IS NOT NULL AS deleted
                FROM claimed j JOIN attachments a ON a.id = j.attachment_id JOIN messages m ON m.id = a.message_id
                """, (rs, row) -> new Job(rs.getObject("attachment_id", UUID.class),
                rs.getObject("integration_id", UUID.class), rs.getLong("uid_validity"), rs.getLong("uid"),
                rs.getString("part_path"), rs.getObject("message_id", UUID.class), rs.getObject("case_id", UUID.class),
                rs.getString("content_type"), rs.getString("storage_key"), rs.getString("correlation_id"),
                rs.getBoolean("deleted")), lease).stream().findFirst().orElse(null);
        if (job == null) return false;
        if (job.deleted()) {
            finish(job, lease, "EMAIL_FILE_MESSAGE_DELETED", false);
            return true;
        }
        AttachmentObjectStorage store = objects.getIfUnique();
        AttachmentSecurityService security = scanner.getIfUnique();
        if (store == null || security == null) {
            finish(job, lease, "ATTACHMENT_STORAGE_UNAVAILABLE", true);
            return true;
        }
        try {
            if (job.storageKey() == null && !transfer(job, lease, store)) return true;
            var result = security.scan(job.id());
            boolean retry = result.scanStatus() == AttachmentScanStatus.SCANNING
                    || result.scanStatus() == AttachmentScanStatus.ERROR
                       && (result.scanError() == null || !result.scanError().startsWith("POLICY_"));
            finish(job, lease, retry ? "EMAIL_FILE_SCAN_UNAVAILABLE" : null, retry);
        } catch (Rejected rejected) {
            finish(job, lease, rejected.getMessage(), false);
        } catch (ImapException failure) {
            finish(job, lease, failure.permanent ? "EMAIL_MAILBOX_UNAVAILABLE" : "EMAIL_FILE_TRANSFER_UNAVAILABLE",
                    !failure.permanent);
        } catch (IOException | RuntimeException unavailable) {
            finish(job, lease, "EMAIL_FILE_TRANSFER_UNAVAILABLE", true);
        }
        return true;
    }

    private boolean transfer(Job job, UUID lease, AttachmentObjectStorage store) throws ImapException, IOException {
        var mailbox = mailboxes.find(job.integration()).orElseThrow(() -> new Rejected("EMAIL_MAILBOX_REMOVED"));
        char[] password;
        try {
            password = secrets.reveal(mailbox);
        } catch (IllegalStateException unreadable) {
            throw new Rejected("MAILBOX_PASSWORD_UNREADABLE");
        }
        Path file;
        try {
            file = imap.fetchPart(mailbox, password, job.uidValidity(), job.uid(), job.part(),
                    ProviderAttachmentGateway.MAX_FILE_BYTES);
        } catch (TooLarge tooLarge) {
            throw new Rejected("POLICY_ATTACHMENT_SIZE");
        } finally {
            Arrays.fill(password, '\0');
        }
        if (file == null) throw new Rejected("EMAIL_FILE_UNAVAILABLE");
        String key = AttachmentStorageKey.generate();
        boolean linked = false;
        try {
            long length = Files.size(file);
            try (var content = new DigestInputStream(Files.newInputStream(file), sha256())) {
                store.put(key, content, length, job.contentType() == null ? "application/octet-stream" : job.contentType());
                String digest = HexFormat.of().formatHex(content.getMessageDigest().digest());
                linked = Boolean.TRUE.equals(tx.execute(status -> jdbc.update("""
                        UPDATE attachments a SET storage_key = ?, sha256 = ?, size_bytes = ?, scan_status = 'PENDING'
                        FROM email_attachment_jobs j
                        WHERE a.id = j.attachment_id AND a.id = ? AND j.lease_token = ? AND a.storage_key IS NULL
                          AND EXISTS (SELECT 1 FROM messages m WHERE m.id = a.message_id AND m.deleted_at IS NULL)
                        """, key, digest, length, job.id(), lease) == 1));
            }
            if (!linked) finish(job, lease, "EMAIL_FILE_MESSAGE_DELETED", false);
            return linked;
        } finally {
            if (!linked) store.delete(key);
            Files.deleteIfExists(file);
        }
    }

    private void finish(Job job, UUID lease, String error, boolean retry) {
        tx.executeWithoutResult(status -> {
            boolean again = retry && Boolean.TRUE.equals(jdbc.queryForObject("""
                    SELECT attempts < ? AND created_at + interval '24 hours' > clock_timestamp()
                    FROM email_attachment_jobs WHERE attachment_id = ?
                    """, Boolean.class, MAX_ATTEMPTS, job.id()));
            if (jdbc.update("""
                    UPDATE email_attachment_jobs
                    SET attempts = attempts + 1,
                        due_at = CASE WHEN ? THEN clock_timestamp() + (15 << attempts) * interval '1 second' END,
                        lease_token = NULL, lease_until = NULL
                    WHERE attachment_id = ? AND lease_token = ?
                    """, again, job.id(), lease) != 1) return;
            if (error != null && !again) {
                jdbc.update("""
                        UPDATE attachments SET scan_status = 'ERROR', scan_error = ?
                        WHERE id = ? AND scan_status NOT IN ('CLEAN', 'INFECTED')
                        """, error, job.id());
            }
            outbox.append("message.updated", "message", job.message(), json.createObjectNode()
                    .put("messageId", job.message().toString()).put("caseId", job.caseId().toString()).toString(),
                    job.correlation());
        });
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private record Job(UUID id, UUID integration, long uidValidity, long uid, String part, UUID message, UUID caseId,
            String contentType, String storageKey, String correlation, boolean deleted) {}

    private static final class Rejected extends RuntimeException {
        Rejected(String code) {
            super(code);
        }
    }
}
