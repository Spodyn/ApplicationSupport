package com.unifiedsupportinbox.integration;

import java.util.UUID;
import org.springframework.security.core.Authentication;

/**
 * Lets a provider adapter that owns its own credential storage (for example an IMAP/SMTP mailbox) create and
 * control its Integration row through the same authorization, audit and uniqueness rules as every provider.
 */
public interface ProviderIntegrationProvisioning {

    IntegrationView createIntegration(Authentication actor, IntegrationProvider provider, String displayName,
            String workspaceExternalId, String workspaceName, String secretRef);

    IntegrationView updateIntegration(Authentication actor, UUID integrationId, IntegrationProvider provider,
            String displayName, String workspaceExternalId, String workspaceName, String secretRef);

    IntegrationView changeStatus(Authentication actor, UUID integrationId, IntegrationStatus status);
}
