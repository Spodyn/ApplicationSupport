package com.unifiedsupportinbox.provider.discord.internal;

import com.unifiedsupportinbox.InboundEventStore;
import com.unifiedsupportinbox.channel.ChannelDiscovery;
import com.unifiedsupportinbox.channel.ChannelGroupingStrategy;
import com.unifiedsupportinbox.channel.DiscoveredChannel;
import com.unifiedsupportinbox.integration.IntegrationHealthReporter;
import com.unifiedsupportinbox.provider.discord.internal.DiscordGatewayProtocol.GuildMessage;
import com.unifiedsupportinbox.provider.discord.internal.DiscordServerRepository.DiscordServer;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Durably accepts Discord gateway dispatches (DEC-DISCORD-CHANNEL-001). Grouping: a message posted directly in a
 * channel starts its own conversation (thread key = its id); a reply to a known message, or a message inside a thread
 * started from it, joins that conversation. Text channels are discovered ignored, so nothing is read until an
 * administrator turns a channel on.
 */
@Service
class DiscordInboundIntake {

    static final String PROVIDER = "DISCORD";
    private final DiscordServerRepository servers;
    private final InboundEventStore events;
    private final ChannelDiscovery channels;
    private final ObjectMapper json;
    private final IntegrationHealthReporter health;
    private final TransactionTemplate tx;

    DiscordInboundIntake(DiscordServerRepository servers, InboundEventStore events, ChannelDiscovery channels,
            ObjectMapper json, IntegrationHealthReporter health, PlatformTransactionManager transactions) {
        this.servers = servers;
        this.events = events;
        this.channels = channels;
        this.json = json;
        this.health = health;
        this.tx = new TransactionTemplate(transactions);
    }

    /** Handles one gateway dispatch for the server; unknown events are ignored. */
    void dispatch(DiscordServer server, String type, JsonNode data) {
        if (type == null || data == null) return;
        String guild = DiscordGatewayProtocol.snowflake(data.path("guild_id"));
        if ("GUILD_CREATE".equals(type)) guild = DiscordGatewayProtocol.snowflake(data.path("id"));
        if (guild != null && !guild.equals(server.guildId())) return;
        String eventGuild = guild;
        tx.executeWithoutResult(status -> {
            if ("GUILD_CREATE".equals(type)) discover(server, DiscordGatewayProtocol.textChannels(data.path("channels")));
            if (eventGuild != null && ("CHANNEL_CREATE".equals(type) || "CHANNEL_UPDATE".equals(type))) {
                discover(server, DiscordGatewayProtocol.textChannels(data));
            }
            DiscordGatewayProtocol.threads(type, data).forEach(thread ->
                    servers.recordThread(server.integrationId(), thread.id(), thread.parentId()));
            if ("MESSAGE_CREATE".equals(type)) {
                GuildMessage message = DiscordGatewayProtocol.message(data);
                if (message != null && message.guildId().equals(server.guildId())) accept(server, message);
            }
        });
    }

    void discover(DiscordServer server, List<DiscordGatewayProtocol.TextChannel> found) {
        found.forEach(channel -> channels.upsert(new DiscoveredChannel(server.integrationId(), channel.id(), channel.name(),
                ChannelGroupingStrategy.DISCORD_ROOT_THREAD, true, null, "{\"discordChannel\":true}", server.defaultCustomerId())));
    }

    private void accept(DiscordServer server, GuildMessage message) {
        String parent = servers.threadParent(server.integrationId(), message.channelId()).orElse(null);
        String channel = parent == null ? message.channelId() : parent;
        String threadKey;
        if (parent != null) {
            threadKey = message.channelId();
        } else if (message.referencedMessageId() != null) {
            threadKey = servers.threadKeyOfMessage(server.integrationId(), message.referencedMessageId())
                    .orElse(message.messageId());
        } else {
            threadKey = message.messageId();
        }
        var payload = json.createObjectNode()
                .put("discordMessage", message.messageId())
                .put("channel", channel)
                .put("threadKey", threadKey)
                .put("authorId", message.authorId())
                .put("authorName", message.authorName())
                .put("text", message.content())
                .put("sentAt", message.sentAt().toString());
        events.persistAuthenticated(PROVIDER, server.integrationId(), message.messageId(), payload.toString(),
                UUID.randomUUID().toString());
        health.providerEventReceived(server.integrationId(), java.time.Instant.now());
    }
}
