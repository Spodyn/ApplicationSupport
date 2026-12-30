package com.unifiedsupportinbox.provider.whatsapp.internal;

import com.unifiedsupportinbox.ApiProblemException;
import com.unifiedsupportinbox.UsiConfigurationProperties;
import com.unifiedsupportinbox.audit.AuditActors;
import com.unifiedsupportinbox.audit.AuditEventStore;
import com.unifiedsupportinbox.customer.CustomerDirectory;
import com.unifiedsupportinbox.integration.IntegrationProvider;
import com.unifiedsupportinbox.integration.IntegrationStatus;
import com.unifiedsupportinbox.integration.ProviderIntegrationProvisioning;
import com.unifiedsupportinbox.provider.whatsapp.internal.WhatsAppNumberRepository.WhatsAppNumber;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * DEC-WHATSAPP-CHANNEL-001: an ADMIN connects a WhatsApp Business number (Cloud API). The access token is verified
 * against Meta before anything is stored (outside any transaction); tokens are write-only and audited without values.
 */
@Service
class WhatsAppNumberService {

    private final WhatsAppNumberRepository numbers;
    private final WhatsAppSecrets secrets;
    private final WhatsAppGraphClient graph;
    private final ProviderIntegrationProvisioning integrations;
    private final CustomerDirectory customers;
    private final AuditEventStore audit;
    private final TransactionTemplate tx;
    private final String callbackUrl;

    WhatsAppNumberService(WhatsAppNumberRepository numbers, WhatsAppSecrets secrets, WhatsAppGraphClient graph,
            ProviderIntegrationProvisioning integrations, CustomerDirectory customers, AuditEventStore audit,
            UsiConfigurationProperties configuration, PlatformTransactionManager transactions,
            @org.springframework.beans.factory.annotation.Value("${usi.provider-callbacks.whatsapp:}") String callbackUrl) {
        this.numbers = numbers;
        this.secrets = secrets;
        this.graph = graph;
        this.integrations = integrations;
        this.customers = customers;
        this.audit = audit;
        this.tx = new TransactionTemplate(transactions);
        this.callbackUrl = callbackUrl == null || callbackUrl.isBlank()
                ? configuration.publicBaseUrl().toString().replaceAll("/+$", "") + "/api/v1/provider-callbacks/whatsapp"
                : callbackUrl.strip().replaceAll("/+$", "");
    }

    record NumberInput(String displayName, String phoneNumberId, UUID defaultCustomerId, String accessToken, String appSecret,
            String businessAccountId, String registrationPin) {
        @Override
        public String toString() {
            return "NumberInput[redacted]";
        }
    }

    record NumberView(UUID integrationId, String displayName, String status, String phoneNumberId, String displayPhoneNumber,
            UUID defaultCustomerId, boolean accessTokenConfigured, boolean appSecretConfigured, String webhookUrl,
            String verifyToken, Instant connectedAt, String businessAccountId, boolean webhookRegistered) {}

    NumberView view(Authentication actor, UUID integrationId) {
        requireAdministrator(actor);
        return toView(numbers.find(integrationId).orElseThrow(() -> ApiProblemException.notFound("WhatsApp number was not found.")));
    }

    NumberView create(Authentication actor, NumberInput input) {
        requireAdministrator(actor);
        String phoneNumberId = phoneNumberId(input);
        UUID customer = customer(input);
        byte[] token = required(input == null ? null : input.accessToken(), "Access token");
        byte[] appSecret = required(input.appSecret(), "App secret");
        String businessAccount = businessAccountId(input);
        String pin = pin(input);
        try {
            String display = verify(token, phoneNumberId);
            register(token, phoneNumberId, pin);
            String secretRef = WhatsAppSecrets.reference(phoneNumberId);
            UUID integrationId = tx.execute(status -> {
                if (numbers.phoneNumberTaken(phoneNumberId, null)) {
                    throw ApiProblemException.conflict("This WhatsApp number is already connected.");
                }
                var integration = integrations.createIntegration(actor, IntegrationProvider.WHATSAPP,
                        displayName(input, display), phoneNumberId, display, secretRef);
                numbers.insert(integration.id(), phoneNumberId, display, customer);
                numbers.businessAccount(integration.id(), businessAccount);
                secrets.store(secretRef, WhatsAppSecrets.ACCESS_TOKEN_NAME, token);
                secrets.store(secretRef, WhatsAppSecrets.APP_SECRET_NAME, appSecret);
                secrets.ensureVerifyToken(secretRef);
                integrations.changeStatus(actor, integration.id(), IntegrationStatus.ENABLED);
                audit(actor, integration.id(), "WHATSAPP_NUMBER_CONNECTED", phoneNumberId, customer, true, true);
                return integration.id();
            });
            connectWebhook(Objects.requireNonNull(integrationId));
            return toView(numbers.find(integrationId).orElseThrow());
        } finally {
            Arrays.fill(token, (byte) 0);
            Arrays.fill(appSecret, (byte) 0);
        }
    }

    NumberView update(Authentication actor, UUID integrationId, NumberInput input) {
        requireAdministrator(actor);
        WhatsAppNumber current = numbers.find(integrationId).orElseThrow(() -> ApiProblemException.notFound("WhatsApp number was not found."));
        if (input == null) throw ApiProblemException.validationFailed("WhatsApp settings are required.");
        if (input.phoneNumberId() != null && !input.phoneNumberId().isBlank() && !input.phoneNumberId().strip().equals(current.phoneNumberId())) {
            throw ApiProblemException.validationFailed("The phone number ID cannot be changed. Connect the new number separately.");
        }
        UUID customer = customer(input);
        boolean tokenGiven = input.accessToken() != null && !input.accessToken().isBlank();
        boolean secretGiven = input.appSecret() != null && !input.appSecret().isBlank();
        byte[] token = tokenGiven ? required(input.accessToken(), "Access token") : null;
        byte[] appSecret = secretGiven ? required(input.appSecret(), "App secret") : null;
        String businessAccount = businessAccountId(input);
        String pin = pin(input);
        try {
            String display = tokenGiven ? verify(token, current.phoneNumberId()) : current.displayPhoneNumber();
            if (pin != null) {
                byte[] acting = tokenGiven ? token.clone() : secrets.resolve(current.secretRef(), WhatsAppSecrets.ACCESS_TOKEN_NAME)
                        .orElseThrow(() -> ApiProblemException.validationFailed("Access token is required."));
                try {
                    register(acting, current.phoneNumberId(), pin);
                } finally {
                    Arrays.fill(acting, (byte) 0);
                }
            }
            tx.executeWithoutResult(status -> {
                numbers.update(integrationId, display, customer);
                if (businessAccount != null) numbers.businessAccount(integrationId, businessAccount);
                if (tokenGiven) secrets.store(current.secretRef(), WhatsAppSecrets.ACCESS_TOKEN_NAME, token);
                if (secretGiven) secrets.store(current.secretRef(), WhatsAppSecrets.APP_SECRET_NAME, appSecret);
                integrations.updateIntegration(actor, integrationId, IntegrationProvider.WHATSAPP, displayName(input, display),
                        current.phoneNumberId(), display, current.secretRef());
                audit(actor, integrationId, "WHATSAPP_NUMBER_UPDATED", current.phoneNumberId(), customer, tokenGiven, secretGiven);
            });
            connectWebhook(integrationId);
            return toView(numbers.find(integrationId).orElseThrow());
        } finally {
            if (token != null) Arrays.fill(token, (byte) 0);
            if (appSecret != null) Arrays.fill(appSecret, (byte) 0);
        }
    }

    /**
     * Sets up the webhook in the Meta app, so nobody has to paste addresses. It runs after the number is stored,
     * because Meta calls the address back at once. Any refusal leaves the number connected and the manual steps visible.
     */
    private void connectWebhook(UUID integrationId) {
        WhatsAppNumber number = numbers.find(integrationId).orElseThrow();
        String callback = callbackUrl + "/" + integrationId;
        boolean registered = false;
        if (callback.startsWith("https://") && number.businessAccountId() != null) {
            byte[] token = secrets.resolve(number.secretRef(), WhatsAppSecrets.ACCESS_TOKEN_NAME).orElse(new byte[0]);
            byte[] appSecret = secrets.resolve(number.secretRef(), WhatsAppSecrets.APP_SECRET_NAME).orElse(new byte[0]);
            try {
                String verifyToken = secrets.ensureVerifyToken(number.secretRef());
                var application = graph.application(token);
                String applicationId = application.ok() && application.body() != null ? application.body().path("id").asText("") : "";
                registered = applicationId.matches("[0-9]{5,32}")
                        && graph.subscribeApplication(applicationId, appSecret, callback, verifyToken).ok()
                        && graph.subscribeAccount(token, number.businessAccountId()).ok()
                        && graph.overrideNumberWebhook(token, number.phoneNumberId(), callback, verifyToken).ok();
            } finally {
                Arrays.fill(token, (byte) 0);
                Arrays.fill(appSecret, (byte) 0);
            }
        }
        numbers.webhookRegistered(integrationId, registered);
    }

    private void register(byte[] token, String phoneNumberId, String pin) {
        if (pin != null && !graph.register(token, phoneNumberId, pin).ok()) {
            throw ApiProblemException.validationFailed("WhatsApp connection failed: WHATSAPP_REGISTRATION_REJECTED");
        }
    }

    private static String businessAccountId(NumberInput input) {
        if (input.businessAccountId() == null || input.businessAccountId().isBlank()) return null;
        if (!input.businessAccountId().strip().matches("[0-9]{5,32}")) {
            throw ApiProblemException.validationFailed("WhatsApp Business Account ID must be the numeric ID from the Meta app (WhatsApp → API Setup).");
        }
        return input.businessAccountId().strip();
    }

    private static String pin(NumberInput input) {
        if (input.registrationPin() == null || input.registrationPin().isBlank()) return null;
        if (!input.registrationPin().strip().matches("[0-9]{6}")) throw ApiProblemException.validationFailed("The PIN must have six digits.");
        return input.registrationPin().strip();
    }

    private String verify(byte[] token, String phoneNumberId) {
        WhatsAppGraphClient.Response response = graph.phoneNumber(token, phoneNumberId);
        if (response.ok()) {
            String display = response.body() == null ? null : response.body().path("display_phone_number").asText(null);
            return display == null || display.isBlank() ? phoneNumberId : WhatsAppPayloads.clean(display, 32);
        }
        if (response.status() == 401 || Integer.valueOf(190).equals(response.errorCode())) {
            throw ApiProblemException.validationFailed("WhatsApp connection failed: WHATSAPP_TOKEN_INVALID");
        }
        if (response.status() == 400 || response.status() == 403 || response.status() == 404) {
            throw ApiProblemException.validationFailed("WhatsApp connection failed: WHATSAPP_NUMBER_NOT_ACCESSIBLE");
        }
        throw ApiProblemException.validationFailed("WhatsApp connection failed: PROVIDER_UNAVAILABLE");
    }

    private NumberView toView(WhatsAppNumber number) {
        String webhook = callbackUrl + "/" + number.integrationId();
        return new NumberView(number.integrationId(), number.displayName(), number.status(), number.phoneNumberId(),
                number.displayPhoneNumber(), number.defaultCustomerId(),
                secrets.present(number.secretRef(), WhatsAppSecrets.ACCESS_TOKEN_NAME),
                secrets.present(number.secretRef(), WhatsAppSecrets.APP_SECRET_NAME), webhook,
                secrets.text(number.secretRef(), WhatsAppSecrets.VERIFY_TOKEN_NAME).orElse(null), number.connectedAt(),
                number.businessAccountId(), number.webhookRegistered());
    }

    private static String phoneNumberId(NumberInput input) {
        if (input == null || input.phoneNumberId() == null || !input.phoneNumberId().strip().matches("[0-9]{5,32}")) {
            throw ApiProblemException.validationFailed("Phone number ID must be the numeric ID from the Meta app (WhatsApp → API Setup).");
        }
        return input.phoneNumberId().strip();
    }

    private UUID customer(NumberInput input) {
        if (input.defaultCustomerId() == null || !customers.isActive(input.defaultCustomerId())) {
            throw ApiProblemException.validationFailed("Choose an active default customer for new WhatsApp contacts.");
        }
        return input.defaultCustomerId();
    }

    private static byte[] required(String value, String label) {
        if (value == null || value.isBlank()) throw ApiProblemException.validationFailed(label + " is required.");
        String trimmed = value.strip();
        if (trimmed.length() > 4096 || !trimmed.chars().allMatch(c -> c > 32 && c < 127)) {
            throw ApiProblemException.validationFailed(label + " is invalid.");
        }
        return trimmed.getBytes(StandardCharsets.US_ASCII);
    }

    private static String displayName(NumberInput input, String display) {
        if (input.displayName() == null || input.displayName().isBlank()) return "WhatsApp " + display;
        String name = input.displayName().strip();
        if (name.length() > 160 || name.codePoints().anyMatch(Character::isISOControl)) {
            throw ApiProblemException.validationFailed("Display name is invalid.");
        }
        return name;
    }

    private void audit(Authentication actor, UUID integrationId, String event, String phoneNumberId, UUID customer,
            boolean tokenGiven, boolean appSecretChanged) {
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("phoneNumberId", phoneNumberId);
        metadata.put("defaultCustomerId", customer.toString());
        metadata.put("accessTokenChanged", tokenGiven);
        metadata.put("appSecretChanged", appSecretChanged);
        audit.append(AuditActors.type(actor), AuditActors.userId(actor), event, "INTEGRATION", integrationId, null, metadata);
    }

    static void requireAdministrator(Authentication actor) {
        if (actor == null || !actor.isAuthenticated()
                || actor.getAuthorities().stream().noneMatch(authority -> "ROLE_ADMIN".equals(authority.getAuthority()))
                || actor.getAuthorities().stream().noneMatch(authority -> "manage_integrations".equals(authority.getAuthority()))) {
            throw ApiProblemException.accessDenied();
        }
    }
}
