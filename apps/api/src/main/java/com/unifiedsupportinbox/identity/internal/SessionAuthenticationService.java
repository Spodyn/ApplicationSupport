package com.unifiedsupportinbox.identity.internal;

import com.unifiedsupportinbox.ApiProblemException;
import java.time.Instant;
import java.util.Locale;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class SessionAuthenticationService {

    private final UserAccountRepository users;
    private final PasswordEncoder encoder;
    private final TwoFactorService twoFactor;
    private final String dummyHash;

    SessionAuthenticationService(
            UserAccountRepository users,
            PasswordEncoder encoder,
            TwoFactorService twoFactor) {
        this.users = users;
        this.encoder = encoder;
        this.twoFactor = twoFactor;
        this.dummyHash = encoder.encode(java.util.UUID.randomUUID().toString());
    }

    @Transactional
    UsiSessionPrincipal authenticate(String suppliedEmail, String suppliedPassword, String code) {
        String email = normalizeEmail(suppliedEmail);
        if (email == null || !PasswordPolicy.acceptsAuthenticationInput(suppliedPassword)) {
            throw ApiProblemException.invalidCredentials();
        }

        UserAccount user = users.findByEmailIgnoreCase(email).orElse(null);

        String storedHash = user == null ? null : user.passwordHash();
        boolean matches = encoder.matches(suppliedPassword, storedHash == null ? dummyHash : storedHash);
        Instant now = Instant.now();

        if (!matches || user == null || storedHash == null || !user.isSessionEligibleAt(now)) {
            throw ApiProblemException.invalidCredentials();
        }

        // The password was correct, so telling the person that a code is needed reveals nothing to a stranger.
        if (twoFactor.enabled(user.id()) && !twoFactor.verify(user.id(), code)) {
            throw ApiProblemException.twoFactorRequired();
        }

        if (encoder.upgradeEncoding(storedHash)) {
            user.setPasswordHash(encoder.encode(suppliedPassword));
        }
        user.recordSuccessfulLogin(now);
        return UsiSessionPrincipal.from(user);
    }

    private static String normalizeEmail(String value) {
        if (value == null) {
            return null;
        }
        String normalized = value.strip().toLowerCase(Locale.ROOT);
        return normalized.length() >= 3 && normalized.length() <= 320 ? normalized : null;
    }
}
