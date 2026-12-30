package com.unifiedsupportinbox.identity;

/**
 * DEC-ROLES-001: the four account roles. Only {@link #CUSTOM} holds individually chosen permissions; administrators
 * have all of them and an ordinary user has none.
 */
public enum UserRole {
    /** An employee: handles Cases, sees own statistics and manages only their own account. */
    USER,
    /** An employee with the permissions chosen by an administrator; never user management. */
    CUSTOM,
    /** Manages everything inside this company. */
    ADMIN,
    /** The service owner: an administrator here who also manages the companies. Granted only by another one. */
    SUPERADMIN;

    public boolean administrator() {
        return this == ADMIN || this == SUPERADMIN;
    }
}
