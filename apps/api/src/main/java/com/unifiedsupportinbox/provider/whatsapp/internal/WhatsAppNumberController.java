package com.unifiedsupportinbox.provider.whatsapp.internal;

import com.unifiedsupportinbox.provider.whatsapp.internal.WhatsAppNumberService.NumberInput;
import com.unifiedsupportinbox.provider.whatsapp.internal.WhatsAppNumberService.NumberView;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** WhatsApp Business number administration (DEC-WHATSAPP-CHANNEL-001). ADMIN with manage_integrations only. */
@RestController
@RequestMapping("/api/v1/admin/integrations")
class WhatsAppNumberController {

    private final WhatsAppNumberService service;

    WhatsAppNumberController(WhatsAppNumberService service) {
        this.service = service;
    }

    @PostMapping("/whatsapp")
    ResponseEntity<NumberView> create(Authentication actor, @RequestBody NumberInput input) {
        return ResponseEntity.status(HttpStatus.CREATED).cacheControl(CacheControl.noStore()).body(service.create(actor, input));
    }

    @GetMapping("/{integrationId}/whatsapp-number")
    ResponseEntity<NumberView> get(Authentication actor, @PathVariable UUID integrationId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.view(actor, integrationId));
    }

    @PutMapping("/{integrationId}/whatsapp-number")
    ResponseEntity<NumberView> update(Authentication actor, @PathVariable UUID integrationId, @RequestBody NumberInput input) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.update(actor, integrationId, input));
    }
}
