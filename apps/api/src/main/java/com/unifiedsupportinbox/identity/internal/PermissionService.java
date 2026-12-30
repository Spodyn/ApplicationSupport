package com.unifiedsupportinbox.identity.internal;

import com.unifiedsupportinbox.ApiProblemException;
import com.unifiedsupportinbox.audit.AuditActorType;
import com.unifiedsupportinbox.audit.AuditEventStore;
import com.unifiedsupportinbox.identity.UserRole;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class PermissionService {

    private final UserAccountRepository users;
    private final PermissionStore permissions;
    private final AuditEventStore auditEvents;

    PermissionService(UserAccountRepository users, PermissionStore permissions, AuditEventStore auditEvents) {
        this.users = users;
        this.permissions = permissions;
        this.auditEvents = auditEvents;
    }

    @Transactional(readOnly = true)
    List<String> effectivePermissions(UUID userId) {
        UserAccount user = users.findById(userId)
                .orElseThrow(() -> ApiProblemException.notFound("User was not found."));
        return effectivePermissions(user);
    }

    @Transactional(readOnly = true)
    boolean hasPermission(UsiSessionPrincipal actor, String permission) {
        return actor != null && effectivePermissions(actor.userId()).contains(permission);
    }

    @Transactional(readOnly = true)
    void requirePermission(UsiSessionPrincipal actor, String permission) {
        if (actor == null || !hasPermission(actor, permission)) {
            throw ApiProblemException.accessDenied();
        }
    }

    @Transactional
    PermissionSnapshot replaceExplicitPermissions(
            UsiSessionPrincipal actor,
            UUID userId,
            List<String> requestedPermissions) {
        requirePermission(actor, PermissionCatalog.MANAGE_USERS);

        UserAccount target = users.findById(userId)
                .orElseThrow(() -> ApiProblemException.notFound("User was not found."));

        if (target.role() != UserRole.CUSTOM) {
            throw ApiProblemException.validationFailed("Permissions can be chosen only for the custom role.");
        }

        List<String> normalized;
        try {
            normalized = PermissionCatalog.forRole(UserRole.CUSTOM, java.util.Objects.requireNonNullElse(requestedPermissions, List.of()));
        } catch (IllegalArgumentException exception) {
            throw ApiProblemException.validationFailed("One or more permission codes are invalid.");
        }

        List<String> previous = permissions.explicitPermissions(userId);
        permissions.replaceExplicitPermissions(userId, normalized);
        auditEvents.append(
                AuditActorType.ADMIN,
                actor.userId(),
                "PERMISSIONS_UPDATED",
                "USER",
                userId,
                null,
                java.util.Map.of("previousPermissions", previous, "newPermissions", normalized));
        return new PermissionSnapshot(
                userId,
                permissions.explicitPermissions(userId),
                effectivePermissions(target));
    }

    List<String> effectivePermissions(UserAccount user) {
        if (!user.isSessionEligibleAt(Instant.now())) {
            return List.of();
        }
        return switch (user.role()) {
            case USER -> List.of();
            case CUSTOM -> permissions.explicitPermissions(user.id()).stream().filter(PermissionCatalog.CUSTOM::contains).toList();
            case ADMIN, SUPERADMIN -> PermissionCatalog.ALL;
        };
    }

    record PermissionSnapshot(
            UUID userId,
            List<String> explicitPermissions,
            List<String> effectivePermissions) {
    }
}
