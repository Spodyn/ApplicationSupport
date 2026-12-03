package com.unifiedsupportinbox.provider.slack.internal;

import java.util.Optional;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Converts Slack message markup into readable plain text for the canonical Message body. */
final class SlackText {

    private static final Pattern TOKEN = Pattern.compile("<([^<>]{1,2000})>");
    /** Matches what the UI Markdown link parser accepts as a destination. */
    private static final Pattern WEB_LINK = Pattern.compile("https?://[^)\\s]{1,2040}", Pattern.CASE_INSENSITIVE);
    private static final Pattern SAFE_LABEL = Pattern.compile("[^\\]\\n]{1,2000}");

    private SlackText() { }

    static String readable(String text, Function<String, Optional<String>> userNames) {
        if (text == null || text.isEmpty()) return text;
        Matcher matcher = TOKEN.matcher(text);
        StringBuilder result = new StringBuilder(text.length());
        while (matcher.find()) {
            matcher.appendReplacement(result, Matcher.quoteReplacement(token(matcher.group(1), userNames)));
        }
        matcher.appendTail(result);
        return result.toString().replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&");
    }

    private static String token(String body, Function<String, Optional<String>> userNames) {
        int bar = body.indexOf('|');
        String target = bar < 0 ? body : body.substring(0, bar);
        String label = bar < 0 ? null : body.substring(bar + 1);
        if (target.startsWith("@")) {
            String id = target.substring(1);
            String name = userNames.apply(id).orElse(blank(label) ? id : label);
            return "@" + name;
        }
        if (target.startsWith("#")) {
            return "#" + (blank(label) ? target.substring(1) : label);
        }
        if (target.startsWith("!")) {
            String command = target.substring(1);
            if (command.equals("here") || command.equals("channel") || command.equals("everyone")) return "@" + command;
            if (!blank(label)) return label.startsWith("@") || command.startsWith("date") ? label : "@" + label;
            return "@" + command;
        }
        if (target.startsWith("mailto:")) {
            return blank(label) ? target.substring("mailto:".length()) : label;
        }
        String text = blank(label) ? target : label;
        if (WEB_LINK.matcher(target).matches() && SAFE_LABEL.matcher(text).matches()) {
            // Safe Markdown link: the UI renders it as a link without linkifying raw URLs (UX_VALIDATION).
            return "[" + text + "](" + target + ")";
        }
        if (blank(label) || label.equals(target)) return target;
        return label + " (" + target + ")";
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }
}
