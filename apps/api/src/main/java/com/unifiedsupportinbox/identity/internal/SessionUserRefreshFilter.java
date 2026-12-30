package com.unifiedsupportinbox.identity.internal;

import com.unifiedsupportinbox.ApiProblemCode;
import com.unifiedsupportinbox.ApiProblemFactory;
import tools.jackson.databind.ObjectMapper;
import org.springframework.http.HttpStatus;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import java.io.IOException;
import java.time.Instant;
import java.util.List;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.web.filter.OncePerRequestFilter;

final class SessionUserRefreshFilter extends OncePerRequestFilter {

    private final UserAccountRepository users;
    private final PlatformOperators permissions;
    private final SecurityContextRepository securityContexts;
    private final TwoFactorService twoFactor;
    private final ApiProblemFactory problems;
    private final ObjectMapper mapper;

    SessionUserRefreshFilter(
            UserAccountRepository users,
            PlatformOperators permissions,
            SecurityContextRepository securityContexts,
            TwoFactorService twoFactor,
            ApiProblemFactory problems,
            ObjectMapper mapper) {
        this.users = users;
        this.permissions = permissions;
        this.securityContexts = securityContexts;
        this.twoFactor = twoFactor;
        this.problems = problems;
        this.mapper = mapper;
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain) throws ServletException, IOException {
        Authentication existing = SecurityContextHolder.getContext().getAuthentication();
        if (existing == null
                || !existing.isAuthenticated()
                || !(existing.getPrincipal() instanceof UsiSessionPrincipal principal)) {
            filterChain.doFilter(request, response);
            return;
        }

        UserAccount user = users.findById(principal.userId()).orElse(null);
        if (user == null || !user.isSessionEligibleAt(Instant.now())) {
            SecurityContextHolder.clearContext();
            HttpSession session = request.getSession(false);
            if (session != null) {
                session.invalidate();
            }
            filterChain.doFilter(request, response);
            return;
        }

        UsiSessionPrincipal refreshedPrincipal = UsiSessionPrincipal.from(user);
        boolean locked = TwoFactorSetupLock.held(request);
        if (locked && !twoFactor.setupMissing(user.id(), user.role())) {
            TwoFactorSetupLock.set(request.getSession(false), false);
            locked = false;
        }
        List<String> effectivePermissions = locked ? List.of() : permissions.sessionPermissions(user);
        UsernamePasswordAuthenticationToken refreshedAuthentication =
                new UsernamePasswordAuthenticationToken(
                        refreshedPrincipal,
                        null,
                        refreshedPrincipal.authorities(effectivePermissions));
        refreshedAuthentication.setDetails(existing.getDetails());

        SecurityContext context = SecurityContextHolder.getContext();
        context.setAuthentication(refreshedAuthentication);
        securityContexts.saveContext(context, request, response);
        if (locked && !TwoFactorSetupLock.allows(request)) {
            response.setStatus(HttpStatus.FORBIDDEN.value());
            response.setContentType("application/problem+json");
            response.setHeader("Cache-Control", "no-store");
            response.getWriter().write(mapper.writeValueAsString(problems.create(HttpStatus.FORBIDDEN,
                    ApiProblemCode.TWO_FACTOR_SETUP_REQUIRED, "Two-factor sign-in required",
                    "Set up two-factor sign-in to continue.", request, List.of())));
            return;
        }
        filterChain.doFilter(request, response);
    }
}
