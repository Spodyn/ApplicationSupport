package com.unifiedsupportinbox.provider.slack.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.unifiedsupportinbox.integration.IntegrationProvider;
import com.unifiedsupportinbox.integration.ProviderIntegrationCredentialLookup;
import com.unifiedsupportinbox.integration.ProviderIntegrationCredentialLookup.CredentialReference;
import com.unifiedsupportinbox.provider.internal.ConfiguredProviderSecretResolver;
import com.unifiedsupportinbox.provider.slack.internal.SlackInboundEventHandler.SlackInboundEvent;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

class SlackReadableMentionsTests {

    private final ObjectMapper json = new ObjectMapper();
    private final UUID integrationId = UUID.randomUUID();
    private final ProviderIntegrationCredentialLookup integrations = mock(ProviderIntegrationCredentialLookup.class);
    private final ConfiguredProviderSecretResolver secrets = mock(ConfiguredProviderSecretResolver.class);
    private final SlackUserLookupClient lookup = mock(SlackUserLookupClient.class);
    private final SlackUserDirectory directory = new SlackUserDirectory(integrations, secrets, lookup, true,
            Clock.fixed(Instant.parse("2026-12-03T10:00:00Z"), ZoneOffset.UTC));

    @Test
    void slackMarkupBecomesReadableText() {
        assertThat(SlackText.mrkdwn(
                "<@U1> see <#C9|support-test> <!here> <https://example.test/a?b=1|docs> <https://example.test> "
                        + "<mailto:a@example.test|a@example.test> <@U2|legacy> <!subteam^S1|@team> &lt;tag&gt; &amp;",
                id -> id.equals("U1") ? Optional.of("Jan Kowalski") : Optional.empty()).body().text())
                .isEqualTo("[@Jan Kowalski](mention:U1) see [#support-test](mention:%23C9) [@here](mention:%21here) "
                        + "[docs](https://example.test/a?b=1) https://example.test "
                        + "[a@example.test](mailto:a@example.test) [@legacy](mention:U2) [@team](mention:%21subteam%5ES1) <tag> &");
        assertThat(SlackText.mrkdwn("<https://example.test/wiki/A_(b)|wiki> <https://example.test/x|a]b>",
                id -> Optional.empty()).body().text())
                .isEqualTo("[wiki](https://example.test/wiki/A_%28b%29) [a\\]b](https://example.test/x)");
        assertThat(SlackText.mrkdwn("<@U0C7NPD2HS4> hi", id -> Optional.empty()).text()).isEqualTo("@U0C7NPD2HS4 hi");
    }

    @Test
    void mentionsAndMissingAuthorProfilesUseDirectoryNamesResolvedBeforeTheTransaction() throws Exception {
        stubToken();
        when(lookup.displayName(any(), eq("UAUTHOR1"))).thenReturn(Optional.of("Jan Kowalski"));
        when(lookup.displayName(any(), eq("UMENTION1"))).thenReturn(Optional.of("Damian Gorsky"));
        SlackInboundEvent inbound = inbound("""
                {"type":"event_callback","event_id":"Ev-mention",
                 "event":{"type":"message","channel":"C-support","channel_type":"channel",
                          "user":"UAUTHOR1","text":"<@UMENTION1> please look","ts":"1720000000.123456"}}
                """);

        directory.prefetch(integrationId, inbound.event());
        directory.prefetch(integrationId, inbound.event());
        var command = ((SlackNormalizer.Accepted) new SlackNormalizer(directory).normalize(inbound, UUID.randomUUID())).command();

        assertThat(command.body()).isEqualTo("[@Damian Gorsky](mention:UMENTION1) please look");
        assertThat(command.authorName()).isEqualTo("Jan Kowalski");
        verify(lookup, times(1)).displayName(any(), eq("UAUTHOR1"));
        verify(lookup, times(1)).displayName(any(), eq("UMENTION1"));
    }

    @Test
    void lookupFailureOrDisabledDirectoryKeepsRawIdentifiersWithoutBlockingIngestion() throws Exception {
        stubToken();
        when(lookup.displayName(any(), any())).thenThrow(new IllegalStateException("network"));
        JsonNode event = json.readTree("""
                {"type":"message","user":"UAUTHOR1","text":"<@UMENTION1>","ts":"1.1"}
                """);
        directory.prefetch(integrationId, event);
        assertThat(directory.cachedName(integrationId, "UMENTION1")).isEmpty();

        SlackUserDirectory disabled = new SlackUserDirectory(integrations, secrets, lookup, false, Clock.systemUTC());
        disabled.prefetch(integrationId, event);
        verify(lookup, times(1)).displayName(any(), any());
    }

    @Test
    void authorWithEventProfileIsNotLookedUp() throws Exception {
        stubToken();
        JsonNode event = json.readTree("""
                {"type":"message","user":"UAUTHOR1","text":"hi","ts":"1.1","user_profile":{"display_name":"Ada"}}
                """);
        directory.prefetch(integrationId, event);
        verify(lookup, never()).displayName(any(), any());
    }

    private void stubToken() {
        when(integrations.findForProvider(IntegrationProvider.SLACK))
                .thenReturn(List.of(new CredentialReference(integrationId, "T1", "slack/test")));
        when(secrets.resolve("slack/test", SlackMessageDeliveryProvider.BOT_TOKEN_CREDENTIAL_FILE))
                .thenAnswer(ignored -> Optional.of("synthetic-token".getBytes(StandardCharsets.UTF_8)));
    }

    private SlackInboundEvent inbound(String payload) throws Exception {
        JsonNode callback = json.readTree(payload);
        return new SlackInboundEvent(UUID.randomUUID(), integrationId, callback.get("event_id").stringValue(),
                callback, callback.get("event"), "corr-test");
    }
}
