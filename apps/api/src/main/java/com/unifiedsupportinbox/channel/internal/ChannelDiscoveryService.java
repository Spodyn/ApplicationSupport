package com.unifiedsupportinbox.channel.internal;

import com.unifiedsupportinbox.ApiProblemException;
import com.unifiedsupportinbox.channel.ChannelDiscovery;
import com.unifiedsupportinbox.channel.ChannelDiscoveryCatalog;
import com.unifiedsupportinbox.channel.ChannelView;
import com.unifiedsupportinbox.channel.DiscoveredChannel;
import java.util.List;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class ChannelDiscoveryService implements ChannelDiscovery, ChannelDiscoveryCatalog {

    private final ChannelRepository channels;
    private com.unifiedsupportinbox.integration.ProviderConnectionConfiguration connections;

    ChannelDiscoveryService(ChannelRepository channels) {
        this.channels = channels;
    }

    @org.springframework.beans.factory.annotation.Autowired
    void connectionConfiguration(com.unifiedsupportinbox.integration.ProviderConnectionConfiguration connections) {this.connections=connections;}

    @Override
    @Transactional
    public void markInactive(UUID integrationId, String externalChannelId) {
        channels.markInactive(integrationId, externalChannelId);
    }

    @Override
    @Transactional
    public void markMissingInactive(UUID integrationId, java.util.Set<String> externalChannelIds) {
        channels.markMissingInactive(integrationId, externalChannelIds);
    }

    @Override @Transactional
    public List<ChannelView> replaceClaim(com.unifiedsupportinbox.integration.ProviderConnectionConfiguration.Claim claim,
            UUID teamId,List<DiscoveredChannel> discovered) {
        connections.lockDiscovery(claim,teamId);
        return replace(claim.integrationId(),discovered);
    }

    @Override
    @Transactional
    public ChannelView upsert(DiscoveredChannel discoveredChannel) {
        try {
            return channels.upsertDiscovery(discoveredChannel).toView();
        } catch (DataIntegrityViolationException exception) {
            throw ApiProblemException.validationFailed("Channel discovery references an unknown integration or invalid channel state.");
        } catch (IllegalArgumentException exception) {
            throw ApiProblemException.validationFailed(exception.getMessage());
        }
    }

    @Override
    @Transactional
    public ChannelView upsertMonitored(DiscoveredChannel discovered, java.time.Instant since) {
        boolean known = channels.findByIntegrationAndExternalChannel(discovered.integrationId(), discovered.externalChannelId()).isPresent();
        ChannelView view = upsert(discovered);
        if (known) return view;
        channels.startMonitoring(view.id(), since);
        return channels.findById(view.id()).orElseThrow().toView();
    }

    @Override
    @Transactional
    public List<ChannelView> replace(UUID integrationId, List<DiscoveredChannel> discoveredChannels) {
        if (integrationId == null) throw ApiProblemException.validationFailed("Integration is required.");
        List<DiscoveredChannel> snapshot = discoveredChannels == null ? List.of() : List.copyOf(discoveredChannels);
        if (snapshot.stream().anyMatch(channel -> !integrationId.equals(channel.integrationId()))) {
            throw ApiProblemException.validationFailed("Every discovered Channel must belong to the requested Integration.");
        }
        try {
            // Only channels that really disappeared change; an unchanged snapshot writes no new state.
            var current = snapshot.stream().map(channel -> channels.upsertDiscovery(channel).toView()).toList();
            channels.markMissingInactive(integrationId, current.stream().map(ChannelView::externalChannelId)
                    .collect(java.util.stream.Collectors.toSet()));
            return current;
        } catch (DataIntegrityViolationException exception) {
            throw ApiProblemException.validationFailed("Channel discovery references an unknown integration or invalid channel state.");
        } catch (IllegalArgumentException exception) {
            throw ApiProblemException.validationFailed(exception.getMessage());
        }
    }
}
