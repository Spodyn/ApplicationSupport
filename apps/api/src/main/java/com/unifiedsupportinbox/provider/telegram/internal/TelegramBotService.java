package com.unifiedsupportinbox.provider.telegram.internal;

import com.unifiedsupportinbox.ApiProblemException;
import com.unifiedsupportinbox.UsiConfigurationProperties;
import com.unifiedsupportinbox.audit.AuditActors;
import com.unifiedsupportinbox.audit.AuditEventStore;
import com.unifiedsupportinbox.customer.CustomerDirectory;
import com.unifiedsupportinbox.integration.IntegrationProvider;
import com.unifiedsupportinbox.integration.IntegrationStatus;
import com.unifiedsupportinbox.integration.ProviderIntegrationProvisioning;
import com.unifiedsupportinbox.provider.telegram.internal.TelegramBotRepository.TelegramBot;
import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;

/**
 * DEC-PROVIDER-TELEGRAM-001: an ADMIN connects a bot with its BotFather token. The token is verified and the webhook is
 * registered with a fresh secret before anything is stored; both calls run outside any transaction. Tokens are
 * write-only and audited without values.
 */
@Service
class TelegramBotService {

    private final TelegramBotRepository bots;
    private final TelegramBotSecrets secrets;
    private final TelegramBotApi api;
    private final ProviderIntegrationProvisioning integrations;
    private final CustomerDirectory customers;
    private final AuditEventStore audit;
    private final TransactionTemplate tx;
    private final String callbackUrl;

    TelegramBotService(TelegramBotRepository bots, TelegramBotSecrets secrets, TelegramBotApi api,
            ProviderIntegrationProvisioning integrations, CustomerDirectory customers, AuditEventStore audit,
            UsiConfigurationProperties configuration, PlatformTransactionManager transactions,
            @Value("${usi.provider-callbacks.telegram:}") String callbackUrl) {
        this.bots = bots;
        this.secrets = secrets;
        this.api = api;
        this.integrations = integrations;
        this.customers = customers;
        this.audit = audit;
        this.tx = new TransactionTemplate(transactions);
        this.callbackUrl = callbackUrl.isBlank()
                ? configuration.publicBaseUrl().toString().replaceAll("/+$", "") + "/api/v1/provider-callbacks/telegram"
                : callbackUrl;
    }

    record BotInput(String displayName, UUID defaultCustomerId, String botToken) {
        @Override
        public String toString() {
            return "BotInput[redacted]";
        }
    }

    record BotView(UUID integrationId, String displayName, String status, String username, boolean readsAllGroupMessages,
            UUID defaultCustomerId, boolean botTokenConfigured, Instant connectedAt) {}

    private record Identity(long id, String username, boolean readsAllGroupMessages) {}

    BotView view(Authentication actor, UUID integrationId) {
        requireAdministrator(actor);
        return toView(existing(integrationId));
    }

    BotView create(Authentication actor, BotInput input) {
        requireAdministrator(actor);
        UUID customer = customer(input);
        String token = token(input.botToken());
        Identity bot = identify(token);
        if (bots.connected(bot.id())) throw ApiProblemException.conflict("This Telegram bot is already connected.");
        String webhookSecret = TelegramBotSecrets.newWebhookSecret();
        registerWebhook(token, webhookSecret, true);
        String secretRef = TelegramBotSecrets.reference(bot.id());
        UUID id = tx.execute(status -> {
            var integration = integrations.createIntegration(actor, IntegrationProvider.TELEGRAM, displayName(input, bot),
                    Long.toString(bot.id()), "@" + bot.username(), secretRef);
            bots.insert(integration.id(), bot.id(), bot.username(), bot.readsAllGroupMessages(), customer);
            secrets.store(secretRef, token, webhookSecret);
            integrations.changeStatus(actor, integration.id(), IntegrationStatus.ENABLED);
            audit(actor, integration.id(), "TELEGRAM_BOT_CONNECTED", bot, customer, true);
            return integration.id();
        });
        return toView(existing(Objects.requireNonNull(id)));
    }

    /** Saving also registers the webhook again, which repairs it after the public address changed. */
    BotView update(Authentication actor, UUID integrationId, BotInput input) {
        requireAdministrator(actor);
        TelegramBot current = existing(integrationId);
        UUID customer = customer(input);
        boolean changed = input.botToken() != null && !input.botToken().isBlank();
        String token = changed ? token(input.botToken()) : secrets.token(current.secretRef())
                .orElseThrow(() -> ApiProblemException.validationFailed("Telegram connection failed: TELEGRAM_BOT_TOKEN_MISSING"));
        Identity bot = identify(token);
        if (bot.id() != current.botId()) {
            throw ApiProblemException.validationFailed("Telegram connection failed: TELEGRAM_BOT_MISMATCH");
        }
        // The stored secret is kept, so updates in flight stay valid even if this save fails half-way.
        String webhookSecret = secrets.webhookSecret(current.secretRef()).orElseGet(TelegramBotSecrets::newWebhookSecret);
        registerWebhook(token, webhookSecret, false);
        tx.executeWithoutResult(status -> {
            secrets.store(current.secretRef(), token, webhookSecret);
            bots.update(integrationId, bot.username(), bot.readsAllGroupMessages(), customer);
            integrations.updateIntegration(actor, integrationId, IntegrationProvider.TELEGRAM, displayName(input, bot),
                    Long.toString(bot.id()), "@" + bot.username(), current.secretRef());
            audit(actor, integrationId, "TELEGRAM_BOT_UPDATED", bot, customer, changed);
        });
        return toView(existing(integrationId));
    }

    private TelegramBot existing(UUID integrationId) {
        return bots.find(integrationId).orElseThrow(() -> ApiProblemException.notFound("Telegram bot was not found."));
    }

    private Identity identify(String token) {
        var response = api.call(token, "getMe", api.body());
        if (response.tokenRejected()) throw ApiProblemException.validationFailed("Telegram connection failed: TELEGRAM_BOT_TOKEN_INVALID");
        JsonNode me = response.result();
        if (!response.ok() || !me.path("is_bot").asBoolean(false) || me.path("id").asLong() <= 0
                || !me.path("username").asText("").matches("[A-Za-z0-9_]{1,64}")) {
            throw ApiProblemException.validationFailed("Telegram connection failed: PROVIDER_UNAVAILABLE");
        }
        return new Identity(me.path("id").asLong(), me.path("username").asText(),
                me.path("can_read_all_group_messages").asBoolean(false));
    }

    private void registerWebhook(String token, String secret, boolean dropPending) {
        var body = api.body().put("url", callbackUrl).put("secret_token", secret).put("drop_pending_updates", dropPending);
        body.putArray("allowed_updates").add("message").add("edited_message").add("my_chat_member");
        var response = api.call(token, "setWebhook", body);
        if (response.ok()) return;
        throw ApiProblemException.validationFailed("Telegram connection failed: "
                + (response.status() == 400 ? "TELEGRAM_WEBHOOK_REJECTED" : "PROVIDER_UNAVAILABLE"));
    }

    private BotView toView(TelegramBot bot) {
        return new BotView(bot.integrationId(), bot.displayName(), bot.status(), bot.username(), bot.readsAllGroupMessages(),
                bot.defaultCustomerId(), secrets.token(bot.secretRef()).isPresent(), bot.connectedAt());
    }

    private UUID customer(BotInput input) {
        if (input == null || input.defaultCustomerId() == null || !customers.isActive(input.defaultCustomerId())) {
            throw ApiProblemException.validationFailed("Choose an active default customer for new Telegram chats.");
        }
        return input.defaultCustomerId();
    }

    private static String token(String value) {
        String token = value == null ? "" : value.strip();
        if (!token.matches("[0-9]{5,20}:[A-Za-z0-9_-]{20,100}")) {
            throw ApiProblemException.validationFailed("Telegram connection failed: TELEGRAM_BOT_TOKEN_INVALID");
        }
        return token;
    }

    private static String displayName(BotInput input, Identity bot) {
        if (input.displayName() == null || input.displayName().isBlank()) return "Telegram @" + bot.username();
        String name = input.displayName().strip();
        if (name.length() > 160 || name.codePoints().anyMatch(Character::isISOControl)) {
            throw ApiProblemException.validationFailed("Display name is invalid.");
        }
        return name;
    }

    private void audit(Authentication actor, UUID integrationId, String event, Identity bot, UUID customer, boolean tokenChanged) {
        audit.append(AuditActors.type(actor), AuditActors.userId(actor), event, "INTEGRATION", integrationId, null,
                Map.of("botId", bot.id(), "defaultCustomerId", customer.toString(), "tokenChanged", tokenChanged));
    }

    private static void requireAdministrator(Authentication actor) {
        if (actor == null || !actor.isAuthenticated()
                || actor.getAuthorities().stream().noneMatch(authority -> "ROLE_ADMIN".equals(authority.getAuthority()))
                || actor.getAuthorities().stream().noneMatch(authority -> "manage_integrations".equals(authority.getAuthority()))) {
            throw ApiProblemException.accessDenied();
        }
    }
}
