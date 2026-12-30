package com.unifiedsupportinbox.identity.internal;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import java.util.Set;

/**
 * DEC-MANDATORY-TWO-FACTOR-001: a session that signed in without the required second step may only set it up or sign
 * out. The mark is made at sign-in, so turning the requirement on never interrupts people who are already working.
 */
final class TwoFactorSetupLock {
    private static final String ATTRIBUTE = "usi.two-factor-setup-required";
    private static final Set<String> OPEN = Set.of("/api/v1/auth/me", "/api/v1/auth/login", "/api/v1/auth/logout",
            "/api/v1/users/me/two-factor", "/api/v1/users/me/two-factor/setup", "/api/v1/users/me/two-factor/confirm",
            "/actuator/health");

    private TwoFactorSetupLock() { }

    static void set(HttpSession session, boolean required) {
        if (required) session.setAttribute(ATTRIBUTE, Boolean.TRUE);
        else session.removeAttribute(ATTRIBUTE);
    }

    static boolean held(HttpServletRequest request) {
        HttpSession session = request.getSession(false);
        return session != null && Boolean.TRUE.equals(session.getAttribute(ATTRIBUTE));
    }

    static boolean allows(HttpServletRequest request) {
        return OPEN.contains(request.getRequestURI().substring(request.getContextPath().length()));
    }
}
