package com.unifiedsupportinbox.provider.discord.internal;

import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Pure Discord Gateway v10 protocol: frames, identify/resume/heartbeat payloads and normalization of the dispatch
 * events USI uses (DEC-DISCORD-CHANNEL-001). Kept free of I/O so it is unit tested without a socket.
 */
final class DiscordGatewayProtocol {

    /** GUILDS | GUILD_MESSAGES | MESSAGE_CONTENT (privileged; enabled for the bot in the Developer Portal). */
    static final int INTENTS = 1 | (1 << 9) | (1 << 15);
    static final int MAX_CONTENT = 20_000;
    /** Close codes after which reconnecting cannot help until the configuration changes. */
    private static final Set<Integer> FATAL_CLOSE = Set.of(4004, 4010, 4011, 4012, 4013, 4014);
    /** Close codes after which the session cannot be resumed. */
    private static final Set<Integer> NEW_SESSION_CLOSE = Set.of(4007, 4009);
    /** Text channel types whose messages USI reads: GUILD_TEXT and GUILD_ANNOUNCEMENT. */
    private static final Set<Integer> TEXT_CHANNELS = Set.of(0, 5);
    /** Thread types: ANNOUNCEMENT_THREAD, PUBLIC_THREAD, PRIVATE_THREAD. */
    private static final Set<Integer> THREADS = Set.of(10, 11, 12);
    /** Message types that are a person writing: DEFAULT and REPLY. */
    private static final Set<Integer> PERSON_MESSAGES = Set.of(0, 19);

    private DiscordGatewayProtocol() {
    }

    record Frame(int op, Long sequence, String type, JsonNode data) {}

    record GuildMessage(String guildId, String channelId, String messageId, String authorId, String authorName,
            String content, Instant sentAt, String referencedMessageId) {}

    record Thread(String id, String parentId) {}

    record TextChannel(String id, String name) {}

    static Frame parse(ObjectMapper json, String text) {
        JsonNode root = json.readTree(text);
        return new Frame(root.path("op").asInt(-1), root.path("s").isNumber() ? root.path("s").asLong() : null,
                root.path("t").isString() ? root.path("t").asText() : null, root.path("d"));
    }

    static String identify(ObjectMapper json, String token) {
        ObjectNode payload = json.createObjectNode().put("op", 2);
        ObjectNode data = payload.putObject("d").put("token", token).put("intents", INTENTS);
        data.putObject("properties").put("os", "linux").put("browser", "usi").put("device", "usi");
        return payload.toString();
    }

    static String resume(ObjectMapper json, String token, String sessionId, Long sequence) {
        ObjectNode payload = json.createObjectNode().put("op", 6);
        ObjectNode data = payload.putObject("d").put("token", token).put("session_id", sessionId);
        if (sequence == null) data.putNull("seq"); else data.put("seq", sequence);
        return payload.toString();
    }

    static String heartbeat(ObjectMapper json, Long sequence) {
        ObjectNode payload = json.createObjectNode().put("op", 1);
        if (sequence == null) payload.putNull("d"); else payload.put("d", sequence);
        return payload.toString();
    }

    static boolean fatal(int closeCode) {
        return FATAL_CLOSE.contains(closeCode);
    }

    static boolean resumable(int closeCode) {
        return !FATAL_CLOSE.contains(closeCode) && !NEW_SESSION_CLOSE.contains(closeCode);
    }

    /** Stable error code recorded for the administrator when the gateway refuses the bot. */
    static String closeError(int closeCode) {
        return switch (closeCode) {
            case 4004 -> "DISCORD_TOKEN_INVALID";
            case 4014 -> "DISCORD_MESSAGE_CONTENT_INTENT_DISABLED";
            default -> "DISCORD_GATEWAY_REFUSED";
        };
    }

    /** A person's message in a server channel or thread, or {@code null} for bots, webhooks and system messages. */
    static GuildMessage message(JsonNode data) {
        if (data == null || !PERSON_MESSAGES.contains(data.path("type").asInt(-1))) return null;
        if (data.path("author").path("bot").asBoolean(false) || data.hasNonNull("webhook_id")) return null;
        String guildId = snowflake(data.path("guild_id"));
        String channelId = snowflake(data.path("channel_id"));
        String messageId = snowflake(data.path("id"));
        String authorId = snowflake(data.path("author").path("id"));
        if (guildId == null || channelId == null || messageId == null || authorId == null) return null;
        String content = data.path("content").asText("");
        if (content.isBlank() && !data.path("attachments").isEmpty()) {
            content = "[Attachment — attachments are not imported from Discord]";
        } else if (!content.isBlank() && !data.path("attachments").isEmpty()) {
            content = content + "\n[Attachment — attachments are not imported from Discord]";
        }
        content = clean(content, MAX_CONTENT);
        if (content.isBlank()) return null;
        Instant sentAt;
        try {
            sentAt = Instant.parse(data.path("timestamp").asText(""));
        } catch (DateTimeParseException invalid) {
            sentAt = Instant.now();
        }
        String reference = data.path("type").asInt() == 19 ? snowflake(data.path("message_reference").path("message_id")) : null;
        return new GuildMessage(guildId, channelId, messageId, authorId, authorName(data), content, sentAt, reference);
    }

    /** Threads announced by GUILD_CREATE, THREAD_CREATE or THREAD_LIST_SYNC. */
    static List<Thread> threads(String type, JsonNode data) {
        List<Thread> result = new ArrayList<>();
        if ("THREAD_CREATE".equals(type) || "THREAD_UPDATE".equals(type)) {
            addThread(result, data);
        } else if ("GUILD_CREATE".equals(type) || "THREAD_LIST_SYNC".equals(type)) {
            data.path("threads").forEach(thread -> addThread(result, thread));
        }
        return result;
    }

    /** Text channels from GUILD_CREATE / CHANNEL_CREATE / CHANNEL_UPDATE or the REST channel list. */
    static List<TextChannel> textChannels(JsonNode channels) {
        List<TextChannel> result = new ArrayList<>();
        if (channels == null) return result;
        if (channels.isObject()) {
            addChannel(result, channels);
        } else {
            channels.forEach(channel -> addChannel(result, channel));
        }
        return result;
    }

    private static void addChannel(List<TextChannel> result, JsonNode channel) {
        String id = snowflake(channel.path("id"));
        if (id == null || !TEXT_CHANNELS.contains(channel.path("type").asInt(-1))) return;
        String name = channel.path("name").asText("");
        result.add(new TextChannel(id, "#" + clean(name.isBlank() ? id : name, 200)));
    }

    private static void addThread(List<Thread> result, JsonNode thread) {
        String id = snowflake(thread.path("id"));
        String parent = snowflake(thread.path("parent_id"));
        if (id != null && parent != null && THREADS.contains(thread.path("type").asInt(-1))) result.add(new Thread(id, parent));
    }

    private static String authorName(JsonNode data) {
        String nick = data.path("member").path("nick").asText(null);
        String global = data.path("author").path("global_name").asText(null);
        String user = data.path("author").path("username").asText(null);
        String name = nick != null && !nick.isBlank() ? nick : global != null && !global.isBlank() ? global : user;
        return name == null || name.isBlank() ? null : clean(name, 200);
    }

    static String snowflake(JsonNode node) {
        return snowflake(node == null ? null : node.asText(null));
    }

    static String snowflake(String value) {
        return value != null && value.matches("[0-9]{17,20}") ? value : null;
    }

    static String clean(String value, int max) {
        StringBuilder text = new StringBuilder();
        value.codePoints().filter(cp -> cp == '\n' || cp == '\t' || !Character.isISOControl(cp)).forEach(text::appendCodePoint);
        String cleaned = text.toString().strip();
        return cleaned.length() <= max ? cleaned : cleaned.substring(0, max);
    }
}
