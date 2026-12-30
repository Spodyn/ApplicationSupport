package com.unifiedsupportinbox.identity.internal;

import com.unifiedsupportinbox.identity.UserRole;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

final class PermissionCatalog {

    static final String MANAGE_USERS = "manage_users";
    static final String MANAGE_INTEGRATIONS = "manage_integrations";

    static final List<String> ALL = List.of(
            MANAGE_USERS,
            MANAGE_INTEGRATIONS,
            "manage_sla",
            "manage_schedule",
            "manage_notifications",
            "view_global_statistics",
            "reassign_cases",
            "force_resolve",
            "view_audit");

    private static final Set<String> KNOWN = Set.copyOf(ALL);

    /** What a custom account may hold: user management would let it make itself an administrator. */
    static final List<String> CUSTOM = ALL.stream().filter(code -> !code.equals(MANAGE_USERS)).toList();

    private PermissionCatalog() {
    }

    static List<String> normalizeRequested(List<String> requested) {
        if (requested == null) {
            throw new IllegalArgumentException("permissions are required");
        }
        LinkedHashSet<String> unique = new LinkedHashSet<>();
        for (String permission : requested) {
            if (permission == null || permission.isBlank() || !KNOWN.contains(permission)) {
                throw new IllegalArgumentException("unknown permission code");
            }
            unique.add(permission);
        }
        return ALL.stream().filter(unique::contains).toList();
    }

    /** The permissions to store for a role; only a custom account's choice matters. */
    static List<String> forRole(UserRole role, List<String> requested) {
        List<String> chosen = normalizeRequested(requested == null ? List.of() : requested);
        return switch (role) {
            case USER -> List.of();
            case ADMIN, SUPERADMIN -> ALL;
            case CUSTOM -> {
                if (!CUSTOM.containsAll(chosen)) throw new IllegalArgumentException("user management is reserved for administrators");
                yield chosen;
            }
        };
    }
}
