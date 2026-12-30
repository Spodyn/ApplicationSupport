package com.unifiedsupportinbox.provider.telegram.internal;

import com.unifiedsupportinbox.channel.ChannelDiscovery;
import com.unifiedsupportinbox.channel.ChannelGroupingStrategy;
import com.unifiedsupportinbox.channel.DiscoveredChannel;
import com.unifiedsupportinbox.provider.telegram.internal.TelegramBotRepository.TelegramBot;
import java.time.Instant;
import java.util.UUID;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Updates of a bot connected in Settings. A chat becomes a channel of the bot's default customer with its first
 * message (or when the bot is added to a group), its name follows Telegram, and only the fields USI uses are stored.
 */
@Component
class TelegramBotUpdates {

    private final TelegramBotRepository bots;
    private final ChannelDiscovery channels;
    private final TelegramInboundDeliveryService inbound;
    private final ObjectMapper json;
    private final TransactionTemplate tx;

    TelegramBotUpdates(TelegramBotRepository bots, ChannelDiscovery channels, TelegramInboundDeliveryService inbound,
            ObjectMapper json, PlatformTransactionManager transactions) {
        this.bots = bots;
        this.channels = channels;
        this.inbound = inbound;
        this.json = json;
        this.tx = new TransactionTemplate(transactions);
    }

    /** False when the integration is not a bot connected in Settings. */
    boolean handle(UUID integrationId, JsonNode update) {
        TelegramBot bot = bots.find(integrationId).orElse(null);
        if (bot == null) return false;
        if (!bot.enabled()) return true;
        if (update.has("my_chat_member")) {
            membership(bot, update.path("my_chat_member"));
            return true;
        }
        if (moved(bot, update.path("message"))) return true;
        boolean edited = update.has("edited_message");
        JsonNode message = update.path(edited ? "edited_message" : "message");
        JsonNode author = message.path("from");
        String kind = kind(message.path("chat"));
        long sentAt = message.path("date").asLong();
        if (kind == null || sentAt <= 0 || !message.path("message_id").isIntegralNumber()
                || !author.path("id").isIntegralNumber() || author.path("is_bot").asBoolean(false)
                || bots.ownSupportAccount(author.path("id").asLong())) {
            return true;
        }
        ObjectNode accepted = accepted(message, kind, edited);
        String chatId = message.path("chat").path("id").asText();
        Instant at = Instant.ofEpochSecond(sentAt);
        tx.executeWithoutResult(status -> {
            if (!edited) discover(bot, message.path("chat"), kind, at);
            if (accepted == null) return;
            var envelope = json.createObjectNode().put("update_id", update.path("update_id").asLong());
            envelope.set(edited ? "edited_message" : "message", accepted);
            inbound.acceptMessage(bot.integrationId(), chatId, at, update.path("update_id").asText(), envelope.toString(),
                    UUID.randomUUID().toString());
        });
        return true;
    }

    private void membership(TelegramBot bot, JsonNode change) {
        JsonNode chat = change.path("chat");
        String kind = kind(chat);
        // A private chat appears with its first message; blocking the bot does not hide the conversation.
        if (kind == null || "private".equals(kind)) return;
        String state = change.path("new_chat_member").path("status").asText();
        if ("left".equals(state) || "kicked".equals(state)) {
            channels.markInactive(bot.integrationId(), chat.path("id").asText());
        } else if ("member".equals(state) || "administrator".equals(state)) {
            tx.executeWithoutResult(status -> discover(bot, chat, kind, Instant.ofEpochSecond(Math.max(1, change.path("date").asLong()))));
        }
    }

    /** Telegram gives a group a new id when it becomes a supergroup, and says so once in the old and once in the new chat. */
    private boolean moved(TelegramBot bot, JsonNode message) {
        JsonNode to = message.path("migrate_to_chat_id");
        JsonNode from = message.path("migrate_from_chat_id");
        String chatId = message.path("chat").path("id").asText();
        if (to.isIntegralNumber()) {
            tx.executeWithoutResult(status -> bots.moveChat(bot.integrationId(), chatId, to.asText()));
        } else if (from.isIntegralNumber()) {
            tx.executeWithoutResult(status -> bots.moveChat(bot.integrationId(), from.asText(), chatId));
        } else {
            return false;
        }
        return true;
    }

    private void discover(TelegramBot bot, JsonNode chat, String kind, Instant at) {
        String chatId = chat.path("id").asText();
        var channel = new DiscoveredChannel(bot.integrationId(), chatId, name(chat, "Telegram " + chatId),
                "forum".equals(kind) ? ChannelGroupingStrategy.TELEGRAM_TOPIC : ChannelGroupingStrategy.TELEGRAM_CHAT_ACTIVE_CASE,
                true, at, json.createObjectNode().put("telegramChatType", kind).toString(), bot.defaultCustomerId());
        if (bots.monitoredElsewhere(bot.integrationId(), chatId)) channels.upsert(channel);
        else channels.upsertMonitored(channel, at.minusSeconds(1));
    }

    /** Null for service messages, the bot's /start command and edits without text. */
    private ObjectNode accepted(JsonNode message, String kind, boolean edited) {
        String text = message.path("text").asText(message.path("caption").asText(""));
        if (text.matches("/start(@\\w+)?( \\S*)?")) return null;
        ObjectNode file = edited ? null : file(message);
        if (text.isBlank() && !edited) text = placeholder(message);
        if (text == null || text.isBlank()) {
            if (file == null) return null;
            text = "";
        }
        var accepted = json.createObjectNode().put("message_id", message.path("message_id").asLong())
                .put("date", message.path("date").asLong()).put("text", text);
        if (edited) {
            if (message.path("edit_date").asLong() < message.path("date").asLong()) return null;
            accepted.put("edit_date", message.path("edit_date").asLong());
        }
        accepted.putObject("chat").put("id", message.path("chat").path("id").asLong());
        accepted.putObject("from").put("id", message.path("from").path("id").asLong()).put("name", name(message.path("from"), null));
        if ("forum".equals(kind)) {
            // Messages outside a topic belong to "General", which Telegram numbers 1.
            accepted.put("message_thread_id", message.path("is_topic_message").asBoolean(false)
                    ? message.path("message_thread_id").asLong(1) : 1);
        }
        TelegramText.copyFormatting(message, accepted);
        if (file != null) accepted.set("attachment", file);
        return accepted;
    }

    private ObjectNode file(JsonNode message) {
        for (String field : new String[] {"document", "video", "audio", "voice", "video_note"}) {
            JsonNode media = message.path(field);
            if (media.isObject()) {
                String fallback = switch (field) {
                    case "voice" -> "voice.ogg";
                    case "video", "video_note" -> "video.mp4";
                    case "audio" -> "audio.mp3";
                    default -> "attachment";
                };
                String type = "video_note".equals(field) ? "video/mp4" : media.path("mime_type").asText("application/octet-stream");
                return file(media.path("file_id").asText(), clean(media.path("file_name").asText(fallback), 255, fallback), clean(type, 120, "application/octet-stream"));
            }
        }
        JsonNode sizes = message.path("photo");
        return sizes.isArray() && !sizes.isEmpty()
                ? file(sizes.path(sizes.size() - 1).path("file_id").asText(), "photo.jpg", "image/jpeg") : null;
    }

    private ObjectNode file(String id, String name, String type) {
        if (id.isBlank() || id.length() > 255) return null;
        return json.createObjectNode().put("id", id).put("name", name).put("type", type);
    }

    private static String placeholder(JsonNode message) {
        if (message.path("sticker").isObject()) return ("[Sticker " + message.path("sticker").path("emoji").asText("")).strip() + "]";
        if (message.path("location").isObject()) {
            return "[Location " + message.path("location").path("latitude").asDouble() + ", " + message.path("location").path("longitude").asDouble() + "]";
        }
        if (message.path("contact").isObject()) {
            return "[Contact " + clean(message.path("contact").path("first_name").asText(""), 120, "") + " "
                    + clean(message.path("contact").path("phone_number").asText(""), 40, "") + "]";
        }
        if (message.path("poll").isObject()) return "[Poll " + clean(message.path("poll").path("question").asText(""), 300, "") + "]";
        return null;
    }

    private static String kind(JsonNode chat) {
        if (!chat.path("id").isIntegralNumber()) return null;
        return switch (chat.path("type").asText()) {
            case "private" -> "private";
            case "group" -> "group";
            case "supergroup" -> chat.path("is_forum").asBoolean(false) ? "forum" : "supergroup";
            default -> null;
        };
    }

    private static String name(JsonNode person, String fallback) {
        String title = person.path("title").asText("");
        String full = title.isBlank() ? person.path("first_name").asText("") + " " + person.path("last_name").asText("") : title;
        if (full.isBlank()) full = person.path("username").asText("");
        return clean(full, 200, fallback);
    }

    private static String clean(String value, int limit, String fallback) {
        String cleaned = value.replaceAll("\\p{Cntrl}", " ").strip();
        if (cleaned.isEmpty()) return fallback;
        return cleaned.codePointCount(0, cleaned.length()) <= limit ? cleaned
                : cleaned.substring(0, cleaned.offsetByCodePoints(0, limit));
    }
}
