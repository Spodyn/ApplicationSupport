package com.unifiedsupportinbox.provider.telegram.internal;

import com.unifiedsupportinbox.OutboxEventStore;
import com.unifiedsupportinbox.channel.ChannelIngestionPolicy;
import com.unifiedsupportinbox.messaging.InboundMessageCommandHandler.Command;
import com.unifiedsupportinbox.messaging.InboundMessageCommandHandler.Result;
import com.unifiedsupportinbox.provider.ProviderAttachmentGateway;
import com.unifiedsupportinbox.storage.AttachmentObjectStorage;
import com.unifiedsupportinbox.storage.AttachmentScanStatus;
import com.unifiedsupportinbox.storage.AttachmentSecurityService;
import com.unifiedsupportinbox.storage.AttachmentStorageKey;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.HexFormat;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** Stores files customers send, for the shared account and for bots. */
@Component
class TdlibInboundAttachments {
    private static final long FILE_LIMIT = ProviderAttachmentGateway.MAX_FILE_BYTES;
    private final ObjectProvider<TdlibAccount> accounts;
    private final TelegramBotRepository bots;
    private final TelegramBotSecrets botSecrets;
    private final TelegramBotApi botApi;
    private final ChannelIngestionPolicy policy;
    private final ObjectProvider<AttachmentObjectStorage> objects;
    private final ObjectProvider<AttachmentSecurityService> scanner;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final OutboxEventStore outbox;
    private final ObjectMapper json;
    private final TdlibPayloads payloads;

    TdlibInboundAttachments(ObjectProvider<TdlibAccount> accounts, TelegramBotRepository bots,
            TelegramBotSecrets botSecrets, TelegramBotApi botApi, ChannelIngestionPolicy policy,
            ObjectProvider<AttachmentObjectStorage> objects, ObjectProvider<AttachmentSecurityService> scanner,
            JdbcTemplate jdbc, PlatformTransactionManager transactions, OutboxEventStore outbox, ObjectMapper json) {
        this.accounts = accounts;
        this.bots = bots;
        this.botSecrets = botSecrets;
        this.botApi = botApi;
        this.policy = policy;
        this.objects = objects;
        this.scanner = scanner;
        this.jdbc = jdbc;
        this.tx = new TransactionTemplate(transactions);
        this.outbox = outbox;
        this.json = json;
        this.payloads = new TdlibPayloads(json);
    }

    // Called with Message persistence in the existing inbound transaction.
    void enqueue(Command command, Result result, JsonNode file) {
        if (!file.isObject()) return;
        String providerId = file.path("id").asText();
        UUID attachmentId = UUID.nameUUIDFromBytes((result.messageId() + ":telegram:" + providerId)
                .getBytes(StandardCharsets.UTF_8));
        if (jdbc.update("""
                INSERT INTO attachments(id,message_id,case_id,original_filename,content_type,size_bytes,provider_file_id)
                VALUES (?,?,?,?,?,0,?) ON CONFLICT(id) DO NOTHING
                """, attachmentId, result.messageId(), result.caseId(), file.path("name").asText(),
                file.path("type").asText(), providerId) == 1) {
            jdbc.update("INSERT INTO telegram_attachment_jobs(attachment_id,due_at) VALUES (?,CURRENT_TIMESTAMP)", attachmentId);
            if (!result.created()) publish(result.messageId(), result.caseId(), command.correlationId());
        }
    }

    @Scheduled(fixedDelay = 1000)
    void processNext() {
        UUID lease = UUID.randomUUID();
        Job job = jdbc.query("""
                WITH due AS (
                    SELECT attachment_id FROM telegram_attachment_jobs
                    WHERE due_at <= CURRENT_TIMESTAMP AND (lease_until IS NULL OR lease_until <= CURRENT_TIMESTAMP)
                    ORDER BY due_at, attachment_id LIMIT 1 FOR UPDATE SKIP LOCKED
                ), claimed AS (
                    UPDATE telegram_attachment_jobs j SET lease_token = ?, lease_until = CURRENT_TIMESTAMP + interval '3 minutes'
                    FROM due WHERE j.attachment_id = due.attachment_id RETURNING j.*
                )
                SELECT a.id, a.message_id, a.case_id, a.original_filename, a.content_type, a.provider_file_id,
                       a.storage_key, c.integration_id, c.external_conversation_id, m.external_message_id,
                       j.created_at, m.correlation_id, m.deleted_at IS NOT NULL AS deleted
                FROM claimed j JOIN attachments a ON a.id = j.attachment_id
                JOIN messages m ON m.id = a.message_id JOIN cases c ON c.id = a.case_id
                """, (row, index) -> new Job(row.getObject("id", UUID.class), row.getObject("message_id", UUID.class),
                row.getObject("case_id", UUID.class), row.getObject("integration_id", UUID.class),
                row.getString("external_conversation_id"), row.getString("external_message_id"),
                row.getString("provider_file_id"), row.getString("original_filename"), row.getString("content_type"),
                row.getString("storage_key"), row.getString("correlation_id"), row.getBoolean("deleted"),
                row.getObject("created_at", OffsetDateTime.class).toInstant()), lease)
                .stream().findFirst().orElse(null);
        if (job == null) return;

        if (job.deleted() || !allowed(job)) {
            finish(job, lease, "TELEGRAM_FILE_CHAT_UNAVAILABLE", false);
            return;
        }
        try {
            var objectStore = objects.getIfUnique();
            var security = scanner.getIfUnique();
            if (objectStore == null || security == null) {
                finish(job, lease, "ATTACHMENT_STORAGE_UNAVAILABLE", true);
                return;
            }
            if (job.storageKey() == null && !download(job, lease, objectStore)) return;
            var result = security.scan(job.id());
            boolean retry = result.scanStatus() == AttachmentScanStatus.SCANNING
                    || result.scanStatus() == AttachmentScanStatus.ERROR
                       && (result.scanError() == null || !result.scanError().startsWith("POLICY_"));
            finish(job, lease, retry ? "TELEGRAM_FILE_SCAN_UNAVAILABLE" : null, retry);
        } catch (FileRejected failure) {
            finish(job, lease, failure.getMessage(), false);
        } catch (IOException | RuntimeException unavailable) {
            finish(job, lease, "TELEGRAM_FILE_TRANSFER_UNAVAILABLE", true);
        }
    }

    private boolean allowed(Job job) {
        return Boolean.TRUE.equals(tx.execute(status -> policy.lockTelegramRoute(job.integration(), job.chat())
                .filter(route -> route.accepts(job.createdAt())).isPresent()));
    }

    private boolean download(Job job, UUID lease, AttachmentObjectStorage objects) throws IOException {
        var bot = bots.find(job.integration());
        if (bot.isPresent()) return downloadFromBot(job, lease, objects, bot.get());
        var account = accounts.getIfAvailable();
        if (account == null) throw new TdlibProcess.Unavailable();
        var session = account.requireReady(job.integration());
        long chat = Long.parseLong(job.chat());
        if (session.channel(chat) == null) throw new FileRejected("TELEGRAM_FILE_CHAT_UNAVAILABLE");
        var message = session.call(payloads.command("getMessage").put("chat_id", chat)
                .put("message_id", Long.parseLong(job.externalMessage())));
        if ("error".equals(TdlibPayloads.type(message))) {
            int code = message.path("code").asInt();
            if (code == 429 || code >= 500) throw new TdlibProcess.Unavailable();
            throw new FileRejected("TELEGRAM_FILE_MESSAGE_UNAVAILABLE");
        }
        var source = TdlibPayloads.file(message.path("content"));
        if (source == null || !job.providerFile().equals(source.metadata().providerFileId())
                || message.path("auto_delete_in").asDouble() > 0
                || message.path("self_destruct_type").isObject() || !allowed(job)) {
            throw new FileRejected("TELEGRAM_FILE_UNAVAILABLE");
        }
        var received = session.call(payloads.command("downloadFile").put("file_id", source.downloadId())
                .put("priority", 16).put("offset", 0).put("limit", FILE_LIMIT + 1).put("synchronous", true));
        var local = received.path("local");
        String rawPath = local.path("path").asText();
        if (rawPath.isBlank()) throw new TdlibProcess.Unavailable();
        Path root = session.fileDirectory().toRealPath();
        Path file = Path.of(rawPath).toRealPath();
        if (!file.startsWith(root) || !Files.isRegularFile(file)) throw new FileRejected("TELEGRAM_FILE_INVALID_PATH");
        try {
            long length = Files.size(file);
            if (length > FILE_LIMIT || received.path("size").asLong() > FILE_LIMIT) {
                throw new FileRejected("POLICY_ATTACHMENT_SIZE");
            }
            if (length <= 0 || !local.path("is_downloading_completed").asBoolean()) throw new TdlibProcess.Unavailable();
            if (!allowed(job)) throw new FileRejected("TELEGRAM_FILE_CHAT_UNAVAILABLE");
            return store(job, lease, objects, file, length);
        } finally {
            // The provider file is only needed while transferring to the quarantined object store.
            session.call(payloads.command("deleteFile").put("file_id", source.downloadId()));
        }
    }

    /** The Bot API hands out files up to 20 MB; a larger one is reported instead of retried. */
    private boolean downloadFromBot(Job job, UUID lease, AttachmentObjectStorage objects,
            TelegramBotRepository.TelegramBot bot) throws IOException {
        String token = botSecrets.token(bot.secretRef()).orElseThrow(() -> new FileRejected("TELEGRAM_BOT_TOKEN_MISSING"));
        var response = botApi.call(token, "getFile", botApi.body().put("file_id", job.providerFile()));
        if (!response.ok()) {
            if (response.says("file is too big")) throw new FileRejected("POLICY_ATTACHMENT_SIZE");
            if (response.status() == 400) throw new FileRejected("TELEGRAM_FILE_UNAVAILABLE");
            throw new IOException("Telegram file is unavailable.");
        }
        Path file = Files.createTempFile("usi-telegram-in-", ".part");
        try {
            long length = botApi.download(token, response.result().path("file_path").asText(), file, FILE_LIMIT);
            if (length > FILE_LIMIT) throw new FileRejected("POLICY_ATTACHMENT_SIZE");
            if (length <= 0) throw new IOException("Telegram file is empty.");
            if (!allowed(job)) throw new FileRejected("TELEGRAM_FILE_CHAT_UNAVAILABLE");
            return store(job, lease, objects, file, length);
        } finally {
            Files.deleteIfExists(file);
        }
    }

    private boolean store(Job job, UUID lease, AttachmentObjectStorage objects, Path file, long length) throws IOException {
        String key = AttachmentStorageKey.generate();
        boolean linked = false;
        try (var content = new DigestInputStream(Files.newInputStream(file), sha256())) {
            objects.put(key, content, length, job.contentType());
            String digest = HexFormat.of().formatHex(content.getMessageDigest().digest());
            linked = Boolean.TRUE.equals(tx.execute(status -> {
                if (policy.lockTelegramRoute(job.integration(), job.chat()).filter(route -> route.accepts(job.createdAt())).isEmpty()) return false;
                return jdbc.update("""
                        UPDATE attachments a SET storage_key = ?, sha256 = ?, size_bytes = ?, scan_status = 'PENDING'
                        FROM telegram_attachment_jobs j
                        WHERE a.id = j.attachment_id AND a.id = ? AND j.lease_token = ? AND a.storage_key IS NULL
                          AND EXISTS (SELECT 1 FROM messages m WHERE m.id = a.message_id AND m.deleted_at IS NULL)
                        """, key, digest, length, job.id(), lease) == 1;
            }));
            if (!linked) finish(job, lease, "TELEGRAM_FILE_CHAT_UNAVAILABLE", false);
            return linked;
        } finally {
            if (!linked) objects.delete(key);
        }
    }

    private void finish(Job job, UUID lease, String error, boolean retry) {
        tx.executeWithoutResult(status -> {
            boolean again = retry && Boolean.TRUE.equals(jdbc.queryForObject("""
                    SELECT attempts < 7 AND created_at + interval '24 hours' > clock_timestamp()
                    FROM telegram_attachment_jobs WHERE attachment_id = ?
                    """, Boolean.class, job.id()));
            if (jdbc.update("""
                    UPDATE telegram_attachment_jobs
                    SET attempts = attempts + 1,
                        due_at = CASE WHEN ? THEN clock_timestamp() + (4 << attempts) * interval '1 second' END,
                        lease_token = NULL, lease_until = NULL
                    WHERE attachment_id = ? AND lease_token = ?
                    """, again, job.id(), lease) != 1) return;
            if (error != null) {
                jdbc.update("""
                        UPDATE attachments SET scan_status = 'ERROR', scan_error = ?
                        WHERE id = ? AND scan_status NOT IN ('CLEAN','INFECTED')
                        """, error, job.id());
            }
            publish(job.message(), job.caseId(), job.correlation());
        });
    }

    private void publish(UUID message, UUID caseId, String correlation) {
        outbox.append("message.updated", "message", message, json.createObjectNode()
                .put("messageId", message.toString()).put("caseId", caseId.toString()).toString(), correlation);
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private record Job(UUID id, UUID message, UUID caseId, UUID integration, String chat, String externalMessage,
            String providerFile, String filename, String contentType, String storageKey, String correlation, boolean deleted, Instant createdAt) {}

    private static final class FileRejected extends RuntimeException {
        FileRejected(String code) { super(code); }
    }
}
