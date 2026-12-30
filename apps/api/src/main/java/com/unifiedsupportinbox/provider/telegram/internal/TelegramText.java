package com.unifiedsupportinbox.provider.telegram.internal;

import com.unifiedsupportinbox.messaging.RichText;
import com.unifiedsupportinbox.messaging.RichText.Span;
import com.unifiedsupportinbox.messaging.RichText.Style;
import java.util.ArrayList;
import java.util.List;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/** Telegram message entities, both ways. Bot API and TDLib count the same UTF-16 units as Java. */
final class TelegramText {

    private TelegramText() { }

    /** Entities of the Bot API ({@code type: "bold"}). */
    static RichText read(String text, JsonNode entities) {
        var spans = new ArrayList<Span>();
        for (JsonNode entity : entities == null ? List.<JsonNode>of() : entities) {
            int start = entity.path("offset").asInt(-1);
            int end = start + entity.path("length").asInt(0);
            if (start < 0 || end > text.length() || end <= start) continue;
            String words = text.substring(start, end);
            Span span = switch (entity.path("type").asText()) {
                case "bold" -> new Span(start, end, Style.BOLD);
                case "italic" -> new Span(start, end, Style.ITALIC);
                case "underline" -> new Span(start, end, Style.UNDERLINE);
                case "strikethrough" -> new Span(start, end, Style.STRIKE);
                case "code" -> new Span(start, end, Style.CODE);
                case "pre" -> new Span(start, end, Style.PRE);
                case "blockquote", "expandable_blockquote" -> new Span(start, end, Style.QUOTE);
                case "mention" -> new Span(start, end, Style.MENTION, words);
                case "text_mention" -> new Span(start, end, Style.MENTION, entity.path("user").path("id").asText(""));
                case "url" -> link(start, end, words.matches("(?i)[a-z][a-z0-9+.-]*:.*") ? words : "https://" + words);
                case "text_link" -> link(start, end, entity.path("url").asText(""));
                case "email" -> link(start, end, "mailto:" + words);
                default -> null;
            };
            if (span != null) spans.add(span);
        }
        return new RichText(text, spans);
    }

    /** Formatting and the answered message of the same chat; other quoted or forwarded content stays out. */
    static void copyFormatting(JsonNode message, ObjectNode accepted) {
        JsonNode entities = message.path(message.path("text").isTextual() ? "entities" : "caption_entities");
        if (entities.isArray() && !entities.isEmpty() && entities.size() <= 200) accepted.set("entities", entities.deepCopy());
        JsonNode answered = message.path("reply_to_message");
        if (!answered.isObject() || answered.path("chat").path("id").asLong() != message.path("chat").path("id").asLong()) return;
        String text = message.path("quote").path("text").asText(answered.path("text").asText(answered.path("caption").asText("")));
        if (text.isBlank()) return;
        JsonNode author = answered.path("from");
        String name = (author.path("first_name").asText("") + " " + author.path("last_name").asText("")).strip();
        accepted.putObject("quote").put("author", name).put("text", text.substring(0, text.offsetByCodePoints(0, Math.min(400, text.codePointCount(0, text.length())))));
    }

    /** The stored body of an accepted message envelope. */
    static RichText.Body body(JsonNode envelope, String text) {
        RichText message = read(text, envelope.get("entities"));
        JsonNode quote = envelope.path("quote");
        return (quote.isObject() ? message.quoting(quote.path("author").asText(""), quote.path("text").asText("")) : message).body();
    }

    private static Span link(int start, int end, String url) {
        String address = RichText.address(url);
        return address == null ? null : new Span(start, end, Style.LINK, address);
    }

    /** TDLib entities rewritten as Bot API entities, so that both connections store one shape. */
    static void copyTdlib(JsonNode source, ArrayNode target) {
        for (JsonNode entity : source) {
            JsonNode type = entity.path("type");
            String name = switch (type.path("@type").asText()) {
                case "textEntityTypeBold" -> "bold";
                case "textEntityTypeItalic" -> "italic";
                case "textEntityTypeUnderline" -> "underline";
                case "textEntityTypeStrikethrough" -> "strikethrough";
                case "textEntityTypeCode" -> "code";
                case "textEntityTypePre", "textEntityTypePreCode" -> "pre";
                case "textEntityTypeBlockQuote", "textEntityTypeExpandableBlockQuote" -> "blockquote";
                case "textEntityTypeMention" -> "mention";
                case "textEntityTypeMentionName" -> "text_mention";
                case "textEntityTypeUrl" -> "url";
                case "textEntityTypeTextUrl" -> "text_link";
                case "textEntityTypeEmailAddress" -> "email";
                default -> null;
            };
            if (name == null || target.size() >= 200) continue;
            ObjectNode copy = target.addObject().put("type", name).put("offset", entity.path("offset").asInt()).put("length", entity.path("length").asInt());
            if (name.equals("text_mention")) copy.putObject("user").put("id", type.path("user_id").asLong());
            if (name.equals("text_link")) copy.put("url", type.path("url").asText());
        }
    }

    /** The part of the text between two offsets with its own ranges; Telegram accepts a limited length per message. */
    static RichText part(RichText text, int from, int to) {
        var spans = new ArrayList<Span>();
        for (Span span : text.spans()) {
            int start = Math.max(span.start(), from) - from;
            int end = Math.min(span.end(), to) - from;
            if (start < end) spans.add(new Span(start, end, span.style(), span.value()));
        }
        return new RichText(text.text().substring(from, to), spans);
    }

    /** Telegram allows no other formatting inside code. */
    private static List<Span> sendable(RichText text) {
        List<Span> code = text.spans().stream().filter(span -> span.style() == Style.PRE || span.style() == Style.CODE).toList();
        return text.spans().stream().filter(span -> span.style() == Style.PRE
                || code.stream().noneMatch(other -> other != span && other.start() < span.end() && other.end() > span.start()
                        && !(span.style() == Style.QUOTE && other.style() == Style.CODE))).toList();
    }

    static void botEntities(RichText text, ArrayNode target) {
        for (Span span : sendable(text)) {
            String type = switch (span.style()) {
                case BOLD -> "bold";
                case ITALIC -> "italic";
                case UNDERLINE -> "underline";
                case STRIKE -> "strikethrough";
                case CODE -> "code";
                case PRE -> "pre";
                case QUOTE -> "blockquote";
                case LINK -> bareLink(text, span) ? null : "text_link";
                // A public @name works on its own; anybody else is addressed by the numeric id.
                case MENTION -> userId(span) > 0 ? "text_mention" : null;
            };
            if (type == null) continue;
            ObjectNode entity = target.addObject().put("type", type).put("offset", span.start()).put("length", span.end() - span.start());
            if (span.style() == Style.LINK) entity.put("url", span.value());
            if (span.style() == Style.MENTION) entity.putObject("user").put("id", userId(span)).put("is_bot", false).put("first_name", "-");
        }
    }

    static void tdlibEntities(RichText text, ArrayNode target) {
        for (Span span : sendable(text)) {
            String type = switch (span.style()) {
                case BOLD -> "textEntityTypeBold";
                case ITALIC -> "textEntityTypeItalic";
                case UNDERLINE -> "textEntityTypeUnderline";
                case STRIKE -> "textEntityTypeStrikethrough";
                case CODE -> "textEntityTypeCode";
                case PRE -> "textEntityTypePre";
                case QUOTE -> "textEntityTypeBlockQuote";
                case LINK -> bareLink(text, span) ? null : "textEntityTypeTextUrl";
                case MENTION -> userId(span) > 0 ? "textEntityTypeMentionName" : null;
            };
            if (type == null) continue;
            ObjectNode entity = target.addObject().put("@type", "textEntity").put("offset", span.start()).put("length", span.end() - span.start());
            ObjectNode detail = entity.putObject("type").put("@type", type);
            if (span.style() == Style.LINK) detail.put("url", span.value());
            if (span.style() == Style.MENTION) detail.put("user_id", userId(span));
        }
    }

    /** Telegram recognises a written address itself. */
    private static boolean bareLink(RichText text, Span span) {
        return text.text().substring(span.start(), span.end()).equals(span.value());
    }

    private static long userId(Span span) {
        return span.value() != null && span.value().matches("[1-9][0-9]{0,17}") ? Long.parseLong(span.value()) : 0;
    }
}
