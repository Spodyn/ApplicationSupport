package com.unifiedsupportinbox.messaging;

import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Formatted message text (DEC-RICH-TEXT-001): plain text plus style ranges. Provider adapters translate their own markup
 * to and from it; a {@link MessageBodyFormat#MARKDOWN} body is its stored form:
 * {@code **bold** _italic_ ++underline++ ~~strike~~ `code`}, a {@code ```} block, {@code > quote},
 * {@code [label](https://…)} and {@code [@name](mention:id)}. A backslash makes a marker literal.
 * The web application parses the same form in {@code lib/domain/rich-text.ts}; both read the shared test vectors.
 */
public record RichText(String text, List<Span> spans) {

    public enum Style { QUOTE, PRE, LINK, MENTION, BOLD, ITALIC, UNDERLINE, STRIKE, CODE }

    /** A half-open range of UTF-16 units. The value is the address of a link or the provider's id of a mention. */
    public record Span(int start, int end, Style style, String value) {
        public Span(int start, int end, Style style) { this(start, end, style, null); }
    }

    /** What an inbound message is stored as. */
    public record Body(String text, MessageBodyFormat format) { }

    /** Provider markup produced by {@link #render}. */
    public interface Markup {
        String text(String literal);
        String open(Style style, String value, String label);
        String close(Style style, String value);
        String pre(String code);
        String quote(String rendered);
        /** The lines between two blocks. */
        default String lines(String rendered) { return rendered; }
        /** Whether blocks need their own lines in the output; HTML blocks bring their own. */
        default boolean blocksOnOwnLines() { return true; }
    }

    private static final Set<Style> BLOCKS = EnumSet.of(Style.QUOTE, Style.PRE);
    private static final Pattern WEB = Pattern.compile("(?i)https?://[^\\s<>\\\\`]+");
    private static final Pattern ADDRESS = Pattern.compile("(?i)(?:https?://|mailto:)[^\\s<>()]{1,2040}");
    private static final Pattern MENTION = Pattern.compile("mention:([A-Za-z0-9%._~*-]{1,1000})");
    private static final Pattern BULLET = Pattern.compile("^([ \\t]*)[-*][ \\t]+");
    private static final Pattern LANGUAGE = Pattern.compile("[A-Za-z0-9+#._-]{1,20}");
    private static final int MAX_SPANS = 2_000;
    private static final String SPECIAL = "\\`*_~+[]>-";

    public RichText {
        Objects.requireNonNull(text, "text");
        int length = text.length();
        spans = spans.stream().filter(span -> span.start() >= 0 && span.end() <= length && span.start() < span.end()).limit(MAX_SPANS).toList();
    }

    public static RichText plain(String text) { return new RichText(text, List.of()); }

    public static RichText of(String body, MessageBodyFormat format) {
        return format == MessageBodyFormat.MARKDOWN ? parse(body) : plain(body);
    }

    /** The words of a stored body without its markers, for rules and other text matching. */
    public static String words(String body, MessageBodyFormat format) {
        return body == null ? null : of(body, format).text();
    }

    /** Text without formatting stays exactly as written. */
    public Body body() {
        // A written web address is recognised by the reader, so it needs no markup.
        List<Span> needed = spans.stream().filter(span -> !bareAddress(span)).toList();
        return needed.isEmpty() ? new Body(text, MessageBodyFormat.PLAIN_TEXT)
                : new Body(new RichText(text, needed).render(new Markdown()), MessageBodyFormat.MARKDOWN);
    }

    private boolean bareAddress(Span span) {
        String words = text.substring(span.start(), span.end());
        if (span.style() != Style.LINK || !words.equals(span.value())) return false;
        Matcher web = WEB.matcher(text).region(span.start(), text.length());
        return web.lookingAt() && trimAddress(web.group()).equals(words);
    }

    /** The form the application stores: plain when nothing in it is formatted. */
    public static Body canonical(String body, MessageBodyFormat format) {
        return format == MessageBodyFormat.MARKDOWN && body != null ? parse(body).body() : new Body(body, format);
    }

    /** Whether both say the same, whatever markup each of them uses. */
    public static boolean sameWords(String left, MessageBodyFormat leftFormat, String right, MessageBodyFormat rightFormat) {
        return left != null && right != null && words(left, leftFormat).strip().equals(words(right, rightFormat).strip());
    }

    /** Joins a quoted message in front of this one. */
    public RichText quoting(String author, String quoted) {
        String name = author == null ? "" : author.replaceAll("\\s+", " ").strip();
        String words = quoted == null ? "" : quoted.strip();
        if (words.length() > 300) words = words.substring(0, words.offsetByCodePoints(0, Math.min(300, words.codePointCount(0, words.length())))) + "…";
        String head = name.isEmpty() ? words : words.isEmpty() ? name : name + "\n" + words;
        if (head.isEmpty()) return this;
        var joined = new ArrayList<Span>();
        joined.add(new Span(0, head.length(), Style.QUOTE));
        if (!name.isEmpty()) joined.add(new Span(0, name.length(), Style.BOLD));
        int shift = head.length() + 1;
        for (Span span : spans) joined.add(new Span(span.start() + shift, span.end() + shift, span.style(), span.value()));
        return new RichText(head + "\n" + text, joined);
    }

    // ---- stored form -> text and ranges ----

    public static RichText parse(String markdown) {
        var out = new Builder();
        String source = markdown.replace("\r\n", "\n");
        String[] lines = source.split("\n", -1);
        boolean first = true;
        for (int index = 0; index < lines.length; index++) {
            String line = lines[index];
            if (!first) out.text.append('\n');
            first = false;
            if (line.startsWith("```")) {
                int end = fenceEnd(lines, index);
                if (end >= 0) {
                    String code = fence(lines, index, end);
                    if (!code.isEmpty()) {
                        int start = out.text.length();
                        out.text.append(code);
                        out.add(start, Style.PRE, null);
                        index = end;
                        continue;
                    }
                }
            }
            if (line.startsWith(">")) {
                int start = out.text.length();
                for (boolean more = false; index < lines.length && lines[index].startsWith(">"); index++, more = true) {
                    if (more) out.text.append('\n');
                    String inner = lines[index].substring(1);
                    line(out, inner.startsWith(" ") ? inner.substring(1) : inner);
                }
                index--;
                out.add(start, Style.QUOTE, null);
                continue;
            }
            line(out, line);
        }
        return out.build();
    }

    private static int fenceEnd(String[] lines, int start) {
        if (lines[start].length() > 6 && lines[start].endsWith("```")) return start;
        for (int index = start + 1; index < lines.length; index++) if (lines[index].stripTrailing().endsWith("```")) return index;
        return -1;
    }

    private static String fence(String[] lines, int start, int end) {
        if (start == end) return lines[start].substring(3, lines[start].length() - 3);
        var code = new ArrayList<String>();
        String opening = lines[start].substring(3);
        if (!opening.isBlank() && !LANGUAGE.matcher(opening.strip()).matches()) code.add(opening);
        for (int index = start + 1; index < end; index++) code.add(lines[index]);
        String closing = lines[end].stripTrailing();
        closing = closing.substring(0, closing.length() - 3);
        if (!closing.isEmpty()) code.add(closing);
        return String.join("\n", code);
    }

    private static void line(Builder out, String line) {
        Matcher bullet = BULLET.matcher(line);
        if (bullet.find()) {
            out.text.append(bullet.group(1)).append("• ");
            line = line.substring(bullet.end());
        }
        inline(out, line, 0, line.length(), true);
    }

    private static void inline(Builder out, String s, int from, int to, boolean links) {
        // A marker without a partner is searched for once per line, which keeps hostile input linear.
        var absent = EnumSet.noneOf(Style.class);
        for (int i = from; i < to; i++) {
            char c = s.charAt(i);
            if (c == '\\' && i + 1 < to && SPECIAL.indexOf(s.charAt(i + 1)) >= 0) {
                out.text.append(s.charAt(++i));
                continue;
            }
            if (c == '`') {
                int end = s.indexOf('`', i + 1);
                if (end > i + 1 && end < to) {
                    int start = out.text.length();
                    out.text.append(s, i + 1, end);
                    out.add(start, Style.CODE, null);
                    i = end;
                    continue;
                }
            }
            if (c == '[' && links) {
                int end = link(out, s, i, to);
                if (end > 0) {
                    i = end;
                    continue;
                }
            }
            if (c == 'h' || c == 'H') {
                Matcher web = WEB.matcher(s).region(i, to);
                if (web.lookingAt()) {
                    String address = trimAddress(web.group());
                    int start = out.text.length();
                    out.text.append(address);
                    if (links) out.add(start, Style.LINK, address);
                    i += address.length() - 1;
                    continue;
                }
            }
            Style style = marker(s, i, to);
            if (style != null && !absent.contains(style)) {
                int length = delimiter(style).length();
                if (opens(s, i, to, style)) {
                    int end = closing(s, i + length, to, style);
                    if (end > 0) {
                        int start = out.text.length();
                        inline(out, s, i + length, end, links);
                        out.add(start, style, null);
                        i = end + length - 1;
                        continue;
                    }
                    absent.add(style);
                }
            }
            out.text.append(c);
        }
    }

    private static Style marker(String s, int i, int to) {
        char c = s.charAt(i);
        if (c == '_') return Style.ITALIC;
        if (i + 1 >= to || s.charAt(i + 1) != c) return null;
        return switch (c) {
            case '*' -> Style.BOLD;
            case '~' -> Style.STRIKE;
            case '+' -> Style.UNDERLINE;
            default -> null;
        };
    }

    private static String delimiter(Style style) {
        return switch (style) {
            case BOLD -> "**";
            case STRIKE -> "~~";
            case UNDERLINE -> "++";
            default -> "_";
        };
    }

    /** Italic and underline never start or end inside a word, so snake_case and C++ stay as written. */
    private static boolean wordBound(Style style) { return style == Style.ITALIC || style == Style.UNDERLINE; }

    private static boolean opens(String s, int i, int to, Style style) {
        int next = i + delimiter(style).length();
        if (next >= to || Character.isWhitespace(s.charAt(next))) return false;
        return !wordBound(style) || i == 0 || !Character.isLetterOrDigit(s.charAt(i - 1));
    }

    private static int closing(String s, int from, int to, Style style) {
        String delimiter = delimiter(style);
        for (int j = from; j + delimiter.length() <= to; j++) {
            char c = s.charAt(j);
            if (c == '\\') { j++; continue; }
            if (c == '`') {
                int end = s.indexOf('`', j + 1);
                if (end > 0 && end < to) { j = end; continue; }
            }
            if (c == ']' && j + 1 < to && s.charAt(j + 1) == '(') {
                int end = s.indexOf(')', j);
                if (end > 0 && end < to) { j = end; continue; }
            }
            if (c == 'h' || c == 'H') {
                Matcher web = WEB.matcher(s).region(j, to);
                if (web.lookingAt()) { j += trimAddress(web.group()).length() - 1; continue; }
            }
            if (j == from || !s.startsWith(delimiter, j) || Character.isWhitespace(s.charAt(j - 1))) continue;
            int after = j + delimiter.length();
            if (wordBound(style) && after < s.length() && Character.isLetterOrDigit(s.charAt(after))) continue;
            return j;
        }
        return -1;
    }

    /** Index of the closing parenthesis, or -1 when this is not a link the application may show. */
    private static int link(Builder out, String s, int open, int to) {
        int close = -1;
        for (int j = open + 1; j < to; j++) {
            if (s.charAt(j) == '\\') { j++; continue; }
            if (s.charAt(j) == ']') { close = j; break; }
        }
        if (close <= open + 1 || close + 1 >= to || s.charAt(close + 1) != '(') return -1;
        int end = s.indexOf(')', close);
        if (end < 0 || end >= to) return -1;
        String target = s.substring(close + 2, end);
        Matcher mention = MENTION.matcher(target);
        boolean mentioned = mention.matches();
        if (!mentioned && !ADDRESS.matcher(target).matches()) return -1;
        int start = out.text.length();
        inline(out, s, open + 1, close, false);
        out.add(start, mentioned ? Style.MENTION : Style.LINK, mentioned ? decode(mention.group(1)) : target);
        return end;
    }

    /** Punctuation after a pasted address belongs to the sentence. */
    private static String trimAddress(String address) {
        int end = address.length();
        while (end > 8 && ".,;:!?)]}'\"*_~`".indexOf(address.charAt(end - 1)) >= 0) end--;
        return address.substring(0, end);
    }

    /** An address that survives the stored form, or null when it is not a web or e-mail address. */
    public static String address(String value) {
        if (value == null) return null;
        String safe = value.strip().replace("(", "%28").replace(")", "%29");
        return ADDRESS.matcher(safe).matches() ? safe : null;
    }

    // ---- text and ranges -> provider markup ----

    /** A block of the message, or the lines between two blocks when the kind is null. */
    private record Section(Style kind, int start, int end) { }

    private List<Section> sections() {
        var result = new ArrayList<Section>();
        int at = 0;
        for (Span span : spans.stream().filter(span -> BLOCKS.contains(span.style()))
                .sorted(Comparator.comparingInt(Span::start).thenComparing(span -> span.style() == Style.PRE ? 0 : 1)).toList()) {
            int start = Math.max(span.start(), at);
            int end = span.end();
            while (start < end && text.charAt(start) == '\n') start++;
            while (end > start && text.charAt(end - 1) == '\n') end--;
            if (start >= end) continue;
            // The line break in front of a block belongs to the block.
            if (start > at) result.add(new Section(null, at, text.charAt(start - 1) == '\n' ? start - 1 : start));
            result.add(new Section(span.style(), start, end));
            at = end < text.length() && text.charAt(end) == '\n' ? end + 1 : end;
        }
        if (at < text.length()) result.add(new Section(null, at, text.length()));
        return result;
    }

    public String render(Markup markup) {
        List<Section> sections = sections();
        List<Span> inline = inlineSpans(sections);
        var out = new ArrayList<String>();
        for (Section section : sections) {
            if (section.kind() == Style.PRE) out.add(markup.pre(text.substring(section.start(), section.end())));
            else {
                String rendered = renderInline(section.start(), section.end(), inline, markup);
                out.add(section.kind() == null ? markup.lines(rendered) : markup.quote(rendered));
            }
        }
        return String.join(markup.blocksOnOwnLines() ? "\n" : "", out);
    }

    /** Words that share the same styles; the value belongs to a link or a mention. */
    public record Piece(String text, Set<Style> styles, String value) { }

    /** A quote, a code block or, without a kind, ordinary lines. */
    public record Block(Style kind, List<Piece> pieces) { }

    /** The message for a provider that takes a structure instead of markup. */
    public List<Block> blocks() {
        List<Section> sections = sections();
        List<Span> inline = inlineSpans(sections);
        return sections.stream().map(section -> new Block(section.kind(), section.kind() == Style.PRE
                ? List.of(new Piece(text.substring(section.start(), section.end()), Set.of(), null))
                : pieces(section.start(), section.end(), inline))).toList();
    }

    private List<Piece> pieces(int from, int to, List<Span> inline) {
        var result = new ArrayList<Piece>();
        int at = from;
        for (int cut : cuts(from, to, inline)) {
            if (cut <= at) continue;
            List<Span> active = active(at, cut, inline);
            var styles = EnumSet.noneOf(Style.class);
            active.forEach(span -> styles.add(span.style()));
            result.add(new Piece(text.substring(at, cut), styles, active.stream().filter(RichText::linked).map(Span::value).findFirst().orElse(null)));
            at = cut;
        }
        return result;
    }

    private static java.util.SortedSet<Integer> cuts(int from, int to, List<Span> inline) {
        var cuts = new java.util.TreeSet<Integer>(List.of(from, to));
        for (Span span : inline) {
            if (span.start() >= to || span.end() <= from) continue;
            cuts.add(Math.max(from, span.start()));
            cuts.add(Math.min(to, span.end()));
        }
        return cuts;
    }

    /** The ranges covering this part, widest first and each style once. */
    private static List<Span> active(int start, int end, List<Span> inline) {
        var active = new ArrayList<Span>();
        for (Span span : inline.stream().filter(span -> span.start() <= start && span.end() >= end)
                .sorted(Comparator.comparingInt((Span span) -> -span.end()).thenComparingInt(Span::start).thenComparing(Span::style)).toList()) {
            if (active.stream().noneMatch(other -> other.style() == span.style() || linked(other) && linked(span))) active.add(span);
        }
        // Code shows its characters literally, so it must be the innermost style.
        active.sort(Comparator.comparing(span -> span.style() == Style.CODE));
        return active;
    }

    /** Inline ranges per line, without outer spaces, so that every marker touches a word. */
    private List<Span> inlineSpans(List<Section> sections) {
        var result = new ArrayList<Span>();
        for (Span span : spans) {
            if (BLOCKS.contains(span.style())) continue;
            int start = span.start();
            while (start < span.end()) {
                int newline = text.indexOf('\n', start);
                int end = newline < 0 || newline > span.end() ? span.end() : newline;
                int from = start;
                int until = end;
                if (span.style() != Style.CODE) {
                    while (from < until && Character.isWhitespace(text.charAt(from))) from++;
                    while (until > from && Character.isWhitespace(text.charAt(until - 1))) until--;
                }
                int first = from;
                int last = until;
                boolean code = sections.stream().anyMatch(block -> block.kind() == Style.PRE && block.start() < last && block.end() > first);
                boolean insideWord = wordBound(span.style()) && (from > 0 && Character.isLetterOrDigit(text.charAt(from - 1))
                        || until < text.length() && Character.isLetterOrDigit(text.charAt(until)));
                if (from < until && !code && !insideWord) result.add(new Span(from, until, span.style(), span.value()));
                start = end + 1;
            }
        }
        return nested(result);
    }

    /** Splits ranges that only partly overlap, because markers can be nested but not crossed. */
    private List<Span> nested(List<Span> spans) {
        var pending = new java.util.PriorityQueue<Span>(Comparator.comparingInt(Span::start)
                .thenComparing(Comparator.comparingInt(Span::end).reversed()).thenComparing(Span::style));
        pending.addAll(spans);
        var result = new ArrayList<Span>();
        var open = new java.util.ArrayDeque<Span>();
        while (!pending.isEmpty()) {
            Span span = pending.poll();
            while (!open.isEmpty() && open.getLast().end() <= span.start()) open.removeLast();
            int limit = open.isEmpty() ? span.end() : open.getLast().end();
            if (span.end() > limit) {
                int rest = limit;
                while (rest < span.end() && Character.isWhitespace(text.charAt(rest))) rest++;
                if (rest < span.end() && !linked(span)) pending.add(new Span(rest, span.end(), span.style(), span.value()));
                int cut = limit;
                while (cut > span.start() && Character.isWhitespace(text.charAt(cut - 1))) cut--;
                if (cut == span.start()) continue;
                span = new Span(span.start(), cut, span.style(), span.value());
            }
            result.add(span);
            open.addLast(span);
        }
        return result;
    }

    private String renderInline(int from, int to, List<Span> inline, Markup markup) {
        var out = new StringBuilder();
        var stack = new java.util.ArrayDeque<Span>();
        int at = from;
        for (int cut : cuts(from, to, inline)) {
            if (cut > at) {
                List<Span> active = active(at, cut, inline);
                while (!active.containsAll(stack) || !prefix(stack, active)) out.append(close(stack.removeLast(), markup));
                for (Span span : active) {
                    if (stack.contains(span)) continue;
                    out.append(markup.open(span.style(), span.value(), text.substring(span.start(), span.end())));
                    stack.addLast(span);
                }
                String literal = text.substring(at, cut);
                out.append(stack.stream().anyMatch(span -> span.style() == Style.CODE) && markup instanceof Markdown
                        ? literal.replace('`', '\'') : at == from || text.charAt(at - 1) == '\n'
                                ? lineStart(literal, markup) : markup.text(literal));
            }
            at = cut;
        }
        while (!stack.isEmpty()) out.append(close(stack.removeLast(), markup));
        return out.toString();
    }

    private static boolean linked(Span span) { return span.style() == Style.LINK || span.style() == Style.MENTION; }

    private static String close(Span span, Markup markup) { return markup.close(span.style(), span.value()); }

    private static boolean prefix(java.util.ArrayDeque<Span> stack, List<Span> active) {
        int index = 0;
        for (Span span : stack) if (index >= active.size() || !active.get(index++).equals(span)) return false;
        return true;
    }

    private static String lineStart(String literal, Markup markup) {
        return markup instanceof Markdown markdown ? markdown.literal(literal, true) : markup.text(literal);
    }

    /** The stored form. */
    private static final class Markdown implements Markup {
        @Override public String text(String literal) { return literal(literal, false); }

        String literal(String literal, boolean atLineStart) {
            var out = new StringBuilder(literal.length() + 8);
            boolean start = atLineStart;
            for (int i = 0; i < literal.length(); i++) {
                char c = literal.charAt(i);
                if (c == 'h' || c == 'H') {
                    Matcher web = WEB.matcher(literal).region(i, literal.length());
                    if (web.lookingAt()) {
                        String address = trimAddress(web.group());
                        if (address.indexOf('[') < 0 && address.indexOf(']') < 0) {
                            out.append(address);
                            i += address.length() - 1;
                            start = false;
                            continue;
                        }
                    }
                }
                boolean marker = switch (c) {
                    case '\\', '`', '[', ']' -> true;
                    case '*', '~', '+' -> same(literal, i, c) || c == '*' && start && spaceAfter(literal, i);
                    case '_' -> i == 0 || i + 1 == literal.length() || !Character.isLetterOrDigit(literal.charAt(i - 1))
                            || !Character.isLetterOrDigit(literal.charAt(i + 1));
                    case '>' -> start;
                    case '-' -> start && spaceAfter(literal, i);
                    default -> false;
                };
                if (marker) out.append('\\');
                out.append(c);
                start = c == '\n' || start && (c == ' ' || c == '\t');
            }
            return out.toString();
        }

        private static boolean same(String s, int i, char c) {
            // A single marker at the edge can meet another one in the neighbouring range.
            return i == 0 || i + 1 == s.length() || s.charAt(i - 1) == c || s.charAt(i + 1) == c;
        }

        private static boolean spaceAfter(String s, int i) { return i + 1 < s.length() && Character.isWhitespace(s.charAt(i + 1)); }

        @Override public String open(Style style, String value, String label) {
            return switch (style) {
                case BOLD, STRIKE, UNDERLINE, ITALIC -> delimiter(style);
                case CODE -> "`";
                case LINK, MENTION -> "[";
                default -> "";
            };
        }

        @Override public String close(Style style, String value) {
            return switch (style) {
                case BOLD, STRIKE, UNDERLINE, ITALIC -> delimiter(style);
                case CODE -> "`";
                case LINK -> "](" + value + ")";
                case MENTION -> "](mention:" + (value == null || value.isBlank() ? "-" : encode(value)) + ")";
                default -> "";
            };
        }

        @Override public String pre(String code) { return "```\n" + code.replace("```", "'''") + "\n```"; }

        @Override public String quote(String rendered) { return "> " + rendered.replace("\n", "\n> "); }
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
    }

    private static String decode(String value) {
        try {
            return URLDecoder.decode(value, StandardCharsets.UTF_8);
        } catch (IllegalArgumentException malformed) {
            return value;
        }
    }

    /** Collects text and ranges while an adapter walks its own markup. */
    public static final class Builder {
        public final StringBuilder text = new StringBuilder();
        private final List<Span> spans = new ArrayList<>();

        /** Marks everything appended since {@code start}. */
        public Builder add(int start, Style style, String value) {
            if (text.length() > start) spans.add(new Span(start, text.length(), style, value));
            return this;
        }

        public Builder append(String value, Style style, String target) {
            int start = text.length();
            text.append(value);
            return add(start, style, target);
        }

        /** Starts a new line unless the text is already at one. */
        public Builder newLine() {
            if (!text.isEmpty() && text.charAt(text.length() - 1) != '\n') text.append('\n');
            return this;
        }

        public RichText build() { return new RichText(text.toString(), List.copyOf(spans)); }

        /** The text without outer blank space, with the ranges moved accordingly. */
        public RichText stripped() {
            String all = text.toString();
            int start = 0;
            int end = all.length();
            while (start < end && Character.isWhitespace(all.charAt(start))) start++;
            while (end > start && Character.isWhitespace(all.charAt(end - 1))) end--;
            var moved = new ArrayList<Span>();
            for (Span span : spans) {
                int from = Math.max(span.start(), start) - start;
                int until = Math.min(span.end(), end) - start;
                if (from < until) moved.add(new Span(from, until, span.style(), span.value()));
            }
            return new RichText(all.substring(start, end), moved);
        }
    }
}
