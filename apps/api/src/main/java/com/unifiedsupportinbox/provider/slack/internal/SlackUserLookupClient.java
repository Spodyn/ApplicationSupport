package com.unifiedsupportinbox.provider.slack.internal;

import java.util.Optional;

/** Slack {@code users.info}; requires the {@code users:read} bot scope. */
interface SlackUserLookupClient {

    /** Display name, real name or handle; empty when Slack does not return one. */
    Optional<String> displayName(byte[] botToken, String userId);
}
