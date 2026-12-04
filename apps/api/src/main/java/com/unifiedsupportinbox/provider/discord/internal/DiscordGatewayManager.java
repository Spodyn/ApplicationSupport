package com.unifiedsupportinbox.provider.discord.internal;

import com.unifiedsupportinbox.provider.discord.internal.DiscordServerRepository.DiscordServer;
import com.unifiedsupportinbox.provider.internal.ConfiguredProviderSecretResolver;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Keeps one gateway connection per enabled Discord server across the cluster: a database lease decides which
 * application instance connects, is renewed on every tick and released on shutdown (DEC-DISCORD-CHANNEL-001).
 * Disabled in tests, which drive the intake directly.
 */
@Component
@ConditionalOnProperty(name = "usi.discord.gateway.enabled", havingValue = "true")
class DiscordGatewayManager implements DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(DiscordGatewayManager.class);
    private static final Duration LEASE = Duration.ofSeconds(60);
    private static final Duration FATAL_BACKOFF = Duration.ofMinutes(10);
    private final UUID instance = UUID.randomUUID();
    private final DiscordServerRepository servers;
    private final DiscordInboundIntake intake;
    private final ConfiguredProviderSecretResolver secrets;
    private final ObjectMapper json;
    private final URI gatewayUrl;
    private final ScheduledExecutorService scheduler = Executors.newScheduledThreadPool(2, runnable -> {
        Thread thread = new Thread(runnable, "discord-gateway");
        thread.setDaemon(true);
        return thread;
    });
    private final Map<UUID, DiscordGatewayConnection> connections = new ConcurrentHashMap<>();
    private final Map<UUID, Instant> refusedUntil = new ConcurrentHashMap<>();

    DiscordGatewayManager(DiscordServerRepository servers, DiscordInboundIntake intake, ConfiguredProviderSecretResolver secrets,
            ObjectMapper json, @Value("${usi.providers.discord.gateway-url:wss://gateway.discord.gg}") String gatewayUrl) {
        this.servers = servers;
        this.intake = intake;
        this.secrets = secrets;
        this.json = json;
        this.gatewayUrl = URI.create(gatewayUrl);
    }

    @Scheduled(fixedDelayString = "${usi.discord.gateway.tick:15s}")
    void tick() {
        var enabled = servers.enabled();
        Set<UUID> wanted = enabled.stream().map(DiscordServer::integrationId).collect(Collectors.toSet());
        for (DiscordServer server : enabled) {
            UUID id = server.integrationId();
            DiscordGatewayConnection current = connections.get(id);
            if (current != null && current.closed()) {
                connections.remove(id);
                current = null;
            }
            Instant refused = refusedUntil.get(id);
            if (current == null && refused != null && refused.isAfter(Instant.now())) continue;
            if (!servers.lease(id, instance, LEASE)) {
                if (current != null) stop(id);
                continue;
            }
            if (current == null) connect(server);
        }
        connections.keySet().stream().filter(id -> !wanted.contains(id)).toList().forEach(this::stop);
    }

    private void connect(DiscordServer server) {
        UUID id = server.integrationId();
        byte[] token = secrets.resolve(server.secretRef(), DiscordServerService.BOT_TOKEN).orElse(null);
        if (token == null) {
            servers.failed(id, "DISCORD_TOKEN_MISSING");
            servers.release(id, instance);
            refusedUntil.put(id, Instant.now().plus(FATAL_BACKOFF));
            return;
        }
        String value = new String(token, StandardCharsets.US_ASCII);
        Arrays.fill(token, (byte) 0);
        DiscordGatewayConnection connection = new DiscordGatewayConnection(value, gatewayUrl, json, new DiscordGatewayConnection.Callbacks() {
            @Override
            public void ready() {
                refusedUntil.remove(id);
                servers.connected(id, instance);
            }

            @Override
            public void dispatch(String type, JsonNode data) {
                try {
                    servers.find(id).ifPresent(current -> intake.dispatch(current, type, data));
                } catch (RuntimeException failure) {
                    log.warn("Discord dispatch {} could not be stored: {}", type, failure.getClass().getSimpleName());
                }
            }

            @Override
            public void fatal(String errorCode) {
                servers.failed(id, errorCode);
                servers.release(id, instance);
                refusedUntil.put(id, Instant.now().plus(FATAL_BACKOFF));
            }
        }, scheduler);
        connections.put(id, connection);
        connection.start();
    }

    private void stop(UUID id) {
        DiscordGatewayConnection connection = connections.remove(id);
        if (connection != null) connection.close();
        servers.release(id, instance);
    }

    @Override
    public void destroy() {
        connections.keySet().stream().toList().forEach(this::stop);
        scheduler.shutdownNow();
    }
}
