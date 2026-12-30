package com.unifiedsupportinbox.provider.slack.internal;

import com.unifiedsupportinbox.messaging.RichText;
import com.unifiedsupportinbox.messaging.RichText.Markup;
import com.unifiedsupportinbox.messaging.RichText.Style;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import tools.jackson.databind.JsonNode;

/** Slack message markup, both ways. Rich text blocks are exact; the {@code text} field is the fallback. */
public final class SlackText {

    /** A mention's id is a Slack user id, {@code !here}, {@code !subteam^ID} or {@code #CHANNEL}. */
    private static final Pattern MENTIONABLE = Pattern.compile("[UW][A-Z0-9]{2,30}|!(?:here|channel|everyone)|!subteam\\^S[A-Z0-9]{2,30}|#[CG][A-Z0-9]{2,30}");
    private static final Pattern TOKEN = Pattern.compile("<([^<>]{1,3000})>");
    private static final Pattern FENCE = Pattern.compile("```(.*?)```", Pattern.DOTALL);
    private static final Pattern STYLED = Pattern.compile("`([^`\\n]+)`|(?<![\\p{L}\\p{N}])([*_~])(?=\\S)(.+?)(?<=\\S)\\2(?![\\p{L}\\p{N}])");
    private static final Pattern SHORTCODE = Pattern.compile("[a-z0-9_+'-]{1,100}", Pattern.CASE_INSENSITIVE);
    private static final int MAX_DEPTH = 6;

    private SlackText() { }

    static RichText readable(JsonNode message, String text, Function<String, Optional<String>> names) {
        RichText blocks = blocks(message == null ? null : message.path("blocks"), text, names);
        return blocks != null ? blocks : mrkdwn(text, names);
    }

    // ---- rich_text blocks ----

    /** Null when the message is not made of rich text only. */
    private static RichText blocks(JsonNode blocks, String text, Function<String, Optional<String>> names) {
        if (blocks == null || !blocks.isArray() || blocks.isEmpty()) return null;
        var channels = channelLabels(text);
        var out = new RichText.Builder();
        for (JsonNode block : blocks) {
            if (!"rich_text".equals(block.path("type").asText())) return null;
            for (JsonNode element : block.path("elements")) {
                switch (element.path("type").asText()) {
                    case "rich_text_section" -> elements(out, element, names, channels);
                    case "rich_text_preformatted" -> {
                        out.newLine();
                        int start = out.text.length();
                        for (JsonNode part : element.path("elements")) out.text.append(part.path("text").asText(part.path("url").asText("")));
                        out.add(start, Style.PRE, null).newLine();
                    }
                    case "rich_text_quote" -> {
                        out.newLine();
                        int start = out.text.length();
                        elements(out, element, names, channels);
                        out.add(start, Style.QUOTE, null).newLine();
                    }
                    case "rich_text_list" -> {
                        boolean ordered = "ordered".equals(element.path("style").asText());
                        int number = element.path("offset").asInt(0);
                        String indent = "   ".repeat(Math.clamp(element.path("indent").asInt(0), 0, 8));
                        for (JsonNode item : element.path("elements")) {
                            out.newLine().text.append(indent).append(ordered ? ++number + ". " : "• ");
                            elements(out, item, names, channels);
                        }
                        out.newLine();
                    }
                    default -> { return null; }
                }
            }
        }
        return out.stripped();
    }

    private static void elements(RichText.Builder out, JsonNode container, Function<String, Optional<String>> names, Map<String, String> channels) {
        for (JsonNode part : container.path("elements")) {
            int start = out.text.length();
            switch (part.path("type").asText()) {
                case "text" -> out.text.append(part.path("text").asText(""));
                case "link" -> {
                    String url = part.path("url").asText("");
                    String address = RichText.address(url);
                    out.text.append(part.path("text").asText(url.replaceFirst("^mailto:", "")));
                    if (address != null) out.add(start, Style.LINK, address);
                }
                case "user" -> {
                    String id = part.path("user_id").asText("");
                    mention(out, "@" + names.apply(id).orElse(id), id);
                }
                case "usergroup" -> {
                    String id = part.path("usergroup_id").asText("");
                    mention(out, group(id, null, names), "!subteam^" + id);
                }
                case "channel" -> {
                    String id = part.path("channel_id").asText("");
                    mention(out, "#" + channels.getOrDefault(id, names.apply("#" + id).orElse(id)), "#" + id);
                }
                case "broadcast" -> {
                    String range = part.path("range").asText("");
                    mention(out, "@" + range, "!" + range);
                }
                case "emoji" -> out.text.append(emoji(part));
                case "date" -> out.text.append(part.path("fallback").asText(part.path("text").asText("")));
                case "color" -> out.text.append(part.path("value").asText(""));
                default -> out.text.append(part.path("text").asText(part.path("url").asText("")));
            }
            JsonNode style = part.path("style");
            if (style.path("code").asBoolean(false)) out.add(start, Style.CODE, null);
            if (style.path("bold").asBoolean(false)) out.add(start, Style.BOLD, null);
            if (style.path("italic").asBoolean(false)) out.add(start, Style.ITALIC, null);
            if (style.path("strike").asBoolean(false)) out.add(start, Style.STRIKE, null);
            if (style.path("underline").asBoolean(false)) out.add(start, Style.UNDERLINE, null);
        }
    }

    /** Slack sends the code points of standard emoji; a workspace's own emoji keeps its name. */
    private static String emoji(JsonNode part) {
        String unicode = part.path("unicode").asText("");
        if (!unicode.isEmpty()) {
            try {
                var out = new StringBuilder();
                for (String point : unicode.split("-")) out.appendCodePoint(Integer.parseInt(point, 16));
                return out.toString();
            } catch (IllegalArgumentException invalid) {
                // Shown by name below.
            }
        }
        String name = part.path("name").asText("");
        return SHORTCODE.matcher(name).matches() ? ":" + name + ":" : "";
    }

    private static Map<String, String> channelLabels(String text) {
        var labels = new HashMap<String, String>();
        Matcher token = Pattern.compile("<#([A-Z0-9]+)\\|([^<>]+)>").matcher(text == null ? "" : text);
        while (token.find()) labels.put(token.group(1), unescape(token.group(2)));
        return labels;
    }

    private static void mention(RichText.Builder out, String label, String id) {
        out.append(label, Style.MENTION, id);
    }

    private static String group(String id, String label, Function<String, Optional<String>> names) {
        if (label != null && !label.isBlank()) return label.startsWith("@") ? label : "@" + label;
        return "@" + names.apply("!subteam^" + id).orElse("grupa");
    }

    // ---- mrkdwn text ----

    public static RichText mrkdwn(String text, Function<String, Optional<String>> names) {
        if (text == null || text.isEmpty()) return RichText.plain(text == null ? "" : text);
        var out = new RichText.Builder();
        Matcher fence = FENCE.matcher(text);
        int at = 0;
        while (fence.find()) {
            String before = text.substring(at, fence.start());
            lines(out, before.endsWith("\n") ? before.substring(0, before.length() - 1) : before, names);
            if (!before.isEmpty() || at > 0) out.newLine();
            int start = out.text.length();
            out.text.append(plainTokens(fence.group(1).strip().isEmpty() ? fence.group(1) : fence.group(1).replaceAll("^\\n|\\n$", "")));
            out.add(start, Style.PRE, null);
            at = fence.end();
            if (at < text.length()) {
                out.newLine();
                if (text.charAt(at) == '\n') at++;
            }
        }
        lines(out, text.substring(at), names);
        return out.build();
    }

    private static void lines(RichText.Builder out, String text, Function<String, Optional<String>> names) {
        if (text.isEmpty()) return;
        String[] lines = text.split("\n", -1);
        int quote = -1;
        for (int index = 0; index < lines.length; index++) {
            String line = lines[index];
            boolean quoted = line.startsWith("&gt;");
            if (!quoted && quote >= 0) {
                out.add(quote, Style.QUOTE, null);
                quote = -1;
            }
            if (index > 0) out.text.append('\n');
            if (quoted) {
                if (quote < 0) quote = out.text.length();
                line = line.substring(4);
                if (line.startsWith(" ")) line = line.substring(1);
            }
            styled(out, line, names, 0);
        }
        if (quote >= 0) out.add(quote, Style.QUOTE, null);
    }

    private static void styled(RichText.Builder out, String text, Function<String, Optional<String>> names, int depth) {
        // Tokens may contain marker characters, so they are set aside before the markers are read.
        var tokens = new ArrayList<String>();
        Matcher token = TOKEN.matcher(text);
        var masked = new StringBuilder();
        while (token.find()) {
            token.appendReplacement(masked, Matcher.quoteReplacement("\u0001" + (char) (0xE000 + tokens.size() % 6000) + "\u0001"));
            tokens.add(token.group(1));
        }
        token.appendTail(masked);
        styledMasked(out, masked.toString(), tokens, names, depth);
    }

    private static void styledMasked(RichText.Builder out, String text, List<String> tokens, Function<String, Optional<String>> names, int depth) {
        Matcher styled = STYLED.matcher(text);
        int at = 0;
        while (depth < MAX_DEPTH && styled.find()) {
            words(out, text.substring(at, styled.start()), tokens, names);
            int start = out.text.length();
            if (styled.group(1) != null) {
                words(out, styled.group(1), tokens, names);
                out.add(start, Style.CODE, null);
            } else {
                styledMasked(out, styled.group(3), tokens, names, depth + 1);
                out.add(start, switch (styled.group(2)) {
                    case "*" -> Style.BOLD;
                    case "_" -> Style.ITALIC;
                    default -> Style.STRIKE;
                }, null);
            }
            at = styled.end();
        }
        words(out, text.substring(at), tokens, names);
    }

    private static void words(RichText.Builder out, String text, List<String> tokens, Function<String, Optional<String>> names) {
        for (int i = 0; i < text.length(); i++) {
            if (text.charAt(i) == '\u0001' && i + 2 < text.length() && text.charAt(i + 2) == '\u0001'
                    && text.charAt(i + 1) - 0xE000 >= 0 && text.charAt(i + 1) - 0xE000 < tokens.size()) {
                token(out, tokens.get(text.charAt(i + 1) - 0xE000), names);
                i += 2;
                continue;
            }
            int next = text.indexOf('\u0001', i + 1);
            int end = next < 0 ? text.length() : next;
            out.text.append(unescape(text.substring(i, end)));
            i = end - 1;
        }
    }

    private static void token(RichText.Builder out, String body, Function<String, Optional<String>> names) {
        int bar = body.indexOf('|');
        String target = unescape(bar < 0 ? body : body.substring(0, bar));
        String label = bar < 0 || body.substring(bar + 1).isBlank() ? null : unescape(body.substring(bar + 1));
        if (target.startsWith("@")) {
            String id = target.substring(1);
            mention(out, "@" + names.apply(id).orElse(label == null ? id : label.replaceFirst("^@", "")), id);
            return;
        }
        if (target.startsWith("#")) {
            mention(out, "#" + (label == null ? names.apply(target).orElse(target.substring(1)) : label), target);
            return;
        }
        if (target.startsWith("!")) {
            String command = target.substring(1);
            if (command.equals("here") || command.equals("channel") || command.equals("everyone")) mention(out, "@" + command, target);
            else if (command.startsWith("subteam^")) mention(out, group(command.substring(8), label, names), target);
            else out.text.append(label == null ? "@" + command : command.startsWith("date") || label.startsWith("@") ? label : "@" + label);
            return;
        }
        String address = RichText.address(target);
        String shown = label == null ? target.replaceFirst("^mailto:", "") : label;
        if (address == null) out.text.append(label == null || label.equals(target) ? target : label + " (" + target + ")");
        else out.append(shown, Style.LINK, address);
    }

    /** Code keeps the raw address or name of a token. */
    private static String plainTokens(String text) {
        Matcher token = TOKEN.matcher(text);
        var out = new StringBuilder();
        while (token.find()) {
            String body = token.group(1);
            int bar = body.indexOf('|');
            token.appendReplacement(out, Matcher.quoteReplacement(bar < 0 ? body : body.substring(bar + 1)));
        }
        token.appendTail(out);
        return unescape(out.toString());
    }

    private static String unescape(String text) {
        return text.replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&");
    }

    // ---- to Slack ----

    /** Slack reads {@code <>&} as its own markup even in plain messages. */
    public static String escape(String text) {
        return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    static List<Map<String, Object>> blocks(RichText message) {
        var elements = new ArrayList<Map<String, Object>>();
        for (RichText.Block block : message.blocks()) {
            var parts = new ArrayList<Map<String, Object>>();
            for (RichText.Piece piece : block.pieces()) part(parts, piece);
            // An empty line between two blocks.
            if (parts.isEmpty()) parts.add(Map.of("type", "text", "text", " "));
            elements.add(Map.of("type", block.kind() == Style.PRE ? "rich_text_preformatted"
                    : block.kind() == Style.QUOTE ? "rich_text_quote" : "rich_text_section", "elements", parts));
        }
        return List.of(Map.of("type", "rich_text", "elements", elements));
    }

    private static void part(List<Map<String, Object>> parts, RichText.Piece piece) {
        var part = new java.util.LinkedHashMap<String, Object>();
        String value = piece.value();
        if (piece.styles().contains(Style.MENTION) && value != null && MENTIONABLE.matcher(value).matches()) {
            if (value.startsWith("!subteam^")) part.putAll(Map.of("type", "usergroup", "usergroup_id", value.substring(9)));
            else if (value.startsWith("!")) part.putAll(Map.of("type", "broadcast", "range", value.substring(1)));
            else if (value.startsWith("#")) part.putAll(Map.of("type", "channel", "channel_id", value.substring(1)));
            else part.putAll(Map.of("type", "user", "user_id", value));
        } else if (piece.styles().contains(Style.LINK)) {
            part.putAll(Map.of("type", "link", "url", value, "text", piece.text()));
        } else {
            part.putAll(Map.of("type", "text", "text", piece.text()));
        }
        if (!"text".equals(part.get("type")) && !"link".equals(part.get("type")) && !parts.isEmpty()) {
            // A mention cut by other styles is still one mention.
            var previous = new java.util.LinkedHashMap<>(parts.getLast());
            previous.remove("style");
            if (previous.equals(part)) return;
        }
        var style = new java.util.LinkedHashMap<String, Object>();
        if (piece.styles().contains(Style.BOLD)) style.put("bold", true);
        if (piece.styles().contains(Style.ITALIC)) style.put("italic", true);
        if (piece.styles().contains(Style.STRIKE)) style.put("strike", true);
        if (piece.styles().contains(Style.CODE)) style.put("code", true);
        if (!style.isEmpty()) part.put("style", style);
        parts.add(part);
    }

    static String mrkdwn(RichText text) {
        return text.render(new Markup() {
            private boolean concealed;

            @Override public String text(String literal) { return concealed ? "" : escape(literal); }

            @Override public String open(Style style, String value, String label) {
                return switch (style) {
                    case BOLD -> "*";
                    case ITALIC -> "_";
                    case STRIKE -> "~";
                    case CODE -> "`";
                    case LINK -> {
                        if (label.equals(value)) concealed = true;
                        yield "<" + escape(value) + (concealed ? "" : "|");
                    }
                    case MENTION -> {
                        if (value == null || !MENTIONABLE.matcher(value).matches()) yield "";
                        concealed = true;
                        yield value.startsWith("!") || value.startsWith("#") ? "<" + value : "<@" + value;
                    }
                    default -> "";
                };
            }

            @Override public String close(Style style, String value) {
                return switch (style) {
                    case BOLD -> "*";
                    case ITALIC -> "_";
                    case STRIKE -> "~";
                    case CODE -> "`";
                    case LINK -> {
                        concealed = false;
                        yield ">";
                    }
                    case MENTION -> {
                        boolean sent = concealed;
                        concealed = false;
                        yield sent ? ">" : "";
                    }
                    default -> "";
                };
            }

            @Override public String pre(String code) { return "```\n" + escape(code) + "\n```"; }

            @Override public String quote(String rendered) { return "> " + rendered.replace("\n", "\n> "); }
        });
    }
}
