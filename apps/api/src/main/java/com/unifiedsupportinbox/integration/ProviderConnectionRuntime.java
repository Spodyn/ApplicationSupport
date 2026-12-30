package com.unifiedsupportinbox.integration;

/** Nonsecret deployment identifiers; credential references remain server-side. */
public interface ProviderConnectionRuntime {
    IntegrationProvider provider();
    record Runtime(String callbackUrl, String clientId, String tenantId, String secretRef, boolean configured) { }
    Runtime runtime(java.util.UUID integrationId);

    /** Stores the connection's own application and returns the reference of its encrypted secret. */
    default String useOwnApplication(java.util.UUID integrationId, String clientId, String tenantId, byte[] clientSecret) {
        throw new UnsupportedOperationException("This provider has no application of its own.");
    }
}
