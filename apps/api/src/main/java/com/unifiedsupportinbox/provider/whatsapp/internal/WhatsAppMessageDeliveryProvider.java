package com.unifiedsupportinbox.provider.whatsapp.internal;

import com.unifiedsupportinbox.integration.IntegrationProvider;
import com.unifiedsupportinbox.messaging.MessageDeliveryProvider;
import com.unifiedsupportinbox.provider.whatsapp.internal.WhatsAppNumberRepository.WhatsAppNumber;
import com.unifiedsupportinbox.storage.AttachmentMetadataCatalog;
import java.time.Duration;
import java.util.Arrays;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Sends an agent reply as a WhatsApp text message to the contact (DEC-WHATSAPP-CHANNEL-001). Free-form messages are
 * accepted by WhatsApp only within 24 hours of the customer's last message; the Case view and the send command
 * already block replies outside that window, and Meta's own refusal (131047) is reported as WHATSAPP_WINDOW_CLOSED.
 * Templates are out of scope, so nothing is sent outside the window. Attachments are not supported.
 */
@Component
class WhatsAppMessageDeliveryProvider implements MessageDeliveryProvider {

    static final int MAX_TEXT = 4096;
    private final WhatsAppNumberRepository numbers;
    private final WhatsAppSecrets secrets;
    private final WhatsAppGraphClient graph;
    private final AttachmentMetadataCatalog attachments;
    private final JdbcTemplate jdbc;

    WhatsAppMessageDeliveryProvider(WhatsAppNumberRepository numbers, WhatsAppSecrets secrets, WhatsAppGraphClient graph,
            AttachmentMetadataCatalog attachments, JdbcTemplate jdbc) {
        this.numbers = numbers;
        this.secrets = secrets;
        this.graph = graph;
        this.attachments = attachments;
        this.jdbc = jdbc;
    }

    @Override
    public boolean supports(IntegrationProvider provider) {
        return provider == IntegrationProvider.WHATSAPP;
    }

    @Override
    public DeliveryResult deliver(DeliveryCommand command) {
        if (command.acceptedBodyRef() != null) return DeliveryResult.sent(command.acceptedBodyRef());
        WhatsAppNumber number = numbers.find(command.integrationId()).orElse(null);
        if (number == null) return DeliveryResult.permanentFailure("WHATSAPP_NUMBER_REMOVED");
        if (!"ENABLED".equals(number.status())) return DeliveryResult.permanentFailure("WHATSAPP_NUMBER_DISABLED");
        String to = command.externalConversationId();
        if (to == null || !to.matches("[0-9]{5,20}")) return DeliveryResult.permanentFailure("WHATSAPP_INVALID_RECIPIENT");
        if (!attachments.findByMessageId(command.messageId()).isEmpty()) return DeliveryResult.permanentFailure("ATTACHMENTS_UNSUPPORTED");
        String body = command.body() == null ? "" : WhatsAppText.write(com.unifiedsupportinbox.messaging.RichText.of(command.body(), command.bodyFormat()));
        if (body.isBlank()) return DeliveryResult.permanentFailure("MESSAGE_EMPTY");
        if (body.length() > MAX_TEXT) return DeliveryResult.permanentFailure("MESSAGE_TOO_LONG");
        String context = jdbc.query("SELECT provider_message_ref FROM message_reply_targets WHERE message_id = ?",
                (rs, row) -> rs.getString(1), command.messageId()).stream().findFirst().orElse(null);
        byte[] token = secrets.resolve(number.secretRef(), WhatsAppSecrets.ACCESS_TOKEN_NAME).orElse(null);
        if (token == null) return DeliveryResult.permanentFailure("WHATSAPP_TOKEN_MISSING");
        WhatsAppGraphClient.Response response;
        try {
            response = graph.sendText(token, number.phoneNumberId(), to, body, context);
        } finally {
            Arrays.fill(token, (byte) 0);
        }
        return outcome(response, command);
    }

    static DeliveryResult outcome(WhatsAppGraphClient.Response response, DeliveryCommand command) {
        if (response.ok()) {
            String id = response.body() == null ? null : response.body().path("messages").path(0).path("id").asText(null);
            if (id == null || id.isBlank() || id.length() > 255) return DeliveryResult.permanentFailure("WHATSAPP_DELIVERY_UNCERTAIN");
            if (command.recordAcceptedBody() != null) command.recordAcceptedBody().accept(id);
            return DeliveryResult.sent(id);
        }
        Integer code = response.errorCode();
        if (code != null && code == 131047) return DeliveryResult.permanentFailure("WHATSAPP_WINDOW_CLOSED");
        if (response.status() == 401 || (code != null && code == 190)) return DeliveryResult.permanentFailure("WHATSAPP_TOKEN_INVALID");
        if (code != null && (code == 131026 || code == 131051 || code == 131030)) return DeliveryResult.permanentFailure("WHATSAPP_RECIPIENT_UNAVAILABLE");
        if (response.status() == 429 || (code != null && (code == 4 || code == 80007 || code == 130429 || code == 131048 || code == 131056))) {
            return DeliveryResult.transientFailure("PROVIDER_RATE_LIMITED", response.retryAfter() == null ? Duration.ofSeconds(30) : response.retryAfter());
        }
        // A timeout or dropped connection may follow an accepted send; WhatsApp has no idempotency key, so the
        // message is not resent automatically.
        if (response.status() == 408 || response.status() == 503 && response.body() == null) {
            return DeliveryResult.permanentFailure("WHATSAPP_DELIVERY_UNCERTAIN");
        }
        if (response.status() >= 500) return DeliveryResult.transientFailure("PROVIDER_UNAVAILABLE", Duration.ofSeconds(30));
        return DeliveryResult.permanentFailure("WHATSAPP_DELIVERY_REJECTED");
    }
}
