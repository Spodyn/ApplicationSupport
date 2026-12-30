package com.unifiedsupportinbox.provider.whatsapp.internal;

import com.unifiedsupportinbox.messaging.RichText;
import com.unifiedsupportinbox.messaging.RichText.Markup;
import com.unifiedsupportinbox.messaging.RichText.Style;
import com.unifiedsupportinbox.provider.slack.internal.SlackText;
import java.util.Optional;

/** WhatsApp uses Slack's markers without its escapes and link tokens. */
final class WhatsAppText {

    private WhatsAppText() { }

    static RichText read(String text) {
        return SlackText.mrkdwn(SlackText.escape(text), id -> Optional.empty());
    }

    static String write(RichText text) {
        return text.render(new Markup() {
            private boolean labelled;

            @Override public String text(String literal) { return literal; }

            @Override public String open(Style style, String value, String label) {
                return switch (style) {
                    case BOLD -> "*";
                    case ITALIC -> "_";
                    case STRIKE -> "~";
                    case CODE -> "`";
                    case LINK -> {
                        labelled = !label.equals(value);
                        yield "";
                    }
                    default -> "";
                };
            }

            @Override public String close(Style style, String value) {
                // The address of a labelled link would otherwise be lost.
                if (style == Style.LINK) return labelled ? " (" + value + ")" : "";
                return open(style, value, "");
            }

            @Override public String pre(String code) { return "```" + code + "```"; }

            @Override public String quote(String rendered) { return "> " + rendered.replace("\n", "\n> "); }
        });
    }
}
