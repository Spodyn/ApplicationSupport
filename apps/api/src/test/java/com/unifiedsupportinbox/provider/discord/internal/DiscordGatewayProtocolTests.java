package com.unifiedsupportinbox.provider.discord.internal;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

class DiscordGatewayProtocolTests {

    private static final ObjectMapper JSON = new ObjectMapper();

    @Test
    void identifyRequestsOnlyTheIntentsUsiNeedsAndResumeCarriesTheLastSequence() {
        JsonNode identify = JSON.readTree(DiscordGatewayProtocol.identify(JSON, "token"));
        assertThat(identify.path("op").asInt()).isEqualTo(2);
        assertThat(identify.path("d").path("intents").asInt()).isEqualTo(1 + 512 + 32768);
        JsonNode resume = JSON.readTree(DiscordGatewayProtocol.resume(JSON, "token", "session", 42L));
        assertThat(resume.path("op").asInt()).isEqualTo(6);
        assertThat(resume.path("d").path("seq").asLong()).isEqualTo(42);
        assertThat(JSON.readTree(DiscordGatewayProtocol.heartbeat(JSON, null)).path("d").isNull()).isTrue();
        var frame = DiscordGatewayProtocol.parse(JSON, "{\"op\":0,\"s\":7,\"t\":\"MESSAGE_CREATE\",\"d\":{}}");
        assertThat(frame.sequence()).isEqualTo(7);
        assertThat(frame.type()).isEqualTo("MESSAGE_CREATE");
    }

    @Test
    void refusedTokensAndDisabledIntentsStopReconnectingWithAStableCode() {
        assertThat(DiscordGatewayProtocol.fatal(4004)).isTrue();
        assertThat(DiscordGatewayProtocol.closeError(4004)).isEqualTo("DISCORD_TOKEN_INVALID");
        assertThat(DiscordGatewayProtocol.closeError(4014)).isEqualTo("DISCORD_MESSAGE_CONTENT_INTENT_DISABLED");
        assertThat(DiscordGatewayProtocol.fatal(1006)).isFalse();
        assertThat(DiscordGatewayProtocol.resumable(1006)).isTrue();
        assertThat(DiscordGatewayProtocol.resumable(4009)).isFalse();
    }

    @Test
    void onlyPeopleWritingBecomeMessagesAndAttachmentsAreMarked() {
        var message = DiscordGatewayProtocol.message(JSON.readTree("""
                {"id":"444444444444444441","channel_id":"333333333333333333","guild_id":"111111111111111111","type":19,
                 "content":"Proszę o pomoc","timestamp":"2026-12-04T10:00:00.000000+00:00",
                 "author":{"id":"555555555555555555","username":"k","global_name":"Kasia"},"member":{"nick":"Kasia z ACME"},
                 "message_reference":{"message_id":"444444444444444440"},"attachments":[{"id":"1"}]}
                """));
        assertThat(message.authorName()).isEqualTo("Kasia z ACME");
        assertThat(message.referencedMessageId()).isEqualTo("444444444444444440");
        assertThat(message.content()).isEqualTo("Proszę o pomoc\n[Attachment — attachments are not imported from Discord]");

        assertThat(DiscordGatewayProtocol.message(JSON.readTree("""
                {"id":"444444444444444441","channel_id":"333333333333333333","guild_id":"111111111111111111","type":0,
                 "content":"bot","author":{"id":"555555555555555555","bot":true},"attachments":[]}
                """))).isNull();
        assertThat(DiscordGatewayProtocol.message(JSON.readTree("""
                {"id":"444444444444444441","channel_id":"333333333333333333","guild_id":"111111111111111111","type":7,
                 "content":"","author":{"id":"555555555555555555"},"attachments":[]}
                """))).as("a member-join system message is not a Case message").isNull();
    }

    @Test
    void threadsAndTextChannelsAreRecognized() {
        assertThat(DiscordGatewayProtocol.threads("GUILD_CREATE", JSON.readTree("""
                {"threads":[{"id":"444444444444444441","parent_id":"333333333333333333","type":11},{"id":"1","parent_id":"2","type":11}]}
                """))).containsExactly(new DiscordGatewayProtocol.Thread("444444444444444441", "333333333333333333"));
        assertThat(DiscordGatewayProtocol.textChannels(JSON.readTree("""
                [{"id":"333333333333333333","type":0,"name":"wsparcie"},{"id":"333333333333333334","type":2,"name":"voice"},
                 {"id":"333333333333333335","type":5,"name":"ogłoszenia"}]
                """))).extracting(DiscordGatewayProtocol.TextChannel::name).containsExactly("#wsparcie", "#ogłoszenia");
    }
}
