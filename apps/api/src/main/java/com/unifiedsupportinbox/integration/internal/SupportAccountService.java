package com.unifiedsupportinbox.integration.internal;

import com.unifiedsupportinbox.ApiProblemException;
import com.unifiedsupportinbox.audit.AuditActors;
import com.unifiedsupportinbox.audit.AuditEventStore;
import com.unifiedsupportinbox.integration.IntegrationProvider;
import com.unifiedsupportinbox.integration.IntegrationStatus;
import com.unifiedsupportinbox.integration.SupportAccountOAuth;
import com.unifiedsupportinbox.integration.SupportAccountOAuth.Outcome;
import jakarta.servlet.http.HttpSession;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Administrator flow that connects, renews and disconnects the shared SUPPORT_ACCOUNT credential of one connection.
 * The state is single-use and bound to the HTTP session and the platform. The provider HTTP exchange runs outside
 * any transaction; only the audit write is transactional. The bot credential
 * never changes here; the sender mode changes only when the administrator had chosen the shared account beforehand.
 */
@Service
class SupportAccountService {

    private static final String STATE_ATTRIBUTE = "usi.support-account.oauth.";
    private static final Duration STATE_LIFETIME = Duration.ofMinutes(10);
    private static final int MAX_CODE_LENGTH = 2048;
    private static final SecureRandom RANDOM = new SecureRandom();

    private final IntegrationRepository integrations;
    private final List<SupportAccountOAuth> flows;
    private final AuditEventStore auditEvents;
    private final TransactionTemplate transactions;

    SupportAccountService(IntegrationRepository integrations, List<SupportAccountOAuth> flows,
            AuditEventStore auditEvents, TransactionTemplate transactions) {
        this.integrations = integrations;
        this.flows = List.copyOf(flows);
        this.auditEvents = auditEvents;
        this.transactions = transactions;
    }

    String start(Authentication actor, HttpSession session, UUID integrationId) {
        IntegrationService.requireManageIntegrations(actor);
        IntegrationRecord integration = active(integrationId)
                .orElseThrow(() -> ApiProblemException.validationFailed("Enable the integration before connecting its account."));
        SupportAccountOAuth flow = flow(integration.provider());
        if (!flow.ready(integrationId)) {
            throw ApiProblemException.validationFailed("OAuth for the " + integration.provider() + " support account is not configured.");
        }
        String state = randomToken();
        String verifier = randomToken();
        session.setAttribute(STATE_ATTRIBUTE + integration.provider(), state + "|"
                + Instant.now().plus(STATE_LIFETIME).toEpochMilli() + "|" + verifier + "|" + integrationId);
        return flow.authorizeUrl(integrationId, state, challenge(verifier), integration.workspaceExternalId());
    }

    /** The connection this browser is signing an account in for; only names it in the result page. */
    static Optional<UUID> pendingConnection(HttpSession session, String provider) {
        if (!(session.getAttribute(STATE_ATTRIBUTE + provider) instanceof String stored)) return Optional.empty();
        String[] parts = stored.split("\\|");
        return parts.length == 4 ? Optional.of(UUID.fromString(parts[3])) : Optional.empty();
    }

    Outcome callback(Authentication actor, HttpSession session, String providerName,
            String code, String state, String error) {
        IntegrationService.requireManageIntegrations(actor);
        IntegrationProvider provider = IntegrationService.senderModeProvider(providerName);
        Optional<Pending> pending = consumeMatchingState(session, provider, state);
        if (pending.isEmpty()) return Outcome.STATE_MISMATCH;
        if (error != null && !error.isBlank()) {
            return "access_denied".equals(error) ? Outcome.ACCESS_DENIED : Outcome.PROVIDER_ERROR;
        }
        if (code == null || code.isBlank() || code.length() > MAX_CODE_LENGTH) return Outcome.MISSING_CODE;
        Optional<IntegrationRecord> integration = active(pending.get().integrationId()).filter(row -> row.provider() == provider);
        if (integration.isEmpty()) return Outcome.NO_INTEGRATION;
        Outcome outcome = flow(provider).connect(integration.get().id(), code, pending.get().verifier(), integration.get().workspaceExternalId());
        if (outcome == Outcome.CONNECTED) {
            transactions.executeWithoutResult(status -> {
                integrations.invalidateQueuedSupportAccountReplies(integration.get().id());
                appendAudit(actor, integration.get(), "SUPPORT_ACCOUNT_CONNECTED");
                applyPlannedMode(actor, integration.get());
            });
        }
        return outcome;
    }

    /** Idempotent: removes only the support-account credential of this connection. */
    void disconnect(Authentication actor, UUID integrationId) {
        IntegrationService.requireManageIntegrations(actor);
        IntegrationRecord integration = integrations.findById(integrationId)
                .orElseThrow(() -> ApiProblemException.notFound("Integration was not found."));
        flow(integration.provider());
        transactions.executeWithoutResult(status -> {
            boolean removed = integrations.deleteSupportAccountCredential(SupportAccountOAuth.secretRef(integrationId));
            // The copy kept for the release before DEC-MANY-CONNECTIONS-001 must not outlive the disconnection.
            integrations.deleteSupportAccountCredential("installed/support-account/"
                    + integration.provider().name().toLowerCase(java.util.Locale.ROOT));
            if (removed) appendAudit(actor, integration, "SUPPORT_ACCOUNT_DISCONNECTED");
        });
    }

    private void applyPlannedMode(Authentication actor, IntegrationRecord integration) {
        var mode = integrations.findSenderMode(integration.id()).orElseThrow();
        if (!"SUPPORT_ACCOUNT".equals(mode.plannedMode()) || !"BOT".equals(mode.mode())) return;
        if (!integrations.updateSenderMode(integration.id(), "SUPPORT_ACCOUNT", mode.version())) return;
        auditEvents.append(AuditActors.type(actor), AuditActors.userId(actor), "SENDER_MODE_CHANGED", "INTEGRATION",
                integration.id(), null, Map.of("provider", integration.provider().name(), "previousMode", mode.mode(),
                        "mode", "SUPPORT_ACCOUNT", "version", mode.version() + 1));
    }

    private void appendAudit(Authentication actor, IntegrationRecord integration, String action) {
        auditEvents.append(AuditActors.type(actor), AuditActors.userId(actor), action, "INTEGRATION",
                integration.id(), null, Map.of("provider", integration.provider().name()));
    }

    private SupportAccountOAuth flow(IntegrationProvider provider) {
        return flows.stream().filter(flow -> flow.provider() == provider).findFirst()
                .orElseThrow(() -> ApiProblemException.validationFailed("Support account is not available for " + provider + "."));
    }

    private Optional<IntegrationRecord> active(UUID integrationId) {
        return integrations.findById(integrationId).filter(row -> row.status() != IntegrationStatus.DISABLED);
    }

    private record Pending(String verifier, UUID integrationId) {
    }

    /** A mismatch leaves the pending state untouched, so a forged callback cannot cancel the real flow. */
    private static Optional<Pending> consumeMatchingState(HttpSession session, IntegrationProvider provider, String actual) {
        String attribute = STATE_ATTRIBUTE + provider;
        if (!(session.getAttribute(attribute) instanceof String stored) || actual == null) return Optional.empty();
        String[] parts = stored.split("\\|");
        if (parts.length != 4) return Optional.empty();
        try {
            if (Instant.now().toEpochMilli() > Long.parseLong(parts[1])) return Optional.empty();
        } catch (NumberFormatException invalid) {
            return Optional.empty();
        }
        boolean matches = MessageDigest.isEqual(parts[0].getBytes(StandardCharsets.US_ASCII),
                actual.getBytes(StandardCharsets.US_ASCII));
        if (!matches) return Optional.empty();
        session.removeAttribute(attribute);
        return Optional.of(new Pending(parts[2], UUID.fromString(parts[3])));
    }

    private static String randomToken() {
        byte[] random = new byte[32];
        RANDOM.nextBytes(random);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(random);
    }

    private static String challenge(String verifier) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(StandardCharsets.US_ASCII));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(digest);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
