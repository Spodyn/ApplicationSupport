package com.unifiedsupportinbox.provider.teams.internal;

import com.unifiedsupportinbox.messaging.InboundMessageCommandHandler.Mutation;
import com.unifiedsupportinbox.messaging.MessageBodyFormat;
import com.unifiedsupportinbox.messaging.RichText;
import com.unifiedsupportinbox.provider.internal.HtmlRichText;
import java.time.Instant;
import tools.jackson.databind.JsonNode;

/** Canonical grouping identity is independent of Bot Connector's per-thread conversation ID. */
record TeamsActivity(String id, String channelId, String conversationId, String thread,
        String author, String authorName, String body, Mutation mutation, Instant occurredAt,
        String serviceUrl, String botId, String contextType, MessageBodyFormat bodyFormat) {
    /** Teams mention markup, e.g. {@code <at id="0">Ada Lovelace</at>}, in every text format. */
    private static final java.util.regex.Pattern MENTION =
            java.util.regex.Pattern.compile("(?is)<at(?:\\s[^>]*)?>(.*?)</at>");
    private static final tools.jackson.databind.ObjectMapper JSON = new tools.jackson.databind.ObjectMapper();
    private static final int MAX_HTML = 200_000;
    static TeamsActivity parse(JsonNode a, String clientId) {
        return parse(a,clientId,false);
    }
    static TeamsActivity parseBotMutation(JsonNode a,String clientId) {
        String author=a.path("from").path("id").asText("");
        if(!java.util.Set.of(clientId,"28:"+clientId).contains(author)
                ||!java.util.Set.of("messageUpdate","messageDelete").contains(a.path("type").asText()))return null;
        return parse(a,clientId,true);
    }
    private static TeamsActivity parse(JsonNode a,String clientId,boolean ownMutation) {
        String type = text(a, "type");
        if (!java.util.Set.of("message", "messageUpdate", "messageDelete").contains(type)) return null;
        String author = text(a.path("from"), "id");
        if (!ownMutation && (author.equals(clientId) || author.equals("28:" + clientId) || author.startsWith("28:"))) return null;
        String conversationType = text(a.path("conversation"), "conversationType");
        String conversation = text(a.path("conversation"), "id");
        String channel, thread, context;
        if ("channel".equals(conversationType)) {
            String membership = a.path("channelData").path("channel").path("membershipType").asText("standard");
            if (!"standard".equalsIgnoreCase(membership)) return null;
            channel = text(a.path("channelData").path("channel"), "id");
            thread = a.path("channelData").path("replyChain").path("id").asText("");
            if (thread.isBlank()) {
                int marker=conversation.indexOf(";messageid=");
                if (marker>=0) {
                    thread=conversation.substring(marker+11);
                    int next=thread.indexOf(';');
                    if (next>=0) thread=thread.substring(0,next);
                }
            }
            if (thread.isBlank()) thread = a.path("replyToId").asText("");
            if (thread.isBlank()) thread = text(a, "id");
            context = "standardChannel";
        } else if ("groupChat".equals(conversationType)) {
            channel = conversation; thread = null; context = "groupChat";
        } else return null;
        Mutation mutation = switch (type) { case "messageUpdate" -> Mutation.EDIT; case "messageDelete" -> Mutation.DELETE; default -> Mutation.CREATE; };
        RichText.Body body = mutation == Mutation.DELETE ? null : content(a).body();
        return new TeamsActivity(text(a, "id"), channel, conversation, thread, author,
                a.path("from").path("name").asText(null), body == null ? null : body.text(), mutation,
                timestamp(text(a, "timestamp")), text(a, "serviceUrl"),
                text(a.path("recipient"), "id"), context, body == null ? MessageBodyFormat.PLAIN_TEXT : body.format());
    }

    /** Teams adds the formatted message as an HTML attachment; it is translated, never kept as markup. */
    private static RichText content(JsonNode a) {
        String text = a.path("text").asText("");
        String html = "xml".equals(a.path("textFormat").asText()) ? text : "";
        for (JsonNode attachment : a.path("attachments")) {
            if (html.isEmpty() && "text/html".equals(attachment.path("contentType").asText())) html = attachment.path("content").asText("");
        }
        if (!html.isEmpty() && html.length() <= MAX_HTML) {
            RichText formatted = HtmlRichText.parse(html, id -> quoted(a, id), id -> mentioned(a, id));
            if (!formatted.text().isBlank() || text.isBlank() || html.equals(text)) return formatted;
        }
        var out = new RichText.Builder();
        var mention = MENTION.matcher(text);
        int at = 0;
        for (int index = 0; mention.find(); index++) {
            out.text.append(text, at, mention.start());
            String id = mentioned(a, Integer.toString(index));
            out.append("@" + mention.group(1).strip(), RichText.Style.MENTION, id == null ? "" : id);
            at = mention.end();
        }
        out.text.append(text.substring(at));
        return out.build();
    }

    private static String mentioned(JsonNode a, String index) {
        if (!index.matches("[0-9]{1,4}")) return null;
        int wanted = Integer.parseInt(index);
        for (JsonNode entity : a.path("entities")) {
            if ("mention".equals(entity.path("type").asText()) && wanted-- == 0) {
                JsonNode who = entity.path("mentioned");
                return who.path("aadObjectId").asText(who.path("id").asText(null));
            }
        }
        return null;
    }

    /** Message history names the answered message in an attachment. */
    private static HtmlRichText.Quoted quoted(JsonNode a, String id) {
        for (JsonNode attachment : a.path("attachments")) {
            if (!"messageReference".equals(attachment.path("contentType").asText()) || !id.equals(attachment.path("id").asText())) continue;
            try {
                JsonNode reference = JSON.readTree(attachment.path("content").asText("{}"));
                JsonNode sender = reference.path("messageSender");
                return new HtmlRichText.Quoted(sender.path("user").path("displayName").asText(sender.path("application").path("displayName").asText("")),
                        RichText.plain(reference.path("messagePreview").asText("")));
            } catch (tools.jackson.core.JacksonException malformed) {
                return null;
            }
        }
        return null;
    }
    private static Instant timestamp(String value) {
        try { return Instant.parse(value); }
        catch(java.time.DateTimeException malformed) { throw new IllegalArgumentException("Malformed Teams timestamp."); }
    }
    static String text(JsonNode node, String name) {
        String value = node.path(name).asText("");
        if (value.isBlank() || value.length() > 2048) throw new IllegalArgumentException("Malformed Teams activity field: " + name);
        return value;
    }
}
