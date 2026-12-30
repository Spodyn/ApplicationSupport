package com.unifiedsupportinbox.provider.telegram.internal;

import com.unifiedsupportinbox.integration.IntegrationConnectionTester;
import com.unifiedsupportinbox.integration.IntegrationProvider;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

/** "Test connection" for a bot (token and registered webhook) or for the shared account. */
@Component
class TelegramConnectionTester implements IntegrationConnectionTester {

    private final TelegramBotRepository bots;
    private final TelegramBotSecrets secrets;
    private final TelegramBotApi api;
    private final ObjectProvider<TdlibConnectionTester> account;

    TelegramConnectionTester(TelegramBotRepository bots, TelegramBotSecrets secrets, TelegramBotApi api,
            ObjectProvider<TdlibConnectionTester> account) {
        this.bots = bots;
        this.secrets = secrets;
        this.api = api;
        this.account = account;
    }

    @Override
    public boolean supports(IntegrationProvider provider) {
        return provider == IntegrationProvider.TELEGRAM;
    }

    @Override
    public Result test(Request request) {
        var bot = bots.find(request.integrationId()).orElse(null);
        if (bot == null) {
            var shared = account.getIfAvailable();
            return shared == null ? Result.unavailable() : shared.test(request);
        }
        String token = secrets.token(bot.secretRef()).orElse(null);
        if (token == null) return new Result(Outcome.UNAUTHORIZED, "TELEGRAM_BOT_TOKEN_MISSING");
        var response = api.call(token, "getWebhookInfo", api.body());
        if (response.unanswered()) return Result.timeout();
        if (response.tokenRejected()) return new Result(Outcome.UNAUTHORIZED, "TELEGRAM_BOT_TOKEN_INVALID");
        if (!response.ok()) return Result.unavailable();
        return response.result().path("url").asText("").isBlank()
                ? new Result(Outcome.UNAVAILABLE, "TELEGRAM_WEBHOOK_MISSING") : Result.success();
    }
}
