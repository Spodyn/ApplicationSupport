package com.unifiedsupportinbox.integration.internal;

import com.unifiedsupportinbox.ApiProblemException;
import com.unifiedsupportinbox.audit.AuditActors;
import com.unifiedsupportinbox.audit.AuditEventStore;
import com.unifiedsupportinbox.integration.IntegrationProvider;
import com.unifiedsupportinbox.integration.IntegrationStatus;
import com.unifiedsupportinbox.integration.SupportAccountOAuth;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Versioned administrator change of the sender of one connection (DEC-MANY-CONNECTIONS-001). It writes only the mode row and the audit event,
 * so discovery and history-window settings stay as they are. No provider HTTP is performed.
 */
@Service
class SenderModeService {

    private static final String SUPPORT_ACCOUNT = "SUPPORT_ACCOUNT";
    /** Providers whose SUPPORT_ACCOUNT implementation passed the full-readiness gate (DEC-SENDER-MODE-001). */
    private static final Set<IntegrationProvider> SUPPORT_ACCOUNT_READY =
            Set.of(IntegrationProvider.SLACK, IntegrationProvider.TEAMS);

    private final IntegrationRepository integrations;
    private final List<SupportAccountOAuth> flows;
    private final AuditEventStore auditEvents;

    SenderModeService(IntegrationRepository integrations,
            List<SupportAccountOAuth> flows, AuditEventStore auditEvents) {
        this.integrations = integrations;
        this.flows = List.copyOf(flows);
        this.auditEvents = auditEvents;
    }

    @Transactional(readOnly = true)
    SenderModeView get(Authentication actor, UUID integrationId) {
        return view(integration(actor, integrationId));
    }

    @Transactional
    SenderModeView change(Authentication actor, UUID integrationId, String mode, long expectedVersion) {
        IntegrationRecord integration = integration(actor, integrationId);
        SenderModeView current = view(integration);
        if (current.version() != expectedVersion) throw versionConflict();
        if (current.mode().equals(mode)) return current;
        if (SUPPORT_ACCOUNT.equals(mode)) requireUsableSupportAccount(integration);
        if (!integrations.updateSenderMode(integrationId, mode, expectedVersion)) throw versionConflict();
        auditEvents.append(AuditActors.type(actor), AuditActors.userId(actor), "SENDER_MODE_CHANGED", "INTEGRATION",
                integrationId, null, Map.of("provider", current.provider().name(), "previousMode", current.mode(),
                        "mode", mode, "version", expectedVersion + 1));
        return view(integration);
    }

    /**
     * Chooses the sender before its shared account is connected. An account that is already usable is
     * changed with {@link #change}; here the choice waits and takes effect when the account is authorised.
     */
    @Transactional
    SenderModeView plan(Authentication actor, UUID integrationId, String mode) {
        IntegrationRecord integration = integration(actor, integrationId);
        SenderModeView current = view(integration);
        if (current.plannedMode().equals(mode)) return current;
        integrations.planSenderMode(integrationId, mode);
        auditEvents.append(AuditActors.type(actor), AuditActors.userId(actor), "SENDER_MODE_PLANNED", "INTEGRATION",
                integrationId, null, Map.of("provider", current.provider().name(), "mode", current.mode(), "plannedMode", mode));
        return view(integration);
    }

    /** The sender proposed for the next connection of a provider; it never changes an existing one. */
    @Transactional(readOnly = true)
    SenderDefaultView nextConnection(Authentication actor, String providerName) {
        IntegrationService.requireManageIntegrations(actor);
        IntegrationProvider provider = IntegrationService.senderModeProvider(providerName);
        return new SenderDefaultView(provider, integrations.defaultSenderMode(provider));
    }

    @Transactional
    SenderDefaultView chooseForNextConnection(Authentication actor, String providerName, String mode) {
        SenderDefaultView current = nextConnection(actor, providerName);
        if (current.mode().equals(mode)) return current;
        integrations.saveDefaultSenderMode(current.provider(), mode);
        return new SenderDefaultView(current.provider(), mode);
    }

    record SenderDefaultView(IntegrationProvider provider, String mode) {
    }

    private IntegrationRecord integration(Authentication actor, UUID integrationId) {
        IntegrationService.requireManageIntegrations(actor);
        IntegrationRecord integration = integrations.findById(integrationId)
                .orElseThrow(() -> ApiProblemException.notFound("Integration was not found."));
        IntegrationService.senderModeProvider(integration.provider().name());
        return integration;
    }

    private SenderModeView view(IntegrationRecord integration) {
        var sender = integrations.findSenderMode(integration.id())
                .orElseThrow(() -> new IllegalStateException("Sender row is missing for " + integration.id()));
        var account = account(integration);
        return new SenderModeView(integration.provider(), sender.mode(), sender.version(), account.isPresent(),
                sender.plannedMode() == null ? sender.mode() : sender.plannedMode(),
                account.map(SupportAccountOAuth.Account::name).orElse(null));
    }

    private Optional<SupportAccountOAuth.Account> account(IntegrationRecord integration) {
        return flows.stream().filter(flow -> flow.provider() == integration.provider()).findFirst()
                .flatMap(flow -> flow.connectedAccount(integration.id()));
    }

    private void requireUsableSupportAccount(IntegrationRecord integration) {
        IntegrationProvider provider = integration.provider();
        String workspace = account(integration)
                .map(SupportAccountOAuth.Account::workspace)
                .orElseThrow(() -> ApiProblemException.validationFailed("Connect the " + provider + " support account first."));
        if (integration.status() == IntegrationStatus.DISABLED || !workspace.equals(integration.workspaceExternalId())) {
            throw ApiProblemException.validationFailed("The support account does not belong to the active integration.");
        }
        if (!SUPPORT_ACCOUNT_READY.contains(provider)) {
            throw ApiProblemException.validationFailed("SUPPORT_ACCOUNT is not ready for " + provider + " yet.");
        }
    }

    private static ApiProblemException versionConflict() {
        return ApiProblemException.conflict("Sender mode was changed in the meantime. Reload and try again.");
    }
}
