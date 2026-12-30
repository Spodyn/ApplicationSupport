package com.unifiedsupportinbox.identity.internal;

import com.unifiedsupportinbox.ApiProblemException;
import com.unifiedsupportinbox.identity.StepUpVerification;
import java.util.UUID;
import org.springframework.stereotype.Service;

@Service
class StepUpService implements StepUpVerification {
    private final TwoFactorService twoFactor;
    private final AuthenticationAbuseGuard abuse;

    StepUpService(TwoFactorService twoFactor, AuthenticationAbuseGuard abuse) {
        this.twoFactor = twoFactor;
        this.abuse = abuse;
    }

    @Override
    public void require(UUID userId, String code) {
        // A missing code only opens the question, so it does not use up an attempt.
        if (code != null && !code.isBlank() && abuse.twoFactor(userId) > 0) {
            throw ApiProblemException.rateLimited("Too many attempts. Try again later.");
        }
        twoFactor.requireFreshCode(userId, code);
    }
}
