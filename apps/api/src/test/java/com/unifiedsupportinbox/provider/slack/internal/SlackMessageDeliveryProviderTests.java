package com.unifiedsupportinbox.provider.slack.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.unifiedsupportinbox.integration.IntegrationHealthReporter;
import com.unifiedsupportinbox.integration.IntegrationHealthReporter.FailureKind;
import com.unifiedsupportinbox.integration.IntegrationProvider;
import com.unifiedsupportinbox.integration.ProviderIntegrationCredentialLookup;
import com.unifiedsupportinbox.integration.ProviderIntegrationCredentialLookup.CredentialReference;
import com.unifiedsupportinbox.integration.SupportAccountOAuth;
import com.unifiedsupportinbox.messaging.MessageBodyFormat;
import com.unifiedsupportinbox.messaging.MessageDeliveryProvider;
import com.unifiedsupportinbox.provider.internal.ConfiguredProviderSecretResolver;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class SlackMessageDeliveryProviderTests {

    private ProviderIntegrationCredentialLookup integrations;
    private ConfiguredProviderSecretResolver secrets;
    private SlackWebApiClient slack;
    private IntegrationHealthReporter health;
    private SlackMessageDeliveryProvider provider;
    private UUID integrationId;

    @BeforeEach
    void setUp() {
        integrations = mock(ProviderIntegrationCredentialLookup.class);
        secrets = mock(ConfiguredProviderSecretResolver.class);
        slack = mock(SlackWebApiClient.class);
        health = mock(IntegrationHealthReporter.class);
        provider = new SlackMessageDeliveryProvider(integrations, secrets, slack, null, health);
        integrationId = UUID.randomUUID();
        when(integrations.findForProvider(IntegrationProvider.SLACK)).thenReturn(List.of(
                new CredentialReference(integrationId, "T123", "slack/workspace-one")));
    }

    @Test
    void sendsSlackThreadReplyAndReturnsProviderTimestamp() {
        byte[] token = fixtureCredential();
        when(secrets.resolve("slack/workspace-one", SlackMessageDeliveryProvider.BOT_TOKEN_CREDENTIAL_FILE))
                .thenReturn(Optional.of(token));
        when(slack.postMessage(
                any(byte[].class), eq("C123"), eq("1712000000.000001"), eq("Support reply"),
                eq(MessageBodyFormat.PLAIN_TEXT), eq("stable-message-id")))
                .thenReturn(new SlackWebApiClient.PostMessageResponse(
                        200, true, "1712345678.123456", null, null));

        MessageDeliveryProvider.DeliveryResult result = provider.deliver(command());

        assertThat(result.outcome()).isEqualTo(MessageDeliveryProvider.Outcome.SENT);
        assertThat(result.providerMessageRef()).isEqualTo("1712345678.123456");
        assertThat(token).containsOnly((byte) 0);
        verify(slack).postMessage(
                any(byte[].class), eq("C123"), eq("1712000000.000001"), eq("Support reply"),
                eq(MessageBodyFormat.PLAIN_TEXT), eq("stable-message-id"));
        verify(health).providerRecovered(integrationId);
    }

    @Test
    void propagatesSlackRateLimitAsTransientFailureAndDegradesHealth() {
        byte[] token = fixtureCredential();
        when(secrets.resolve("slack/workspace-one", SlackMessageDeliveryProvider.BOT_TOKEN_CREDENTIAL_FILE))
                .thenReturn(Optional.of(token));
        when(slack.postMessage(any(), any(), any(), any(), any(), any()))
                .thenReturn(new SlackWebApiClient.PostMessageResponse(
                        429, false, null, "rate_limited", Duration.ofSeconds(9)));

        MessageDeliveryProvider.DeliveryResult result = provider.deliver(command());

        assertThat(result.outcome()).isEqualTo(MessageDeliveryProvider.Outcome.TRANSIENT_FAILURE);
        assertThat(result.errorCode()).isEqualTo("SLACK_RATE_LIMITED");
        assertThat(result.retryAfter()).isEqualTo(Duration.ofSeconds(9));
        assertThat(token).containsOnly((byte) 0);
        verify(health).providerFailure(integrationId, "SLACK_RATE_LIMITED", FailureKind.DEGRADED);
    }

    @Test
    void revokedTokenMarksIntegrationDisconnected() {
        byte[] token = fixtureCredential();
        when(secrets.resolve("slack/workspace-one", SlackMessageDeliveryProvider.BOT_TOKEN_CREDENTIAL_FILE))
                .thenReturn(Optional.of(token));
        when(slack.postMessage(any(), any(), any(), any(), any(), any()))
                .thenReturn(new SlackWebApiClient.PostMessageResponse(
                        200, false, null, "token_revoked", null));

        MessageDeliveryProvider.DeliveryResult result = provider.deliver(command());

        assertThat(result.outcome()).isEqualTo(MessageDeliveryProvider.Outcome.PERMANENT_FAILURE);
        assertThat(result.errorCode()).isEqualTo("SLACK_TOKEN_REVOKED");
        verify(health).providerFailure(integrationId, "SLACK_TOKEN_REVOKED", FailureKind.DISCONNECTED);
    }

    @Test
    void missingScopeMarksIntegrationDisconnected() {
        byte[] token = fixtureCredential();
        when(secrets.resolve("slack/workspace-one", SlackMessageDeliveryProvider.BOT_TOKEN_CREDENTIAL_FILE))
                .thenReturn(Optional.of(token));
        when(slack.postMessage(any(), any(), any(), any(), any(), any()))
                .thenReturn(new SlackWebApiClient.PostMessageResponse(
                        200, false, null, "missing_scope", null));

        MessageDeliveryProvider.DeliveryResult result = provider.deliver(command());

        assertThat(result.errorCode()).isEqualTo("SLACK_MISSING_SCOPE");
        verify(health).providerFailure(integrationId, "SLACK_MISSING_SCOPE", FailureKind.DISCONNECTED);
    }

    @Test
    void workspaceMigrationIsTransientFailure() {
        byte[] token = fixtureCredential();
        when(secrets.resolve("slack/workspace-one", SlackMessageDeliveryProvider.BOT_TOKEN_CREDENTIAL_FILE))
                .thenReturn(Optional.of(token));
        when(slack.postMessage(any(), any(), any(), any(), any(), any()))
                .thenReturn(new SlackWebApiClient.PostMessageResponse(
                        200, false, null, "team_added_to_org", null));

        MessageDeliveryProvider.DeliveryResult result = provider.deliver(command());

        assertThat(result.outcome()).isEqualTo(MessageDeliveryProvider.Outcome.TRANSIENT_FAILURE);
        assertThat(result.errorCode()).isEqualTo("SLACK_TEAM_ADDED_TO_ORG");
        assertThat(result.retryAfter()).isNull();
    }

    @Test
    void gatewayTimeoutIsTransientFailure() {
        byte[] token = fixtureCredential();
        when(secrets.resolve("slack/workspace-one", SlackMessageDeliveryProvider.BOT_TOKEN_CREDENTIAL_FILE))
                .thenReturn(Optional.of(token));
        when(slack.postMessage(any(), any(), any(), any(), any(), any()))
                .thenReturn(new SlackWebApiClient.PostMessageResponse(
                        408, false, null, "http_408", Duration.ofSeconds(3)));

        MessageDeliveryProvider.DeliveryResult result = provider.deliver(command());

        assertThat(result.outcome()).isEqualTo(MessageDeliveryProvider.Outcome.TRANSIENT_FAILURE);
        assertThat(result.errorCode()).isEqualTo("SLACK_HTTP_408");
        assertThat(result.retryAfter()).isEqualTo(Duration.ofSeconds(3));
    }

    @Test
    void missingBotTokenIsPermanentConfigurationFailureAndDisconnectsHealth() {
        when(secrets.resolve("slack/workspace-one", SlackMessageDeliveryProvider.BOT_TOKEN_CREDENTIAL_FILE))
                .thenReturn(Optional.empty());

        MessageDeliveryProvider.DeliveryResult result = provider.deliver(command());

        assertThat(result.outcome()).isEqualTo(MessageDeliveryProvider.Outcome.PERMANENT_FAILURE);
        assertThat(result.errorCode()).isEqualTo("SLACK_BOT_TOKEN_MISSING");
        verify(health).providerFailure(integrationId, "SLACK_BOT_TOKEN_MISSING", FailureKind.DISCONNECTED);
    }

    @ParameterizedTest
    @CsvSource({
        "channel_not_found,SLACK_CHANNEL_NOT_FOUND",
        "is_archived,SLACK_IS_ARCHIVED",
        "no_permission,SLACK_NO_PERMISSION"
    })
    void channelFailureDoesNotDisconnectTheIntegration(String slackError, String code) {
        byte[] token = fixtureCredential();
        when(secrets.resolve("slack/workspace-one", SlackMessageDeliveryProvider.BOT_TOKEN_CREDENTIAL_FILE))
                .thenReturn(Optional.of(token));
        when(slack.postMessage(any(), any(), any(), any(), any(), any()))
                .thenReturn(new SlackWebApiClient.PostMessageResponse(
                        403, false, null, slackError, null));

        MessageDeliveryProvider.DeliveryResult result = provider.deliver(command());

        assertThat(result.outcome()).isEqualTo(MessageDeliveryProvider.Outcome.PERMANENT_FAILURE);
        assertThat(result.errorCode()).isEqualTo(code);
        verifyNoInteractions(health);
    }

    @Test
    void supportAccountRepliesUseUserTokenUnderEachThreadRoot() {
        connectSupportAccount("T123");
        List<String> tokens = answerPosts(new SlackWebApiClient.PostMessageResponse(
                200, true, "1712345678.123456", null, null));

        var first = provider.deliver(supportCommand("1712000000.000001", "first-key"));
        var second = provider.deliver(supportCommand("1712000000.000002", "second-key"));

        assertThat(first.outcome()).isEqualTo(MessageDeliveryProvider.Outcome.SENT);
        assertThat(second.outcome()).isEqualTo(MessageDeliveryProvider.Outcome.SENT);
        assertThat(tokens).containsExactly(userToken(), userToken());
        verify(slack).postMessage(any(), eq("C123"), eq("1712000000.000001"), eq("Support reply"),
                eq(MessageBodyFormat.PLAIN_TEXT), eq("first-key"));
        verify(slack).postMessage(any(), eq("C123"), eq("1712000000.000002"), eq("Support reply"),
                eq(MessageBodyFormat.PLAIN_TEXT), eq("second-key"));
    }

    @Test
    void supportAccountAuthRevokedFailsWithoutBotFallbackOrDisconnectingTheBot() {
        connectSupportAccount("T123");
        List<String> tokens = answerPosts(new SlackWebApiClient.PostMessageResponse(
                200, false, null, "auth_revoked", null));

        var result = provider.deliver(supportCommand("1712000000.000001", "stable-message-id"));

        assertThat(tokens).containsExactly(userToken());
        assertThat(result.outcome()).isEqualTo(MessageDeliveryProvider.Outcome.PERMANENT_FAILURE);
        verifyNoInteractions(health);
    }

    @Test
    void supportAccountRateLimitIsRetriedLaterWithoutBotFallback() {
        connectSupportAccount("T123");
        List<String> tokens = answerPosts(new SlackWebApiClient.PostMessageResponse(
                429, false, null, "rate_limited", Duration.ofSeconds(9)));

        var result = provider.deliver(supportCommand("1712000000.000001", "stable-message-id"));

        assertThat(tokens).containsExactly(userToken());
        assertThat(result.outcome()).isEqualTo(MessageDeliveryProvider.Outcome.TRANSIENT_FAILURE);
        assertThat(result.errorCode()).isEqualTo("SLACK_RATE_LIMITED");
        assertThat(result.retryAfter()).isEqualTo(Duration.ofSeconds(9));
    }

    @Test
    void missingSupportAccountSendsNothingEvenWhenBotTokenExists() {
        stubBotToken();
        List<String> tokens = answerPosts(new SlackWebApiClient.PostMessageResponse(
                200, true, "1712345678.123456", null, null));

        var result = provider.deliver(supportCommand("1712000000.000001", "stable-message-id"));

        assertThat(tokens).isEmpty();
        assertThat(result.outcome()).isEqualTo(MessageDeliveryProvider.Outcome.PERMANENT_FAILURE);
        assertThat(result.errorCode()).isEqualTo("SENDER_ACCOUNT_NOT_CONNECTED");
    }

    @Test
    void supportAccountFromAnotherWorkspaceSendsNothing() {
        connectSupportAccount("T999");
        List<String> tokens = answerPosts(new SlackWebApiClient.PostMessageResponse(
                200, true, "1712345678.123456", null, null));

        var result = provider.deliver(supportCommand("1712000000.000001", "stable-message-id"));

        assertThat(tokens).isEmpty();
        assertThat(result.outcome()).isEqualTo(MessageDeliveryProvider.Outcome.PERMANENT_FAILURE);
        assertThat(result.errorCode()).isEqualTo("SENDER_ACCOUNT_WORKSPACE_MISMATCH");
    }

    @ParameterizedTest
    @CsvSource({"EDIT", "DELETE"})
    void supportAccountMessagesAreMutatedWithTheUserTokenOnly(String action) {
        connectSupportAccount("T123");
        List<String> tokens = answerMutations();

        var result = provider.mutate(supportMutation(action));

        assertThat(result.outcome()).isEqualTo(MessageDeliveryProvider.MutationOutcome.CONFIRMED);
        assertThat(tokens).containsExactly(userToken());
    }

    @Test
    void supportAccountMutationWithoutItsAccountNeverFallsBackToTheBot() {
        stubBotToken();
        List<String> tokens = answerMutations();

        assertThat(provider.mutate(supportMutation("EDIT")).errorCode()).isEqualTo("SENDER_ACCOUNT_NOT_CONNECTED");
        connectSupportAccount("T999");
        assertThat(provider.mutate(supportMutation("EDIT")).errorCode()).isEqualTo("SENDER_ACCOUNT_WORKSPACE_MISMATCH");
        assertThat(tokens).isEmpty();
    }

    @Test
    void supportAccountSendsTextOnceAndThenItsFilesWithTheUserToken() {
        connectSupportAccount("T123", "chat:write,files:write");
        List<String> tokens = answerPosts(new SlackWebApiClient.PostMessageResponse(
                200, true, "1712345678.123456", null, null));
        SlackOutboundAttachmentService files = mock(SlackOutboundAttachmentService.class);
        when(files.hasAttachments(any())).thenReturn(true);
        List<String> uploads = new ArrayList<>();
        when(files.uploadAll(any(), any())).thenAnswer(invocation -> {
            uploads.add(new String(invocation.<byte[]>getArgument(1), StandardCharsets.UTF_8));
            if (uploads.size() == 1) throw com.unifiedsupportinbox.provider.ProviderAttachmentException.unavailable("SLACK_UPLOAD_BYTES_FAILED", null);
            return true;
        });
        var withFiles = new SlackMessageDeliveryProvider(integrations, secrets, slack, files, health);

        var first = withFiles.deliver(supportCommand("1712000000.000001", "key", "Support reply", null));
        assertThat(first.outcome()).isEqualTo(MessageDeliveryProvider.Outcome.TRANSIENT_FAILURE);
        var retried = withFiles.deliver(supportCommand("1712000000.000001", "key", "Support reply", "1712345678.123456"));

        assertThat(retried).isEqualTo(MessageDeliveryProvider.DeliveryResult.sent("1712345678.123456"));
        assertThat(tokens).containsExactly(userToken());
        assertThat(uploads).containsExactly(userToken(), userToken());
        assertThat(withFiles.deliver(supportCommand("1712000000.000001", "only-file", "", null)).outcome())
                .isEqualTo(MessageDeliveryProvider.Outcome.SENT);
        assertThat(tokens).hasSize(1);
        verifyNoInteractions(health);
    }

    @Test
    void supportAccountWithoutTheFilePermissionSendsNeitherTextNorFile() {
        connectSupportAccount("T123");
        List<String> tokens = answerPosts(new SlackWebApiClient.PostMessageResponse(
                200, true, "1712345678.123456", null, null));
        SlackOutboundAttachmentService files = mock(SlackOutboundAttachmentService.class);
        when(files.hasAttachments(any())).thenReturn(true);

        var result = new SlackMessageDeliveryProvider(integrations, secrets, slack, files, health)
                .deliver(supportCommand("1712000000.000001", "key", "Support reply", null));

        assertThat(result.errorCode()).isEqualTo("SENDER_ACCOUNT_ATTACHMENTS_UNSUPPORTED");
        assertThat(tokens).isEmpty();
        verify(files, org.mockito.Mockito.never()).uploadAll(any(), any());
    }

    private List<String> answerMutations() {
        when(integrations.findEnabledForProvider(IntegrationProvider.SLACK)).thenReturn(List.of(
                new CredentialReference(integrationId, "T123", "slack/workspace-one")));
        List<String> tokens = new ArrayList<>();
        when(slack.mutate(any(), any())).thenAnswer(invocation -> {
            tokens.add(new String(invocation.<byte[]>getArgument(0), StandardCharsets.UTF_8));
            return MessageDeliveryProvider.MutationResult.confirmed();
        });
        return tokens;
    }

    private MessageDeliveryProvider.MutationCommand supportMutation(String action) {
        return new MessageDeliveryProvider.MutationCommand(UUID.randomUUID(), UUID.randomUUID(), integrationId,
                IntegrationProvider.SLACK, "C123", action, "EDIT".equals(action) ? "after" : null,
                MessageBodyFormat.PLAIN_TEXT, new MessageDeliveryProvider.MutationTarget("1712345678.123456", "C123",
                        null, null, null, "[]", "slack/workspace-one"),
                MessageDeliveryProvider.Sender.SUPPORT_ACCOUNT);
    }

    private void stubBotToken() {
        when(secrets.resolve("slack/workspace-one", SlackMessageDeliveryProvider.BOT_TOKEN_CREDENTIAL_FILE))
                .thenAnswer(invocation -> Optional.of(fixtureCredential()));
    }

    /** The bot token stays available, so any fallback to it is observable. */
    private void connectSupportAccount(String workspace) {
        connectSupportAccount(workspace, "chat:write");
    }

    private void connectSupportAccount(String workspace, String scope) {
        stubBotToken();
        String credential = """
                {"accessToken":"%s","identity":"U-SUPPORT","workspace":"%s","scope":"%s"}
                """.formatted(userToken(), workspace, scope);
        when(secrets.resolve(org.mockito.ArgumentMatchers.startsWith("installed/support-account/"),
                org.mockito.ArgumentMatchers.eq(SupportAccountOAuth.CREDENTIAL_KEY_NAME)))
                .thenAnswer(invocation -> Optional.of(credential.getBytes(StandardCharsets.UTF_8)));
    }

    /** Copies each token at call time because the provider clears the buffer afterwards. */
    private List<String> answerPosts(SlackWebApiClient.PostMessageResponse response) {
        List<String> tokens = new ArrayList<>();
        when(slack.postMessage(any(), any(), any(), any(), any(), any())).thenAnswer(invocation -> {
            tokens.add(new String(invocation.<byte[]>getArgument(0), StandardCharsets.UTF_8));
            return response;
        });
        return tokens;
    }

    private MessageDeliveryProvider.DeliveryCommand supportCommand(String threadTs, String idempotencyKey) {
        return supportCommand(threadTs, idempotencyKey, "Support reply", null);
    }

    private MessageDeliveryProvider.DeliveryCommand supportCommand(String threadTs, String idempotencyKey, String body,
            String acceptedBodyRef) {
        return new MessageDeliveryProvider.DeliveryCommand(
                UUID.randomUUID(), idempotencyKey, UUID.randomUUID(), IntegrationProvider.SLACK,
                integrationId, "C123", threadTs, body, MessageBodyFormat.PLAIN_TEXT, "corr-123",
                acceptedBodyRef, ignored -> { }, ignored -> { }, MessageDeliveryProvider.Sender.SUPPORT_ACCOUNT);
    }

    private static String userToken() {
        return "xoxp-" + "fixture-user";
    }

    private MessageDeliveryProvider.DeliveryCommand command() {
        return new MessageDeliveryProvider.DeliveryCommand(
                UUID.randomUUID(), "stable-message-id", UUID.randomUUID(), IntegrationProvider.SLACK,
                integrationId, "C123", "1712000000.000001", "Support reply",
                MessageBodyFormat.PLAIN_TEXT, "corr-123");
    }

    private static byte[] fixtureCredential() {
        return ("fixture-" + "provider-credential").getBytes(StandardCharsets.US_ASCII);
    }
}
