package com.unifiedsupportinbox.identity.internal;

import com.unifiedsupportinbox.identity.UserRole;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

record CurrentSessionResponse(
        UUID id,
        String email,
        String displayName,
        UserRole role,
        Instant createdAt,
        List<String> effectivePermissions,
        boolean twoFactorSetupRequired,
        String pictureUrl) {

    static CurrentSessionResponse from(
            UsiSessionPrincipal principal,
            List<String> effectivePermissions,
            boolean twoFactorSetupRequired,
            String pictureUrl) {
        return new CurrentSessionResponse(
                principal.userId(),
                principal.email(),
                principal.displayName(),
                principal.role(),
                principal.createdAt(),
                List.copyOf(effectivePermissions),
                twoFactorSetupRequired,
                pictureUrl);
    }
}
