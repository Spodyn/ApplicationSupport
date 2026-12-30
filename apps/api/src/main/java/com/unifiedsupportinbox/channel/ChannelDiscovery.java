package com.unifiedsupportinbox.channel;

public interface ChannelDiscovery {
    ChannelView upsert(DiscoveredChannel discoveredChannel);
    /**
     * Records a chat somebody opened with, or invited, a support bot. A new chat is monitored from {@code since}, so
     * its first message counts; later calls keep whatever the administrator decided for it.
     */
    ChannelView upsertMonitored(DiscoveredChannel discoveredChannel, java.time.Instant since);

    void markInactive(java.util.UUID integrationId, String externalChannelId);
    void markMissingInactive(java.util.UUID integrationId, java.util.Set<String> externalChannelIds);
}
