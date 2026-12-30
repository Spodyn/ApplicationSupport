package com.unifiedsupportinbox.provider.teamspersonal.internal;

import com.unifiedsupportinbox.integration.IntegrationConnectionTester;
import com.unifiedsupportinbox.integration.IntegrationProvider;
import org.springframework.stereotype.Component;

/** The generic "Test connection" action: the signed-in account must still answer with its chat list. */
@Component
class TeamsPersonalConnectionTester implements IntegrationConnectionTester {

    private final TeamsPersonalAccounts accounts;

    TeamsPersonalConnectionTester(TeamsPersonalAccounts accounts) {
        this.accounts = accounts;
    }

    @Override
    public boolean supports(IntegrationProvider provider) {
        return provider == IntegrationProvider.TEAMS_PERSONAL;
    }

    @Override
    public Result test(Request request) {
        try {
            accounts.refreshChats(request.integrationId());
            return Result.success();
        } catch (TeamsPersonalAccounts.NotConnected signedOut) {
            return new Result(Outcome.UNAUTHORIZED, "TEAMS_PERSONAL_SIGNED_OUT");
        } catch (TeamsPersonalBridge.Unavailable unavailable) {
            return Result.unavailable();
        }
    }
}
