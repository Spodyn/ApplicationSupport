package com.unifiedsupportinbox.mail.internal;

import com.unifiedsupportinbox.mail.AccountMailer;
import com.unifiedsupportinbox.mail.internal.MailSettingsRepository.Scope;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

@Service
class AccountMailService implements AccountMailer {

    private final MailSettingsRepository settings;
    private final MailDeliveryRepository deliveries;
    private final MailCredentialCipher cipher;
    private final ObjectMapper json;

    AccountMailService(MailSettingsRepository settings, MailDeliveryRepository deliveries, MailCredentialCipher cipher,
            ObjectMapper json) {
        this.settings = settings;
        this.deliveries = deliveries;
        this.cipher = cipher;
        this.json = json;
    }

    @Override
    @Transactional(readOnly = true)
    public boolean available() {
        return settings.enabled();
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean queue(AccountEmail email) {
        if (email == null || email.kind() == null || email.userId() == null || email.rawToken() == null || email.expiresAt() == null) {
            throw new IllegalArgumentException("Account e-mail is incomplete.");
        }
        boolean platform = email.kind() == Kind.COMPANY_DELETION_CODE;
        if (!(platform ? settings.enabled(Scope.PLATFORM) : settings.enabled())) return false;
        String recipient = MailAddresses.normalize(email.recipient());
        if (!MailAddresses.valid(recipient)) return false;
        String template = switch (email.kind()) {
            case PASSWORD_RESET -> MailTemplates.ACCOUNT_RESET;
            case INVITATION -> MailTemplates.INVITATION;
            case COMPANY_DELETION_CODE -> MailTemplates.COMPANY_DELETION;
        };
        deliveries.supersedePendingAccountMail(email.userId(), template);
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("name", email.displayName());
        payload.put("token", email.rawToken());
        payload.put("expiresAt", email.expiresAt().toString());
        byte[] plaintext = json.writeValueAsBytes(payload);
        try {
            return deliveries.insertIfAbsent("account:" + template + ":" + email.userId() + ":" + UUID.randomUUID(),
                    platform ? "PLATFORM" : "ACCOUNT", template, recipient, settings.organization().locale().code(), null, email.userId(),
                    cipher.encrypt(MailCredentialCipher.PAYLOAD, plaintext), email.expiresAt());
        } finally {
            Arrays.fill(plaintext, (byte) 0);
            payload.clear();
        }
    }
}
