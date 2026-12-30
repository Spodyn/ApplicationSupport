package com.unifiedsupportinbox.mail.internal;

import com.unifiedsupportinbox.ApiProblemException;
import com.unifiedsupportinbox.audit.AuditActorType;
import com.unifiedsupportinbox.audit.AuditActors;
import com.unifiedsupportinbox.audit.AuditEventStore;
import com.unifiedsupportinbox.mail.PlatformMail;
import com.unifiedsupportinbox.mail.internal.MailRuleRepository.Recipient;
import com.unifiedsupportinbox.mail.internal.MailRuleRepository.Rule;
import com.unifiedsupportinbox.mail.internal.MailSettingsRepository.MailSecurity;
import com.unifiedsupportinbox.mail.internal.MailSettingsRepository.MailSettings;
import com.unifiedsupportinbox.mail.internal.MailSettingsRepository.Scope;
import com.unifiedsupportinbox.mail.internal.MailTransport.MailTransportException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Administrator-only system mail configuration (DEC-SYSTEM-MAIL-001: ADMIN role only). */
@Service
class MailSettingsService implements PlatformMail {

    static final Set<String> EVENT_TYPES = Set.of(
            "sla_breached", "sla_warning", "unclaimed_too_long", "in_progress_too_long", "integration_disconnected",
            WeeklyReportScheduler.EVENT);
    static final Set<String> RECIPIENT_TYPES = Set.of("ADDRESS", "ADMINS", "CASE_OWNER");
    private static final UUID SETTINGS_ENTITY = UUID.nameUUIDFromBytes("usi:mail_settings".getBytes(StandardCharsets.UTF_8));
    private static final UUID PLATFORM_SETTINGS_ENTITY =
            UUID.nameUUIDFromBytes("usi:platform_mail_settings".getBytes(StandardCharsets.UTF_8));
    private static final Pattern HOST = Pattern.compile(
            "(?=.{1,253}$)[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?(?:\\.[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?)*");
    private static final Pattern SEVERITY = Pattern.compile("[a-z][a-z0-9_]{0,31}");
    private static final int MAX_RULES = 50;
    private static final int MAX_RECIPIENTS = 20;

    private final MailSettingsRepository settings;
    private final MailRuleRepository rules;
    private final MailDeliveryRepository deliveries;
    private final MailCredentialCipher cipher;
    private final MailTransport transport;
    private final AuditEventStore audit;
    private final JdbcTemplate jdbc;

    MailSettingsService(MailSettingsRepository settings, MailRuleRepository rules, MailDeliveryRepository deliveries,
            MailCredentialCipher cipher, MailTransport transport, AuditEventStore audit, JdbcTemplate jdbc) {
        this.settings = settings;
        this.rules = rules;
        this.deliveries = deliveries;
        this.cipher = cipher;
        this.transport = transport;
        this.audit = audit;
        this.jdbc = jdbc;
    }

    @Override
    @Transactional(readOnly = true)
    public String providedVersion() {
        MailSettings current = settings.load(Scope.PLATFORM);
        return current.enabled() && current.complete() ? "v" + current.version() : ProvidedServer.OFF;
    }

    @Override
    @Transactional(readOnly = true)
    public ProvidedServer provided() {
        MailSettings current = settings.load(Scope.PLATFORM);
        if (!current.enabled() || !current.complete()) return ProvidedServer.off();
        String password = null;
        if (current.passwordConfigured()) {
            byte[] raw = cipher.decrypt(MailCredentialCipher.SMTP_LOGIN, current.passwordCiphertext());
            password = new String(raw, StandardCharsets.UTF_8);
            Arrays.fill(raw, (byte) 0);
        }
        return new ProvidedServer("v" + current.version(), true, current.host(), current.port(), current.security().name(),
                current.username(), password, current.fromAddress(), current.fromName(), current.replyTo());
    }

    /** DEC-SHARED-MAIL-001: takes over the server handed out by the owner's console, or forgets it. */
    @Transactional
    void accept(ProvidedServer input) {
        long version = settings.lock(Scope.PLATFORM).version();
        boolean on = input.enabled() && !ProvidedServer.OFF.equals(input.version());
        update(Scope.PLATFORM, AuditActorType.SYSTEM, null, new SettingsInput(on, on ? input.host() : null, on ? input.port() : null,
                on ? input.security() : null, on ? input.username() : null, on ? input.password() : null, !on || input.password() == null,
                on ? input.fromAddress() : null, on ? input.fromName() : null, on ? input.replyTo() : null, version));
        settings.provide(on ? input.version() : null);
    }

    @Transactional(readOnly = true)
    SettingsView get(Authentication actor) {
        requireAdmin(actor);
        return companyView(settings.load(Scope.COMPANY));
    }

    @Override
    @Transactional(readOnly = true)
    public boolean available() {
        return settings.enabled(Scope.PLATFORM);
    }

    @Override
    @Transactional(readOnly = true)
    public PlatformMail.Settings settings() {
        return platformView(view(settings.load(Scope.PLATFORM)));
    }

    @Override
    @Transactional
    public PlatformMail.Settings update(UUID actor, PlatformMail.SettingsInput input) {
        return platformView(update(Scope.PLATFORM, AuditActorType.ADMIN, actor, input == null ? null : new SettingsInput(input.enabled(),
                input.host(), input.port(), input.security(), input.username(), input.password(), input.clearPassword(),
                input.fromAddress(), input.fromName(), input.replyTo(), input.version())));
    }

    @Override
    public PlatformMail.TestResult test(UUID actor, String recipient) {
        TestResult result = test(Scope.PLATFORM, actor, recipient);
        return new PlatformMail.TestResult(result.outcome(), result.errorCode(), result.testedAt());
    }

    @Transactional
    SettingsView update(Authentication actor, SettingsInput input) {
        requireAdmin(actor);
        return update(Scope.COMPANY, AuditActors.type(actor), AuditActors.userId(actor), input);
    }

    private SettingsView update(Scope scope, AuditActorType actorType, UUID actor, SettingsInput input) {
        if (input == null) throw ApiProblemException.validationFailed("Mail settings are required.");
        MailSettings current = settings.lock(scope);
        if (input.version() == null || input.version() != current.version()) {
            throw ApiProblemException.conflict("Mail settings were changed by someone else. Reload and try again.");
        }
        String host = optional(input.host(), 253);
        if (host != null && !HOST.matcher(host).matches()) throw ApiProblemException.validationFailed("SMTP host is invalid.");
        int port = input.port() == null ? 587 : input.port();
        if (port < 1 || port > 65535) throw ApiProblemException.validationFailed("SMTP port is invalid.");
        MailSecurity security = parseSecurity(input.security());
        String username = optional(input.username(), 320);
        String fromAddress = address(input.fromAddress(), "Sender address");
        String replyTo = address(input.replyTo(), "Reply-to address");
        String fromName = optional(input.fromName(), 120);

        byte[] password = current.passwordCiphertext();
        boolean passwordChanged = false;
        if (Boolean.TRUE.equals(input.clearPassword()) || username == null) {
            passwordChanged = password != null;
            password = null;
        }
        if (input.password() != null && !input.password().isEmpty() && username != null) {
            if (input.password().length() > 512 || input.password().chars().anyMatch(c -> c == '\r' || c == '\n' || c == 0)) {
                throw ApiProblemException.validationFailed("SMTP password is invalid.");
            }
            byte[] raw = input.password().getBytes(StandardCharsets.UTF_8);
            try {
                password = cipher.encrypt(MailCredentialCipher.SMTP_LOGIN, raw);
            } finally {
                Arrays.fill(raw, (byte) 0);
            }
            passwordChanged = true;
        }
        if (security == MailSecurity.NONE && username != null) {
            // Never send SMTP credentials over an unencrypted connection.
            throw ApiProblemException.validationFailed("SMTP authentication requires STARTTLS or SSL/TLS.");
        }
        boolean enabled = Boolean.TRUE.equals(input.enabled());
        if (enabled && (host == null || fromAddress == null)) {
            throw ApiProblemException.validationFailed("SMTP host and sender address are required to enable e-mail.");
        }
        MailSettings next = new MailSettings(enabled, host, port, security, username, password, fromAddress, fromName,
                replyTo, current.lastTestAt(), current.lastTestOutcome(), current.lastTestErrorCode(), current.version(),
                current.updatedAt());
        settings.update(scope, next, actor);
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("enabled", enabled);
        metadata.put("host", host == null ? "" : host);
        metadata.put("port", port);
        metadata.put("security", security.name());
        metadata.put("passwordChanged", passwordChanged);
        audit.appendChange(actorType, actor, scope == Scope.PLATFORM ? "PLATFORM_MAIL_SETTINGS_UPDATED" : "MAIL_SETTINGS_UPDATED",
                "MAIL_SETTINGS", scope == Scope.PLATFORM ? PLATFORM_SETTINGS_ENTITY : SETTINGS_ENTITY,
                view(current), view(next), metadata);
        return scope == Scope.COMPANY ? companyView(settings.load(scope)) : view(settings.load(scope));
    }

    /** Sends synchronously with the saved settings; deliberately not transactional (remote call). */
    TestResult test(Authentication actor, String requestedRecipient) {
        requireAdmin(actor);
        return test(Scope.COMPANY, AuditActors.userId(actor), requestedRecipient);
    }

    private TestResult test(Scope scope, UUID actor, String requestedRecipient) {
        MailSettings current = settings.load(scope);
        if (scope == Scope.COMPANY && !current.enabled() && settings.provided()) current = settings.load(Scope.PLATFORM);
        if (!current.complete()) throw ApiProblemException.validationFailed("Save the SMTP host and sender address first.");
        String recipient = requestedRecipient == null || requestedRecipient.isBlank()
                ? ownEmail(actor) : MailAddresses.normalize(requestedRecipient);
        if (!MailAddresses.valid(recipient)) throw ApiProblemException.validationFailed("Test recipient is invalid.");
        char[] password = null;
        String errorCode = null;
        try {
            if (current.passwordConfigured()) {
                byte[] raw = cipher.decrypt(MailCredentialCipher.SMTP_LOGIN, current.passwordCiphertext());
                password = new String(raw, StandardCharsets.UTF_8).toCharArray();
                Arrays.fill(raw, (byte) 0);
            }
            var organization = settings.organization();
            transport.send(current, password, MailTemplates.test(recipient, organization.name()));
        } catch (MailTransportException failure) {
            errorCode = failure.code();
        } catch (IllegalStateException unreadable) {
            errorCode = "SMTP_PASSWORD_UNREADABLE";
        } finally {
            if (password != null) Arrays.fill(password, '\0');
        }
        settings.recordTest(scope, errorCode == null, errorCode);
        return new TestResult(errorCode == null ? "SENT" : "FAILED", errorCode, Instant.now());
    }

    @Transactional(readOnly = true)
    List<RuleView> listRules(Authentication actor) {
        requireAdmin(actor);
        return rules.list().stream().map(MailSettingsService::view).toList();
    }

    @Transactional
    List<RuleView> replaceRules(Authentication actor, List<RuleInput> input) {
        requireAdmin(actor);
        if (input == null || input.size() > MAX_RULES) throw ApiProblemException.validationFailed("Too many e-mail notification rules.");
        rules.lockAll();
        Set<UUID> existing = new HashSet<>();
        List<RuleView> before = rules.list().stream().map(MailSettingsService::view).toList();
        before.forEach(rule -> existing.add(rule.id()));
        Set<String> names = new HashSet<>();
        List<Rule> next = new ArrayList<>();
        for (RuleInput rule : input) {
            if (rule == null) throw ApiProblemException.validationFailed("E-mail notification rule is required.");
            String name = optional(rule.name(), 160);
            if (name == null || !names.add(name.toLowerCase(Locale.ROOT))) {
                throw ApiProblemException.validationFailed("Each e-mail notification rule needs a unique name.");
            }
            if (rule.id() != null && !existing.contains(rule.id())) throw ApiProblemException.notFound("E-mail notification rule was not found.");
            List<String> events = distinct(rule.eventTypes());
            if (events.isEmpty() || !EVENT_TYPES.containsAll(events)) throw ApiProblemException.validationFailed("Choose supported notification events.");
            List<String> severities = distinct(rule.severityFilters());
            if (severities.stream().anyMatch(value -> !SEVERITY.matcher(value).matches())) {
                throw ApiProblemException.validationFailed("Severity filter is invalid.");
            }
            next.add(new Rule(rule.id(), name, rule.enabled() == null || rule.enabled(), events, severities,
                    recipients(rule.recipients()), null));
        }
        rules.replace(next);
        List<RuleView> after = rules.list().stream().map(MailSettingsService::view).toList();
        audit.appendChange(AuditActors.type(actor), AuditActors.userId(actor), "MAIL_NOTIFICATION_RULES_UPDATED", "MAIL_SETTINGS",
                SETTINGS_ENTITY, Map.of("rules", before), Map.of("rules", after), Map.of("ruleCount", after.size()));
        return after;
    }

    @Transactional(readOnly = true)
    List<DeliveryView> deliveries(Authentication actor) {
        requireAdmin(actor);
        return deliveries.listRecent(100).stream().map(row -> new DeliveryView(row.id(), row.category(), row.template(),
                // The address that confirms company deletion is known only to the server.
                MailTemplates.COMPANY_DELETION.equals(row.template()) ? "•••" : row.recipient(), row.status(), row.attempts(), row.lastErrorCode(), row.createdAt(), row.sentAt())).toList();
    }

    private List<Recipient> recipients(List<RecipientInput> input) {
        if (input == null || input.isEmpty() || input.size() > MAX_RECIPIENTS) {
            throw ApiProblemException.validationFailed("Choose between 1 and 20 recipients.");
        }
        Set<String> seen = new LinkedHashSet<>();
        List<Recipient> result = new ArrayList<>();
        for (RecipientInput recipient : input) {
            String type = recipient == null || recipient.type() == null ? "" : recipient.type().strip().toUpperCase(Locale.ROOT);
            if (!RECIPIENT_TYPES.contains(type)) throw ApiProblemException.validationFailed("Recipient type is invalid.");
            String value = null;
            if (type.equals("ADDRESS")) {
                value = MailAddresses.normalize(recipient.value());
                if (!MailAddresses.valid(value)) throw ApiProblemException.validationFailed("Recipient e-mail address is invalid.");
            }
            if (seen.add(type + ":" + value)) result.add(new Recipient(type, value));
        }
        return result;
    }

    private String ownEmail(UUID userId) {
        return jdbc.query("SELECT email FROM users WHERE id = ?", (rs, row) -> rs.getString(1), userId)
                .stream().findFirst().map(MailAddresses::normalize)
                .orElseThrow(() -> ApiProblemException.validationFailed("Test recipient is required."));
    }

    private static List<String> distinct(List<String> values) {
        if (values == null) return List.of();
        return values.stream().filter(java.util.Objects::nonNull).map(String::strip).filter(value -> !value.isEmpty())
                .distinct().toList();
    }

    private static MailSecurity parseSecurity(String value) {
        if (value == null || value.isBlank()) return MailSecurity.STARTTLS;
        try {
            return MailSecurity.valueOf(value.strip().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException exception) {
            throw ApiProblemException.validationFailed("SMTP security mode is invalid.");
        }
    }

    private static String address(String value, String field) {
        String normalized = optional(value, 320);
        if (normalized == null) return null;
        normalized = MailAddresses.normalize(normalized);
        if (!MailAddresses.valid(normalized)) throw ApiProblemException.validationFailed(field + " is invalid.");
        return normalized;
    }

    private static String optional(String value, int max) {
        if (value == null) return null;
        String stripped = value.strip();
        if (stripped.isEmpty()) return null;
        if (stripped.length() > max || stripped.chars().anyMatch(Character::isISOControl)) {
            throw ApiProblemException.validationFailed("A mail setting is too long or contains control characters.");
        }
        return stripped;
    }

    static void requireAdmin(Authentication actor) {
        if (actor == null || !actor.isAuthenticated()
                || actor.getAuthorities().stream().noneMatch(authority -> "ROLE_ADMIN".equals(authority.getAuthority()))) {
            throw ApiProblemException.accessDenied();
        }
    }

    private SettingsView companyView(MailSettings value) {
        return view(value, !value.enabled() && settings.provided());
    }

    private static SettingsView view(MailSettings value) {
        return view(value, false);
    }

    private static SettingsView view(MailSettings value, boolean provided) {
        return new SettingsView(value.enabled(), value.host(), value.port(), value.security().name(), value.username(),
                value.passwordConfigured(), value.fromAddress(), value.fromName(), value.replyTo(), value.lastTestAt(),
                value.lastTestOutcome(), value.lastTestErrorCode(), value.version(), value.updatedAt(), provided);
    }

    private static PlatformMail.Settings platformView(SettingsView value) {
        return new PlatformMail.Settings(value.enabled(), value.host(), value.port(), value.security(), value.username(),
                value.passwordConfigured(), value.fromAddress(), value.fromName(), value.replyTo(), value.lastTestAt(),
                value.lastTestOutcome(), value.lastTestErrorCode(), value.version(), value.updatedAt());
    }

    private static RuleView view(Rule rule) {
        return new RuleView(rule.id(), rule.name(), rule.enabled(), rule.eventTypes(), rule.severityFilters(),
                rule.recipients().stream().map(recipient -> new RecipientInput(recipient.type(), recipient.value())).toList(),
                rule.updatedAt());
    }

    record SettingsInput(Boolean enabled, String host, Integer port, String security, String username, String password,
            Boolean clearPassword, String fromAddress, String fromName, String replyTo, Long version) {
    }

    record SettingsView(boolean enabled, String host, int port, String security, String username, boolean passwordConfigured,
            String fromAddress, String fromName, String replyTo, Instant lastTestAt, String lastTestOutcome,
            String lastTestErrorCode, long version, Instant updatedAt, boolean provided) {
    }

    record TestResult(String outcome, String errorCode, Instant testedAt) {
    }

    record RecipientInput(String type, String value) {
    }

    record RuleInput(UUID id, String name, Boolean enabled, List<String> eventTypes, List<String> severityFilters,
            List<RecipientInput> recipients) {
    }

    record RuleView(UUID id, String name, boolean enabled, List<String> eventTypes, List<String> severityFilters,
            List<RecipientInput> recipients, Instant updatedAt) {
    }

    record DeliveryView(UUID id, String category, String template, String recipient, String status, int attempts,
            String lastErrorCode, Instant createdAt, Instant sentAt) {
    }
}
