package com.unifiedsupportinbox.provider.internal;

import com.unifiedsupportinbox.messaging.RichText;
import com.unifiedsupportinbox.messaging.RichText.Markup;
import com.unifiedsupportinbox.messaging.RichText.Style;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.web.util.HtmlUtils;

/** Message HTML of Microsoft Teams, both ways. Unknown tags keep their text; nothing of the source HTML is stored. */
public final class HtmlRichText {

    private static final Pattern TOKEN = Pattern.compile("<!--.*?-->|<(/?)([A-Za-z][A-Za-z0-9:]*)((?:[^<>\"']|\"[^\"]*\"|'[^']*')*)>", Pattern.DOTALL);
    private static final Pattern ATTRIBUTE = Pattern.compile("([A-Za-z_:][-A-Za-z0-9_:.]*)\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|([^\\s\"'>]+))");
    private static final java.util.Set<String> EMPTY = java.util.Set.of("br", "img", "hr", "input", "meta", "link");
    private static final int MAX_DEPTH = 200;

    private HtmlRichText() { }

    /** A message another message answers. */
    public record Quoted(String author, RichText text) { }

    private record Open(String tag, int start, Style style, String value, boolean hidden, int[] counter) { }

    public static RichText parse(String html) {
        return parse(html, id -> null, id -> null);
    }

    /**
     * @param quoted the message behind an {@code <attachment id>} element, or null
     * @param mention the provider id behind a mention's number, or null
     */
    public static RichText parse(String html, Function<String, Quoted> quoted, Function<String, String> mention) {
        var out = new RichText.Builder();
        var stack = new ArrayDeque<Open>();
        Matcher token = TOKEN.matcher(html);
        int at = 0;
        while (token.find()) {
            text(out, stack, html.substring(at, token.start()));
            at = token.end();
            if (token.group(2) == null) continue;
            String tag = token.group(2).toLowerCase(Locale.ROOT);
            if (!token.group(1).isEmpty()) close(out, stack, tag);
            else open(out, stack, tag, attributes(token.group(3)), EMPTY.contains(tag) || token.group(3).stripTrailing().endsWith("/"), quoted, mention);
        }
        text(out, stack, html.substring(at));
        while (!stack.isEmpty()) finish(out, stack.pop());
        return out.stripped();
    }

    private static void open(RichText.Builder out, ArrayDeque<Open> stack, String tag, Map<String, String> attributes, boolean empty,
            Function<String, Quoted> quoted, Function<String, String> mention) {
        boolean hidden = !stack.isEmpty() && stack.peek().hidden();
        if (hidden && empty) return;
        String type = attributes.getOrDefault("itemtype", "").toLowerCase(Locale.ROOT);
        switch (tag) {
            case "br" -> { out.text.append('\n'); return; }
            case "hr" -> { out.newLine(); return; }
            case "img" -> {
                // Pictures arrive as attachments; an emoji is part of the text.
                if (type.contains("emoji")) out.text.append(attributes.getOrDefault("alt", ""));
                return;
            }
            case "emoji" -> {
                out.text.append(attributes.getOrDefault("alt", ""));
                if (!empty) push(stack, new Open(tag, out.text.length(), null, null, true, null));
                return;
            }
            case "attachment" -> {
                Quoted answer = quoted.apply(attributes.getOrDefault("id", ""));
                if (answer != null) {
                    out.newLine();
                    int start = out.text.length();
                    if (answer.author() != null && !answer.author().isBlank()) out.append(answer.author().strip(), Style.BOLD, null);
                    if (!answer.text().text().isBlank()) out.newLine().text.append(answer.text().text().strip());
                    out.add(start, Style.QUOTE, null).newLine();
                }
                if (!empty) push(stack, new Open(tag, out.text.length(), null, null, true, null));
                return;
            }
            default -> { }
        }
        if (empty) return;
        Style style = null;
        String value = null;
        int[] counter = null;
        boolean block = false;
        boolean conceal = hidden;
        switch (tag) {
            case "b", "strong" -> style = Style.BOLD;
            case "i", "em" -> style = Style.ITALIC;
            case "u", "ins" -> style = Style.UNDERLINE;
            case "s", "strike", "del" -> style = Style.STRIKE;
            case "code" -> style = inside(stack, "pre", "codeblock") ? null : Style.CODE;
            case "h1", "h2", "h3", "h4", "h5", "h6" -> { style = Style.BOLD; block = true; }
            case "pre", "codeblock" -> { style = inside(stack, "pre", "codeblock") ? null : Style.PRE; block = true; }
            case "blockquote" -> { style = Style.QUOTE; block = true; }
            case "a" -> {
                value = RichText.address(HtmlUtils.htmlUnescape(attributes.getOrDefault("href", "")));
                style = value == null ? null : Style.LINK;
            }
            case "at", "span" -> {
                if (tag.equals("at") || type.endsWith("/mention")) {
                    String id = attributes.getOrDefault("itemid", attributes.getOrDefault("id", ""));
                    value = mention.apply(id);
                    if (value == null) value = "";
                    style = Style.MENTION;
                    if (out.text.isEmpty() || out.text.charAt(out.text.length() - 1) != '@') out.text.append('@');
                }
            }
            case "ol" -> { counter = new int[1]; block = true; }
            case "p", "div", "ul", "table", "tr" -> block = true;
            case "td", "th" -> { if (!out.text.isEmpty() && out.text.charAt(out.text.length() - 1) != '\n') out.text.append("\t"); }
            case "li" -> {
                out.newLine();
                Open list = stack.stream().filter(open -> open.tag().equals("ol") || open.tag().equals("ul")).findFirst().orElse(null);
                long depth = stack.stream().filter(open -> open.tag().equals("ol") || open.tag().equals("ul")).count();
                out.text.append("   ".repeat((int) Math.clamp(depth - 1, 0, 8)));
                out.text.append(list != null && list.counter() != null ? ++list.counter()[0] + ". " : "• ");
            }
            case "script", "style", "title", "uriobject", "legacyquote", "swift" -> conceal = true;
            default -> { }
        }
        // A paragraph that opens a list item continues the line of its bullet.
        boolean itemStart = !stack.isEmpty() && stack.peek().tag().equals("li") && stack.peek().start() == out.text.length();
        if (block && !itemStart) out.newLine();
        int start = style == Style.MENTION ? out.text.length() - 1 : out.text.length();
        push(stack, new Open(tag, start, style, value, conceal, counter));
    }

    private static void push(ArrayDeque<Open> stack, Open open) {
        if (stack.size() < MAX_DEPTH) stack.push(open);
    }

    private static boolean inside(ArrayDeque<Open> stack, String... tags) {
        var wanted = java.util.Set.of(tags);
        return stack.stream().anyMatch(open -> wanted.contains(open.tag()));
    }

    private static void close(RichText.Builder out, ArrayDeque<Open> stack, String tag) {
        if (stack.stream().noneMatch(open -> open.tag().equals(tag))) return;
        while (true) {
            Open open = stack.pop();
            finish(out, open);
            if (open.tag().equals(tag)) return;
        }
    }

    private static void finish(RichText.Builder out, Open open) {
        if (open.style() == Style.PRE || open.style() == Style.QUOTE) {
            // Blank lines at the end belong to the markup, not to the block.
            while (out.text.length() > open.start() && out.text.charAt(out.text.length() - 1) == '\n') out.text.setLength(out.text.length() - 1);
        }
        if (open.style() != null) out.add(open.start(), open.style(), open.value());
        switch (open.tag()) {
            case "p", "div", "ul", "ol", "li", "table", "tr", "pre", "codeblock", "blockquote", "h1", "h2", "h3", "h4", "h5", "h6" -> out.newLine();
            default -> { }
        }
    }

    private static void text(RichText.Builder out, ArrayDeque<Open> stack, String raw) {
        if (raw.isEmpty() || !stack.isEmpty() && stack.peek().hidden()) return;
        String value = HtmlUtils.htmlUnescape(raw).replace("\u200b", "").replace("\ufeff", "");
        if (inside(stack, "pre", "codeblock")) {
            out.text.append(value.replace("\r", "").replace('\u00a0', ' '));
            return;
        }
        value = value.replaceAll("[ \\t\\r\\n]+", " ").replace('\u00a0', ' ');
        boolean lineStart = out.text.isEmpty() || Character.isWhitespace(out.text.charAt(out.text.length() - 1));
        out.text.append(lineStart && value.startsWith(" ") && raw.charAt(0) != '\u00a0' && !raw.startsWith("&nbsp;") ? value.substring(1) : value);
    }

    private static Map<String, String> attributes(String source) {
        var result = new HashMap<String, String>();
        Matcher matcher = ATTRIBUTE.matcher(source == null ? "" : source);
        while (matcher.find()) {
            String value = matcher.group(2) != null ? matcher.group(2) : matcher.group(3) != null ? matcher.group(3) : matcher.group(4);
            result.putIfAbsent(matcher.group(1).toLowerCase(Locale.ROOT), HtmlUtils.htmlUnescape(value));
        }
        return result;
    }

    /** Escaped HTML with a fixed set of tags. The mention function returns the complete element of one mention. */
    public static String render(RichText text, java.util.function.BiFunction<String, String, String> mention, String preOpen, String preClose) {
        return text.render(new Markup() {
            private int concealed;

            @Override public String text(String literal) {
                return concealed > 0 ? "" : escape(literal).replaceAll("(?<= ) |^ (?= )", "&nbsp;").replace("\n", "<br>");
            }

            @Override public String open(Style style, String value, String label) {
                return switch (style) {
                    case BOLD -> "<strong>";
                    case ITALIC -> "<em>";
                    case UNDERLINE -> "<u>";
                    case STRIKE -> "<s>";
                    case CODE -> "<code>";
                    case LINK -> "<a href=\"" + escape(value) + "\">";
                    case MENTION -> {
                        String element = value == null ? null : mention.apply(value, label.startsWith("@") ? label.substring(1) : label);
                        if (element == null) yield "";
                        concealed++;
                        yield element;
                    }
                    default -> "";
                };
            }

            @Override public String close(Style style, String value) {
                return switch (style) {
                    case BOLD -> "</strong>";
                    case ITALIC -> "</em>";
                    case UNDERLINE -> "</u>";
                    case STRIKE -> "</s>";
                    case CODE -> "</code>";
                    case LINK -> "</a>";
                    case MENTION -> {
                        concealed = 0;
                        yield "";
                    }
                    default -> "";
                };
            }

            @Override public String pre(String code) { return preOpen + escape(code).replace("\n", "<br>") + preClose; }

            @Override public String lines(String rendered) { return "<p>" + (rendered.isEmpty() ? "&nbsp;" : rendered) + "</p>"; }

            @Override public String quote(String rendered) { return "<blockquote>" + rendered + "</blockquote>"; }

            @Override public boolean blocksOnOwnLines() { return false; }
        });
    }

    public static String escape(String value) { return HtmlUtils.htmlEscape(value, "UTF-8"); }
}
