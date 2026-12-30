package com.unifiedsupportinbox.provider.telegram.internal;

import static com.unifiedsupportinbox.InboundEventOutcomeStore.IGNORED_BOT_MESSAGE;
import static com.unifiedsupportinbox.InboundEventOutcomeStore.INACTIVE_CHANNEL;
import static com.unifiedsupportinbox.InboundEventOutcomeStore.UNMAPPED_CHANNEL;
import static com.unifiedsupportinbox.InboundEventOutcomeStore.UNSUPPORTED_PROVIDER_EVENT;

import com.unifiedsupportinbox.InboundEventOutcomeStore;
import com.unifiedsupportinbox.InboundEventProcessor;
import com.unifiedsupportinbox.InboundEventStore;
import com.unifiedsupportinbox.channel.ChannelIngestionPolicy;
import com.unifiedsupportinbox.messaging.InboundMessageCommandHandler;
import com.unifiedsupportinbox.messaging.InboundMessageCommandHandler.Mutation;
import com.unifiedsupportinbox.integration.IntegrationProvider;
import java.time.Instant;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** Processes durable Telegram updates into the provider-neutral inbound message boundary. */
@Component
class TelegramInboundWorker {
    private final InboundEventProcessor processor;
    private final InboundEventOutcomeStore outcomes;
    private final ChannelIngestionPolicy channels;
    private final ObjectProvider<InboundMessageCommandHandler> handlers;
    private final ObjectMapper json;
    private final ObjectProvider<TdlibInboundAttachments> attachments;

    TelegramInboundWorker(InboundEventProcessor processor, InboundEventOutcomeStore outcomes,
            ChannelIngestionPolicy channels, ObjectProvider<InboundMessageCommandHandler> handlers, ObjectMapper json,
            ObjectProvider<TdlibInboundAttachments> attachments) {
        this.processor = processor; this.outcomes = outcomes;
        this.channels = channels; this.handlers = handlers; this.json = json; this.attachments = attachments;
    }

    void process(UUID eventId) {
        processor.process(eventId, "TELEGRAM_PROCESSING_FAILED", inbound -> {
            if (!"TELEGRAM".equals(inbound.provider())) return;
            TelegramMessage message = decode(inbound);
            if (message == null) { outcomes.mark(inbound.id(), UNSUPPORTED_PROVIDER_EVENT); return; }
            if (message.fromBot()) { outcomes.mark(inbound.id(), IGNORED_BOT_MESSAGE); return; }
            ChannelIngestionPolicy.Decision channel = channels.lockTelegramRoute(inbound.integrationId(), message.chatId()).orElse(null);
            if (channel == null) { outcomes.mark(inbound.id(), UNMAPPED_CHANNEL); return; }
            if (channel.ignoredForInbound()) { outcomes.markIgnoredByChannel(inbound.id()); return; }
            if (!channel.active()) { outcomes.mark(inbound.id(), INACTIVE_CHANNEL); return; }
            if (!channel.accepts(inbound.receivedAt())) { outcomes.markIgnoredByChannel(inbound.id()); return; }
            InboundMessageCommandHandler handler = handlers.getIfUnique();
            if (handler == null) throw new IllegalStateException("Inbound message handler is unavailable.");
            var command = new InboundMessageCommandHandler.Command(inbound.id(), inbound.integrationId(), channel.channelId(),
                    IntegrationProvider.TELEGRAM, inbound.externalEventId(), message.chatId(), message.messageId(),
                    message.threadKey(), message.authorId(), message.text(), message.mutation(),
                    message.occurredAt(), inbound.correlationId(), message.authorName(), message.format());
            var result = handler.handle(command);
            if (message.attachment() != null) {
                attachments.ifAvailable(transfer -> transfer.enqueue(command, result, message.attachment()));
            }
        });
    }

    private TelegramMessage decode(InboundEventStore.InboundEvent inbound) {
        try {
            JsonNode root = json.readTree(inbound.payloadJson());
            if (root != null && root.has("telegramAccountEvent")) {
                if (!inbound.externalEventId().equals(root.path("telegramAccountEvent").asText())) {
                    throw new IllegalArgumentException("Invalid Telegram account event identity.");
                }
                var body = TelegramText.body(root, root.path("text").asText());
                return new TelegramMessage(root.path("chatId").asText(), root.path("messageId").asText(),
                        root.path("topicId").asText(null), root.path("authorId").asText(),
                        body.text(), false, Mutation.valueOf(root.path("mutation").asText()),
                        Instant.ofEpochSecond(root.path("occurredAt").asLong()), root.get("attachment"), root.path("authorName").asText(null), body.format());
            }
            if (root == null || !root.isObject() || !root.path("update_id").isIntegralNumber()
                    || !inbound.externalEventId().equals(root.path("update_id").asText())) throw new IllegalArgumentException("Malformed Telegram update.");
            boolean edited = root.has("edited_message");
            JsonNode message = root.get(edited ? "edited_message" : "message");
            if (message == null || !message.isObject()) return null;
            if (!message.path("message_id").isIntegralNumber() || !message.path("date").isIntegralNumber()
                    || !message.path("chat").path("id").isIntegralNumber() || !message.path("from").path("id").isIntegralNumber()) throw new IllegalArgumentException("Malformed Telegram message.");
            JsonNode from = message.path("from");
            boolean bot = from.path("is_bot").asBoolean(false);
            String text = message.has("text") && message.path("text").isTextual() ? message.path("text").asText() : "";
            String chatId = message.path("chat").path("id").asText();
            String messageId = message.path("message_id").asText();
            String topic = message.path("message_thread_id").isIntegralNumber()
                    ? message.path("message_thread_id").asText()
                    : null;
            JsonNode occurredAt = message.path(edited ? "edit_date" : "date");
            if (edited && (!occurredAt.isIntegralNumber() || !message.path("text").isTextual())) return null;
            // The envelope of a bot connected in Settings also carries the author's name and one file.
            JsonNode attachment = message.path("attachment").isObject() ? message.get("attachment") : null;
            var body = TelegramText.body(message, text);
            return new TelegramMessage(
                    chatId,
                    messageId,
                    topic,
                    from.path("id").asText(),
                    body.text(),
                    bot,
                    edited ? Mutation.EDIT : Mutation.CREATE,
                    Instant.ofEpochSecond(occurredAt.asLong()), attachment, from.path("name").asText(null), body.format());
        } catch (RuntimeException bad) { throw new IllegalArgumentException("Malformed Telegram update."); }
    }
    private record TelegramMessage(String chatId, String messageId, String threadKey, String authorId, String text, boolean fromBot, Mutation mutation, Instant occurredAt, JsonNode attachment, String authorName, com.unifiedsupportinbox.messaging.MessageBodyFormat format) {}
}
