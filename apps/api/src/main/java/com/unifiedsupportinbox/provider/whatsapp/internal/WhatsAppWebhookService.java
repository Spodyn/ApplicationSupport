package com.unifiedsupportinbox.provider.whatsapp.internal;

import com.unifiedsupportinbox.ApiProblemException;
import com.unifiedsupportinbox.InboundEventStore;
import com.unifiedsupportinbox.channel.ChannelDiscovery;
import com.unifiedsupportinbox.channel.ChannelGroupingStrategy;
import com.unifiedsupportinbox.channel.DiscoveredChannel;
import com.unifiedsupportinbox.integration.IntegrationHealthReporter;
import com.unifiedsupportinbox.provider.whatsapp.internal.WhatsAppNumberRepository.WhatsAppNumber;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * DEC-WHATSAPP-CHANNEL-001 webhook boundary. The raw body is authenticated with HMAC-SHA256 under the number's Meta
 * app secret before it is parsed; each customer message is durably stored as an inbound event (idempotent on the
 * WhatsApp message id) and its sender is discovered as a channel mapped to the number's default Customer.
 */
@Service
class WhatsAppWebhookService {

    static final String PROVIDER = "WHATSAPP";
    static final int MAX_BODY_BYTES = 1024 * 1024;
    private final WhatsAppNumberRepository numbers;
    private final WhatsAppSecrets secrets;
    private final InboundEventStore events;
    private final ChannelDiscovery channels;
    private final ObjectMapper json;
    private final IntegrationHealthReporter health;
    private final TransactionTemplate tx;

    WhatsAppWebhookService(WhatsAppNumberRepository numbers, WhatsAppSecrets secrets, InboundEventStore events,
            ChannelDiscovery channels, ObjectMapper json, IntegrationHealthReporter health, PlatformTransactionManager transactions) {
        this.numbers = numbers;
        this.secrets = secrets;
        this.events = events;
        this.channels = channels;
        this.json = json;
        this.health = health;
        this.tx = new TransactionTemplate(transactions);
    }

    /** Meta's subscription check: echo the challenge only for this number's verify token. */
    String verify(UUID integrationId, String mode, String token, String challenge) {
        WhatsAppNumber number = numbers.find(integrationId).orElseThrow(ApiProblemException::accessDenied);
        if (!"subscribe".equals(mode) || token == null || challenge == null || challenge.length() > 256
                || !challenge.chars().allMatch(c -> c > 32 && c < 127)) {
            throw ApiProblemException.accessDenied();
        }
        String expected = secrets.text(number.secretRef(), WhatsAppSecrets.VERIFY_TOKEN_NAME).orElseThrow(ApiProblemException::accessDenied);
        if (!MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8), token.getBytes(StandardCharsets.UTF_8))) {
            throw ApiProblemException.accessDenied();
        }
        return challenge;
    }

    /** Returns the number of customer messages accepted. */
    int receive(UUID integrationId, String signature, byte[] rawBody) {
        WhatsAppNumber number = numbers.find(integrationId).orElseThrow(ApiProblemException::authenticationRequired);
        if (rawBody == null || rawBody.length > MAX_BODY_BYTES) throw ApiProblemException.validationFailed("Webhook body is too large.");
        if (!signatureMatches(number, signature, rawBody)) throw ApiProblemException.authenticationRequired();
        if (!"ENABLED".equals(number.status())) return 0;
        JsonNode root;
        try {
            root = json.readTree(rawBody);
        } catch (JacksonException malformed) {
            throw ApiProblemException.validationFailed("Webhook body is not valid JSON.");
        }
        var messages = WhatsAppPayloads.messages(root).stream()
                .filter(message -> number.phoneNumberId().equals(message.phoneNumberId()))
                .toList();
        tx.executeWithoutResult(status -> messages.forEach(message -> accept(number, message)));
        return messages.size();
    }

    private void accept(WhatsAppNumber number, WhatsAppPayloads.Incoming message) {
        String name = message.profileName() == null ? "+" + message.waId() : message.profileName() + " (+" + message.waId() + ")";
        channels.upsert(new DiscoveredChannel(number.integrationId(), message.waId(), WhatsAppPayloads.clean(name, 255),
                ChannelGroupingStrategy.WHATSAPP_CONTACT, true, message.sentAt(), "{\"whatsappContact\":true}",
                number.defaultCustomerId()));
        var payload = json.createObjectNode()
                .put("whatsappMessage", message.messageId())
                .put("from", message.waId())
                .put("profileName", message.profileName())
                .put("text", message.body())
                .put("sentAt", message.sentAt().toString())
                .put("context", message.contextMessageId());
        events.persistAuthenticated(PROVIDER, number.integrationId(), message.messageId(), payload.toString(),
                UUID.randomUUID().toString());
        health.providerEventReceived(number.integrationId(), java.time.Instant.now());
    }

    private boolean signatureMatches(WhatsAppNumber number, String header, byte[] rawBody) {
        if (header == null || !header.startsWith("sha256=") || header.length() != 71) return false;
        byte[] supplied;
        try {
            supplied = HexFormat.of().parseHex(header.substring(7));
        } catch (IllegalArgumentException invalid) {
            return false;
        }
        byte[] secret = secrets.resolve(number.secretRef(), WhatsAppSecrets.APP_SECRET_NAME).orElse(null);
        if (secret == null) return false;
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret, "HmacSHA256"));
            return MessageDigest.isEqual(mac.doFinal(rawBody), supplied);
        } catch (GeneralSecurityException unavailable) {
            return false;
        } finally {
            Arrays.fill(secret, (byte) 0);
        }
    }
}
