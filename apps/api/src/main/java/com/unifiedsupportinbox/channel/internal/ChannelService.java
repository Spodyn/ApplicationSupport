package com.unifiedsupportinbox.channel.internal;

import com.unifiedsupportinbox.ApiProblemException;
import com.unifiedsupportinbox.audit.AuditActors;
import com.unifiedsupportinbox.audit.AuditEventStore;
import com.unifiedsupportinbox.channel.ChannelView;
import com.unifiedsupportinbox.customer.CustomerDirectory;
import com.unifiedsupportinbox.channel.ChannelGroupingStrategy;
import com.unifiedsupportinbox.integration.IntegrationProvider;
import java.util.HashSet;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class ChannelService {

    private static final String MANAGE_INTEGRATIONS = "manage_integrations";

    private final ChannelRepository channels;
    private final CustomerDirectory customers;
    private final AuditEventStore auditEvents;

    ChannelService(
            ChannelRepository channels,
            CustomerDirectory customers,
            AuditEventStore auditEvents) {
        this.channels = channels;
        this.customers = customers;
        this.auditEvents = auditEvents;
    }

    @Transactional(readOnly = true)
    List<ChannelView> list(Authentication actor) {
        requireManageIntegrations(actor);
        return channels.findAll().stream().map(ChannelRecord::toView).toList();
    }

    @Transactional
    ChannelView update(
            Authentication actor,
            UUID channelId,
            Boolean ignored,
            UUID customerId,
            ChannelGroupingStrategy groupingStrategy) {
        requireManageIntegrations(actor);

        boolean configurationRequested = customerId != null || groupingStrategy != null;
        if (!configurationRequested && ignored == null) {
            throw ApiProblemException.validationFailed("At least one channel setting must be provided.");
        }
        if ((customerId == null) != (groupingStrategy == null)) {
            throw ApiProblemException.validationFailed(
                    "customerId and groupingStrategy must be provided together.");
        }

        ChannelRecord channel = channels.findById(channelId)
                .orElseThrow(() -> ApiProblemException.notFound("Channel was not found."));

        ChannelRecord before = channel;
        if (configurationRequested) {
            if (!channels.activeCustomerExists(customerId)) {
                throw ApiProblemException.validationFailed("Customer must exist and be active.");
            }
            validateGrouping(channel.provider(), groupingStrategy);
            channel = channels.configure(channelId, customerId, groupingStrategy);
        }
        if (ignored != null) {
            channel = channels.setIgnored(channelId, ignored);
        }
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("customerId", channel.customerId());
        metadata.put("ignored", channel.ignored());
        metadata.put("groupingStrategy", channel.groupingStrategy().name());
        auditEvents.appendChange(AuditActors.type(actor), AuditActors.userId(actor), "CHANNEL_CONFIGURATION_UPDATED",
                "CHANNEL", channel.id(), settings(before), settings(channel), metadata);
        return channel.toView();
    }

    @Transactional
    int setTelegramMonitoring(Authentication actor, UUID integrationId, List<UUID> channelIds, boolean monitored) {
        requireManageIntegrations(actor);
        if (new HashSet<>(channelIds).size() != channelIds.size()) {
            throw ApiProblemException.validationFailed("Channel selection contains duplicates.");
        }
        var selected = channels.lockTelegramChannels(integrationId, channelIds);
        if (selected.size() != channelIds.size()) {
            throw ApiProblemException.notFound("One or more selected Telegram chats were not found.");
        }
        if (monitored && selected.stream().anyMatch(chat ->
                !chat.active() || chat.customerId() == null || !channels.activeCustomerExists(chat.customerId()))) {
            throw ApiProblemException.validationFailed("Each monitored chat must be active and have an active customer.");
        }

        int changed = channels.setIgnored(channelIds, !monitored);
        if (changed > 0) {
            auditEvents.append(AuditActors.type(actor), AuditActors.userId(actor), "TELEGRAM_MONITORING_UPDATED",
                    "INTEGRATION", integrationId, null,
                    Map.of("channelIds", channelIds, "monitored", monitored, "updatedCount", changed));
        }
        return changed;
    }

    /** What a person can change on a channel, with the customer's name instead of its identifier. */
    private static Map<String, Object> settings(ChannelRecord channel) {
        Map<String, Object> values = new LinkedHashMap<>();
        values.put("customer", channel.customerName());
        values.put("ignored", channel.ignored());
        values.put("groupingStrategy", channel.groupingStrategy() == null ? null : channel.groupingStrategy().name());
        return values;
    }

    private static void validateGrouping(
            IntegrationProvider provider,
            ChannelGroupingStrategy groupingStrategy) {
        boolean supported = switch (provider) {
            case SLACK -> groupingStrategy == ChannelGroupingStrategy.SLACK_ROOT_THREAD;
            case TEAMS -> groupingStrategy == ChannelGroupingStrategy.TEAMS_ROOT_REPLIES;
            case TELEGRAM -> groupingStrategy == ChannelGroupingStrategy.TELEGRAM_TOPIC
                    || groupingStrategy == ChannelGroupingStrategy.TELEGRAM_CHAT_ACTIVE_CASE;
            case EMAIL -> groupingStrategy == ChannelGroupingStrategy.EMAIL_THREAD;
            case WHATSAPP -> groupingStrategy == ChannelGroupingStrategy.WHATSAPP_CONTACT;
            case DISCORD -> groupingStrategy == ChannelGroupingStrategy.DISCORD_ROOT_THREAD;
            case TEAMS_PERSONAL -> groupingStrategy == ChannelGroupingStrategy.TEAMS_PERSONAL_CHAT;
        };
        if (!supported) {
            throw ApiProblemException.validationFailed(
                    "Grouping strategy is not supported by this channel provider.");
        }
    }

    @Transactional
    ChannelView configure(Authentication actor, UUID channelId, UUID customerId, Boolean ignored) {
        requireManageIntegrations(actor);
        if (customerId != null && !customers.isActive(customerId)) {
            throw ApiProblemException.validationFailed("Channel customer must be active.");
        }
        try {
            ChannelRecord before = channels.findById(channelId).orElseThrow(() -> new IllegalArgumentException("Channel was not found."));
            ChannelRecord updated = channels.configure(channelId, customerId, ignored);
            Map<String, Object> metadata = new LinkedHashMap<>();
            metadata.put("customerId", customerId);
            metadata.put("ignored", updated.ignored());
            auditEvents.appendChange(AuditActors.type(actor), AuditActors.userId(actor), "CHANNEL_CONFIGURATION_UPDATED",
                    "CHANNEL", updated.id(), settings(before), settings(updated), metadata);
            return updated.toView();
        } catch (IllegalArgumentException exception) {
            throw ApiProblemException.notFound("Channel was not found.");
        }
    }

    private static void requireManageIntegrations(Authentication actor) {
        boolean allowed = actor != null
                && actor.isAuthenticated()
                && actor.getAuthorities().stream()
                        .anyMatch(authority -> MANAGE_INTEGRATIONS.equals(authority.getAuthority()));
        if (!allowed) throw ApiProblemException.accessDenied();
    }
}
