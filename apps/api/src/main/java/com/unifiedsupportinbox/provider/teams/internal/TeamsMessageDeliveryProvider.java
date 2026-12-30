package com.unifiedsupportinbox.provider.teams.internal;

import com.unifiedsupportinbox.integration.IntegrationProvider;
import com.unifiedsupportinbox.integration.ProviderIntegrationCredentialLookup;
import com.unifiedsupportinbox.messaging.MessageDeliveryProvider;
import com.unifiedsupportinbox.provider.internal.ConfiguredProviderSecretResolver;
import java.util.Arrays;
import java.util.UUID;
import org.springframework.stereotype.Component;

@Component
@org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(name="usi.providers.teams.outbound.enabled", havingValue="true", matchIfMissing=true)
class TeamsMessageDeliveryProvider implements MessageDeliveryProvider {
    private static final tools.jackson.databind.ObjectMapper JSON=new tools.jackson.databind.ObjectMapper();
    private final ProviderIntegrationCredentialLookup integrations;
    private final ConfiguredProviderSecretResolver secrets;
    private final TeamsRouteStore routes;
    private final TeamsConnectorClient connector;
    private final TeamsApplications applications;
    private final TeamsOutboundAttachments files;
    private final TeamsOutboundAcceptance acceptance;
    private final TeamsGraphReplies graph;
    TeamsMessageDeliveryProvider(ProviderIntegrationCredentialLookup integrations,ConfiguredProviderSecretResolver secrets,
            TeamsRouteStore routes,TeamsConnectorClient connector,String clientId,String tenantId,
            TeamsOutboundAttachments files,TeamsOutboundAcceptance acceptance) {
        this(integrations,secrets,routes,connector,new TeamsApplications(clientId,tenantId),files,acceptance,null);
    }
    @org.springframework.beans.factory.annotation.Autowired
    TeamsMessageDeliveryProvider(ProviderIntegrationCredentialLookup integrations,ConfiguredProviderSecretResolver secrets,
            TeamsRouteStore routes,TeamsConnectorClient connector,TeamsApplications applications,TeamsOutboundAttachments files,TeamsOutboundAcceptance acceptance,
            TeamsGraphReplies graph) {
        this.integrations=integrations;this.secrets=secrets;this.routes=routes;this.connector=connector;
        this.applications=applications;this.files=files;this.acceptance=acceptance;this.graph=graph;
    }
    @Override public boolean supports(IntegrationProvider provider) { return provider==IntegrationProvider.TEAMS; }
    @Override public MutationCapability mutationCapability(MutationTarget target,boolean hasAttachments,boolean hasText) {
        if(target==null||target.providerMessageRef()==null||target.providerMessageRef().isBlank()||target.senderId()==null
                ||target.conversationId()==null||!TeamsJwtAuthenticator.safeServiceUrl(target.serviceUrl()))
            return new MutationCapability(false,false,"PROVIDER_TARGET_UNAVAILABLE","PROVIDER_TARGET_UNAVAILABLE");
        boolean editable=hasText || (hasAttachments && hasSavedAttachments(target));
        boolean completeDelete=!hasAttachments || onlyInlineAttachments(target);
        return new MutationCapability(editable,completeDelete,editable?null:"NO_TEXT_RESOURCE",completeDelete?null:"MULTIPLE_PROVIDER_RESOURCES");
    }
    /** A shared-account reply is one Graph message, so deleting it also removes its images. Editing is not requested. */
    @Override public MutationCapability mutationCapability(MutationTarget target,boolean hasAttachments,boolean hasText,Sender sender,UUID integration) {
        if(!sender.supportAccount())return mutationCapability(target,hasAttachments,hasText);
        if(target==null||!TeamsGraphReplies.isMessageId(target.providerMessageRef()))
            return new MutationCapability(false,false,"PROVIDER_TARGET_UNAVAILABLE","PROVIDER_TARGET_UNAVAILABLE");
        boolean allowed=graph!=null&&graph.canDelete(integration,applications.of(integration).tenantId());
        return new MutationCapability(false,allowed,"SENDER_ACCOUNT_EDIT_UNSUPPORTED",allowed?null:"SENDER_ACCOUNT_DELETE_NOT_AUTHORIZED");
    }
    private static boolean hasSavedAttachments(MutationTarget target) {
        try {
            var attachments=JSON.readTree(target.attachmentPayload());
            return attachments!=null&&attachments.isArray()&&!attachments.isEmpty();
        }catch(RuntimeException invalid){return false;}
    }
    private static boolean onlyInlineAttachments(MutationTarget target) {
        try {
            var attachments=JSON.readTree(target.attachmentPayload());
            if(attachments==null||!attachments.isArray()||attachments.isEmpty())return false;
            for(var attachment:attachments) {
                String type=attachment.path("contentType").asText();
                if(!java.util.Set.of("image/png","image/jpeg","image/gif").contains(type)
                        ||!attachment.path("contentUrl").asText().startsWith("data:"+type+";base64,"))return false;
            }
            return true;
        }catch(RuntimeException invalid){return false;}
    }
    @Override public MutationResult mutate(MutationCommand command) {
        var application=applications.of(command.integrationId());
        var target=command.target();
        var matches=integrations.findEnabledForProvider(IntegrationProvider.TEAMS).stream().filter(i->i.integrationId().equals(command.integrationId())
                &&application.tenantId().equals(i.workspaceExternalId())&&java.util.Objects.equals(i.secretRef(),target.credentialRef())).toList();
        if(matches.size()!=1||!application.configured())return MutationResult.failed("TEAMS_CREDENTIAL_REFERENCE_CHANGED");
        if(command.sender().supportAccount())return "DELETE".equals(command.action())
                ?graph.delete(command,application.tenantId()):MutationResult.failed("SENDER_ACCOUNT_EDIT_UNSUPPORTED");
        if(!application.isBot(target.senderId())
                ||!routes.approvedContext(command.integrationId(),command.externalChannelId(),target.contextType()))
            return MutationResult.failed("TEAMS_CONVERSATION_ROUTE_MISSING");
        byte[] secret=secrets.resolve(matches.getFirst().secretRef(),"teams-client-secret").orElse(null);
        if(secret==null)return MutationResult.failed("TEAMS_CLIENT_SECRET_MISSING");
        try{return connector.mutate(connector.token(application.clientId(),application.tenantId(),secret),command,routes.replyReference(command.messageId()));}
        catch(TeamsConnectorClient.TokenUnavailable failure){return failure.retryable?MutationResult.retry("TEAMS_TOKEN_UNAVAILABLE",null):MutationResult.failed("TEAMS_AUTH_FAILED");}
        finally{Arrays.fill(secret,(byte)0);}
    }
    /** A channel-based Case posts new threads, except when the author replies inside the selected message's thread. */
    private TeamsRouteStore.Route route(DeliveryCommand command,boolean reply) {
        UUID integration=command.integrationId();
        String channel=command.externalConversationId(),thread=command.externalThreadKey();
        if(!routes.channelMode(command.caseId()))return routes.find(integration,channel,thread);
        if(!reply||thread==null)return routes.findChannel(integration,channel);
        var existing=routes.find(integration,channel,thread);
        if(existing!=null)return existing;
        // A thread started by USI has no inbound route yet; its conversation is addressed by its root activity.
        var base=routes.findChannel(integration,channel);
        return base==null?null:new TeamsRouteStore.Route(channel+";messageid="+thread,base.serviceUrl(),base.botId(),base.contextType());
    }
    @Override public DeliveryResult deliver(DeliveryCommand command) {
        if (command==null || command.provider()!=IntegrationProvider.TEAMS) return DeliveryResult.permanentFailure("TEAMS_INVALID_COMMAND");
        if (command.acceptedBodyRef()!=null) return DeliveryResult.sent(command.acceptedBodyRef());
        var application=applications.of(command.integrationId());
        if (acceptance.accepted(command))return DeliveryResult.sent(null);
        var matches=integrations.findEnabledForProvider(IntegrationProvider.TEAMS).stream()
                .filter(i->i.integrationId().equals(command.integrationId()) && application.tenantId().equals(i.workspaceExternalId())).toList();
        if (matches.size()!=1 || !application.configured()) return DeliveryResult.permanentFailure("TEAMS_CREDENTIAL_REFERENCE_MISSING");
        if (command.sender().supportAccount()) return graph.reply(command,application.tenantId());
        String quoted=routes.replyReference(command.messageId());
        var route=route(command,quoted!=null);
        if (route==null || !application.isBot(route.botId())
                || !routes.approvedContext(command.integrationId(),command.externalConversationId(),route.contextType()))
            return DeliveryResult.permanentFailure("TEAMS_CONVERSATION_ROUTE_MISSING");
        byte[] secret=secrets.resolve(matches.getFirst().secretRef(),"teams-client-secret").orElse(null);
        if (secret==null) return DeliveryResult.permanentFailure("TEAMS_CLIENT_SECRET_MISSING");
        if (quoted!=null) route=route.quoting(quoted);
        try {
            var prepared=files.prepare(command);
            String token=connector.token(application.clientId(),application.tenantId(),secret);
            return prepared.isEmpty()?connector.send(token,route,command):connector.send(token,route,command,prepared);
        }
        catch(com.unifiedsupportinbox.provider.ProviderAttachmentException failed){return failed.retryable()
                ? DeliveryResult.transientFailure(failed.errorCode(),failed.retryAfter()):DeliveryResult.permanentFailure(failed.errorCode());}
        catch(com.unifiedsupportinbox.storage.AttachmentQuarantinedException failed){return DeliveryResult.permanentFailure("ATTACHMENT_NOT_CLEAN");}
        catch (TeamsConnectorClient.TokenUnavailable failed) { return failed.retryable
                ? DeliveryResult.transientFailure("TEAMS_TOKEN_UNAVAILABLE",null) : DeliveryResult.permanentFailure("TEAMS_AUTH_FAILED"); }
        finally { Arrays.fill(secret,(byte)0); }
    }
}
