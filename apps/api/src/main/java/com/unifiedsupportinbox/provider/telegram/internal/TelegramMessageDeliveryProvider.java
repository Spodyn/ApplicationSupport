package com.unifiedsupportinbox.provider.telegram.internal;

import com.unifiedsupportinbox.integration.IntegrationProvider;
import com.unifiedsupportinbox.messaging.MessageDeliveryProvider;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

/** A reply always leaves through the connection that received the chat: a bot or the shared account. */
@Component
class TelegramMessageDeliveryProvider implements MessageDeliveryProvider {

    private final TelegramBotRepository bots;
    private final TelegramBotMessageDelivery bot;
    private final ObjectProvider<TdlibMessageDeliveryProvider> account;

    TelegramMessageDeliveryProvider(TelegramBotRepository bots, TelegramBotMessageDelivery bot,
            ObjectProvider<TdlibMessageDeliveryProvider> account) {
        this.bots = bots;
        this.bot = bot;
        this.account = account;
    }

    @Override
    public boolean supports(IntegrationProvider provider) {
        return provider == IntegrationProvider.TELEGRAM;
    }

    @Override
    public DeliveryResult deliver(DeliveryCommand command) {
        var connected = bots.find(command.integrationId());
        if (connected.isPresent()) return bot.deliver(connected.get(), command);
        var shared = account.getIfAvailable();
        return shared == null ? DeliveryResult.transientFailure("PROVIDER_UNAVAILABLE", null) : shared.deliver(command);
    }

    @Override
    public MutationCapability mutationCapability(MutationTarget target, boolean hasAttachments, boolean hasText) {
        if (target != null && target.contextType() != null && target.contextType().startsWith("telegram-bot-")) {
            return bot.mutationCapability(target, hasAttachments, hasText);
        }
        var shared = account.getIfAvailable();
        return shared == null ? new MutationCapability(false, false, "PROVIDER_UNAVAILABLE", "PROVIDER_UNAVAILABLE")
                : shared.mutationCapability(target, hasAttachments, hasText);
    }

    @Override
    public MutationResult mutate(MutationCommand command) {
        var connected = bots.find(command.integrationId());
        if (connected.isPresent()) return bot.mutate(connected.get(), command);
        var shared = account.getIfAvailable();
        return shared == null ? MutationResult.failed("PROVIDER_UNAVAILABLE") : shared.mutate(command);
    }
}
