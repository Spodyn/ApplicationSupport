package com.unifiedsupportinbox.mail.internal;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
class MailSettingsRepository {

    private static final String COLUMNS = """
            enabled, host, port, security, username, password_ciphertext, from_address, from_name,
            reply_to, last_test_at, last_test_outcome, last_test_error_code, version, updated_at
            """;

    private final JdbcTemplate jdbc;

    MailSettingsRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    MailSettings load(Scope scope) {
        return jdbc.queryForObject("SELECT " + COLUMNS + " FROM mail_settings WHERE id = ?", (rs, row) -> map(rs), scope.id);
    }

    MailSettings lock(Scope scope) {
        return jdbc.queryForObject("SELECT " + COLUMNS + " FROM mail_settings WHERE id = ? FOR UPDATE", (rs, row) -> map(rs), scope.id);
    }

    /** Whether this company can send mail, with its own server or with the one HDInbox provides. */
    boolean enabled() {
        return enabled(companyServer());
    }

    /** DEC-SHARED-MAIL-001: the company's own server wins; without one the server provided from the owner's console works. */
    Scope companyServer() {
        return !enabled(Scope.COMPANY) && provided() ? Scope.PLATFORM : Scope.COMPANY;
    }

    /** Row 2 is the owner's console mail in the owner's installation and the provided server in a company. */
    boolean provided() {
        return Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT enabled AND provided_version IS NOT NULL FROM mail_settings WHERE id = 2", Boolean.class));
    }

    void provide(String version) {
        jdbc.update("UPDATE mail_settings SET provided_version = ? WHERE id = 2", version);
    }

    boolean enabled(Scope scope) {
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT enabled FROM mail_settings WHERE id = ?", Boolean.class, scope.id));
    }

    void update(Scope scope, MailSettings next, UUID actor) {
        jdbc.update("""
                UPDATE mail_settings SET enabled = ?, host = ?, port = ?, security = ?, username = ?,
                    password_ciphertext = ?, from_address = ?, from_name = ?, reply_to = ?,
                    version = version + 1, updated_by = ?, updated_at = now()
                WHERE id = ?
                """, next.enabled(), next.host(), next.port(), next.security().name(), next.username(),
                next.passwordCiphertext(), next.fromAddress(), next.fromName(), next.replyTo(), actor, scope.id);
    }

    void recordTest(Scope scope, boolean sent, String errorCode) {
        jdbc.update("""
                UPDATE mail_settings SET last_test_at = now(), last_test_outcome = ?, last_test_error_code = ?
                WHERE id = ?
                """, sent ? "SENT" : "FAILED", errorCode, scope.id);
    }

    Organization organization() {
        // Every e-mail is in English for now, whatever language the interface uses.
        return jdbc.query("SELECT organization_name FROM organization_settings LIMIT 1",
                        (rs, row) -> new Organization(rs.getString(1), MailLocale.EN))
                .stream().findFirst().orElse(new Organization("HDInbox", MailLocale.EN));
    }

    private static MailSettings map(ResultSet rs) throws SQLException {
        return new MailSettings(
                rs.getBoolean("enabled"),
                rs.getString("host"),
                rs.getInt("port"),
                MailSecurity.valueOf(rs.getString("security")),
                rs.getString("username"),
                rs.getBytes("password_ciphertext"),
                rs.getString("from_address"),
                rs.getString("from_name"),
                rs.getString("reply_to"),
                instant(rs.getTimestamp("last_test_at")),
                rs.getString("last_test_outcome"),
                rs.getString("last_test_error_code"),
                rs.getLong("version"),
                instant(rs.getTimestamp("updated_at")));
    }

    private static Instant instant(Timestamp value) {
        return value == null ? null : value.toInstant();
    }

    /** Whose mail it is: the company's, or the owner's console (DEC-PLATFORM-MAIL-001). */
    enum Scope {
        COMPANY(1),
        PLATFORM(2);

        private final int id;

        Scope(int id) {
            this.id = id;
        }
    }

    enum MailSecurity {
        STARTTLS,
        SSL_TLS,
        NONE
    }

    enum MailLocale {
        PL,
        EN;

        static MailLocale of(String value) {
            return value != null && value.toLowerCase(java.util.Locale.ROOT).startsWith("en") ? EN : PL;
        }

        String code() {
            return name().toLowerCase(java.util.Locale.ROOT);
        }
    }

    record Organization(String name, MailLocale locale) {
    }

    record MailSettings(
            boolean enabled,
            String host,
            int port,
            MailSecurity security,
            String username,
            byte[] passwordCiphertext,
            String fromAddress,
            String fromName,
            String replyTo,
            Instant lastTestAt,
            String lastTestOutcome,
            String lastTestErrorCode,
            long version,
            Instant updatedAt) {

        boolean passwordConfigured() {
            return passwordCiphertext != null && passwordCiphertext.length > 0;
        }

        boolean complete() {
            return host != null && fromAddress != null;
        }
    }
}
