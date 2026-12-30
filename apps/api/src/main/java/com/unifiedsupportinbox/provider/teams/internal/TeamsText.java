package com.unifiedsupportinbox.provider.teams.internal;

import com.unifiedsupportinbox.messaging.RichText;
import com.unifiedsupportinbox.messaging.RichText.Markup;
import com.unifiedsupportinbox.messaging.RichText.Style;
import com.unifiedsupportinbox.provider.internal.HtmlRichText;
import java.util.List;
import java.util.Map;

/** Outbound Teams formatting: HTML for the shared account and for the bot, Markdown for a bot reply that quotes a message. */
final class TeamsText {

    private static final String USER_ID = "[0-9a-fA-F]{8}(?:-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}";
    private static final String BOT_MENTION_ID = USER_ID + "|29:[A-Za-z0-9_-]{10,200}";

    private TeamsText() { }

    static String graphHtml(RichText text, List<Map<String, Object>> mentions) {
        return HtmlRichText.render(text, (id, name) -> {
            if (!id.matches(USER_ID)) return null;
            int index = mentions.size();
            mentions.add(Map.of("id", index, "mentionText", name, "mentioned",
                    Map.of("user", Map.of("id", id, "displayName", name, "userIdentityType", "aadUser"))));
            return "<at id=\"" + index + "\">" + HtmlRichText.escape(name) + "</at>";
        }, "<codeblock class=\"PlainText\"><code>", "</code></codeblock>");
    }

    static String html(String markdown, List<Map<String, Object>> entities) {
        return HtmlRichText.render(RichText.parse(markdown), (id, name) -> botMention(id, name, entities), "<pre>", "</pre>");
    }

    /** Null when Teams could not resolve the id, so the name is sent as ordinary text. */
    private static String botMention(String id, String name, List<Map<String, Object>> entities) {
        if (id == null || !id.matches(BOT_MENTION_ID)) return null;
        String element = "<at>" + HtmlRichText.escape(name) + "</at>";
        entities.add(Map.of("type", "mention", "text", element, "mentioned", Map.of("id", id, "name", name)));
        return element;
    }

    static String markdown(String markdown, List<Map<String, Object>> entities) {
        return RichText.parse(markdown).render(new Markup() {
            private boolean concealed;

            @Override public String text(String literal) {
                return concealed ? "" : literal.replaceAll("([\\\\`*_~\\[\\]<>#])", "\\\\$1").replace("\n", "\n\n");
            }

            @Override public String open(Style style, String value, String label) {
                return switch (style) {
                    case BOLD -> "**";
                    case ITALIC -> "_";
                    case STRIKE -> "~~";
                    case CODE -> "`";
                    case LINK -> "[";
                    case MENTION -> {
                        String element = botMention(value, label.startsWith("@") ? label.substring(1) : label, entities);
                        concealed = element != null;
                        yield concealed ? element : "";
                    }
                    default -> "";
                };
            }

            @Override public String close(Style style, String value) {
                return switch (style) {
                    case LINK -> "](" + value + ")";
                    case MENTION -> {
                        concealed = false;
                        yield "";
                    }
                    case BOLD, ITALIC, STRIKE, CODE -> open(style, value, "");
                    default -> "";
                };
            }

            @Override public String pre(String code) { return "\n```\n" + code + "\n```\n"; }

            @Override public String quote(String rendered) { return "\n> " + rendered.replace("\n\n", "\n>\n> ") + "\n"; }
        });
    }
}
