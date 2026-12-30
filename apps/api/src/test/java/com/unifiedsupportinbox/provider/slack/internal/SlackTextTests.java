package com.unifiedsupportinbox.provider.slack.internal;

import static org.assertj.core.api.Assertions.assertThat;

import com.unifiedsupportinbox.messaging.RichText;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

class SlackTextTests {

    private final ObjectMapper json = new ObjectMapper();
    private final Map<String, String> names = Map.of("U123", "Jan Kowalski", "!subteam^S1", "wsparcie");

    @Test
    void richTextBlocksKeepEveryStyle() throws Exception {
        var message = json.readTree("""
                {"text":"fallback <#C1|pomoc>","blocks":[{"type":"rich_text","elements":[
                  {"type":"rich_text_section","elements":[
                    {"type":"text","text":"bold","style":{"bold":true}},{"type":"text","text":" "},
                    {"type":"text","text":"gone","style":{"strike":true,"italic":true}},{"type":"text","text":" 2*3*4 "},
                    {"type":"user","user_id":"U123"},{"type":"text","text":" "},{"type":"usergroup","usergroup_id":"S1"},
                    {"type":"text","text":" "},{"type":"broadcast","range":"here"},{"type":"text","text":" "},
                    {"type":"channel","channel_id":"C1"},{"type":"emoji","name":"eyes","unicode":"1f440"},
                    {"type":"link","url":"https://example.test/a","text":"docs"}]},
                  {"type":"rich_text_list","style":"bullet","indent":0,"elements":[{"type":"rich_text_section","elements":[{"type":"text","text":"one"}]}]},
                  {"type":"rich_text_list","style":"ordered","indent":1,"elements":[{"type":"rich_text_section","elements":[{"type":"text","text":"two"}]}]},
                  {"type":"rich_text_quote","elements":[{"type":"text","text":"said\\nso"}]},
                  {"type":"rich_text_preformatted","elements":[{"type":"text","text":"a *b*\\n c"}]}]}]}
                """);
        assertThat(SlackText.readable(message, message.path("text").asText(), this::name).body().text()).isEqualTo("""
                **bold** _~~gone~~_ 2*3*4 [@Jan Kowalski](mention:U123) [@wsparcie](mention:%21subteam%5ES1) [@here](mention:%21here) \
                [#pomoc](mention:%23C1)👀[docs](https://example.test/a)
                • one
                   1. two
                > said
                > so
                ```
                a *b*
                 c
                ```""");
    }

    @Test
    void markupWithoutBlocksIsReadToo() {
        assertThat(SlackText.mrkdwn("*bold* _it_ ~st~ `c*d*` 2*3*4 a_b_c &lt;x&gt;\n&gt; said\nend ```x *y*```", this::name).body().text())
                .isEqualTo("**bold** _it_ ~~st~~ `c*d*` 2*3*4 a_b_c <x>\n> said\nend \n```\nx *y*\n```");
    }

    @Test
    void sendsBlocksWithRealMentionsAndEscapedFallback() {
        RichText message = RichText.parse("**Hi** [@Jan](mention:U123) [@here](mention:%21here) a < b & [docs](https://example.test/?a=1&b=2)\n> q\n```\n*x*\n```");
        assertThat(SlackText.mrkdwn(message)).isEqualTo(
                "*Hi* <@U123> <!here> a &lt; b &amp; <https://example.test/?a=1&amp;b=2|docs>\n> q\n```\n*x*\n```");
        assertThat(json.valueToTree(SlackText.blocks(message)).toString())
                .contains("\"text\":\"Hi\"").contains("\"style\":{\"bold\":true}")
                .contains("\"user_id\":\"U123\"").contains("\"range\":\"here\"")
                .contains("rich_text_quote").contains("rich_text_preformatted");
    }

    @Test
    void foreignMentionIdsAreSentAsText() {
        assertThat(SlackText.mrkdwn(RichText.parse("[@Ada](mention:29%3Aabc)"))).isEqualTo("@Ada");
    }

    private Optional<String> name(String id) { return Optional.ofNullable(names.get(id)); }
}
