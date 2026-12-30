package com.unifiedsupportinbox.identity.internal;

import com.unifiedsupportinbox.ApiProblemException;
import com.unifiedsupportinbox.audit.AuditActorType;
import com.unifiedsupportinbox.audit.AuditEventStore;
import com.unifiedsupportinbox.identity.StepUpVerification;
import com.unifiedsupportinbox.identity.UserRole;
import com.unifiedsupportinbox.mail.AccountMailer;
import java.nio.CharBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class UserAdministrationService {

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Duration INVITATION_TTL = Duration.ofHours(24);
    private static final Duration RESET_TTL = Duration.ofMinutes(5);
    private static final Duration ENTRY_TTL = Duration.ofMinutes(2);
    /** How long a superadmin may stay in a company after one entry. */
    private static final Duration VISIT = Duration.ofHours(8);

    private final UserAccountRepository users;
    private final PermissionStore permissionStore;
    private final PermissionService permissionService;
    private final JdbcTemplate jdbc;
    private final PasswordEncoder encoder;
    private final AuditEventStore audit;
    private final AccountMailer mailer;
    private final PlatformOperators operators;
    private final StepUpVerification stepUp;
    private final TwoFactorService twoFactor;

    UserAdministrationService(
            UserAccountRepository users,
            PermissionStore permissionStore,
            PermissionService permissionService,
            JdbcTemplate jdbc,
            PasswordEncoder encoder,
            AuditEventStore audit,
            AccountMailer mailer,
            PlatformOperators operators,
            StepUpVerification stepUp,
            TwoFactorService twoFactor) {
        this.users = users;
        this.permissionStore = permissionStore;
        this.permissionService = permissionService;
        this.jdbc = jdbc;
        this.encoder = encoder;
        this.audit = audit;
        this.mailer = mailer;
        this.operators = operators;
        this.stepUp = stepUp;
        this.twoFactor = twoFactor;
    }

    @Transactional(readOnly = true)
    List<UserView> list(UsiSessionPrincipal actor, String search, UserRole role, Boolean active) {
        requireManager(actor);
        String term = search == null ? null : search.strip().toLowerCase(Locale.ROOT);
        return users.findAll().stream()
                .filter(user -> term == null || term.isBlank()
                        || user.email().contains(term)
                        || user.displayName().toLowerCase(Locale.ROOT).contains(term))
                .filter(user -> role == null || user.role() == role)
                .filter(user -> active == null || user.active() == active)
                .map(this::view)
                .sorted((left, right) -> left.fullName().compareToIgnoreCase(right.fullName()))
                .toList();
    }

    @Transactional(readOnly = true)
    UserView current(UsiSessionPrincipal actor) {
        requireManager(actor);
        return view(requireUser(actor.userId()));
    }

    @Transactional
    UserView create(UsiSessionPrincipal actor, UserInput input) {
        requireManager(actor);
        validateInput(input);
        if (input.role() == UserRole.SUPERADMIN) requireSuperadmin(actor, input.twoFactorCode());
        if (users.findByEmailIgnoreCase(input.email()).isPresent()) {
            throw ApiProblemException.conflict("A user with this email already exists.");
        }
        UserAccount saved = users.saveAndFlush(new UserAccount(
                input.email(), input.fullName(), null, input.role(), input.active(),
                input.validFrom(), input.validUntil()));
        replacePermissions(saved, input.permissions());
        assertManagingAdministratorRemains();
        audit.append(actorType(actor), actor.userId(), "USER_CREATED", "USER", saved.id(), null,
                Map.of("role", saved.role().name(), "active", saved.active()));
        return view(saved);
    }

    @Transactional
    UserView update(UsiSessionPrincipal actor, UUID userId, UserInput input) {
        requireManager(actor);
        operators.requireMayManage(actor.userId(), userId);
        validateInput(input);
        lockAdministrators();
        UserAccount target = requireUser(userId);
        UserRole previous = target.role();
        UserView before = view(target);
        if (previous != input.role() && (previous == UserRole.SUPERADMIN || input.role() == UserRole.SUPERADMIN)) {
            requireSuperadmin(actor, input.twoFactorCode());
        }
        users.findByEmailIgnoreCase(input.email())
                .filter(other -> !other.id().equals(userId))
                .ifPresent(other -> { throw ApiProblemException.conflict("A user with this email already exists."); });
        target.updateProfile(input.email(), input.fullName(), input.role());
        target.setActive(input.active());
        target.setValidityWindow(input.validFrom(), input.validUntil());
        replacePermissions(target, input.permissions());
        users.saveAndFlush(target);
        assertManagingAdministratorRemains();
        assertSuperadminRemains(previous);
        // A new role starts with a new sign-in, which also asks for the second step the role may require.
        if (!target.isSessionEligibleAt(Instant.now()) || previous != target.role()) invalidateSessions(target.id());
        UserView after = view(target);
        audit.appendChange(actorType(actor), actor.userId(), "USER_UPDATED", "USER", target.id(), before, after,
                Map.of("previousRole", previous.name(), "role", target.role().name(), "active", target.active()));
        return after;
    }

    @Transactional
    UserView deactivate(UsiSessionPrincipal actor, UUID userId) {
        requireManager(actor);
        operators.requireMayManage(actor.userId(), userId);
        if (actor.userId().equals(userId)) {
            throw ApiProblemException.conflict("You cannot deactivate your own account.");
        }
        lockAdministrators();
        UserAccount target = requireUser(userId);
        target.setActive(false);
        target.setValidityWindow(target.validFrom(), Instant.now());
        users.saveAndFlush(target);
        assertManagingAdministratorRemains();
        assertSuperadminRemains(target.role());
        invalidateSessions(userId);
        audit.append(actorType(actor), actor.userId(), "USER_DEACTIVATED", "USER", userId, null, Map.of());
        return view(target);
    }

    @Transactional
    void delete(UsiSessionPrincipal actor, UUID userId) {
        requireManager(actor);
        operators.requireMayManage(actor.userId(), userId);
        if (actor.userId().equals(userId)) throw ApiProblemException.conflict("You cannot delete your own account.");
        lockAdministrators();
        UserAccount target = requireUser(userId);
        if (assignedCases(userId) > 0) {
            throw ApiProblemException.conflict("Reassign this user's active Cases before deleting the account.");
        }
        permissionStore.replaceExplicitPermissions(userId, List.of());
        audit.append(actorType(actor), actor.userId(), "USER_DELETED", "USER", userId, null,
                Map.of("name", target.email(), "role", target.role().name()));
        try {
            users.delete(target);
            users.flush();
        } catch (DataIntegrityViolationException exception) {
            throw ApiProblemException.conflict("This account is referenced by operational history and cannot be deleted; deactivate it instead.");
        }
        assertManagingAdministratorRemains();
        assertSuperadminRemains(target.role());
    }

    @Transactional
    CredentialToken issueInvitation(UsiSessionPrincipal actor, UUID userId) {
        requireManager(actor);
        operators.requireMayManage(actor.userId(), userId);
        UserAccount target = requireUser(userId);
        target.setPasswordHash(null);
        users.saveAndFlush(target);
        invalidateSessions(userId);
        return mailed(target, AccountMailer.Kind.INVITATION,
                issueToken(actor, target, "INVITATION", INVITATION_TTL, "USER_INVITATION_CREATED"));
    }

    /**
     * The service owner creates or re-invites a company's administrator. An account that already works keeps its
     * password; the returned link lets the invited person set a new one.
     */
    @Transactional
    CredentialToken inviteAdministrator(String email, String fullName) {
        lockAdministrators();
        UserAccount target = users.findByEmailIgnoreCase(email.strip()).orElse(null);
        if (target == null) {
            target = users.saveAndFlush(new UserAccount(email, fullName, null, UserRole.ADMIN, true, null, null));
            permissionStore.replaceExplicitPermissions(target.id(), PermissionCatalog.ALL);
        } else if (!target.role().administrator() || !target.active()) {
            throw ApiProblemException.conflict("This account exists and is not an active administrator.");
        }
        boolean first = target.passwordHash() == null;
        return mailed(target, first ? AccountMailer.Kind.INVITATION : AccountMailer.Kind.PASSWORD_RESET,
                issueToken(null, target, first ? "INVITATION" : "PASSWORD_RESET",
                        first ? INVITATION_TTL : RESET_TTL, "ADMIN_INVITED_BY_PLATFORM"));
    }

    /**
     * DEC-SUPERADMIN-COMPANY-ACCESS-001: the owner of the service enters this company. Each superadmin has one account
     * here without a password, open for a few hours after every entry, so the history always shows who did what.
     */
    @Transactional
    CredentialToken admitSuperadmin(UUID personId, String fullName) {
        lockAdministrators();
        String email = "superadmin-" + personId + "@hdinbox.invalid";
        UserAccount person = users.findByEmailIgnoreCase(email).orElse(null);
        if (person == null) {
            person = new UserAccount(email, fullName, null, UserRole.SUPERADMIN, true, null, null);
        } else if (!person.visitingSuperadmin()) {
            throw ApiProblemException.conflict("This account cannot be used to enter the company.");
        }
        person.updateProfile(email, fullName, UserRole.SUPERADMIN);
        person.setActive(true);
        person.setValidityWindow(null, Instant.now().plus(VISIT));
        person = users.saveAndFlush(person);
        return issueToken(null, person, "PLATFORM_ENTRY", ENTRY_TTL, "SUPERADMIN_ADMITTED");
    }

    /** Uses the entry link up and returns who came with it. */
    @Transactional
    UsiSessionPrincipal acceptEntry(String rawToken) {
        UUID userId = jdbc.query("""
                UPDATE account_action_tokens SET used_at = now()
                WHERE token_hash = ? AND token_type = 'PLATFORM_ENTRY' AND used_at IS NULL AND expires_at > now()
                RETURNING user_id
                """, (rs, row) -> rs.getObject(1, UUID.class), hash(rawToken)).stream().findFirst()
                .orElseThrow(ApiProblemException::authenticationRequired);
        UserAccount person = requireUser(userId);
        Instant now = Instant.now();
        if (!person.visitingSuperadmin() || !person.isSessionEligibleAt(now)) throw ApiProblemException.authenticationRequired();
        person.recordSuccessfulLogin(now);
        return UsiSessionPrincipal.from(users.saveAndFlush(person));
    }

    @Transactional
    CredentialToken issuePasswordReset(UsiSessionPrincipal actor, UUID userId) {
        requireManager(actor);
        operators.requireMayManage(actor.userId(), userId);
        UserAccount target = requireUser(userId);
        return mailed(target, AccountMailer.Kind.PASSWORD_RESET,
                issueToken(actor, target, "PASSWORD_RESET", RESET_TTL, "USER_PASSWORD_RESET_CREATED"));
    }

    @Transactional
    void requestPasswordReset(String email) {
        users.findByEmailIgnoreCase(email == null ? "" : email.strip()).ifPresent(user -> {
            // Self-service reset is useful only when the link can be e-mailed; otherwise no token is created.
            if (user.active() && !user.visitingSuperadmin() && mailer.available()) {
                mailed(user, AccountMailer.Kind.PASSWORD_RESET,
                        issueToken(null, user, "PASSWORD_RESET", RESET_TTL, "USER_PASSWORD_RESET_REQUESTED"));
            }
        });
    }

    /**
     * {@code expectedType} null accepts either one-time credential token type. Whoever has two-factor sign-in on also
     * proves it here, so a stolen mailbox alone never opens the account; a missing or wrong code leaves the link usable.
     */
    @Transactional
    void consumeToken(String rawToken, String rawPassword, String expectedType, String twoFactorCode) {
        if (rawToken == null || rawToken.isBlank()) throw ApiProblemException.validationFailed("The action token is invalid.");
        char[] password = rawPassword == null ? new char[0] : rawPassword.toCharArray();
        try {
            PasswordPolicy.validateForStorage(password);
            TokenRow token = jdbc.query("""
                    SELECT id, user_id FROM account_action_tokens
                    WHERE token_hash = ? AND used_at IS NULL AND expires_at > now()
                      AND token_type IN ('INVITATION', 'PASSWORD_RESET')
                      AND (?::varchar IS NULL OR token_type = ?::varchar)
                    FOR UPDATE
                    """, (rs, row) -> new TokenRow(rs.getObject("id", UUID.class), rs.getObject("user_id", UUID.class)),
                    hash(rawToken), expectedType, expectedType).stream().findFirst()
                    .orElseThrow(() -> ApiProblemException.validationFailed("The action token is invalid or expired."));
            UserAccount user = requireUser(token.userId());
            if (!user.active()) throw ApiProblemException.validationFailed("The action token is invalid or expired.");
            if (twoFactor.enabled(user.id())) stepUp.require(user.id(), twoFactorCode);
            user.setPasswordHash(encoder.encode(CharBuffer.wrap(password)));
            users.saveAndFlush(user);
            audit.append(user.role().administrator() ? AuditActorType.ADMIN : AuditActorType.USER, user.id(),
                    "USER_PASSWORD_CHANGED", "USER", user.id(), null, Map.of());
            jdbc.update("UPDATE account_action_tokens SET used_at = now() WHERE user_id = ? AND used_at IS NULL", user.id());
            invalidateSessions(user.id());
        } catch (IllegalArgumentException exception) {
            throw ApiProblemException.validationFailed(exception.getMessage());
        } finally {
            java.util.Arrays.fill(password, '\0');
        }
    }

    private CredentialToken mailed(UserAccount user, AccountMailer.Kind kind, CredentialToken token) {
        boolean queued = user.active() && mailer.queue(new AccountMailer.AccountEmail(
                kind, user.id(), user.email(), user.displayName(), token.token(), token.expiresAt()));
        return new CredentialToken(token.token(), token.expiresAt(), queued);
    }

    private CredentialToken issueToken(UsiSessionPrincipal actor, UserAccount user, String type, Duration ttl, String auditAction) {
        byte[] random = new byte[32];
        RANDOM.nextBytes(random);
        String raw = Base64.getUrlEncoder().withoutPadding().encodeToString(random);
        Instant expiresAt = Instant.now().plus(ttl);
        jdbc.update("UPDATE account_action_tokens SET used_at = now() WHERE user_id = ? AND token_type = ? AND used_at IS NULL", user.id(), type);
        jdbc.update("INSERT INTO account_action_tokens (user_id, token_type, token_hash, expires_at, created_by) VALUES (?, ?, ?, ?, ?)",
                user.id(), type, hash(raw), Timestamp.from(expiresAt), actor == null ? null : actor.userId());
        audit.append(actor == null ? AuditActorType.SYSTEM : actorType(actor), actor == null ? null : actor.userId(),
                auditAction, "USER", user.id(), null, Map.of("expiresAt", expiresAt.toString()));
        return new CredentialToken(raw, expiresAt, false);
    }

    private UserView view(UserAccount user) {
        return new UserView(user.id(), user.displayName(), user.email(), user.role(), user.active(),
                user.validFrom(), user.validUntil(), user.lastLoginAt(), presence(user.id()), assignedCases(user.id()),
                permissionService.effectivePermissions(user));
    }

    private String presence(UUID userId) {
        Integer count = jdbc.queryForObject("SELECT count(*) FROM spring_session WHERE principal_name = ? AND expiry_time > ?",
                Integer.class, userId.toString(), System.currentTimeMillis());
        return count != null && count > 0 ? "online" : "offline";
    }

    private int assignedCases(UUID userId) {
        Integer count = jdbc.queryForObject("SELECT count(*) FROM cases WHERE owner_user_id = ? AND status IN ('VERIFICATION', 'WAITING_FOR_CUSTOMER')", Integer.class, userId);
        return count == null ? 0 : count;
    }

    private void replacePermissions(UserAccount user, List<String> requested) {
        List<String> normalized;
        try {
            normalized = PermissionCatalog.forRole(user.role(), requested);
        } catch (IllegalArgumentException exception) {
            throw ApiProblemException.validationFailed("One or more permission codes are invalid.");
        }
        permissionStore.replaceExplicitPermissions(user.id(), normalized);
    }

    private void validateInput(UserInput input) {
        if (input == null || input.email() == null || input.fullName() == null || input.role() == null) {
            throw ApiProblemException.validationFailed("Name, email and role are required.");
        }
        if (input.validFrom() != null && input.validUntil() != null && !input.validFrom().isBefore(input.validUntil())) {
            throw ApiProblemException.validationFailed("validFrom must be before validUntil.");
        }
    }

    private void requireManager(UsiSessionPrincipal actor) {
        permissionService.requirePermission(actor, PermissionCatalog.MANAGE_USERS);
    }

    private UserAccount requireUser(UUID id) {
        return users.findById(id).orElseThrow(() -> ApiProblemException.notFound("User was not found."));
    }

    private void lockAdministrators() {
        jdbc.queryForList("SELECT id FROM users WHERE role IN ('ADMIN', 'SUPERADMIN') ORDER BY id FOR UPDATE", UUID.class);
    }

    private void requireSuperadmin(UsiSessionPrincipal actor, String code) {
        if (!operators.operator(actor.userId())) throw ApiProblemException.accessDenied();
        stepUp.require(actor.userId(), code);
    }

    private void assertSuperadminRemains(UserRole previous) {
        if (previous == UserRole.SUPERADMIN && activeWith("('SUPERADMIN')") == 0) {
            throw ApiProblemException.conflict("At least one active superadmin is required.");
        }
    }

    private void assertManagingAdministratorRemains() {
        if (activeWith("('ADMIN', 'SUPERADMIN')") == 0) throw ApiProblemException.conflict("At least one active administrator with user-management permission is required.");
    }

    private int activeWith(String roles) {
        return jdbc.queryForObject("SELECT count(*) FROM users WHERE active AND role IN " + roles
                + " AND (valid_from IS NULL OR valid_from <= now()) AND (valid_until IS NULL OR valid_until > now())", Integer.class);
    }

    private void invalidateSessions(UUID userId) {
        jdbc.update("DELETE FROM spring_session WHERE principal_name = ?", userId.toString());
    }

    private static AuditActorType actorType(UsiSessionPrincipal actor) {
        return actor.role().administrator() ? AuditActorType.ADMIN : AuditActorType.USER;
    }

    private static String hash(String raw) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(raw.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    record UserInput(String fullName, String email, UserRole role, boolean active,
                     Instant validFrom, Instant validUntil, List<String> permissions, String twoFactorCode) { }
    record UserView(UUID id, String fullName, String email, UserRole role, boolean active,
                    Instant validFrom, Instant validUntil, Instant lastLoginAt, String presence,
                    int activeAssignedCases, List<String> permissions) { }
    record CredentialToken(String token, Instant expiresAt, boolean emailQueued) { }
    private record TokenRow(UUID id, UUID userId) { }
}
