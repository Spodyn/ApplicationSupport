package com.unifiedsupportinbox.provider.telegram.internal;

import com.unifiedsupportinbox.channel.ChannelGroupingStrategy;
import com.unifiedsupportinbox.channel.DiscoveredChannel;
import com.unifiedsupportinbox.provider.ProviderAttachmentMetadata;
import java.time.Instant;
import java.util.UUID;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

final class TdlibPayloads {
    private final ObjectMapper json;

    TdlibPayloads(ObjectMapper json) {
        this.json = json;
    }

    ObjectNode command(String type) {
        return json.createObjectNode().put("@type", type);
    }

    DiscoveredChannel discovered(UUID integration, JsonNode chat, JsonNode group, long self) {
        String kind = switch (type(chat.path("type"))) {
            case "chatTypePrivate" -> chat.path("type").path("user_id").asLong() == self ? null : "private";
            case "chatTypeBasicGroup" -> member(group, true) ? "group" : null;
            case "chatTypeSupergroup" -> validSupergroup(group) ? group.path("is_forum").asBoolean() ? "forum" : "supergroup" : null;
            default -> null;
        };
        long id = chat.path("id").asLong();
        String title = chat.path("title").asText().strip();
        if (kind == null || id == 0 || title.isEmpty() || chat.path("message_auto_delete_time").asInt() > 0
                || chat.path("has_protected_content").asBoolean()) return null;

        var strategy = "forum".equals(kind) ? ChannelGroupingStrategy.TELEGRAM_TOPIC
                : ChannelGroupingStrategy.TELEGRAM_CHAT_ACTIVE_CASE;
        return new DiscoveredChannel(integration, Long.toString(id),
                title.substring(0, title.offsetByCodePoints(0, Math.min(255, title.codePointCount(0, title.length())))),
                strategy, true, null, json.createObjectNode().put("telegramChatType", kind).toString());
    }

    private static boolean validSupergroup(JsonNode group) {
        return group != null && member(group, false) && !group.path("is_channel").asBoolean()
                && !group.path("is_broadcast_group").asBoolean() && !group.path("is_direct_messages_group").asBoolean();
    }

    private static boolean member(JsonNode group, boolean basic) {
        if (group == null || basic && !group.path("is_active").asBoolean()) return false;
        var status = group.path("status");
        return switch (type(status)) {
            case "chatMemberStatusMember", "chatMemberStatusAdministrator" -> true;
            case "chatMemberStatusCreator", "chatMemberStatusRestricted" -> status.path("is_member").asBoolean();
            default -> false;
        };
    }

    Incoming incoming(JsonNode message, DiscoveredChannel route, long self, boolean edit) {
        if (route == null || message.path("is_outgoing").asBoolean() || message.path("is_channel_post").asBoolean()
                || present(message.path("self_destruct_type")) || message.path("self_destruct_in").asDouble() > 0
                || message.path("auto_delete_in").asDouble() > 0 || present(message.path("ephemeral_content"))
                || message.path("ephemeral_message_id").asInt() != 0 || message.path("via_bot_user_id").asLong() != 0) {
            return null;
        }
        var sender = message.path("sender_id");
        long userId = sender.path("user_id").asLong();
        long senderChat = sender.path("chat_id").asLong();
        long id = message.path("id").asLong();
        long sent = message.path("date").asLong();
        long changed = edit ? message.path("edit_date").asLong() : sent;
        if (id <= 0 || sent <= 0 || changed < sent || userId == self || userId == 777000 || userId <= 0 && senderChat == 0) {
            return null;
        }
        var content = message.path("content");
        boolean isText = "messageText".equals(type(content));
        FileSource file = file(content);
        if (!isText && file == null) return null;
        String text = content.path(isText ? "text" : "caption").path("text").asText();

        var topic = message.path("topic_id");
        String chatId = route.externalChannelId();
        String eventId = "account:" + chatId + ":" + id + (edit ? ":edit:" + changed : ":create");
        var payload = json.createObjectNode().put("telegramAccountEvent", eventId)
                .put("chatId", chatId).put("messageId", Long.toString(id))
                .put("authorId", userId > 0 ? Long.toString(userId) : "chat:" + senderChat)
                .put("text", text).put("occurredAt", changed)
                .put("mutation", edit ? "EDIT" : "CREATE");
        var entities = content.path(isText ? "text" : "caption").path("entities");
        if (entities.isArray() && !entities.isEmpty()) TelegramText.copyTdlib(entities, payload.putArray("entities"));
        if (route.groupingStrategy() == ChannelGroupingStrategy.TELEGRAM_TOPIC) {
            int topicId = topic.path("forum_topic_id").asInt();
            if (!"messageTopicForum".equals(type(topic)) || topicId <= 0) return null;
            payload.put("topicId", Integer.toString(topicId));
        }
        if (file != null && !edit) {
            var attachment = payload.putObject("attachment");
            attachment.put("id", file.metadata().providerFileId());
            attachment.put("name", file.metadata().filename());
            attachment.put("type", file.metadata().contentType());
        }
        return new Incoming(chatId, eventId, Instant.ofEpochSecond(sent), payload);
    }

    static FileSource file(JsonNode content) {
        if (content.path("is_secret").asBoolean()) return null;

        var kind = type(content);
        String field = switch (kind) {
            case "messageDocument" -> "document";
            case "messageAudio" -> "audio";
            case "messageVideo" -> "video";
            case "messageVoiceNote" -> "voice_note";
            case "messageAnimation" -> "animation";
            case "messagePhoto" -> "photo";
            default -> null;
        };
        if (field == null) return null;
        var media = content.path(field);
        JsonNode file;
        String name = media.path("file_name").asText(null);
        String mime = media.path("mime_type").asText(null);
        if ("photo".equals(field)) {
            var sizes = media.path("sizes");
            if (sizes.isEmpty()) return null;
            file = sizes.path(sizes.size() - 1).path("photo");
            name = "photo.jpg";
            mime = "image/jpeg";
        } else {
            file = media.path("voice_note".equals(field) ? "voice" : field);
            if ("voice_note".equals(field)) name = "voice.ogg";
        }
        String id = file.path("remote").path("unique_id").asText();
        int fileId = file.path("id").asInt();
        if (id.isBlank() || fileId <= 0) return null;
        return new FileSource(fileId, new ProviderAttachmentMetadata(id, name, mime, 0));
    }

    record FileSource(int downloadId, ProviderAttachmentMetadata metadata) {}

    static String type(JsonNode node) {
        return node.path("@type").asText();
    }

    private static boolean present(JsonNode node) {
        return !node.isMissingNode() && !node.isNull();
    }

    record Incoming(String chatId, String eventId, Instant sentAt, ObjectNode payload) {}
}
