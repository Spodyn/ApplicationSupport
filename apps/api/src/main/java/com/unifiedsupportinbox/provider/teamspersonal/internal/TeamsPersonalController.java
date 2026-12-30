package com.unifiedsupportinbox.provider.teamspersonal.internal;

import com.unifiedsupportinbox.provider.teamspersonal.internal.TeamsPersonalService.AccountInput;
import com.unifiedsupportinbox.provider.teamspersonal.internal.TeamsPersonalService.AccountView;
import com.unifiedsupportinbox.provider.teamspersonal.internal.TeamsPersonalService.ChatsResult;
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

/** Personal Teams account administration (DEC-TEAMS-PERSONAL-001). ADMIN with manage_integrations only. */
@RestController
@RequestMapping("/api/v1/admin/integrations")
class TeamsPersonalController {

    private final TeamsPersonalService service;

    TeamsPersonalController(TeamsPersonalService service) {
        this.service = service;
    }

    @PostMapping("/teams-personal")
    ResponseEntity<AccountView> create(Authentication actor, @RequestBody AccountInput input) {
        return ResponseEntity.status(HttpStatus.CREATED).cacheControl(CacheControl.noStore()).body(service.create(actor, input));
    }

    @GetMapping("/{integrationId}/teams-personal-account")
    ResponseEntity<AccountView> get(Authentication actor, @PathVariable UUID integrationId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.view(actor, integrationId));
    }

    @PutMapping("/{integrationId}/teams-personal-account")
    ResponseEntity<AccountView> update(Authentication actor, @PathVariable UUID integrationId, @RequestBody AccountInput input) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.update(actor, integrationId, input));
    }

    @PostMapping("/{integrationId}/teams-personal-account/login")
    ResponseEntity<AccountView> login(Authentication actor, @PathVariable UUID integrationId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.login(actor, integrationId));
    }

    @PostMapping("/{integrationId}/teams-personal-account/logout")
    ResponseEntity<AccountView> logout(Authentication actor, @PathVariable UUID integrationId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.logout(actor, integrationId));
    }

    @PostMapping("/{integrationId}/teams-personal-account/refresh-chats")
    ResponseEntity<ChatsResult> refresh(Authentication actor, @PathVariable UUID integrationId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.refresh(actor, integrationId));
    }
}
