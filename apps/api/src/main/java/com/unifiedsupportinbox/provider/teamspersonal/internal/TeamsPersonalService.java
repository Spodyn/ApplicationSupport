package com.unifiedsupportinbox.provider.teamspersonal.internal;

import com.unifiedsupportinbox.ApiProblemException;
import com.unifiedsupportinbox.audit.AuditActors;
import com.unifiedsupportinbox.audit.AuditEventStore;
import com.unifiedsupportinbox.customer.CustomerDirectory;
import com.unifiedsupportinbox.integration.IntegrationProvider;
import com.unifiedsupportinbox.integration.IntegrationStatus;
import com.unifiedsupportinbox.integration.ProviderIntegrationProvisioning;
import com.unifiedsupportinbox.provider.internal.InstalledProviderSecrets;
import com.unifiedsupportinbox.provider.teamspersonal.internal.TeamsPersonalRepository.Account;
import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * DEC-TEAMS-PERSONAL-001: an ADMIN adds a personal Teams account and signs in with a device code on Microsoft's own
 * page, so no password reaches the application. The unofficial interface must be acknowledged explicitly.
 */
@Service
class TeamsPersonalService {

    private final TeamsPersonalRepository repository;
    private final TeamsPersonalAccounts accounts;
    private final ProviderIntegrationProvisioning integrations;
    private final CustomerDirectory customers;
    private final AuditEventStore audit;
    private final TransactionTemplate tx;

    TeamsPersonalService(TeamsPersonalRepository repository, TeamsPersonalAccounts accounts,
            ProviderIntegrationProvisioning integrations, CustomerDirectory customers, AuditEventStore audit,
            PlatformTransactionManager transactions) {
        this.repository = repository;
        this.accounts = accounts;
        this.integrations = integrations;
        this.customers = customers;
        this.audit = audit;
        this.tx = new TransactionTemplate(transactions);
    }

    record AccountInput(String displayName, UUID defaultCustomerId, Boolean unofficialAcknowledged) {}

    record AccountView(UUID integrationId, String displayName, String status, UUID defaultCustomerId, boolean available,
            String state, String accountName, String loginCode, String loginUrl, Instant loginExpiresAt, Instant connectedAt,
            String lastErrorCode) {}

    record ChatsResult(int discoveredChats) {}

    AccountView view(Authentication actor, UUID integrationId) {
        requireAdministrator(actor);
        return toView(find(integrationId));
    }

    AccountView create(Authentication actor, AccountInput input) {
        requireAdministrator(actor);
        UUID customer = customer(input);
        if (!Boolean.TRUE.equals(input.unofficialAcknowledged())) {
            throw ApiProblemException.validationFailed("Confirm that personal Teams uses an unofficial interface and a test account.");
        }
        String name = displayName(input, "Teams (personal)");
        String workspace = UUID.randomUUID().toString();
        UUID id = tx.execute(status -> {
            var integration = integrations.createIntegration(actor, IntegrationProvider.TEAMS_PERSONAL, name, workspace,
                    "Microsoft Teams", InstalledProviderSecrets.PREFIX + "teams-personal/" + workspace);
            repository.insert(integration.id(), customer);
            integrations.changeStatus(actor, integration.id(), IntegrationStatus.ENABLED);
            audit(actor, integration.id(), "TEAMS_PERSONAL_ACCOUNT_ADDED");
            return integration.id();
        });
        return toView(find(Objects.requireNonNull(id)));
    }

    AccountView update(Authentication actor, UUID integrationId, AccountInput input) {
        requireAdministrator(actor);
        Account account = find(integrationId);
        UUID customer = customer(input);
        String name = displayName(input, account.displayName());
        String workspace = account.secretRef().substring(account.secretRef().lastIndexOf('/') + 1);
        tx.executeWithoutResult(status -> {
            repository.updateCustomer(integrationId, customer);
            integrations.updateIntegration(actor, integrationId, IntegrationProvider.TEAMS_PERSONAL, name, workspace,
                    "Microsoft Teams", account.secretRef());
        });
        return toView(find(integrationId));
    }

    AccountView login(Authentication actor, UUID integrationId) {
        requireAdministrator(actor);
        Account account = find(integrationId);
        accounts.login(account);
        audit(actor, integrationId, "TEAMS_PERSONAL_LOGIN_STARTED");
        return toView(account);
    }

    AccountView logout(Authentication actor, UUID integrationId) {
        requireAdministrator(actor);
        accounts.logout(find(integrationId));
        audit(actor, integrationId, "TEAMS_PERSONAL_SIGNED_OUT");
        return toView(find(integrationId));
    }

    ChatsResult refresh(Authentication actor, UUID integrationId) {
        requireAdministrator(actor);
        find(integrationId);
        try {
            return new ChatsResult(accounts.refreshChats(integrationId));
        } catch (TeamsPersonalAccounts.NotConnected | TeamsPersonalBridge.Unavailable unavailable) {
            throw ApiProblemException.conflict("The account is not connected. Sign in first.");
        }
    }

    private Account find(UUID integrationId) {
        return repository.find(integrationId).orElseThrow(() -> ApiProblemException.notFound("Personal Teams account was not found."));
    }

    private AccountView toView(Account account) {
        var state = accounts.state(account.integrationId());
        String error = state.errorCode() == null ? account.lastErrorCode() : state.errorCode();
        return new AccountView(account.integrationId(), account.displayName(), account.status(), account.defaultCustomerId(),
                accounts.available(), state.state(), account.accountName(), state.loginCode(), state.loginUrl(),
                state.loginExpiresAt(), account.connectedAt(), "WAIT_CODE".equals(state.state()) || "READY".equals(state.state()) ? null : error);
    }

    private UUID customer(AccountInput input) {
        if (input == null || input.defaultCustomerId() == null || !customers.isActive(input.defaultCustomerId())) {
            throw ApiProblemException.validationFailed("Choose an active default customer for the account's chats.");
        }
        return input.defaultCustomerId();
    }

    private static String displayName(AccountInput input, String fallback) {
        if (input.displayName() == null || input.displayName().isBlank()) return fallback;
        String name = input.displayName().strip();
        if (name.length() > 160 || name.codePoints().anyMatch(Character::isISOControl)) {
            throw ApiProblemException.validationFailed("Display name is invalid.");
        }
        return name;
    }

    private void audit(Authentication actor, UUID integrationId, String event) {
        tx.executeWithoutResult(status -> audit.append(AuditActors.type(actor), AuditActors.userId(actor), event,
                "INTEGRATION", integrationId, null, Map.of()));
    }

    private static void requireAdministrator(Authentication actor) {
        if (actor == null || !actor.isAuthenticated()
                || actor.getAuthorities().stream().noneMatch(authority -> "ROLE_ADMIN".equals(authority.getAuthority()))
                || actor.getAuthorities().stream().noneMatch(authority -> "manage_integrations".equals(authority.getAuthority()))) {
            throw ApiProblemException.accessDenied();
        }
    }
}
