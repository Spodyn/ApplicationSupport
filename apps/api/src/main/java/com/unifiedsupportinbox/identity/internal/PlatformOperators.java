package com.unifiedsupportinbox.identity.internal;

import com.unifiedsupportinbox.ApiProblemException;
import com.unifiedsupportinbox.identity.UserRole;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * DEC-PLATFORM-001: the owner of the service. The authority exists only in the installation with
 * {@code usi.platform.enabled}, is bound to a user id chosen on the server, and cannot be granted, edited or taken
 * over through ordinary user administration.
 */
@Component
@Order(100)
class PlatformOperators implements ApplicationRunner {
    static final String OPERATOR = "platform_operator";
    /** The person is an operator but must first turn on two-factor sign-in. */
    static final String SETUP_REQUIRED = "platform_operator_setup";
    private static final Logger LOG = LoggerFactory.getLogger(PlatformOperators.class);

    private final JdbcTemplate jdbc;
    private final UserAccountRepository users;
    private final PermissionService permissions;
    private final TwoFactorService twoFactor;
    private final boolean enabled;
    private final boolean twoFactorRequired;
    private final String ownerEmail;

    PlatformOperators(JdbcTemplate jdbc, UserAccountRepository users, PermissionService permissions, TwoFactorService twoFactor,
            @Value("${usi.platform.enabled:false}") boolean enabled,
            @Value("${usi.platform.require-two-factor:true}") boolean twoFactorRequired,
            @Value("${usi.platform.owner-email:}") String ownerEmail) {
        this.jdbc = jdbc;
        this.users = users;
        this.permissions = permissions;
        this.twoFactor = twoFactor;
        this.enabled = enabled;
        this.twoFactorRequired = twoFactorRequired;
        this.ownerEmail = ownerEmail;
    }

    /** Appoints the first operator once; afterwards the e-mail setting has no effect. */
    @Override
    public void run(ApplicationArguments arguments) {
        if (!enabled || ownerEmail.isBlank()) return;
        users.findByEmailIgnoreCase(ownerEmail.strip())
                .filter(user -> user.role() == UserRole.ADMIN && user.isSessionEligibleAt(Instant.now()))
                .ifPresent(user -> {
                    int added = jdbc.update("""
                            INSERT INTO platform_operators (user_id)
                            SELECT ? WHERE NOT EXISTS (SELECT 1 FROM platform_operators) ON CONFLICT DO NOTHING
                            """, user.id());
                    if (added == 1) LOG.info("Platform operator appointed from the server configuration.");
                });
    }

    /** Ordinary permissions plus the platform authority of this session. */
    List<String> sessionPermissions(UserAccount user) {
        List<String> effective = new ArrayList<>(permissions.effectivePermissions(user));
        if (enabled && user.isSessionEligibleAt(Instant.now()) && operator(user.id())) {
            effective.add(!twoFactorRequired || twoFactor.enabled(user.id()) ? OPERATOR : SETUP_REQUIRED);
        }
        return List.copyOf(effective);
    }

    List<String> sessionPermissions(UUID userId) {
        return users.findById(userId).map(this::sessionPermissions).orElseThrow(ApiProblemException::authenticationRequired);
    }

    /** Only an operator may change an operator's account. */
    void requireMayManage(UUID actorId, UUID targetId) {
        if (operator(targetId) && !operator(actorId)) throw ApiProblemException.accessDenied();
    }

    private boolean operator(UUID userId) {
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM platform_operators WHERE user_id = ?)",
                Boolean.class, userId));
    }
}
