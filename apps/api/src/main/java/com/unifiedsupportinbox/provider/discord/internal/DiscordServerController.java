package com.unifiedsupportinbox.provider.discord.internal;

import com.unifiedsupportinbox.provider.discord.internal.DiscordServerService.RefreshResult;
import com.unifiedsupportinbox.provider.discord.internal.DiscordServerService.ServerInput;
import com.unifiedsupportinbox.provider.discord.internal.DiscordServerService.ServerView;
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

/** Discord server administration (DEC-DISCORD-CHANNEL-001). ADMIN with manage_integrations only. */
@RestController
@RequestMapping("/api/v1/admin/integrations")
class DiscordServerController {

    private final DiscordServerService service;

    DiscordServerController(DiscordServerService service) {
        this.service = service;
    }

    @PostMapping("/discord")
    ResponseEntity<ServerView> create(Authentication actor, @RequestBody ServerInput input) {
        return ResponseEntity.status(HttpStatus.CREATED).cacheControl(CacheControl.noStore()).body(service.create(actor, input));
    }

    @GetMapping("/{integrationId}/discord-server")
    ResponseEntity<ServerView> get(Authentication actor, @PathVariable UUID integrationId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.view(actor, integrationId));
    }

    @PutMapping("/{integrationId}/discord-server")
    ResponseEntity<ServerView> update(Authentication actor, @PathVariable UUID integrationId, @RequestBody ServerInput input) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.update(actor, integrationId, input));
    }

    @PostMapping("/{integrationId}/discord-server/refresh-channels")
    ResponseEntity<RefreshResult> refresh(Authentication actor, @PathVariable UUID integrationId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.refresh(actor, integrationId));
    }
}
