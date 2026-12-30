package com.unifiedsupportinbox.provider.telegram.internal;

import com.unifiedsupportinbox.integration.IntegrationConnectionTester.Request;
import com.unifiedsupportinbox.integration.IntegrationConnectionTester.Result;
import com.unifiedsupportinbox.integration.TelegramAccountRuntime;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "usi.providers.telegram.account.enabled", havingValue = "true")
class TdlibConnectionTester {
    private final TdlibAccount account;

    TdlibConnectionTester(TdlibAccount account) {
        this.account = account;
    }

    Result test(Request request) {
        if (!TelegramAccountRuntime.accountWorkspace(request.workspaceExternalId())) return Result.unavailable();
        var view = account.view(request.integrationId());
        return "READY".equals(view.state()) ? view.connected() ? Result.success() : Result.timeout() : Result.unauthorized();
    }
}
