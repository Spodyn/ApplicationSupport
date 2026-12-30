package com.unifiedsupportinbox.provider.telegram.internal;

import com.unifiedsupportinbox.provider.telegram.internal.TelegramBotService.BotInput;
import com.unifiedsupportinbox.provider.telegram.internal.TelegramBotService.BotView;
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

/** Telegram bot administration (DEC-PROVIDER-TELEGRAM-001). ADMIN with manage_integrations only. */
@RestController
@RequestMapping("/api/v1/admin/integrations")
class TelegramBotController {

    private final TelegramBotService service;

    TelegramBotController(TelegramBotService service) {
        this.service = service;
    }

    @PostMapping("/telegram-bot")
    ResponseEntity<BotView> create(Authentication actor, @RequestBody BotInput input) {
        return ResponseEntity.status(HttpStatus.CREATED).cacheControl(CacheControl.noStore()).body(service.create(actor, input));
    }

    @GetMapping("/{integrationId}/telegram-bot")
    ResponseEntity<BotView> get(Authentication actor, @PathVariable UUID integrationId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.view(actor, integrationId));
    }

    @PutMapping("/{integrationId}/telegram-bot")
    ResponseEntity<BotView> update(Authentication actor, @PathVariable UUID integrationId, @RequestBody BotInput input) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.update(actor, integrationId, input));
    }
}
