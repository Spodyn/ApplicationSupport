package com.unifiedsupportinbox.provider.discord.internal;

import com.unifiedsupportinbox.integration.IntegrationProvider;
import com.unifiedsupportinbox.messaging.MessageDeliveryProvider;
import com.unifiedsupportinbox.provider.discord.internal.DiscordServerRepository.DiscordServer;
import com.unifiedsupportinbox.provider.internal.ConfiguredProviderSecretResolver;
import com.unifiedsupportinbox.storage.AttachmentMetadataCatalog;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.Arrays;
import java.util.HexFormat;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Posts an agent reply to Discord (DEC-DISCORD-CHANNEL-001): into the conversation's thread when one exists,
 * otherwise in the channel as a reply to the conversation's first message. Mentions are never pinged and the
 * idempotency nonce makes a retry return the original message. Attachments are not supported.
 */
@Component
class DiscordMessageDeliveryProvider implements MessageDeliveryProvider {

    static final int MAX_TEXT = 2000;
    private final DiscordServerRepository servers;
    private final ConfiguredProviderSecretResolver secrets;
    private final DiscordRestClient rest;
    private final AttachmentMetadataCatalog attachments;
    private final JdbcTemplate jdbc;

    DiscordMessageDeliveryProvider(DiscordServerRepository servers, ConfiguredProviderSecretResolver secrets,
            DiscordRestClient rest, AttachmentMetadataCatalog attachments, JdbcTemplate jdbc) {
        this.servers = servers;
        this.secrets = secrets;
        this.rest = rest;
        this.attachments = attachments;
        this.jdbc = jdbc;
    }

    @Override
    public boolean supports(IntegrationProvider provider) {
        return provider == IntegrationProvider.DISCORD;
    }

    @Override
    public DeliveryResult deliver(DeliveryCommand command) {
        if (command.acceptedBodyRef() != null) return DeliveryResult.sent(command.acceptedBodyRef());
        DiscordServer server = servers.find(command.integrationId()).orElse(null);
        if (server == null) return DeliveryResult.permanentFailure("DISCORD_SERVER_REMOVED");
        if (!"ENABLED".equals(server.status())) return DeliveryResult.permanentFailure("DISCORD_SERVER_DISABLED");
        String channel = DiscordGatewayProtocol.snowflake(command.externalConversationId());
        if (channel == null) return DeliveryResult.permanentFailure("DISCORD_INVALID_CHANNEL");
        if (!attachments.findByMessageId(command.messageId()).isEmpty()) return DeliveryResult.permanentFailure("ATTACHMENTS_UNSUPPORTED");
        String body = command.body() == null ? "" : com.unifiedsupportinbox.messaging.RichText.words(command.body(), command.bodyFormat());
        if (body.isBlank()) return DeliveryResult.permanentFailure("MESSAGE_EMPTY");
        if (body.length() > MAX_TEXT) return DeliveryResult.permanentFailure("MESSAGE_TOO_LONG");
        String threadKey = DiscordGatewayProtocol.snowflake(command.externalThreadKey());
        String replyTo = jdbc.query("SELECT provider_message_ref FROM message_reply_targets WHERE message_id = ?",
                (rs, row) -> rs.getString(1), command.messageId()).stream().findFirst().orElse(null);
        // A thread exists for the conversation: the reply goes into it. Otherwise it answers the conversation's
        // first message in the channel, which keeps the next customer reply in the same Case.
        String target = channel;
        if (threadKey != null && servers.threadParent(server.integrationId(), threadKey).isPresent()) {
            target = threadKey;
        } else if (replyTo == null) {
            replyTo = threadKey;
        }
        byte[] token = secrets.resolve(server.secretRef(), DiscordServerService.BOT_TOKEN).orElse(null);
        if (token == null) return DeliveryResult.permanentFailure("DISCORD_TOKEN_MISSING");
        DiscordRestClient.Response response;
        try {
            response = rest.createMessage(token, target, body, replyTo, nonce(command.idempotencyKey()));
        } finally {
            Arrays.fill(token, (byte) 0);
        }
        return outcome(response, command);
    }

    static DeliveryResult outcome(DiscordRestClient.Response response, DeliveryCommand command) {
        if (response.ok()) {
            String id = response.body() == null ? null : DiscordGatewayProtocol.snowflake(response.body().path("id"));
            if (id == null) return DeliveryResult.permanentFailure("DISCORD_DELIVERY_UNCERTAIN");
            if (command.recordAcceptedBody() != null) command.recordAcceptedBody().accept(id);
            return DeliveryResult.sent(id);
        }
        if (response.status() == 429) {
            return DeliveryResult.transientFailure("PROVIDER_RATE_LIMITED", response.retryAfter() == null ? Duration.ofSeconds(5) : response.retryAfter());
        }
        if (response.status() == 401) return DeliveryResult.permanentFailure("DISCORD_TOKEN_INVALID");
        if (response.status() == 403) return DeliveryResult.permanentFailure("DISCORD_MISSING_PERMISSIONS");
        if (response.status() == 404) return DeliveryResult.permanentFailure("DISCORD_CHANNEL_NOT_FOUND");
        // The nonce makes a resend safe: Discord returns the message the first attempt created.
        if (response.status() >= 500 || response.status() == 408) return DeliveryResult.transientFailure("PROVIDER_UNAVAILABLE", Duration.ofSeconds(15));
        return DeliveryResult.permanentFailure("DISCORD_DELIVERY_REJECTED");
    }

    /** Discord nonces are at most 25 characters; the idempotency key is hashed into one. */
    static String nonce(String idempotencyKey) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(String.valueOf(idempotencyKey).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest).substring(0, 25);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
