package com.unifiedsupportinbox.provider.whatsapp.internal;

import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Meta WhatsApp Cloud API webhook (DEC-WHATSAPP-CHANNEL-001). Public, authenticated by verify token / signature. */
@RestController
@RequestMapping("/api/v1/provider-callbacks/whatsapp")
class WhatsAppWebhookController {

    private final WhatsAppWebhookService webhooks;

    WhatsAppWebhookController(WhatsAppWebhookService webhooks) {
        this.webhooks = webhooks;
    }

    @GetMapping(value = "/{integrationId}", produces = MediaType.TEXT_PLAIN_VALUE)
    ResponseEntity<String> verify(@PathVariable UUID integrationId,
            @RequestParam(name = "hub.mode", required = false) String mode,
            @RequestParam(name = "hub.verify_token", required = false) String token,
            @RequestParam(name = "hub.challenge", required = false) String challenge) {
        return ResponseEntity.ok().contentType(MediaType.TEXT_PLAIN).body(webhooks.verify(integrationId, mode, token, challenge));
    }

    @PostMapping(value = "/{integrationId}", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<Void> receive(@PathVariable UUID integrationId,
            @RequestHeader(value = "X-Hub-Signature-256", required = false) String signature,
            @RequestBody byte[] rawBody) {
        webhooks.receive(integrationId, signature, rawBody);
        return ResponseEntity.ok().build();
    }
}
