package com.unifiedsupportinbox.channel;

public interface ChannelDiscovery {
    ChannelView upsert(DiscoveredChannel discoveredChannel);
    void markInactive(java.util.UUID integrationId, String externalChannelId);
}
