package com.unifiedsupportinbox.provider.slack.internal;

import com.unifiedsupportinbox.integration.IntegrationHealthReporter;
import com.unifiedsupportinbox.integration.IntegrationHealthReporter.FailureKind;
import com.unifiedsupportinbox.integration.IntegrationProvider;
import com.unifiedsupportinbox.integration.ProviderIntegrationCredentialLookup;
import com.unifiedsupportinbox.integration.ProviderIntegrationCredentialLookup.CredentialReference;
import com.unifiedsupportinbox.integration.SupportAccountOAuth;
import com.unifiedsupportinbox.messaging.MessageDeliveryProvider;
import com.unifiedsupportinbox.provider.ProviderAttachmentException;
import com.unifiedsupportinbox.provider.internal.ConfiguredProviderSecretResolver;
import com.unifiedsupportinbox.storage.AttachmentQuarantinedException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Component
@ConditionalOnProperty(
        name = "usi.providers.slack.outbound.enabled",
        havingValue = "true",
        matchIfMissing = true)
class SlackMessageDeliveryProvider implements MessageDeliveryProvider {

    static final String BOT_TOKEN_CREDENTIAL_FILE = "slack-bot-token";
    private static final ObjectMapper JSON = new ObjectMapper();

    private final ProviderIntegrationCredentialLookup integrations;
    private final ConfiguredProviderSecretResolver secrets;
    private final SlackWebApiClient slack;
    private final SlackOutboundAttachmentService attachments;
    private final IntegrationHealthReporter integrationHealth;

    SlackMessageDeliveryProvider(
            ProviderIntegrationCredentialLookup integrations,
            ConfiguredProviderSecretResolver secrets,
            SlackWebApiClient slack) {
        this(integrations, secrets, slack, null, null);
    }

    @Autowired
    SlackMessageDeliveryProvider(
            ProviderIntegrationCredentialLookup integrations,
            ConfiguredProviderSecretResolver secrets,
            SlackWebApiClient slack,
            SlackOutboundAttachmentService attachments,
            IntegrationHealthReporter integrationHealth) {
        this.integrations = integrations;
        this.secrets = secrets;
        this.slack = slack;
        this.attachments = attachments;
        this.integrationHealth = integrationHealth;
    }

    @Override
    public boolean supports(IntegrationProvider provider) {
        return provider == IntegrationProvider.SLACK;
    }

    @Override
    public boolean supportsSupportAccount(IntegrationProvider provider) {
        return supports(provider);
    }

    @Override
    public DeliveryResult deliver(DeliveryCommand command) {
        if (command == null || command.provider() != IntegrationProvider.SLACK) {
            return DeliveryResult.permanentFailure("SLACK_INVALID_COMMAND");
        }
        if (command.externalConversationId() == null || command.externalConversationId().isBlank()) {
            return DeliveryResult.permanentFailure("SLACK_CHANNEL_MISSING");
        }

        CredentialReference integration = credentialFor(command);
        if (integration == null) {
            reportFailure(command.integrationId(), "SLACK_CREDENTIAL_REFERENCE_MISSING");
            return DeliveryResult.permanentFailure("SLACK_CREDENTIAL_REFERENCE_MISSING");
        }
        if (command.sender().supportAccount()) {
            return deliverAsSupportAccount(command, integration.workspaceExternalId());
        }

        byte[] token = secrets.resolve(integration.secretRef(), BOT_TOKEN_CREDENTIAL_FILE).orElse(null);
        if (token == null) {
            reportFailure(command.integrationId(), "SLACK_BOT_TOKEN_MISSING");
            return DeliveryResult.permanentFailure("SLACK_BOT_TOKEN_MISSING");
        }

        try {
            DeliveryResult messageResult = DeliveryResult.sent(command.acceptedBodyRef());
            if (command.acceptedBodyRef() == null && command.body() != null && !command.body().isBlank()) {
                var receipt=slack.postMessage(
                        token,
                        command.externalConversationId(),
                        command.externalThreadKey(),
                        command.body(),
                        command.bodyFormat(),
                        command.idempotencyKey());
                messageResult = SlackDeliveryErrorClassifier.classifyPost(receipt);
                if (messageResult.outcome() != Outcome.SENT) {
                    reportResult(command.integrationId(), messageResult);
                    return messageResult;
                }
                command.recordAcceptedBody().accept(messageResult.providerMessageRef());
                try {
                    command.recordMutationTarget().accept(new MutationTarget(messageResult.providerMessageRef(),command.externalConversationId(),
                            receipt.senderId(),null,null,"[]",null));
                }catch(RuntimeException unavailable) {
                    org.slf4j.LoggerFactory.getLogger(getClass()).warn("Slack mutation target checkpoint unavailable; messageId={}",command.messageId());
                }
            }
            if (attachments != null) {
                DeliveryResult failed = uploadFiles(command, null, messageResult.providerMessageRef() == null);
                if (failed != null) {
                    if (!"SLACK_INVALID_COMMAND".equals(failed.errorCode()) && !"ATTACHMENT_NOT_CLEAN".equals(failed.errorCode())) {
                        reportResult(command.integrationId(), failed);
                    }
                    return failed;
                }
            }
            reportRecovered(command.integrationId());
            return messageResult;
        } catch (RuntimeException failure) {
            reportDegraded(command.integrationId(), "SLACK_REQUEST_FAILED");
            throw failure;
        } finally {
            Arrays.fill(token, (byte) 0);
        }
    }

    /** Null when every file of the Message is in the thread, otherwise the failure. */
    private DeliveryResult uploadFiles(DeliveryCommand command, byte[] senderToken, boolean filesRequired) {
        try {
            return attachments.uploadAll(command, senderToken) || !filesRequired
                    ? null : DeliveryResult.permanentFailure("SLACK_INVALID_COMMAND");
        } catch (ProviderAttachmentException failure) {
            return failure.retryable()
                    ? DeliveryResult.transientFailure(failure.errorCode(), failure.retryAfter())
                    : DeliveryResult.permanentFailure(failure.errorCode());
        } catch (AttachmentQuarantinedException quarantined) {
            return DeliveryResult.permanentFailure("ATTACHMENT_NOT_CLEAN");
        }
    }

    /**
     * Posts the text and then the files with the shared account's user token only. Bot health and the mutation
     * target stay untouched. Without the files:write permission nothing is sent, so no reply loses its file.
     */
    private DeliveryResult deliverAsSupportAccount(DeliveryCommand command, String workspace) {
        boolean files = attachments != null && attachments.hasAttachments(command.messageId());
        if (command.acceptedBodyRef() != null && !files) return DeliveryResult.sent(command.acceptedBodyRef());
        boolean text = command.body() != null && !command.body().isBlank();
        if (!text && !files) return DeliveryResult.permanentFailure("SLACK_INVALID_COMMAND");
        JsonNode account = connectedSupportAccount(command.integrationId());
        String unavailable = accountUnavailable(account, workspace);
        if (unavailable != null) return DeliveryResult.permanentFailure(unavailable);
        if (files && !SlackSupportAccountOAuth.mayUploadFiles(account)) {
            return DeliveryResult.permanentFailure("SENDER_ACCOUNT_ATTACHMENTS_UNSUPPORTED");
        }
        byte[] token = userToken(account);
        try {
            DeliveryResult result = DeliveryResult.sent(command.acceptedBodyRef());
            if (command.acceptedBodyRef() == null && text) {
                result = postWithUserToken(command, token);
                if (result.outcome() != Outcome.SENT) return result;
            }
            DeliveryResult failed = files ? uploadFiles(command, token, true) : null;
            return failed == null ? result : failed;
        } finally {
            Arrays.fill(token, (byte) 0);
        }
    }

    /** Null when the connected account may act in this workspace, otherwise the stable error code. */
    private static String accountUnavailable(JsonNode account, String workspace) {
        if (account == null) return "SENDER_ACCOUNT_NOT_CONNECTED";
        if (!Objects.equals(workspace, account.path("workspace").asString(""))) return "SENDER_ACCOUNT_WORKSPACE_MISMATCH";
        return account.path("accessToken").asString("").startsWith("xoxp-")
                && !account.path("identity").asString("").isBlank() ? null : "SENDER_ACCOUNT_NOT_CONNECTED";
    }

    private static byte[] userToken(JsonNode account) {
        return account.path("accessToken").asString("").getBytes(StandardCharsets.UTF_8);
    }

    private DeliveryResult postWithUserToken(DeliveryCommand command, byte[] token) {
        DeliveryResult result = SlackDeliveryErrorClassifier.classifyPost(slack.postMessage(
                token,
                command.externalConversationId(),
                command.externalThreadKey(),
                command.body(),
                command.bodyFormat(),
                command.idempotencyKey()));
        if (result.outcome() == Outcome.SENT) command.recordAcceptedBody().accept(result.providerMessageRef());
        return result;
    }

    private JsonNode connectedSupportAccount(UUID integrationId) {
        byte[] credential = secrets.resolve(SupportAccountOAuth.secretRef(integrationId),
                SupportAccountOAuth.CREDENTIAL_KEY_NAME).orElse(null);
        if (credential == null) return null;
        try {
            return JSON.readTree(credential);
        } finally {
            Arrays.fill(credential, (byte) 0);
        }
    }

    @Override public MutationCapability mutationCapability(MutationTarget target,boolean hasAttachments,boolean hasText) {
        if(target==null||target.providerMessageRef()==null||!target.providerMessageRef().matches("[0-9]+\\.[0-9]+"))
            return new MutationCapability(false,false,"PROVIDER_TARGET_UNAVAILABLE","PROVIDER_TARGET_UNAVAILABLE");
        return new MutationCapability(hasText,!hasAttachments,hasText?null:"NO_TEXT_RESOURCE",hasAttachments?"MULTIPLE_PROVIDER_RESOURCES":null);
    }

    @Override public MutationResult mutate(MutationCommand command) {
        var matches=integrations.findEnabledForProvider(IntegrationProvider.SLACK).stream()
                .filter(i->i.integrationId().equals(command.integrationId())).toList();
        if(matches.size()!=1)return MutationResult.failed("SLACK_CREDENTIAL_REFERENCE_CHANGED");
        if(command.sender().supportAccount())return mutateAsSupportAccount(command,matches.getFirst().workspaceExternalId());
        if(!Objects.equals(matches.getFirst().secretRef(),command.target().credentialRef()))
            return MutationResult.failed("SLACK_CREDENTIAL_REFERENCE_CHANGED");
        byte[] token=secrets.resolve(matches.getFirst().secretRef(),BOT_TOKEN_CREDENTIAL_FILE).orElse(null);
        if(token==null)return MutationResult.failed("SLACK_BOT_TOKEN_MISSING");
        try{return slack.mutate(token,command);}finally{Arrays.fill(token,(byte)0);}
    }

    /** Slack lets only the author change a user Message, so the bot token is never tried here. */
    private MutationResult mutateAsSupportAccount(MutationCommand command, String workspace) {
        JsonNode account = connectedSupportAccount(command.integrationId());
        String unavailable = accountUnavailable(account, workspace);
        if (unavailable != null) return MutationResult.failed(unavailable);
        byte[] token = userToken(account);
        try {
            return slack.mutate(token, command);
        } finally {
            Arrays.fill(token, (byte) 0);
        }
    }

    private void reportResult(java.util.UUID integrationId, DeliveryResult result) {
        if (integrationHealth == null || result == null) return;
        if (result.outcome() == MessageDeliveryProvider.Outcome.SENT
                || result.outcome() == MessageDeliveryProvider.Outcome.DELIVERED) {
            reportRecovered(integrationId);
            return;
        }
        String code = result.errorCode();
        if (SlackDeliveryErrorClassifier.isIntegrationFailure(code)) {
            integrationHealth.providerFailure(integrationId, code, FailureKind.DISCONNECTED);
            return;
        }
        if (result.outcome() == MessageDeliveryProvider.Outcome.TRANSIENT_FAILURE) {
            reportDegraded(integrationId, code);
        }
    }

    private void reportFailure(java.util.UUID integrationId, String code) {
        if (integrationHealth == null) return;
        integrationHealth.providerFailure(integrationId, code, FailureKind.DISCONNECTED);
    }

    private void reportDegraded(java.util.UUID integrationId, String code) {
        if (integrationHealth == null) return;
        integrationHealth.providerFailure(integrationId, code, FailureKind.DEGRADED);
    }

    private void reportRecovered(java.util.UUID integrationId) {
        if (integrationHealth != null) integrationHealth.providerRecovered(integrationId);
    }

    private CredentialReference credentialFor(DeliveryCommand command) {
        List<CredentialReference> matches = integrations.findForProvider(IntegrationProvider.SLACK).stream()
                .filter(reference -> command.integrationId().equals(reference.integrationId()))
                .toList();
        return matches.size() == 1 ? matches.getFirst() : null;
    }
}
