package com.unifiedsupportinbox.provider.telegram.internal;

import static com.unifiedsupportinbox.provider.telegram.internal.TdlibPayloads.type;

import com.unifiedsupportinbox.channel.ChannelIngestionPolicy;
import com.unifiedsupportinbox.messaging.RichText;
import com.unifiedsupportinbox.messaging.MessageDeliveryProvider.DeliveryCommand;
import com.unifiedsupportinbox.messaging.MessageDeliveryProvider.DeliveryResult;
import com.unifiedsupportinbox.messaging.MessageDeliveryProvider.MutationCapability;
import com.unifiedsupportinbox.messaging.MessageDeliveryProvider.MutationCommand;
import com.unifiedsupportinbox.messaging.MessageDeliveryProvider.MutationResult;
import com.unifiedsupportinbox.messaging.MessageDeliveryProvider.MutationTarget;
import com.unifiedsupportinbox.messaging.MessageDeliveryProvider.Outcome;
import com.unifiedsupportinbox.storage.AttachmentMetadata;
import com.unifiedsupportinbox.storage.AttachmentMetadataCatalog;
import com.unifiedsupportinbox.storage.AttachmentObjectStorage;
import com.unifiedsupportinbox.storage.AttachmentSecurityService;
import com.unifiedsupportinbox.storage.AttachmentQuarantinedException;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;

import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/** The shared-account side of {@link TelegramMessageDeliveryProvider}. */
@Component
@ConditionalOnProperty(name = "usi.providers.telegram.account.enabled", havingValue = "true")
class TdlibMessageDeliveryProvider {
    private static final String TEXT_TARGET = "telegram-account-text";
    private static final String DOCUMENT_TARGET = "telegram-account-document";

    private final TdlibAccount accounts;
    private final ChannelIngestionPolicy channels;
    private final AttachmentMetadataCatalog attachments;
    private final ObjectProvider<AttachmentObjectStorage> objects;
    private final ObjectProvider<AttachmentSecurityService> scanner;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final TdlibPayloads payloads;

    TdlibMessageDeliveryProvider(TdlibAccount accounts, ChannelIngestionPolicy channels,
            AttachmentMetadataCatalog attachments, ObjectProvider<AttachmentObjectStorage> objects,
            ObjectProvider<AttachmentSecurityService> scanner, JdbcTemplate jdbc,
            PlatformTransactionManager transactions, ObjectMapper json) {
        this.accounts = accounts;
        this.channels = channels;
        this.attachments = attachments;
        this.objects = objects;
        this.scanner = scanner;
        this.jdbc = jdbc;
        this.tx = new TransactionTemplate(transactions);
        this.payloads = new TdlibPayloads(json);
    }

    DeliveryResult deliver(DeliveryCommand command) {
        try {
            var session = accounts.requireReady(command.integrationId());
            long chat = Long.parseLong(command.externalConversationId());
            if (!eligible(session, command.integrationId(), chat)) {
                return DeliveryResult.permanentFailure("TELEGRAM_CHAT_UNMONITORED");
            }
            List<AttachmentMetadata> files = attachments.findByMessageId(command.messageId());
            var rich = RichText.of(command.body() == null ? "" : command.body(), command.bodyFormat());
            String body = rich.text();
            String accepted = command.acceptedBodyRef();
            int parts = 0;
            for (int start = 0; start < body.length() && !body.isBlank();) {
                int end = Math.min(start + 4096, body.length());
                if (end < body.length() && Character.isHighSurrogate(body.charAt(end - 1))) end--;
                var receipt = sendPart(session, command, "text-" + parts++, chat, text(TelegramText.part(rich, start, end)));
                if (receipt.outcome() != Outcome.SENT) return receipt;
                if (accepted == null) accepted = receipt.providerMessageRef();
                start = end;
            }
            if (accepted != null && command.acceptedBodyRef() == null) command.recordAcceptedBody().accept(accepted);
            for (var file : files) {
                var receipt = sendAttachment(session, command, chat, file);
                if (receipt.outcome() != Outcome.SENT) return receipt;
                if (accepted == null) accepted = receipt.providerMessageRef();
            }
            if (accepted == null) return DeliveryResult.permanentFailure("TELEGRAM_EMPTY_MESSAGE");
            if (parts == 1 && files.isEmpty()) {
                command.recordMutationTarget().accept(new MutationTarget(accepted, Long.toString(chat), null,
                        null, TEXT_TARGET, "[]", null));
            } else if (body.isBlank() && files.size() == 1) {
                if (command.acceptedBodyRef() == null) command.recordAcceptedBody().accept(accepted);
                command.recordMutationTarget().accept(new MutationTarget(accepted, Long.toString(chat), null,
                        null, DOCUMENT_TARGET, "[]", null));
            }
            return DeliveryResult.sent(accepted);
        } catch (TdlibProcess.Unavailable unavailable) {
            return DeliveryResult.transientFailure("TELEGRAM_ACCOUNT_UNAVAILABLE", null);
        } catch (IllegalArgumentException invalid) {
            return DeliveryResult.permanentFailure("TELEGRAM_INVALID_ROUTE");
        } catch (AttachmentQuarantinedException rejected) {
            return DeliveryResult.permanentFailure("ATTACHMENT_NOT_CLEAN");
        }
    }

    private boolean eligible(TdlibAccount.Session session, UUID integration, long chat) {
        return session.channel(chat) != null && Boolean.TRUE.equals(tx.execute(status ->
                channels.lockTelegramRoute(integration, Long.toString(chat))
                        .filter(ChannelIngestionPolicy.Decision::monitored).isPresent()));
    }

    private DeliveryResult sendAttachment(TdlibAccount.Session session, DeliveryCommand command, long chat,
            AttachmentMetadata attachment) {
        if (attachment.providerFileId() != null) return DeliveryResult.sent(attachment.providerFileId());
        var storage = objects.getIfUnique();
        var security = scanner.getIfUnique();
        if (storage == null || security == null) return DeliveryResult.transientFailure("ATTACHMENT_STORAGE_UNAVAILABLE", null);

        var clean = security.requireClean(attachment.id());
        Path directory = null;
        Path file = null;
        try {
            directory = Files.createTempDirectory("usi-telegram-out-");
            String name = clean.originalFilename().replaceAll("[^\\p{L}\\p{N}._ -]", "_");
            if (name.isBlank() || ".".equals(name) || "..".equals(name)) name = "attachment";
            file = directory.resolve(name);
            try (var input = storage.open(clean.storageKey())) {
                Files.copy(input, file);
            }
            var input = payloads.command("inputFileLocal").put("path", file.toString());
            var document = payloads.command("inputDocument");
            document.set("document", input);
            var content = payloads.command("inputMessageDocument");
            content.set("document", document);
            var receipt = sendPart(session, command, clean.id().toString(), chat, content);
            if (receipt.outcome() == Outcome.SENT) {
                attachments.recordProviderFileId(clean.id(), receipt.providerMessageRef());
            }
            return receipt;
        } catch (IOException failure) {
            return DeliveryResult.transientFailure("TELEGRAM_ATTACHMENT_UNAVAILABLE", null);
        } finally {
            try {
                if (file != null) Files.deleteIfExists(file);
                if (directory != null) Files.deleteIfExists(directory);
            } catch (IOException ignored) {
                // Deployment temporary storage is ephemeral and accessible only to the API workload.
            }
        }
    }

    private DeliveryResult sendPart(TdlibAccount.Session session, DeliveryCommand command, String key, long chat,
            ObjectNode content) {
        var request = payloads.command("sendMessage").put("chat_id", chat);
        if (command.externalThreadKey() != null) {
            request.set("topic_id", payloads.command("messageTopicForum")
                    .put("forum_topic_id", Integer.parseInt(command.externalThreadKey())));
        }
        var replyTo = jdbc.query("""
                SELECT external_message_id FROM telegram_account_reply_targets WHERE message_id = ?
                """, (row, index) -> row.getLong(1), command.messageId()).stream().findFirst().orElse(null);
        if (replyTo != null) {
            request.set("reply_to", payloads.command("inputMessageReplyToMessage").put("message_id", replyTo));
        }
        request.set("input_message_content", content);
        if (!eligible(session, command.integrationId(), chat)) return DeliveryResult.permanentFailure("TELEGRAM_CHAT_UNMONITORED");
        int inserted = jdbc.update("""
                INSERT INTO telegram_account_delivery_parts(message_id, part_key)
                VALUES (?, ?) ON CONFLICT DO NOTHING
                """, command.messageId(), key);
        if (inserted == 0) {
            Long sent = jdbc.queryForObject("""
                    SELECT external_message_id FROM telegram_account_delivery_parts WHERE message_id = ? AND part_key = ?
                    """, Long.class, command.messageId(), key);
            return sent == null ? DeliveryResult.permanentFailure("TELEGRAM_DELIVERY_UNCERTAIN") : DeliveryResult.sent(sent.toString());
        }
        final JsonNode confirmation;
        try {
            confirmation = session.send(request);
        } catch (TdlibProcess.Unavailable unknown) {
            return DeliveryResult.permanentFailure("TELEGRAM_DELIVERY_UNCERTAIN");
        }
        if ("error".equals(type(confirmation))) {
            int code = confirmation.path("code").asInt();
            // Definitive provider failures may be retried. A missing confirmation may have delivered.
            jdbc.update("DELETE FROM telegram_account_delivery_parts WHERE message_id = ? AND part_key = ?",
                    command.messageId(), key);
            if (code == 429) return DeliveryResult.transientFailure("TELEGRAM_RATE_LIMITED", retryAfter(confirmation));
            if (code >= 500) return DeliveryResult.transientFailure("TELEGRAM_PROVIDER_UNAVAILABLE", null);
            return DeliveryResult.permanentFailure("TELEGRAM_DELIVERY_REJECTED");
        }
        long sentId = confirmation.path("id").asLong();
        if (sentId <= 0 || !confirmation.path("is_outgoing").asBoolean()) {
            return DeliveryResult.permanentFailure("TELEGRAM_DELIVERY_UNCERTAIN");
        }
        jdbc.update("""
                UPDATE telegram_account_delivery_parts SET external_message_id = ? WHERE message_id = ? AND part_key = ?
                """, sentId, command.messageId(), key);
        return DeliveryResult.sent(Long.toString(sentId));
    }

    private ObjectNode formattedText(RichText body) {
        var formatted = payloads.command("formattedText").put("text", body.text());
        TelegramText.tdlibEntities(body, formatted.putArray("entities"));
        return formatted;
    }

    private ObjectNode text(RichText body) {
        var content = payloads.command("inputMessageText");
        content.set("text", formattedText(body));
        content.set("link_preview_options", payloads.command("linkPreviewOptions").put("is_disabled", true));
        return content;
    }

    MutationCapability mutationCapability(MutationTarget target, boolean hasAttachments, boolean hasText) {
        boolean allowed = target != null && (TEXT_TARGET.equals(target.contextType()) && !hasAttachments && hasText
                || DOCUMENT_TARGET.equals(target.contextType()) && hasAttachments);
        return new MutationCapability(allowed, allowed, allowed ? null : "TELEGRAM_TARGET_UNSUPPORTED",
                allowed ? null : "TELEGRAM_TARGET_UNSUPPORTED");
    }

    MutationResult mutate(MutationCommand command) {
        try {
            var session = accounts.requireReady(command.integrationId());
            long chat = Long.parseLong(command.externalChannelId());
            if (!eligible(session, command.integrationId(), chat)) return MutationResult.failed("TELEGRAM_CHAT_UNMONITORED");
            var target = command.target();
            if (target == null || !Long.toString(chat).equals(target.conversationId())
                    || !(TEXT_TARGET.equals(target.contextType()) || DOCUMENT_TARGET.equals(target.contextType()))) {
                return MutationResult.failed("TELEGRAM_TARGET_UNSUPPORTED");
            }
            long message = Long.parseLong(target.providerMessageRef());
            var properties = session.call(payloads.command("getMessageProperties").put("chat_id", chat).put("message_id", message));
            ObjectNode request;
            if ("EDIT".equals(command.action()) && properties.path("can_be_edited").asBoolean() && command.body() != null) {
                var rich = RichText.of(command.body(), command.bodyFormat());
                String body = rich.text();
                if (DOCUMENT_TARGET.equals(target.contextType())) {
                    int limit = session.call(payloads.command("getOption").put("name", "message_caption_length_max"))
                            .path("value").asInt(1024);
                    if (body.codePointCount(0, body.length()) > limit) {
                        return MutationResult.failed("TELEGRAM_CAPTION_TOO_LONG");
                    }
                    request = payloads.command("editMessageCaption").put("chat_id", chat).put("message_id", message);
                    request.set("caption", formattedText(rich));
                } else {
                    if (body.length() > 4096) return MutationResult.failed("TELEGRAM_MUTATION_NOT_ALLOWED");
                    request = payloads.command("editMessageText").put("chat_id", chat).put("message_id", message);
                    request.set("input_message_content", text(rich));
                }
            } else if ("DELETE".equals(command.action()) && properties.path("can_be_deleted_for_all_users").asBoolean()) {
                request = payloads.command("deleteMessages").put("chat_id", chat).put("revoke", true);
                request.putArray("message_ids").add(message);
            } else {
                return MutationResult.failed("TELEGRAM_MUTATION_NOT_ALLOWED");
            }
            var response = session.call(request);
            if (!"error".equals(type(response))) return MutationResult.confirmed();
            if (response.path("code").asInt() == 429) return MutationResult.retry("TELEGRAM_RATE_LIMITED", retryAfter(response));
            if ("MESSAGE_NOT_MODIFIED".equals(response.path("message").asText())) return MutationResult.confirmed();
            return MutationResult.failed("TELEGRAM_MUTATION_REJECTED");
        } catch (TdlibProcess.Unavailable unavailable) {
            return MutationResult.uncertain("TELEGRAM_MUTATION_UNCERTAIN");
        } catch (IllegalArgumentException invalid) {
            return MutationResult.failed("TELEGRAM_INVALID_ROUTE");
        }
    }

    private static Duration retryAfter(JsonNode error) {
        var match = java.util.regex.Pattern.compile("(?:retry after |FLOOD_WAIT_)([0-9]{1,6})",
                java.util.regex.Pattern.CASE_INSENSITIVE).matcher(error.path("message").asText());
        return Duration.ofSeconds(match.find() ? Long.parseLong(match.group(1)) : 60);
    }
}
