package com.unifiedsupportinbox.provider.telegram.internal;

import com.unifiedsupportinbox.ApiProblemException;
import com.unifiedsupportinbox.audit.AuditActors;
import com.unifiedsupportinbox.audit.AuditEventStore;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/admin/integrations/{integrationId}/telegram-account")
class TdlibAccountController {
    private final ObjectProvider<TdlibAccount> accounts;
    private final AuditEventStore audit;
    private final TransactionTemplate transactions;

    TdlibAccountController(ObjectProvider<TdlibAccount> accounts, AuditEventStore audit,
            PlatformTransactionManager transactionManager) {
        this.accounts = accounts;
        this.audit = audit;
        this.transactions = new TransactionTemplate(transactionManager);
    }

    @GetMapping
    ResponseEntity<TdlibAccount.View> view(Authentication actor, @PathVariable UUID integrationId) {
        requireAdministrator(actor);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(account().view(integrationId));
    }

    @PostMapping("/authorize")
    ResponseEntity<TdlibAccount.View> authorize(Authentication actor, @PathVariable UUID integrationId,
            @Valid @RequestBody AuthorizationRequest input) {
        requireAdministrator(actor);
        try {
            account().authorize(integrationId, input.action(), input.value());
            appendAudit(actor, integrationId, "TELEGRAM_AUTHORIZATION_SUBMITTED");
            return view(actor, integrationId);
        } catch (TdlibProcess.Unavailable unavailable) {
            throw ApiProblemException.conflict("Telegram account is unavailable.");
        }
    }

    @PostMapping("/discover")
    ResponseEntity<TdlibAccount.View> discover(Authentication actor, @PathVariable UUID integrationId) {
        requireAdministrator(actor);
        try {
            account().discover(integrationId);
            appendAudit(actor, integrationId, "TELEGRAM_DISCOVERY_REQUESTED");
            return view(actor, integrationId);
        } catch (TdlibProcess.Unavailable unavailable) {
            throw ApiProblemException.conflict("Telegram account is unavailable.");
        }
    }

    @PutMapping("/discover")
    ResponseEntity<TdlibAccount.View> automaticDiscovery(Authentication actor, @PathVariable UUID integrationId,
            @Valid @RequestBody AutomaticDiscoveryRequest input) {
        requireAdministrator(actor);
        try {
            account().automaticDiscovery(integrationId, input.enabled());
            appendAudit(actor, integrationId, "TELEGRAM_AUTOMATIC_DISCOVERY_CONFIGURED");
            return view(actor, integrationId);
        } catch (TdlibProcess.Unavailable unavailable) {
            throw ApiProblemException.conflict("Telegram account is unavailable.");
        }
    }

    @PostMapping("/disconnect")
    ResponseEntity<TdlibAccount.View> disconnect(Authentication actor, @PathVariable UUID integrationId) {
        requireAdministrator(actor);
        try {
            if (account().disconnect(integrationId)) {
                appendAudit(actor, integrationId, "TELEGRAM_SESSION_REVOCATION_REQUESTED");
            }
            return view(actor, integrationId);
        } catch (TdlibProcess.Unavailable unavailable) {
            throw ApiProblemException.conflict("Telegram account is unavailable.");
        }
    }

    private TdlibAccount account() {
        var account = accounts.getIfAvailable();
        if (account == null) throw ApiProblemException.conflict("Telegram account integration is disabled.");
        return account;
    }

    private void appendAudit(Authentication actor, UUID integrationId, String event) {
        transactions.executeWithoutResult(status -> audit.append(
                AuditActors.type(actor), AuditActors.userId(actor), event, "INTEGRATION", integrationId, null, Map.of()));
    }

    private static void requireAdministrator(Authentication actor) {
        if (actor == null || !actor.isAuthenticated()
                || actor.getAuthorities().stream().noneMatch(a -> "ROLE_ADMIN".equals(a.getAuthority()))
                || actor.getAuthorities().stream().noneMatch(a -> "manage_integrations".equals(a.getAuthority()))) {
            throw ApiProblemException.accessDenied();
        }
    }

    record AutomaticDiscoveryRequest(@jakarta.validation.constraints.NotNull Boolean enabled) {}

    record AuthorizationRequest(@NotBlank @Size(max = 16) String action, @Size(max = 512) String value) {
        @Override public String toString() { return "TelegramAuthorizationRequest[redacted]"; }
    }
}
