package com.unifiedsupportinbox.provider.telegram.internal;

import static org.assertj.core.api.Assertions.assertThat;

import com.unifiedsupportinbox.messaging.RichText;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

class TelegramTextTests {

    private final ObjectMapper json = new ObjectMapper();

    @Test
    void entitiesBecomeFormattingAndTheAnsweredMessageAQuote() throws Exception {
        var message = json.readTree("""
                {"message_id":2,"chat":{"id":5},"text":"👋 bold @ada site",
                 "entities":[{"type":"bold","offset":3,"length":4},{"type":"mention","offset":8,"length":4},
                             {"type":"text_link","offset":13,"length":4,"url":"https://example.test/"}],
                 "reply_to_message":{"message_id":1,"chat":{"id":5},"from":{"first_name":"Ada"},"text":"ready?"}}
                """);
        var envelope = json.createObjectNode();
        TelegramText.copyFormatting(message, envelope);
        assertThat(TelegramText.body(envelope, message.path("text").asText()).text())
                .isEqualTo("> **Ada**\n> ready?\n👋 **bold** [@ada](mention:%40ada) [site](https://example.test/)");
        var elsewhere = json.createObjectNode();
        TelegramText.copyFormatting(json.readTree("""
                {"chat":{"id":5},"text":"x","reply_to_message":{"chat":{"id":6},"text":"other chat"}}"""), elsewhere);
        assertThat(elsewhere.has("quote")).isFalse();
    }

    @Test
    void accountEntitiesUseTheSameShape() throws Exception {
        var target = json.createArrayNode();
        TelegramText.copyTdlib(json.readTree("""
                [{"offset":0,"length":3,"type":{"@type":"textEntityTypeStrikethrough"}},
                 {"offset":4,"length":3,"type":{"@type":"textEntityTypeMentionName","user_id":77}}]"""), target);
        assertThat(TelegramText.read("abc Ada", target).body().text()).isEqualTo("~~abc~~ [Ada](mention:77)");
    }

    @Test
    void longMessagesKeepFormattingInEveryPart() {
        var rich = RichText.parse("**abcdef** [@Ada](mention:77) `x`");
        var entities = json.createArrayNode();
        TelegramText.botEntities(TelegramText.part(rich, 3, rich.text().length()), entities);
        assertThat(entities.toString()).contains("{\"type\":\"bold\",\"offset\":0,\"length\":3}")
                .contains("\"type\":\"text_mention\"").contains("{\"type\":\"code\",\"offset\":9,\"length\":1}");
    }
}
