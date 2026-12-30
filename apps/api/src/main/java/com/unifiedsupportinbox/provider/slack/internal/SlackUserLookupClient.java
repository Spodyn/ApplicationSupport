package com.unifiedsupportinbox.provider.slack.internal;

import java.util.Optional;

/** Slack {@code users.info}; requires the {@code users:read} bot scope. */
interface SlackUserLookupClient {

    /** Display name, real name or handle; empty when Slack does not return one. */
    Optional<String> displayName(byte[] botToken, String userId);

    /** Handles of the workspace's user groups by id; empty without the {@code usergroups:read} scope. */
    default java.util.Map<String, String> userGroups(byte[] botToken) {
        return java.util.Map.of();
    }

    /** Active people of the workspace by id, at most a few thousand; empty when Slack does not list them. */
    default java.util.Map<String, String> people(byte[] botToken) {
        return java.util.Map.of();
    }
}
