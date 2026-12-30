package com.unifiedsupportinbox.provider.internal;

import static org.assertj.core.api.Assertions.assertThat;

import com.unifiedsupportinbox.messaging.RichText;
import java.util.Map;
import org.junit.jupiter.api.Test;

class HtmlRichTextTests {

    @Test
    void teamsFormattingIsKept() {
        assertThat(body("<p>Hi <strong>bold</strong>, <i>italic</i>, <u>under</u>, <s>gone</s> &amp; <code>x &lt; y</code></p>\n<p>next</p>"))
                .isEqualTo("Hi **bold**, _italic_, ++under++, ~~gone~~ & `x < y`\nnext");
        assertThat(body("<ul><li>one</li><li>two<ol><li>deep</li></ol></li></ul><ol><li><p>first</p></li><li>second</li></ol>"))
                .isEqualTo("• one\n• two\n   1. deep\n1. first\n2. second");
        assertThat(body("<p>a</p><pre><code>if (x) {<br>  y\n}</code></pre><p>b</p>")).isEqualTo("a\n```\nif (x) {\n  y\n}\n```\nb");
        assertThat(body("<a href=\"https://example.test/?a=1&amp;b=2\">docs</a> <a href=\"javascript:alert(1)\">bad</a>"))
                .isEqualTo("[docs](https://example.test/?a=1&b=2) bad");
    }

    @Test
    void repliesAndMentionsAreRecognisable() {
        assertThat(body("<blockquote itemscope itemtype=\"http://schema.skype.com/Reply\" itemid=\"17\"><strong itemprop=\"mri\" itemid=\"8:x\">Ada</strong>"
                + "<span itemprop=\"time\" itemid=\"17\"></span><p itemprop=\"preview\">is it ready?</p></blockquote><p>yes</p>"))
                .isEqualTo("> **Ada**\n> is it ready?\nyes");
        assertThat(HtmlRichText.parse("<p><span itemtype=\"http://schema.skype.com/Mention\" itemid=\"0\">Ada B</span>&nbsp;look</p>",
                id -> null, Map.of("0", "8:live:ada")::get).body().text()).isEqualTo("[@Ada B](mention:8%3Alive%3Aada) look");
        assertThat(HtmlRichText.parse("<attachment id=\"5\"></attachment><p>yes</p>",
                id -> new HtmlRichText.Quoted("Ada", RichText.plain("ready?")), id -> null).body().text()).isEqualTo("> **Ada**\n> ready?\nyes");
    }

    @Test
    void executableMarkupNeverSurvives() {
        assertThat(body("<script>alert(1)</script><img src=x onerror=alert(1)><style>x</style>ok<b onclick=\"x()\">!</b>")).isEqualTo("ok**!**");
        assertThat(HtmlRichText.render(RichText.parse("**<script>** [a\"b](https://example.test/\"x)"), (id, name) -> null, "<pre>", "</pre>"))
                .doesNotContain("<script>").contains("<strong>&lt;script&gt;</strong>");
    }

    @Test
    void sendsParagraphsBlocksAndMentions() {
        assertThat(HtmlRichText.render(RichText.parse("**Hi** [@Ada](mention:a1)\n> q\n> r\n```\na\n  b\n```\nend"),
                (id, name) -> "<at id=\"" + id + "\">" + name + "</at>", "<pre>", "</pre>"))
                .isEqualTo("<p><strong>Hi</strong> <at id=\"a1\">Ada</at></p><blockquote>q<br>r</blockquote><pre>a<br>  b</pre><p>end</p>");
    }

    private static String body(String html) { return HtmlRichText.parse(html).body().text(); }
}
