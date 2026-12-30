package com.unifiedsupportinbox.identity.internal;

import com.unifiedsupportinbox.ApiProblemException;
import com.unifiedsupportinbox.audit.AuditActorType;
import com.unifiedsupportinbox.audit.AuditEventStore;
import com.unifiedsupportinbox.identity.UserRole;
import com.unifiedsupportinbox.mail.MailSecretProtector;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.transaction.annotation.Transactional;

/**
 * Two-factor sign-in with an authenticator app. The secret is encrypted with the instance key and one code cannot be
 * used twice. DEC-MANDATORY-TWO-FACTOR-001: the organization may require it; a person without it then sets it up right
 * after signing in. There are no recovery codes: an administrator resets a lost phone.
 */
@Service
class TwoFactorService {
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final String PURPOSE = "user-two-factor";

    private final JdbcTemplate jdbc;
    private final MailSecretProtector protector;
    private final UserAccountRepository users;
    private final PasswordEncoder encoder;
    private final AuditEventStore audit;
    private final boolean administrators;
    private final boolean owners;

    TwoFactorService(JdbcTemplate jdbc, MailSecretProtector protector, UserAccountRepository users,
            PasswordEncoder encoder, AuditEventStore audit,
            @Value("${usi.security.administrator-two-factor:true}") boolean administrators,
            @Value("${usi.platform.require-two-factor:true}") boolean owners) {
        this.jdbc = jdbc;
        this.protector = protector;
        this.users = users;
        this.encoder = encoder;
        this.audit = audit;
        this.administrators = administrators;
        this.owners = owners;
    }

    @Transactional(readOnly = true)
    Status status(UsiSessionPrincipal person) {
        return new Status(enabled(person.userId()), required(person.role()));
    }

    boolean enabled(UUID userId) {
        return Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT EXISTS (SELECT 1 FROM user_two_factor WHERE user_id = ? AND confirmed_at IS NOT NULL)",
                Boolean.class, userId));
    }

    /** Whether this role needs two-factor sign-in: administrators always (DEC-ROLES-001), others when the company says so. */
    boolean required(UserRole role) {
        if (role == UserRole.SUPERADMIN && owners || role.administrator() && administrators) return true;
        String policy = jdbc.queryForObject("SELECT two_factor_policy FROM organization_settings WHERE singleton = TRUE", String.class);
        return "EVERYONE".equals(policy) || "ADMINS".equals(policy) && role.administrator();
    }

    /** The person must set up two-factor sign-in before using anything else. */
    boolean setupMissing(UUID userId, UserRole role) {
        return required(role) && !enabled(userId);
    }

    /** Prepares a secret; signing in is unchanged until {@link #confirm} proves the password and that the app has it. */
    @Transactional
    Setup begin(UUID userId) {
        UserAccount user = users.findById(userId).orElseThrow(ApiProblemException::authenticationRequired);
        if (enabled(userId)) throw ApiProblemException.conflict("Two-factor sign-in is already on.");
        byte[] secret = new byte[20];
        RANDOM.nextBytes(secret);
        jdbc.update("""
                INSERT INTO user_two_factor (user_id, secret) VALUES (?, ?)
                ON CONFLICT (user_id) DO UPDATE
                    SET (secret, last_step, created_at) = (EXCLUDED.secret, 0, CURRENT_TIMESTAMP)
                """, userId, protector.protect(PURPOSE, secret));
        String key = Totp.base32(secret);
        String label = URLEncoder.encode("HDInbox:" + user.email(), StandardCharsets.UTF_8).replace("+", "%20");
        return new Setup(key, "otpauth://totp/" + label + "?secret=" + key + "&issuer=HDInbox");
    }

    /** Turns two-factor sign-in on and signs out every other session. */
    @Transactional
    void confirm(UUID userId, String password, String code, String currentSessionId) {
        requirePassword(userId, password);
        Row row = lock(userId);
        if (row == null || row.confirmed()) throw ApiProblemException.conflict("Start the setup again.");
        if (!acceptTotp(userId, row, code)) throw invalidCode();
        jdbc.update("UPDATE user_two_factor SET confirmed_at = CURRENT_TIMESTAMP WHERE user_id = ?", userId);
        jdbc.update("DELETE FROM spring_session WHERE principal_name = ? AND session_id <> ?", userId.toString(),
                currentSessionId == null ? "" : currentSessionId);
        record(userId, userId, "TWO_FACTOR_ENABLED");
    }

    @Transactional
    void disable(UUID userId, String password, String code) {
        UserAccount user = requirePassword(userId, password);
        if (required(user.role())) throw ApiProblemException.conflict("The organization requires two-factor sign-in.");
        if (!verify(userId, code)) throw invalidCode();
        remove(userId);
        record(userId, userId, "TWO_FACTOR_DISABLED");
    }

    /** A dangerous operation: whoever asks proves again that the phone is in their hand. */
    @Transactional
    void requireFreshCode(UUID actorId, String code) {
        UserAccount actor = users.findById(actorId).orElseThrow(ApiProblemException::authenticationRequired);
        UserRole role = actor.role();
        // The code was already given in the owner's console, which made the link this person came with.
        if (actor.visitingSuperadmin()) return;
        if (!enabled(actorId)) {
            if (required(role)) throw ApiProblemException.conflict("Turn on two-factor sign-in first.");
            return;
        }
        if (code == null || code.isBlank()) throw ApiProblemException.twoFactorRequired();
        if (!verify(actorId, code)) throw invalidCode();
    }

    /** An administrator helps a person who lost the phone. */
    @Transactional
    void reset(UUID actorId, UUID userId) {
        if (users.findById(userId).isEmpty()) throw ApiProblemException.notFound("User was not found.");
        remove(userId);
        jdbc.update("DELETE FROM spring_session WHERE principal_name = ?", userId.toString());
        record(actorId, userId, "TWO_FACTOR_RESET");
    }

    /** Accepts an unused app code. */
    @Transactional
    boolean verify(UUID userId, String code) {
        Row row = lock(userId);
        if (row == null || !row.confirmed()) return true;
        if (code == null || code.isBlank() || code.length() > 64) return false;
        return acceptTotp(userId, row, code);
    }

    private boolean acceptTotp(UUID userId, Row row, String code) {
        byte[] secret;
        try {
            secret = protector.reveal(PURPOSE, row.secret());
        } catch (IllegalStateException keyChanged) {
            return false; // The instance key was replaced; an administrator has to reset this person's second step.
        }
        long step = Totp.matchingStep(secret, code == null ? "" : code.replaceAll("\\s", ""), Instant.now(), row.lastStep());
        java.util.Arrays.fill(secret, (byte) 0);
        if (step < 0) return false;
        jdbc.update("UPDATE user_two_factor SET last_step = ? WHERE user_id = ?", step, userId);
        return true;
    }

    private Row lock(UUID userId) {
        return jdbc.query("SELECT secret, confirmed_at IS NOT NULL AS confirmed, last_step FROM user_two_factor WHERE user_id = ? FOR UPDATE",
                (rs, n) -> new Row(rs.getBytes("secret"), rs.getBoolean("confirmed"), rs.getLong("last_step")), userId)
                .stream().findFirst().orElse(null);
    }

    private void remove(UUID userId) {
        jdbc.update("DELETE FROM user_two_factor WHERE user_id = ?", userId);
    }

    private UserAccount requirePassword(UUID userId, String password) {
        UserAccount user = users.findById(userId).orElseThrow(ApiProblemException::authenticationRequired);
        if (!PasswordPolicy.acceptsAuthenticationInput(password) || user.passwordHash() == null
                || !encoder.matches(password, user.passwordHash())) {
            throw ApiProblemException.passwordIncorrect();
        }
        return user;
    }

    private void record(UUID actorId, UUID userId, String action) {
        boolean admin = users.findById(actorId).map(user -> user.role().administrator()).orElse(false);
        audit.append(admin ? AuditActorType.ADMIN : AuditActorType.USER, actorId, action, "USER", userId, null, Map.of());
    }

    private static ApiProblemException invalidCode() {
        return ApiProblemException.twoFactorCodeInvalid();
    }

    record Status(boolean enabled, boolean required) { }
    record Setup(String secret, String uri) { }
    private record Row(byte[] secret, boolean confirmed, long lastStep) { }
}
