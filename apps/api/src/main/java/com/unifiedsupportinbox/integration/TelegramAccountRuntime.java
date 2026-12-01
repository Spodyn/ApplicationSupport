package com.unifiedsupportinbox.integration;

/** Deployment marker for the account-based Telegram adapter and its secret reference. */
public interface TelegramAccountRuntime {
    String WORKSPACE = "tdlib-account";
    String SECRET_REF = "telegram/account";

    boolean available();
    boolean configured();
    void provision(int apiId, String apiHash);
}
