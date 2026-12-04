package com.unifiedsupportinbox.provider.discord.internal;

import com.unifiedsupportinbox.integration.IntegrationConnectionTester;
import com.unifiedsupportinbox.integration.IntegrationProvider;
import com.unifiedsupportinbox.provider.internal.ConfiguredProviderSecretResolver;
import java.util.Arrays;
import org.springframework.stereotype.Component;

/** The generic "Test connection" action for a Discord server: the bot token must still read the server. */
@Component
class DiscordConnectionTester implements IntegrationConnectionTester {

    private final DiscordServerRepository servers;
    private final ConfiguredProviderSecretResolver secrets;
    private final DiscordRestClient rest;

    DiscordConnectionTester(DiscordServerRepository servers, ConfiguredProviderSecretResolver secrets, DiscordRestClient rest) {
        this.servers = servers;
        this.secrets = secrets;
        this.rest = rest;
    }

    @Override
    public boolean supports(IntegrationProvider provider) {
        return provider == IntegrationProvider.DISCORD;
    }

    @Override
    public Result test(Request request) {
        var server = servers.find(request.integrationId()).orElse(null);
        if (server == null) return new Result(Outcome.UNAVAILABLE, "DISCORD_SERVER_REMOVED");
        byte[] token = secrets.resolve(server.secretRef(), DiscordServerService.BOT_TOKEN).orElse(null);
        if (token == null) return new Result(Outcome.UNAUTHORIZED, "DISCORD_TOKEN_MISSING");
        try {
            DiscordRestClient.Response response = rest.guild(token, server.guildId());
            if (response.ok()) return Result.success();
            if (response.status() == 408) return Result.timeout();
            if (response.status() == 401) return new Result(Outcome.UNAUTHORIZED, "DISCORD_TOKEN_INVALID");
            if (response.status() == 403 || response.status() == 404) {
                return new Result(Outcome.UNAUTHORIZED, "DISCORD_BOT_NOT_IN_SERVER");
            }
            return Result.unavailable();
        } finally {
            Arrays.fill(token, (byte) 0);
        }
    }
}
