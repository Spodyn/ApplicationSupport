package com.unifiedsupportinbox.integration;

/** Deployment marker for the account-based Telegram adapter and its secret reference. */
public interface TelegramAccountRuntime {
    String WORKSPACE = "tdlib-account";
    String SECRET_REF = "telegram/account";

    /** The first account keeps the original workspace; further accounts add their own suffix to it. */
    static boolean accountWorkspace(String workspaceExternalId) {
        return workspaceExternalId != null
                && (workspaceExternalId.equals(WORKSPACE) || workspaceExternalId.startsWith(WORKSPACE + ":"));
    }

    boolean available();
    boolean configured();
    /** Whether somebody has already signed in with this connection. */
    boolean signedIn(java.util.UUID integrationId);
    void provision(int apiId, String apiHash);
}
