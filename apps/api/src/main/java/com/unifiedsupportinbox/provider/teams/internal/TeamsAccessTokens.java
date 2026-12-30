package com.unifiedsupportinbox.provider.teams.internal;

import com.unifiedsupportinbox.integration.*;
import com.unifiedsupportinbox.provider.ProviderAttachmentException;
import com.unifiedsupportinbox.provider.internal.ConfiguredProviderSecretResolver;
import java.net.URI;
import java.util.*;
import org.springframework.stereotype.Component;

/** Credentials remain in the existing secret_ref store; tokens never enter transfer state. */
@Component
class TeamsAccessTokens {
    private final ProviderIntegrationCredentialLookup integrations;
    private final ConfiguredProviderSecretResolver secrets;
    private final TeamsConnectorClient connector;
    private final TeamsApplications applications;
    TeamsAccessTokens(ProviderIntegrationCredentialLookup integrations, ConfiguredProviderSecretResolver secrets,
            TeamsConnectorClient connector, TeamsApplications applications) {
        this.integrations=integrations;this.secrets=secrets;this.connector=connector;this.applications=applications;
    }
    String token(UUID integration, String scope) {
        return token(integration,scope,true);
    }
    String configurationToken(UUID integration,String scope) {return token(integration,scope,false);}
    private String token(UUID integration,String scope,boolean enabledOnly) {
        var application=applications.of(integration);
        var credential=(enabledOnly?integrations.findEnabledForProvider(IntegrationProvider.TEAMS):integrations.findForProvider(IntegrationProvider.TEAMS)).stream()
                .filter(i->integration.equals(i.integrationId()) && application.tenantId().equals(i.workspaceExternalId())).findFirst()
                .orElseThrow(()->ProviderAttachmentException.authentication("TEAMS_AUTH_FAILED"));
        byte[] secret=secrets.resolve(credential.secretRef(),"teams-client-secret")
                .orElseThrow(()->ProviderAttachmentException.authentication("TEAMS_CLIENT_SECRET_MISSING"));
        try {
            return connector.token(URI.create("https://login.microsoftonline.com/"+UUID.fromString(application.tenantId())+"/oauth2/v2.0/token"),application.clientId(),secret,scope);
        } catch (TeamsConnectorClient.TokenUnavailable failure) {
            if(failure.retryable) throw ProviderAttachmentException.unavailable("TEAMS_TOKEN_UNAVAILABLE",null);
            throw ProviderAttachmentException.authentication("TEAMS_AUTH_FAILED");
        } finally {Arrays.fill(secret,(byte)0);}
    }
}
