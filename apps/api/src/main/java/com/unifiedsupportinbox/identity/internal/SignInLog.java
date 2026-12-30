package com.unifiedsupportinbox.identity.internal;

import com.unifiedsupportinbox.audit.AuditActorType;
import com.unifiedsupportinbox.audit.AuditEventStore;
import java.util.Locale;
import java.util.Map;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** Sign-ins in the audit history (DEC-LOG-VIEWS-001). An unknown address is not kept: people type passwords there by mistake. */
@Component
class SignInLog {
    private final AuditEventStore audit;
    private final UserAccountRepository users;

    SignInLog(AuditEventStore audit, UserAccountRepository users) {
        this.audit = audit;
        this.users = users;
    }

    @Transactional
    public void signedIn(UsiSessionPrincipal user, String address) {
        audit.append(type(user), user.userId(), "USER_SIGNED_IN", "USER", user.userId(), null, Map.of("address", address));
    }

    @Transactional
    public void refused(String suppliedEmail, String reason, String address) {
        if (suppliedEmail == null) return;
        users.findByEmailIgnoreCase(suppliedEmail.strip().toLowerCase(Locale.ROOT)).ifPresent(user ->
                audit.append(AuditActorType.SYSTEM, null, "USER_SIGN_IN_FAILED", "USER", user.id(), null,
                        Map.of("reason", reason, "address", address)));
    }

    @Transactional
    public void signedOut(Authentication authentication) {
        if (authentication != null && authentication.getPrincipal() instanceof UsiSessionPrincipal user) {
            audit.append(type(user), user.userId(), "USER_SIGNED_OUT", "USER", user.userId(), null, Map.of());
        }
    }

    private static AuditActorType type(UsiSessionPrincipal user) {
        return user.role().administrator() ? AuditActorType.ADMIN : AuditActorType.USER;
    }
}
