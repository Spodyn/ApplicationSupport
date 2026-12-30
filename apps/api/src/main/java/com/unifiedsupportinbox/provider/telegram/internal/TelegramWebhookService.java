package com.unifiedsupportinbox.provider.telegram.internal;

import com.unifiedsupportinbox.ApiProblemException;
import com.unifiedsupportinbox.integration.ProviderIntegrationCredentialLookup.CredentialReference;
import java.time.Instant;
import java.util.UUID;
import org.springframework.stereotype.Service;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Service
class TelegramWebhookService {
    private final TelegramWebhookAuthenticator authenticator;
    private final TelegramInboundDeliveryService inboundEvents;
    private final ObjectMapper objectMapper;
    private final TelegramBotUpdates botUpdates;
    TelegramWebhookService(
            TelegramWebhookAuthenticator authenticator,
            TelegramInboundDeliveryService inboundEvents,
            ObjectMapper objectMapper, TelegramBotUpdates botUpdates) {
        this.authenticator = authenticator;
        this.inboundEvents = inboundEvents;
        this.objectMapper = objectMapper;
        this.botUpdates = botUpdates;
    }
    void handle(String secretToken, byte[] rawBody) {
        CredentialReference integration = authenticator.authenticate(secretToken);
        JsonNode payload = parse(rawBody);
        JsonNode updateId = payload.get("update_id");
        if (updateId == null || !updateId.isIntegralNumber() || !updateId.canConvertToLong()
                || updateId.asLong() < 0) {
            throw ApiProblemException.validationFailed("Telegram update_id is required.");
        }
        if (botUpdates.handle(integration.integrationId(), payload)) return;
        String updateType = payload.has("edited_message") ? "edited_message" : "message";
        JsonNode message = payload.path(updateType);
        JsonNode chat = message.path("chat");
        JsonNode author = message.path("from");
        JsonNode sentAt = message.path("date");
        String chatType = chat.path("type").asText();
        if (!("private".equals(chatType) || "group".equals(chatType) || "supergroup".equals(chatType))
                || !chat.path("id").isIntegralNumber() || !chat.path("id").canConvertToLong()
                || !message.path("message_id").isIntegralNumber()
                || !author.path("id").isIntegralNumber() || author.path("is_bot").asBoolean(false)
                || !sentAt.isIntegralNumber() || !sentAt.canConvertToInt() || sentAt.asInt() <= 0) {
            return;
        }

        // Forwarded objects can contain content from another conversation.
        var envelope = objectMapper.createObjectNode().put("update_id", updateId.asLong());
        var accepted = envelope.putObject(updateType);
        if ("edited_message".equals(updateType)) {
            JsonNode editDate = message.path("edit_date");
            if (!editDate.isIntegralNumber() || !editDate.canConvertToInt() || editDate.asInt() < sentAt.asInt()
                    || !message.path("text").isTextual()) {
                return;
            }
            accepted.put("edit_date", editDate.asInt());
        }
        accepted.put("message_id", message.path("message_id").asLong());
        accepted.put("date", sentAt.asInt());
        accepted.putObject("chat").put("id", chat.path("id").asLong());
        accepted.putObject("from").put("id", author.path("id").asLong());
        if (message.path("message_thread_id").isIntegralNumber()) {
            accepted.put("message_thread_id", message.path("message_thread_id").asLong());
        }
        if (message.path("text").isTextual()) {
            accepted.put("text", message.path("text").asText());
            TelegramText.copyFormatting(message, accepted);
        }
        inboundEvents.acceptMessage(integration.integrationId(), chat.path("id").asText(),
                Instant.ofEpochSecond(sentAt.asInt()), updateId.asText(), envelope.toString(),
                UUID.randomUUID().toString());
    }
    private JsonNode parse(byte[] rawBody) {
        try {
            JsonNode payload = objectMapper.readTree(rawBody);
            if (payload == null || !payload.isObject()) {
                throw ApiProblemException.validationFailed("Telegram request body must be a JSON object.");
            }
            return payload;
        } catch (JacksonException exception) {
            throw ApiProblemException.validationFailed("Telegram request body must be valid JSON.");
        }
    }
}
