package com.unifiedsupportinbox.provider.telegram.internal;

import com.unifiedsupportinbox.channel.ChannelIngestionPolicy;
import com.unifiedsupportinbox.messaging.RichText;
import com.unifiedsupportinbox.messaging.MessageDeliveryProvider.DeliveryCommand;
import com.unifiedsupportinbox.messaging.MessageDeliveryProvider.DeliveryResult;
import com.unifiedsupportinbox.messaging.MessageDeliveryProvider.MutationCapability;
import com.unifiedsupportinbox.messaging.MessageDeliveryProvider.MutationCommand;
import com.unifiedsupportinbox.messaging.MessageDeliveryProvider.MutationResult;
import com.unifiedsupportinbox.messaging.MessageDeliveryProvider.MutationTarget;
import com.unifiedsupportinbox.messaging.MessageDeliveryProvider.Outcome;
import com.unifiedsupportinbox.provider.telegram.internal.TelegramBotApi.Response;
import com.unifiedsupportinbox.provider.telegram.internal.TelegramBotRepository.TelegramBot;
import com.unifiedsupportinbox.storage.AttachmentMetadata;
import com.unifiedsupportinbox.storage.AttachmentMetadataCatalog;
import com.unifiedsupportinbox.storage.AttachmentObjectStorage;
import com.unifiedsupportinbox.storage.AttachmentQuarantinedException;
import com.unifiedsupportinbox.storage.AttachmentSecurityService;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.node.ObjectNode;

/**
 * The bot side of {@link TelegramMessageDeliveryProvider}. Telegram has no idempotency key: every part is noted before
 * it is sent, and a part without a confirmation is never sent again automatically.
 */
@Component
class TelegramBotMessageDelivery {

    static final String TEXT_TARGET = "telegram-bot-text";
    static final String DOCUMENT_TARGET = "telegram-bot-document";
    private static final int TEXT_LIMIT = 4096;
    private static final int CAPTION_LIMIT = 1024;

    private final TelegramBotRepository bots;
    private final TelegramBotSecrets secrets;
    private final TelegramBotApi api;
    private final ChannelIngestionPolicy channels;
    private final AttachmentMetadataCatalog attachments;
    private final ObjectProvider<AttachmentObjectStorage> objects;
    private final ObjectProvider<AttachmentSecurityService> scanner;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;

    TelegramBotMessageDelivery(TelegramBotRepository bots, TelegramBotSecrets secrets, TelegramBotApi api,
            ChannelIngestionPolicy channels, AttachmentMetadataCatalog attachments, ObjectProvider<AttachmentObjectStorage> objects,
            ObjectProvider<AttachmentSecurityService> scanner, JdbcTemplate jdbc, PlatformTransactionManager transactions) {
        this.bots = bots;
        this.secrets = secrets;
        this.api = api;
        this.channels = channels;
        this.attachments = attachments;
        this.objects = objects;
        this.scanner = scanner;
        this.jdbc = jdbc;
        this.tx = new TransactionTemplate(transactions);
    }

    /** One reply on its way; the chat id changes when Telegram turned the group into a supergroup. */
    private static final class Route {
        final String token;
        long chat;

        Route(String token, long chat) {
            this.token = token;
            this.chat = chat;
        }
    }

    @FunctionalInterface
    private interface Call {
        Response send(ObjectNode fields) throws IOException;
    }

    DeliveryResult deliver(TelegramBot bot, DeliveryCommand command) {
        try {
            if (!bot.enabled()) return DeliveryResult.permanentFailure("TELEGRAM_BOT_DISABLED");
            if (!monitored(bot, command.externalConversationId())) return DeliveryResult.permanentFailure("TELEGRAM_CHAT_UNMONITORED");
            String token = secrets.token(bot.secretRef()).orElse(null);
            if (token == null) return DeliveryResult.permanentFailure("TELEGRAM_BOT_TOKEN_MISSING");
            var route = new Route(token, Long.parseLong(command.externalConversationId()));
            List<AttachmentMetadata> files = attachments.findByMessageId(command.messageId());
            var rich = RichText.of(command.body() == null ? "" : command.body(), command.bodyFormat());
            String body = rich.text();
            String accepted = command.acceptedBodyRef();
            int parts = 0;
            for (int start = 0; start < body.length() && !body.isBlank();) {
                int end = Math.min(start + TEXT_LIMIT, body.length());
                if (end < body.length() && Character.isHighSurrogate(body.charAt(end - 1))) end--;
                var part = TelegramText.part(rich, start, end);
                var receipt = sendPart(route, command, "text-" + parts++,
                        fields -> api.call(token, "sendMessage", withoutPreview(formatted(fields, "text", part))));
                if (receipt.outcome() != Outcome.SENT) return receipt;
                if (accepted == null) accepted = receipt.providerMessageRef();
                start = end;
            }
            if (accepted != null && command.acceptedBodyRef() == null) command.recordAcceptedBody().accept(accepted);
            for (var file : files) {
                var receipt = sendAttachment(route, command, file);
                if (receipt.outcome() != Outcome.SENT) return receipt;
                if (accepted == null) accepted = receipt.providerMessageRef();
            }
            if (accepted == null) return DeliveryResult.permanentFailure("TELEGRAM_EMPTY_MESSAGE");
            if (parts == 1 && files.isEmpty()) {
                command.recordMutationTarget().accept(target(accepted, route.chat, TEXT_TARGET));
            } else if (parts == 0 && files.size() == 1) {
                if (command.acceptedBodyRef() == null) command.recordAcceptedBody().accept(accepted);
                command.recordMutationTarget().accept(target(accepted, route.chat, DOCUMENT_TARGET));
            }
            return DeliveryResult.sent(accepted);
        } catch (NumberFormatException invalid) {
            return DeliveryResult.permanentFailure("TELEGRAM_INVALID_ROUTE");
        } catch (AttachmentQuarantinedException rejected) {
            return DeliveryResult.permanentFailure("ATTACHMENT_NOT_CLEAN");
        }
    }

    private static MutationTarget target(String message, long chat, String type) {
        return new MutationTarget(message, Long.toString(chat), null, null, type, "[]", null);
    }

    private static ObjectNode formatted(ObjectNode fields, String name, RichText text) {
        fields.put(name, text.text());
        var entities = fields.arrayNode();
        TelegramText.botEntities(text, entities);
        if (!entities.isEmpty()) fields.set("text".equals(name) ? "entities" : "caption_entities", entities);
        return fields;
    }

    private static ObjectNode withoutPreview(ObjectNode fields) {
        fields.putObject("link_preview_options").put("is_disabled", true);
        return fields;
    }

    private boolean monitored(TelegramBot bot, String chat) {
        return Boolean.TRUE.equals(tx.execute(status -> channels.lockTelegramRoute(bot.integrationId(), chat)
                .filter(ChannelIngestionPolicy.Decision::monitored).isPresent()));
    }

    private DeliveryResult sendAttachment(Route route, DeliveryCommand command, AttachmentMetadata attachment) {
        if (attachment.providerFileId() != null) return DeliveryResult.sent(attachment.providerFileId());
        var storage = objects.getIfUnique();
        var security = scanner.getIfUnique();
        if (storage == null || security == null) return DeliveryResult.transientFailure("ATTACHMENT_STORAGE_UNAVAILABLE", null);
        var clean = security.requireClean(attachment.id());
        Path file = null;
        try {
            file = Files.createTempFile("usi-telegram-out-", ".part");
            try (var input = storage.open(clean.storageKey())) {
                Files.copy(input, file, StandardCopyOption.REPLACE_EXISTING);
            }
            Path source = file;
            var receipt = sendPart(route, command, clean.id().toString(), fields -> api.sendDocument(route.token, fields, source,
                    clean.originalFilename(), clean.contentType()));
            if (receipt.outcome() == Outcome.SENT) attachments.recordProviderFileId(clean.id(), receipt.providerMessageRef());
            return receipt;
        } catch (IOException failure) {
            return DeliveryResult.transientFailure("TELEGRAM_ATTACHMENT_UNAVAILABLE", null);
        } finally {
            try {
                if (file != null) Files.deleteIfExists(file);
            } catch (IOException ignored) {
                // Deployment temporary storage is ephemeral and accessible only to the API workload.
            }
        }
    }

    private DeliveryResult sendPart(Route route, DeliveryCommand command, String key, Call call) {
        UUID message = command.messageId();
        if (jdbc.update("INSERT INTO telegram_account_delivery_parts(message_id, part_key) VALUES (?, ?) ON CONFLICT DO NOTHING",
                message, key) == 0) {
            Long sent = jdbc.queryForObject("SELECT external_message_id FROM telegram_account_delivery_parts WHERE message_id = ? AND part_key = ?",
                    Long.class, message, key);
            return sent == null ? DeliveryResult.permanentFailure("TELEGRAM_DELIVERY_UNCERTAIN") : DeliveryResult.sent(sent.toString());
        }
        Response response = attempt(route, command, call);
        if (response != null && response.migratedTo() != null) {
            route.chat = response.migratedTo();
            response = attempt(route, command, call);
        }
        if (response != null && response.ok() && response.result().path("message_id").asLong() > 0) {
            long sent = response.result().path("message_id").asLong();
            jdbc.update("UPDATE telegram_account_delivery_parts SET external_message_id = ? WHERE message_id = ? AND part_key = ?",
                    sent, message, key);
            return DeliveryResult.sent(Long.toString(sent));
        }
        if (response != null && (response.unanswered() || response.ok())) return DeliveryResult.permanentFailure("TELEGRAM_DELIVERY_UNCERTAIN");
        // Telegram answered that nothing was sent, so the part may be tried again.
        jdbc.update("DELETE FROM telegram_account_delivery_parts WHERE message_id = ? AND part_key = ?", message, key);
        if (response == null) return DeliveryResult.transientFailure("TELEGRAM_ATTACHMENT_UNAVAILABLE", null);
        if (response.status() == 429) return DeliveryResult.transientFailure("TELEGRAM_RATE_LIMITED", retryAfter(response));
        if (response.status() >= 500) return DeliveryResult.transientFailure("TELEGRAM_PROVIDER_UNAVAILABLE", null);
        if (response.tokenRejected()) return DeliveryResult.permanentFailure("TELEGRAM_BOT_TOKEN_INVALID");
        if (response.status() == 403) return DeliveryResult.permanentFailure("TELEGRAM_BOT_BLOCKED");
        return DeliveryResult.permanentFailure("TELEGRAM_DELIVERY_REJECTED");
    }

    /** Null when the file could not be read locally, before anything was sent. */
    private Response attempt(Route route, DeliveryCommand command, Call call) {
        var fields = api.body().put("chat_id", route.chat);
        // Topic 1 is "General"; Telegram refuses it as an explicit thread.
        if (command.externalThreadKey() != null && !"1".equals(command.externalThreadKey())) {
            fields.put("message_thread_id", Long.parseLong(command.externalThreadKey()));
        }
        jdbc.query("SELECT external_message_id FROM telegram_account_reply_targets WHERE message_id = ?",
                (row, index) -> row.getLong(1), command.messageId()).stream().findFirst().ifPresent(replyTo ->
                fields.putObject("reply_parameters").put("message_id", replyTo).put("allow_sending_without_reply", true));
        try {
            return call.send(fields);
        } catch (IOException unreadable) {
            return null;
        }
    }

    MutationCapability mutationCapability(MutationTarget target, boolean hasAttachments, boolean hasText) {
        boolean allowed = TEXT_TARGET.equals(target.contextType()) && !hasAttachments && hasText
                || DOCUMENT_TARGET.equals(target.contextType()) && hasAttachments;
        String reason = allowed ? null : "TELEGRAM_TARGET_UNSUPPORTED";
        return new MutationCapability(allowed, allowed, reason, reason);
    }

    MutationResult mutate(TelegramBot bot, MutationCommand command) {
        var target = command.target();
        if (target == null || !(TEXT_TARGET.equals(target.contextType()) || DOCUMENT_TARGET.equals(target.contextType()))) {
            return MutationResult.failed("TELEGRAM_TARGET_UNSUPPORTED");
        }
        if (!bot.enabled() || !monitored(bot, command.externalChannelId())) return MutationResult.failed("TELEGRAM_CHAT_UNMONITORED");
        String token = secrets.token(bot.secretRef()).orElse(null);
        if (token == null) return MutationResult.failed("TELEGRAM_BOT_TOKEN_MISSING");
        ObjectNode fields;
        try {
            fields = api.body().put("chat_id", Long.parseLong(target.conversationId()))
                    .put("message_id", Long.parseLong(target.providerMessageRef()));
        } catch (NumberFormatException invalid) {
            return MutationResult.failed("TELEGRAM_INVALID_ROUTE");
        }
        String method;
        if ("DELETE".equals(command.action())) {
            method = "deleteMessage";
        } else if ("EDIT".equals(command.action()) && command.body() != null) {
            boolean caption = DOCUMENT_TARGET.equals(target.contextType());
            var rich = RichText.of(command.body(), command.bodyFormat());
            if (caption && rich.text().length() > CAPTION_LIMIT) return MutationResult.failed("TELEGRAM_CAPTION_TOO_LONG");
            if (rich.text().length() > TEXT_LIMIT) return MutationResult.failed("TELEGRAM_MUTATION_NOT_ALLOWED");
            method = caption ? "editMessageCaption" : "editMessageText";
            formatted(fields, caption ? "caption" : "text", rich);
            if (!caption) withoutPreview(fields);
        } else {
            return MutationResult.failed("TELEGRAM_MUTATION_NOT_ALLOWED");
        }
        Response response = api.call(token, method, fields);
        // Repeating either operation is safe, and Telegram says so when the first attempt had already worked.
        if (response.ok() || response.says("message is not modified") || response.says("message to delete not found")) {
            return MutationResult.confirmed();
        }
        if (response.unanswered()) return MutationResult.uncertain("TELEGRAM_MUTATION_UNCERTAIN");
        if (response.status() == 429) return MutationResult.retry("TELEGRAM_RATE_LIMITED", retryAfter(response));
        if (response.status() >= 500) return MutationResult.retry("TELEGRAM_PROVIDER_UNAVAILABLE", Duration.ofSeconds(30));
        return MutationResult.failed("TELEGRAM_MUTATION_REJECTED");
    }

    private static Duration retryAfter(Response response) {
        return response.retryAfter() == null ? Duration.ofSeconds(30) : response.retryAfter();
    }
}
