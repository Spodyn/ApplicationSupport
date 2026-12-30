package com.unifiedsupportinbox.integration;

import java.util.Optional;
import java.util.UUID;

/**
 * Provider side of the administrator OAuth flow that connects the shared SUPPORT_ACCOUNT credential of one connection
 * (Slack user token with chat:write, Microsoft Graph delegated ChannelMessage.Send). The Integration module
 * owns state, session binding and permissions; the provider owns the token exchange and the identity check.
 * The code exchange is an HTTP call and must never run inside a database transaction.
 */
public interface SupportAccountOAuth {

    /** Credential key under {@link #secretRef(UUID)}; one row per connection, replaced on renewal. */
    String CREDENTIAL_KEY_NAME = "support-account";

    static String secretRef(UUID integrationId) {
        return "installed/support-account/" + integrationId;
    }

    /** The one address registered in the provider's application; the connection travels in the server-side state. */
    static String callbackUrl(String publicBaseUrl, IntegrationProvider provider) {
        String base = publicBaseUrl.endsWith("/") ? publicBaseUrl.substring(0, publicBaseUrl.length() - 1) : publicBaseUrl;
        return base + "/api/v1/admin/integrations/sender-mode/" + provider.name() + "/support-account/oauth/callback";
    }

    IntegrationProvider provider();

    /** True when the app client id, public URL and client secret of the connection are configured. */
    boolean ready(UUID integrationId);

    /** The stored account; empty when no account is connected. No provider HTTP. */
    Optional<Account> connectedAccount(UUID integrationId);

    String authorizeUrl(UUID integrationId, String state, String codeChallenge, String expectedWorkspaceExternalId);

    /** Exchanges the code, validates workspace/tenant and identity, and stores the encrypted credential. */
    Outcome connect(UUID integrationId, String code, String codeVerifier, String expectedWorkspaceExternalId);

    /** Workspace or tenant of the account and its name for administrators; the name may be unknown. */
    record Account(String workspace, String name) {
    }

    enum Outcome {
        CONNECTED,
        STATE_MISMATCH,
        ACCESS_DENIED,
        PROVIDER_ERROR,
        MISSING_CODE,
        NO_INTEGRATION,
        OAUTH_NOT_CONFIGURED,
        EXCHANGE_FAILED,
        WORKSPACE_MISMATCH,
        TENANT_MISMATCH
    }
}
