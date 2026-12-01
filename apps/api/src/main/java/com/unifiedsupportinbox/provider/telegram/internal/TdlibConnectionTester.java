package com.unifiedsupportinbox.provider.telegram.internal;

import com.unifiedsupportinbox.integration.IntegrationConnectionTester;
import com.unifiedsupportinbox.integration.IntegrationProvider;
import com.unifiedsupportinbox.integration.TelegramAccountRuntime;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "usi.providers.telegram.account.enabled", havingValue = "true")
class TdlibConnectionTester implements IntegrationConnectionTester {
    private final TdlibAccount account;

    TdlibConnectionTester(TdlibAccount account) {
        this.account = account;
    }

    @Override public boolean supports(IntegrationProvider provider) {
        return provider == IntegrationProvider.TELEGRAM;
    }

    @Override public Result test(Request request) {
        if (!TelegramAccountRuntime.WORKSPACE.equals(request.workspaceExternalId())) return Result.unavailable();
        var view = account.view(request.integrationId());
        return "READY".equals(view.state()) ? view.connected() ? Result.success() : Result.timeout() : Result.unauthorized();
    }
}
