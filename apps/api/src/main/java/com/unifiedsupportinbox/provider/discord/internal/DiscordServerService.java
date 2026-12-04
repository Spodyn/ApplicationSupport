package com.unifiedsupportinbox.provider.discord.internal;

import com.unifiedsupportinbox.ApiProblemException;
import com.unifiedsupportinbox.audit.AuditActors;
import com.unifiedsupportinbox.audit.AuditEventStore;
import com.unifiedsupportinbox.customer.CustomerDirectory;
import com.unifiedsupportinbox.integration.IntegrationProvider;
import com.unifiedsupportinbox.integration.IntegrationStatus;
import com.unifiedsupportinbox.integration.ProviderIntegrationProvisioning;
import com.unifiedsupportinbox.provider.discord.internal.DiscordServerRepository.DiscordServer;
import com.unifiedsupportinbox.provider.internal.ConfiguredProviderSecretResolver;
import com.unifiedsupportinbox.provider.internal.InstalledProviderSecrets;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * DEC-DISCORD-CHANNEL-001: an ADMIN connects a Discord server with the organization's bot. The token is verified
 * against Discord before it is stored (outside any transaction), kept write-only and encrypted, and text channels are
 * discovered switched off until an administrator turns them on in Channels.
 */
@Service
class DiscordServerService {

    static final String BOT_TOKEN = "bot-token";
    /** VIEW_CHANNEL | SEND_MESSAGES | READ_MESSAGE_HISTORY | SEND_MESSAGES_IN_THREADS. */
    static final long BOT_PERMISSIONS = (1L << 10) | (1L << 11) | (1L << 16) | (1L << 38);

    private final DiscordServerRepository servers;
    private final DiscordRestClient rest;
    private final DiscordInboundIntake intake;
    private final InstalledProviderSecrets store;
    private final ConfiguredProviderSecretResolver secrets;
    private final ProviderIntegrationProvisioning integrations;
    private final CustomerDirectory customers;
    private final AuditEventStore audit;
    private final TransactionTemplate tx;

    DiscordServerService(DiscordServerRepository servers, DiscordRestClient rest, DiscordInboundIntake intake,
            InstalledProviderSecrets store, ConfiguredProviderSecretResolver secrets,
            ProviderIntegrationProvisioning integrations, CustomerDirectory customers, AuditEventStore audit,
            PlatformTransactionManager transactions) {
        this.servers = servers;
        this.rest = rest;
        this.intake = intake;
        this.store = store;
        this.secrets = secrets;
        this.integrations = integrations;
        this.customers = customers;
        this.audit = audit;
        this.tx = new TransactionTemplate(transactions);
    }

    record ServerInput(String displayName, String applicationId, String guildId, UUID defaultCustomerId, String botToken) {
        @Override
        public String toString() {
            return "ServerInput[redacted]";
        }
    }

    record ServerView(UUID integrationId, String displayName, String status, String applicationId, String guildId,
            String guildName, UUID defaultCustomerId, boolean botTokenConfigured, String installUrl,
            Instant gatewayConnectedAt, String lastErrorCode) {}

    record RefreshResult(int discoveredChannels) {}

    static String installUrl(String applicationId, String guildId) {
        return "https://discord.com/oauth2/authorize?client_id=" + applicationId + "&scope=bot&permissions=" + BOT_PERMISSIONS
                + "&guild_id=" + guildId + "&disable_guild_select=true";
    }

    ServerView view(Authentication actor, UUID integrationId) {
        requireAdministrator(actor);
        return toView(find(integrationId));
    }

    ServerView create(Authentication actor, ServerInput input) {
        requireAdministrator(actor);
        if (input == null) throw ApiProblemException.validationFailed("Discord settings are required.");
        String applicationId = snowflake(input.applicationId(), "Application ID");
        String guildId = snowflake(input.guildId(), "Server ID");
        UUID customer = customer(input);
        byte[] token = token(input.botToken());
        try {
            String guildName = verify(token, guildId);
            String secretRef = InstalledProviderSecrets.PREFIX + "discord/" + guildId;
            UUID integrationId = tx.execute(status -> {
                if (servers.guildTaken(guildId, null)) throw ApiProblemException.conflict("This Discord server is already connected.");
                var integration = integrations.createIntegration(actor, IntegrationProvider.DISCORD,
                        displayName(input, guildName), guildId, guildName, secretRef);
                servers.insert(integration.id(), applicationId, guildId, customer);
                store.store(secretRef, BOT_TOKEN, token);
                integrations.changeStatus(actor, integration.id(), IntegrationStatus.ENABLED);
                audit(actor, integration.id(), "DISCORD_SERVER_CONNECTED", guildId, customer, true);
                return integration.id();
            });
            DiscordServer server = servers.find(Objects.requireNonNull(integrationId)).orElseThrow();
            try {
                discoverChannels(server, token);
            } catch (ApiProblemException unavailable) {
                // The server is connected; the gateway's GUILD_CREATE or "refresh channels" discovers them later.
            }
            return toView(server);
        } finally {
            Arrays.fill(token, (byte) 0);
        }
    }

    ServerView update(Authentication actor, UUID integrationId, ServerInput input) {
        requireAdministrator(actor);
        DiscordServer current = find(integrationId);
        if (input == null) throw ApiProblemException.validationFailed("Discord settings are required.");
        if (input.guildId() != null && !input.guildId().isBlank() && !input.guildId().strip().equals(current.guildId())) {
            throw ApiProblemException.validationFailed("The server ID cannot be changed. Connect the other server separately.");
        }
        String applicationId = snowflake(input.applicationId(), "Application ID");
        UUID customer = customer(input);
        boolean tokenGiven = input.botToken() != null && !input.botToken().isBlank();
        byte[] token = tokenGiven ? token(input.botToken()) : null;
        try {
            String guildName = tokenGiven ? verify(token, current.guildId()) : null;
            tx.executeWithoutResult(status -> {
                servers.update(integrationId, applicationId, customer);
                if (tokenGiven) store.store(current.secretRef(), BOT_TOKEN, token);
                String workspace = guildName == null ? current.guildName() : guildName;
                String name = input.displayName() == null || input.displayName().isBlank()
                        ? (guildName == null ? current.displayName() : displayName(input, guildName)) : displayName(input, workspace);
                integrations.updateIntegration(actor, integrationId, IntegrationProvider.DISCORD, name, current.guildId(),
                        workspace, current.secretRef());
                audit(actor, integrationId, "DISCORD_SERVER_UPDATED", current.guildId(), customer, tokenGiven);
            });
            return toView(find(integrationId));
        } finally {
            if (token != null) Arrays.fill(token, (byte) 0);
        }
    }

    /** Re-reads the server's text channels and threads; new channels arrive switched off. */
    RefreshResult refresh(Authentication actor, UUID integrationId) {
        requireAdministrator(actor);
        DiscordServer server = find(integrationId);
        byte[] token = secrets.resolve(server.secretRef(), BOT_TOKEN)
                .orElseThrow(() -> ApiProblemException.validationFailed("The bot token is missing. Enter it again."));
        try {
            return new RefreshResult(discoverChannels(server, token));
        } finally {
            Arrays.fill(token, (byte) 0);
        }
    }

    private int discoverChannels(DiscordServer server, byte[] token) {
        DiscordRestClient.Response channels = rest.channels(token, server.guildId());
        if (!channels.ok()) {
            throw ApiProblemException.validationFailed("Discord channels could not be read: " + errorCode(channels));
        }
        List<DiscordGatewayProtocol.TextChannel> found = DiscordGatewayProtocol.textChannels(channels.body());
        DiscordRestClient.Response threads = rest.activeThreads(token, server.guildId());
        tx.executeWithoutResult(status -> {
            intake.discover(server, found);
            if (threads.ok() && threads.body() != null) {
                DiscordGatewayProtocol.threads("THREAD_LIST_SYNC", threads.body())
                        .forEach(thread -> servers.recordThread(server.integrationId(), thread.id(), thread.parentId()));
            }
        });
        return found.size();
    }

    private String verify(byte[] token, String guildId) {
        DiscordRestClient.Response response = rest.guild(token, guildId);
        if (response.ok()) {
            String name = response.body() == null ? null : response.body().path("name").asText(null);
            return name == null || name.isBlank() ? guildId : DiscordGatewayProtocol.clean(name, 160);
        }
        throw ApiProblemException.validationFailed("Discord connection failed: " + errorCode(response));
    }

    private static String errorCode(DiscordRestClient.Response response) {
        return switch (response.status()) {
            case 401 -> "DISCORD_TOKEN_INVALID";
            case 403, 404 -> "DISCORD_BOT_NOT_IN_SERVER";
            case 429 -> "PROVIDER_RATE_LIMITED";
            default -> "PROVIDER_UNAVAILABLE";
        };
    }

    private DiscordServer find(UUID integrationId) {
        return servers.find(integrationId).orElseThrow(() -> ApiProblemException.notFound("Discord server was not found."));
    }

    private ServerView toView(DiscordServer server) {
        var token = secrets.resolve(server.secretRef(), BOT_TOKEN);
        token.ifPresent(bytes -> Arrays.fill(bytes, (byte) 0));
        return new ServerView(server.integrationId(), server.displayName(), server.status(), server.applicationId(),
                server.guildId(), server.guildName(), server.defaultCustomerId(), token.isPresent(),
                installUrl(server.applicationId(), server.guildId()), server.gatewayConnectedAt(), server.lastErrorCode());
    }

    private static String snowflake(String value, String label) {
        String id = value == null ? null : DiscordGatewayProtocol.snowflake(value.strip());
        if (id == null) throw ApiProblemException.validationFailed(label + " must be a Discord ID (17–20 digits).");
        return id;
    }

    private UUID customer(ServerInput input) {
        if (input.defaultCustomerId() == null || !customers.isActive(input.defaultCustomerId())) {
            throw ApiProblemException.validationFailed("Choose an active default customer for the server's channels.");
        }
        return input.defaultCustomerId();
    }

    private static byte[] token(String value) {
        if (value == null || value.isBlank()) throw ApiProblemException.validationFailed("Bot token is required.");
        String trimmed = value.strip();
        if (trimmed.length() > 512 || !trimmed.chars().allMatch(c -> c > 32 && c < 127)) {
            throw ApiProblemException.validationFailed("Bot token is invalid.");
        }
        return trimmed.getBytes(StandardCharsets.US_ASCII);
    }

    private static String displayName(ServerInput input, String guildName) {
        if (input.displayName() == null || input.displayName().isBlank()) return "Discord " + guildName;
        String name = input.displayName().strip();
        if (name.length() > 160 || name.codePoints().anyMatch(Character::isISOControl)) {
            throw ApiProblemException.validationFailed("Display name is invalid.");
        }
        return name;
    }

    private void audit(Authentication actor, UUID integrationId, String event, String guildId, UUID customer, boolean tokenGiven) {
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("guildId", guildId);
        metadata.put("defaultCustomerId", customer.toString());
        metadata.put("botTokenChanged", tokenGiven);
        audit.append(AuditActors.type(actor), AuditActors.userId(actor), event, "INTEGRATION", integrationId, null, metadata);
    }

    static void requireAdministrator(Authentication actor) {
        if (actor == null || !actor.isAuthenticated()
                || actor.getAuthorities().stream().noneMatch(authority -> "ROLE_ADMIN".equals(authority.getAuthority()))
                || actor.getAuthorities().stream().noneMatch(authority -> "manage_integrations".equals(authority.getAuthority()))) {
            throw ApiProblemException.accessDenied();
        }
    }
}
