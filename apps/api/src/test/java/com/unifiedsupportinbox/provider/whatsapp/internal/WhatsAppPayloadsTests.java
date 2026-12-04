package com.unifiedsupportinbox.provider.whatsapp.internal;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

class WhatsAppPayloadsTests {

    private static final ObjectMapper JSON = new ObjectMapper();

    @Test
    void customerMessagesAreNormalizedAndStatusesOrReactionsAreDropped() {
        var messages = WhatsAppPayloads.messages(JSON.readTree("""
                {"object":"whatsapp_business_account","entry":[{"id":"waba","changes":[{"field":"messages","value":{
                  "metadata":{"phone_number_id":"1234567890123"},
                  "contacts":[{"profile":{"name":"Kasia"},"wa_id":"48555123456"}],
                  "messages":[
                    {"from":"48555123456","id":"wamid.1","timestamp":"1764842400","type":"text","text":{"body":" Cześć \\u0007"},
                     "context":{"id":"wamid.0"}},
                    {"from":"48555123456","id":"wamid.2","timestamp":"1764842401","type":"document",
                     "document":{"filename":"faktura.pdf","caption":"w załączniku"}},
                    {"from":"48555123456","id":"wamid.3","timestamp":"1764842402","type":"reaction","reaction":{"emoji":"👍"}},
                    {"from":"48555123456","id":"wamid.4","timestamp":"1764842403","type":"interactive",
                     "interactive":{"type":"button_reply","button_reply":{"id":"b1","title":"Tak"}}}
                  ],
                  "statuses":[{"id":"wamid.9","status":"read"}]}}]}]}
                """));
        assertThat(messages).hasSize(3);
        assertThat(messages.get(0).body()).isEqualTo("Cześć");
        assertThat(messages.get(0).profileName()).isEqualTo("Kasia");
        assertThat(messages.get(0).contextMessageId()).isEqualTo("wamid.0");
        assertThat(messages.get(0).sentAt().getEpochSecond()).isEqualTo(1764842400L);
        assertThat(messages.get(1).body()).isEqualTo("[Document: faktura.pdf — attachments are not imported from WhatsApp]\nw załączniku");
        assertThat(messages.get(2).body()).isEqualTo("Tak");
    }

    @Test
    void otherWebhookObjectsAndMalformedSendersAreIgnored() {
        assertThat(WhatsAppPayloads.messages(JSON.readTree("{\"object\":\"page\",\"entry\":[]}"))).isEmpty();
        assertThat(WhatsAppPayloads.messages(JSON.readTree("""
                {"object":"whatsapp_business_account","entry":[{"changes":[{"field":"messages","value":{
                  "metadata":{"phone_number_id":"1234567890123"},
                  "messages":[{"from":"not-a-number","id":"wamid.1","type":"text","text":{"body":"x"}}]}}]}]}
                """))).isEmpty();
    }
}
