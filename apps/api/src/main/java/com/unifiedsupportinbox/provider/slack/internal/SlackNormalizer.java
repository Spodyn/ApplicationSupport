package com.unifiedsupportinbox.provider.slack.internal;

import com.unifiedsupportinbox.integration.IntegrationProvider;
import com.unifiedsupportinbox.messaging.InboundMessageCommandHandler.Command;
import com.unifiedsupportinbox.messaging.InboundMessageCommandHandler.Mutation;
import com.unifiedsupportinbox.messaging.RichText;
import com.unifiedsupportinbox.provider.slack.internal.SlackInboundEventHandler.SlackInboundEvent;
import java.time.DateTimeException;
import java.time.Instant;
import java.util.UUID;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

/** Maps supported Slack Events API message semantics into the provider-neutral inbound contract. */
@Component
class SlackNormalizer {

    private final SlackUserDirectory users;

    SlackNormalizer() {
        this(null);
    }

    @org.springframework.beans.factory.annotation.Autowired
    SlackNormalizer(SlackUserDirectory users) {
        this.users = users;
    }

    RichText.Body readable(SlackInboundEvent inbound, JsonNode message, String body) {
        return SlackText.readable(message, body, id -> users == null ? java.util.Optional.empty()
                : users.cachedName(inbound.integrationId(), id)).body();
    }

    private String authorName(SlackInboundEvent inbound, JsonNode message, String author) {
        String profile = profileName(message);
        if (profile != null || users == null) return profile;
        return users.cachedName(inbound.integrationId(), author).orElse(null);
    }

    Result normalize(SlackInboundEvent inbound, UUID channelId) {
        JsonNode event = inbound.event();
        String type = requiredText(event, "type", "Slack event type is required.");
        if (!"message".equals(type)) {
            return new Filtered(FilterReason.UNSUPPORTED_EVENT);
        }

        String channelType = optionalText(event, "channel_type");
        if (!"channel".equals(channelType) && !"group".equals(channelType)) {
            return new Filtered(FilterReason.UNSUPPORTED_CONVERSATION);
        }
        String channel = requiredText(event, "channel", "Slack message channel is required.");
        String subtype = optionalText(event, "subtype");
        if (subtype == null) {
            return normalizeCreate(inbound, channelId, channel, event);
        }
        return switch (subtype) {
            case "file_share", "thread_broadcast", "reply_broadcast" -> normalizeCreate(inbound, channelId, channel, event);
            case "bot_message" -> new Filtered(FilterReason.BOT_OR_APP_MESSAGE);
            case "message_changed" -> normalizeEdit(inbound, channelId, channel, event);
            case "message_deleted" -> normalizeDelete(inbound, channelId, channel, event);
            default -> new Filtered(FilterReason.UNSUPPORTED_EVENT);
        };
    }

    private Result normalizeCreate(
            SlackInboundEvent inbound,
            UUID channelId,
            String channel,
            JsonNode message) {
        String author = optionalText(message, "user");
        if (isBotLike(inbound, message, author)) {
            return new Filtered(FilterReason.BOT_OR_APP_MESSAGE);
        }
        if (author == null) {
            throw malformed("MALFORMED_SLACK_MESSAGE", "Slack human message user is required.");
        }
        String messageTs = requiredText(message, "ts", "Slack message ts is required.");
        String threadKey = threadKey(message, messageTs);
        JsonNode text = message.get("text");
        String body = (text == null || text.isNull()) && !SlackFileReference.from(message).isEmpty()
                ? "" : requiredTextAllowEmpty(message, "text", "Slack message text is required.");

        return accepted(inbound, channelId, channel, messageTs, threadKey, author, readable(inbound, message, body),
                Mutation.CREATE, parseSlackTimestamp(messageTs), authorName(inbound, message, author));
    }

    private Result normalizeEdit(
            SlackInboundEvent inbound,
            UUID channelId,
            String channel,
            JsonNode event) {
        JsonNode message = requiredObject(event, "message", "Slack message_changed message is required.");
        String author = optionalText(message, "user");
        if (isBotLike(inbound, message, author)) {
            return new Filtered(FilterReason.BOT_OR_APP_MESSAGE);
        }
        if (author == null) {
            throw malformed("MALFORMED_SLACK_EDIT", "Slack edited human message user is required.");
        }
        String messageTs = requiredText(message, "ts", "Slack edited message ts is required.");
        String body = requiredTextAllowEmpty(message, "text", "Slack edited message text is required.");
        // Reply count changes and link previews also arrive as message_changed; they are not edits.
        JsonNode previousText = event.path("previous_message").path("text");
        if (previousText.isTextual() && body.equals(previousText.stringValue())) {
            return new Filtered(FilterReason.UNSUPPORTED_EVENT);
        }
        String threadKey = threadKey(message, messageTs);

        JsonNode edited = message.get("edited");
        String occurredAt = edited != null && edited.isObject() ? optionalText(edited, "ts") : null;
        if (occurredAt == null) occurredAt = optionalText(event, "event_ts");
        if (occurredAt == null) occurredAt = messageTs;

        return accepted(inbound, channelId, channel, messageTs, threadKey, author, readable(inbound, message, body),
                Mutation.EDIT, parseSlackTimestamp(occurredAt), null);
    }

    private Result normalizeDelete(
            SlackInboundEvent inbound,
            UUID channelId,
            String channel,
            JsonNode event) {
        JsonNode previous = requiredObject(
                event, "previous_message", "Slack message_deleted previous_message is required.");
        String author = optionalText(previous, "user");
        if (isBotLike(inbound, previous, author)) {
            return new Filtered(FilterReason.BOT_OR_APP_MESSAGE);
        }
        if (author == null) {
            throw malformed("MALFORMED_SLACK_DELETE", "Slack deleted human message user is required.");
        }

        String deletedTs = optionalText(event, "deleted_ts");
        if (deletedTs == null) deletedTs = requiredText(previous, "ts", "Slack deleted message ts is required.");
        String threadKey = threadKey(previous, deletedTs);
        String occurredAt = optionalText(event, "event_ts");
        if (occurredAt == null) occurredAt = deletedTs;

        return accepted(inbound, channelId, channel, deletedTs, threadKey, author, null,
                Mutation.DELETE, parseSlackTimestamp(occurredAt), null);
    }

    private static String threadKey(JsonNode message, String messageTs) {
        String thread = optionalText(message, "thread_ts");
        String subtype = optionalText(message, "subtype");
        if ("thread_broadcast".equals(subtype) || "reply_broadcast".equals(subtype)) {
            if (thread == null || parseSlackTimestamp(thread).equals(parseSlackTimestamp(messageTs))) {
                throw malformed("MALFORMED_SLACK_MESSAGE", "Slack broadcast requires a distinct thread_ts.");
            }
        }
        if (thread == null) return messageTs;
        parseSlackTimestamp(thread);
        return thread;
    }

    private static Accepted accepted(
            SlackInboundEvent inbound,
            UUID channelId,
            String channel,
            String messageId,
            String threadKey,
            String author,
            RichText.Body body,
            Mutation mutation,
            Instant occurredAt,
            String authorName) {
        return new Accepted(new Command(
                inbound.inboundEventId(),
                inbound.integrationId(),
                channelId,
                IntegrationProvider.SLACK,
                inbound.externalEventId(),
                channel,
                messageId,
                threadKey,
                author,
                body == null ? null : body.text(),
                mutation,
                occurredAt,
                inbound.correlationId(), authorName, body == null ? null : body.format()));
    }

    private static String profileName(JsonNode message) {
        JsonNode profile = message.path("user_profile");
        String name = optionalText(profile, "display_name");
        if (name == null) name = optionalText(profile, "real_name");
        return name != null && name.length() <= 200 ? name : null;
    }

    private static boolean isBotLike(SlackInboundEvent inbound, JsonNode message, String author) {
        if (presentText(message, "bot_id") || presentText(message, "app_id") || message.has("bot_profile")) {
            return true;
        }
        String subtype = optionalText(message, "subtype");
        if ("bot_message".equals(subtype)) return true;
        if (author == null) return false;

        JsonNode authorizations = inbound.callback().get("authorizations");
        if (authorizations == null || !authorizations.isArray()) return false;
        for (JsonNode authorization : authorizations) {
            if (authorization != null && authorization.isObject()
                    && authorization.path("is_bot").asBoolean(false)
                    && author.equals(optionalText(authorization, "user_id"))) {
                return true;
            }
        }
        return false;
    }

    private static Instant parseSlackTimestamp(String value) {
        try {
            int dot = value.indexOf('.');
            String secondsPart = dot < 0 ? value : value.substring(0, dot);
            String fraction = dot < 0 ? "" : value.substring(dot + 1);
            if (secondsPart.isBlank() || fraction.length() > 9 || !secondsPart.chars().allMatch(Character::isDigit)
                    || !fraction.chars().allMatch(Character::isDigit)) {
                throw new NumberFormatException("invalid Slack timestamp");
            }
            long seconds = Long.parseLong(secondsPart);
            int nanos = fraction.isEmpty()
                    ? 0
                    : Integer.parseInt((fraction + "000000000").substring(0, 9));
            return Instant.ofEpochSecond(seconds, nanos);
        } catch (NumberFormatException | DateTimeException exception) {
            throw malformed("MALFORMED_SLACK_TIMESTAMP", "Slack timestamp is invalid.");
        }
    }

    private static JsonNode requiredObject(JsonNode object, String field, String detail) {
        JsonNode value = object.get(field);
        if (value == null || !value.isObject()) {
            throw malformed("MALFORMED_SLACK_MESSAGE", detail);
        }
        return value;
    }

    private static String requiredText(JsonNode object, String field, String detail) {
        String value = optionalText(object, field);
        if (value == null) throw malformed("MALFORMED_SLACK_MESSAGE", detail);
        return value;
    }

    private static String requiredTextAllowEmpty(JsonNode object, String field, String detail) {
        JsonNode value = object.get(field);
        if (value == null || !value.isTextual()) {
            throw malformed("MALFORMED_SLACK_MESSAGE", detail);
        }
        return value.stringValue();
    }

    private static String optionalText(JsonNode object, String field) {
        JsonNode value = object == null ? null : object.get(field);
        return value != null && value.isTextual() && !value.stringValue().isBlank()
                ? value.stringValue()
                : null;
    }

    private static boolean presentText(JsonNode object, String field) {
        return optionalText(object, field) != null;
    }

    private static SlackInboundProcessingException malformed(String code, String detail) {
        return SlackInboundProcessingException.malformed(code, detail);
    }

    sealed interface Result permits Accepted, Filtered {
    }

    record Accepted(Command command) implements Result {
    }

    record Filtered(FilterReason reason) implements Result {
    }

    enum FilterReason {
        BOT_OR_APP_MESSAGE,
        UNSUPPORTED_CONVERSATION,
        UNSUPPORTED_EVENT
    }
}
