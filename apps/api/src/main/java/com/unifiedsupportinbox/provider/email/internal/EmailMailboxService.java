package com.unifiedsupportinbox.provider.email.internal;

import com.unifiedsupportinbox.ApiProblemException;
import com.unifiedsupportinbox.audit.AuditActors;
import com.unifiedsupportinbox.audit.AuditEventStore;
import com.unifiedsupportinbox.customer.CustomerDirectory;
import com.unifiedsupportinbox.integration.IntegrationProvider;
import com.unifiedsupportinbox.integration.IntegrationStatus;
import com.unifiedsupportinbox.integration.ProviderIntegrationProvisioning;
import com.unifiedsupportinbox.provider.email.internal.EmailMailboxRepository.Mailbox;
import com.unifiedsupportinbox.provider.email.internal.EmailMailboxRepository.Security;
import java.time.Instant;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Administration of support mailboxes. Every change is verified against the real IMAP and SMTP servers
 * before it is stored (network I/O runs outside any transaction), the password is write-only and encrypted,
 * and every save is audited without secret values.
 */
@Service
class EmailMailboxService {

    static final String SECRET_REF = "email/mailbox";
    private final EmailMailboxRepository mailboxes;
    private final MailboxSecrets secrets;
    private final MailboxProbe probe;
    private final ProviderIntegrationProvisioning integrations;
    private final CustomerDirectory customers;
    private final AuditEventStore audit;
    private final TransactionTemplate tx;

    EmailMailboxService(EmailMailboxRepository mailboxes, MailboxSecrets secrets, MailboxProbe probe,
            ProviderIntegrationProvisioning integrations, CustomerDirectory customers, AuditEventStore audit,
            PlatformTransactionManager transactions) {
        this.mailboxes = mailboxes;
        this.secrets = secrets;
        this.probe = probe;
        this.integrations = integrations;
        this.customers = customers;
        this.audit = audit;
        this.tx = new TransactionTemplate(transactions);
    }

    record MailboxInput(String displayName, String address, String imapHost, Integer imapPort, String imapSecurity,
            String smtpHost, Integer smtpPort, String smtpSecurity, String username, String password, String folder,
            UUID defaultCustomerId, Long version) {
        @Override
        public String toString() {
            return "MailboxInput[redacted]";
        }
    }

    record MailboxView(UUID integrationId, String displayName, String status, String address, String imapHost,
            int imapPort, String imapSecurity, String smtpHost, int smtpPort, String smtpSecurity, String username,
            boolean passwordConfigured, String folder, UUID defaultCustomerId, Instant monitoringSince,
            Instant lastPollAt, String lastErrorCode, long version) {}

    record TestResult(boolean imapOk, boolean smtpOk, String errorCode) {}

    MailboxView view(Authentication actor, UUID integrationId) {
        requireAdministrator(actor);
        return toView(mailboxes.find(integrationId).orElseThrow(() -> ApiProblemException.notFound("Mailbox was not found.")));
    }

    MailboxView create(Authentication actor, MailboxInput input) {
        requireAdministrator(actor);
        Mailbox candidate = validate(input, null, null);
        if (input.password() == null || input.password().isEmpty()) {
            throw ApiProblemException.validationFailed("Mailbox password is required.");
        }
        char[] password = input.password().toCharArray();
        try {
            verify(candidate, password);
            byte[] ciphertext = secrets.protect(password);
            UUID integrationId = tx.execute(status -> {
                if (mailboxes.addressTaken(candidate.address(), null)) {
                    throw ApiProblemException.conflict("This mailbox is already connected.");
                }
                var integration = integrations.createIntegration(actor, IntegrationProvider.EMAIL,
                        displayName(input, candidate), candidate.address(), candidate.address(), SECRET_REF);
                mailboxes.insert(integration.id(), withPassword(candidate, ciphertext), AuditActors.userId(actor));
                integrations.changeStatus(actor, integration.id(), IntegrationStatus.ENABLED);
                audit(actor, integration.id(), "EMAIL_MAILBOX_CONNECTED", candidate, true);
                return integration.id();
            });
            return toView(mailboxes.find(Objects.requireNonNull(integrationId)).orElseThrow());
        } finally {
            Arrays.fill(password, '\0');
        }
    }

    MailboxView update(Authentication actor, UUID integrationId, MailboxInput input) {
        requireAdministrator(actor);
        Mailbox current = mailboxes.find(integrationId).orElseThrow(() -> ApiProblemException.notFound("Mailbox was not found."));
        if (input.version() == null) throw ApiProblemException.validationFailed("Mailbox version is required.");
        Mailbox candidate = validate(input, integrationId, current);
        boolean passwordChanged = input.password() != null && !input.password().isEmpty();
        boolean serverChanged = !current.imapHost().equals(candidate.imapHost()) || current.imapPort() != candidate.imapPort()
                || current.imapSecurity() != candidate.imapSecurity() || !current.username().equals(candidate.username())
                || !current.folder().equals(candidate.folder()) || !current.address().equals(candidate.address());
        boolean smtpChanged = !current.smtpHost().equals(candidate.smtpHost()) || current.smtpPort() != candidate.smtpPort()
                || current.smtpSecurity() != candidate.smtpSecurity();
        char[] password = keepStored(passwordChanged, input, current);
        try {
            if (passwordChanged || serverChanged || smtpChanged) verify(candidate, password);
            byte[] ciphertext = passwordChanged ? secrets.protect(password) : current.passwordCiphertext();
            tx.executeWithoutResult(status -> {
                if (mailboxes.addressTaken(candidate.address(), integrationId)) {
                    throw ApiProblemException.conflict("This mailbox is already connected.");
                }
                if (!mailboxes.update(withPassword(candidate, ciphertext), input.version(), serverChanged, AuditActors.userId(actor))) {
                    throw ApiProblemException.conflict("Mailbox settings were changed by someone else. Reload and try again.");
                }
                integrations.updateIntegration(actor, integrationId, IntegrationProvider.EMAIL, displayName(input, candidate),
                        candidate.address(), candidate.address(), SECRET_REF);
                audit(actor, integrationId, "EMAIL_MAILBOX_UPDATED", candidate, passwordChanged);
            });
            return toView(mailboxes.find(integrationId).orElseThrow());
        } finally {
            Arrays.fill(password, '\0');
        }
    }

    TestResult test(Authentication actor, UUID integrationId) {
        requireAdministrator(actor);
        Mailbox mailbox = mailboxes.find(integrationId).orElseThrow(() -> ApiProblemException.notFound("Mailbox was not found."));
        char[] password;
        try {
            password = secrets.reveal(mailbox);
        } catch (IllegalStateException unreadable) {
            return new TestResult(false, false, "MAILBOX_PASSWORD_UNREADABLE");
        }
        try {
            return probe(mailbox, password);
        } finally {
            Arrays.fill(password, '\0');
        }
    }

    TestResult probe(Mailbox mailbox, char[] password) {
        MailboxProbe.Result result = probe.probe(mailbox, password);
        return new TestResult(result.imapOk(), result.smtpOk(), result.errorCode());
    }

    /** The newly typed password, or the stored one when the field was left empty. */
    private char[] keepStored(boolean changed, MailboxInput input, Mailbox current) {
        return changed ? input.password().toCharArray() : revealOrRequire(current);
    }

    private void verify(Mailbox candidate, char[] password) {
        TestResult result = probe(candidate, password);
        if (result.errorCode() != null) {
            throw ApiProblemException.validationFailed("Mailbox connection failed: " + result.errorCode());
        }
    }

    private char[] revealOrRequire(Mailbox current) {
        try {
            return secrets.reveal(current);
        } catch (IllegalStateException unreadable) {
            throw ApiProblemException.validationFailed("The stored mailbox password cannot be read. Enter it again.");
        }
    }

    private Mailbox validate(MailboxInput input, UUID integrationId, Mailbox current) {
        if (input == null) throw ApiProblemException.validationFailed("Mailbox settings are required.");
        String address = EmailAddresses.normalize(input.address());
        if (address == null) throw ApiProblemException.validationFailed("Mailbox address must be one valid e-mail address.");
        String imapHost = host(input.imapHost(), "IMAP server");
        String smtpHost = host(input.smtpHost(), "SMTP server");
        int imapPort = port(input.imapPort(), "IMAP port");
        int smtpPort = port(input.smtpPort(), "SMTP port");
        Security imapSecurity = security(input.imapSecurity());
        Security smtpSecurity = security(input.smtpSecurity());
        String username = input.username() == null || input.username().isBlank() ? address : input.username().strip();
        if (username.length() > 320 || username.codePoints().anyMatch(Character::isISOControl)) {
            throw ApiProblemException.validationFailed("Mailbox username is invalid.");
        }
        String folder = input.folder() == null || input.folder().isBlank() ? "INBOX" : input.folder().strip();
        if (folder.length() > 200 || folder.codePoints().anyMatch(Character::isISOControl)) {
            throw ApiProblemException.validationFailed("Mailbox folder is invalid.");
        }
        if (input.defaultCustomerId() == null || !customers.isActive(input.defaultCustomerId())) {
            throw ApiProblemException.validationFailed("Choose an active default customer for new senders.");
        }
        if (input.password() != null && input.password().length() > 1024) {
            throw ApiProblemException.validationFailed("Mailbox password is too long.");
        }
        return new Mailbox(integrationId, address, imapHost, imapPort, imapSecurity, smtpHost, smtpPort, smtpSecurity,
                username, current == null ? null : current.passwordCiphertext(), folder, input.defaultCustomerId(),
                current == null ? null : current.uidValidity(), current == null ? 0 : current.lastUid(),
                current == null ? null : current.monitoringSince(), null, null, current == null ? 0 : current.version(),
                displayNameOrNull(input), current == null ? null : current.status());
    }

    private static Mailbox withPassword(Mailbox mailbox, byte[] ciphertext) {
        return new Mailbox(mailbox.integrationId(), mailbox.address(), mailbox.imapHost(), mailbox.imapPort(),
                mailbox.imapSecurity(), mailbox.smtpHost(), mailbox.smtpPort(), mailbox.smtpSecurity(), mailbox.username(),
                ciphertext, mailbox.folder(), mailbox.defaultCustomerId(), mailbox.uidValidity(), mailbox.lastUid(),
                mailbox.monitoringSince(), mailbox.lastPollAt(), mailbox.lastErrorCode(), mailbox.version(),
                mailbox.displayName(), mailbox.status());
    }

    private static String displayName(MailboxInput input, Mailbox candidate) {
        String name = displayNameOrNull(input);
        return name == null ? candidate.address() : name;
    }

    private static String displayNameOrNull(MailboxInput input) {
        if (input.displayName() == null || input.displayName().isBlank()) return null;
        String name = input.displayName().strip();
        if (name.length() > 160 || name.codePoints().anyMatch(Character::isISOControl)) {
            throw ApiProblemException.validationFailed("Display name is invalid.");
        }
        return name;
    }

    private static String host(String value, String label) {
        if (value == null || value.isBlank()) throw ApiProblemException.validationFailed(label + " is required.");
        String host = value.strip().toLowerCase(Locale.ROOT);
        if (host.length() > 253 || !host.matches("[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?(\\.[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?)*")) {
            throw ApiProblemException.validationFailed(label + " must be a host name.");
        }
        return host;
    }

    private static int port(Integer value, String label) {
        if (value == null || value < 1 || value > 65535) throw ApiProblemException.validationFailed(label + " is invalid.");
        return value;
    }

    private static Security security(String value) {
        try {
            return Security.valueOf(value == null ? "" : value.strip().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException invalid) {
            // Plaintext IMAP/SMTP would send the mailbox password unencrypted: only TLS modes are accepted.
            throw ApiProblemException.validationFailed("Security must be SSL_TLS or STARTTLS.");
        }
    }

    private void audit(Authentication actor, UUID integrationId, String event, Mailbox mailbox, boolean passwordChanged) {
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("address", mailbox.address());
        metadata.put("imapHost", mailbox.imapHost());
        metadata.put("smtpHost", mailbox.smtpHost());
        metadata.put("folder", mailbox.folder());
        metadata.put("defaultCustomerId", mailbox.defaultCustomerId().toString());
        metadata.put("passwordChanged", passwordChanged);
        audit.append(AuditActors.type(actor), AuditActors.userId(actor), event, "INTEGRATION", integrationId, null, metadata);
    }

    private static MailboxView toView(Mailbox mailbox) {
        return new MailboxView(mailbox.integrationId(), mailbox.displayName(), mailbox.status(), mailbox.address(),
                mailbox.imapHost(), mailbox.imapPort(), mailbox.imapSecurity().name(), mailbox.smtpHost(),
                mailbox.smtpPort(), mailbox.smtpSecurity().name(), mailbox.username(), mailbox.passwordCiphertext() != null,
                mailbox.folder(), mailbox.defaultCustomerId(), mailbox.monitoringSince(), mailbox.lastPollAt(),
                mailbox.lastErrorCode(), mailbox.version());
    }

    static void requireAdministrator(Authentication actor) {
        if (actor == null || !actor.isAuthenticated()
                || actor.getAuthorities().stream().noneMatch(authority -> "ROLE_ADMIN".equals(authority.getAuthority()))
                || actor.getAuthorities().stream().noneMatch(authority -> "manage_integrations".equals(authority.getAuthority()))) {
            throw ApiProblemException.accessDenied();
        }
    }
}
