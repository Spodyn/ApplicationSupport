package com.unifiedsupportinbox.identity.internal;

import com.unifiedsupportinbox.ApiProblemCode;
import com.unifiedsupportinbox.ApiProblemException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.util.List;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/auth")
class AuthController {

    private final ProfileService profiles;
    private final UserAdministrationService accounts;
    private final SessionAuthenticationService authentication;
    private final SecurityContextRepository securityContexts;
    private final PlatformOperators permissions;
    private final AuthenticationAbuseGuard abuse;
    private final TwoFactorService twoFactor;
    private final SignInLog signIns;

    AuthController(
            SessionAuthenticationService authentication,
            SecurityContextRepository securityContexts,
            PlatformOperators permissions, AuthenticationAbuseGuard abuse, TwoFactorService twoFactor,
            SignInLog signIns,
            ProfileService profiles, UserAdministrationService accounts) {
        this.accounts = accounts;
        this.profiles = profiles;
        this.authentication = authentication;
        this.securityContexts = securityContexts;
        this.permissions = permissions;
        this.abuse = abuse;
        this.twoFactor = twoFactor;
        this.signIns = signIns;
    }

    @PostMapping("/login")
    ResponseEntity<CurrentSessionResponse> login(
            @Valid @RequestBody LoginRequest input,
            HttpServletRequest request,
            HttpServletResponse response) {
        long retryAfter = abuse.login(input.email(), request.getRemoteAddr());
        if (retryAfter > 0) {
            response.setHeader("Retry-After", Long.toString(retryAfter));
            throw ApiProblemException.rateLimited("Too many authentication attempts. Try again later.");
        }
        UsiSessionPrincipal principal;
        try {
            principal = authentication.authenticate(input.email(), input.password(), input.code());
        } catch (ApiProblemException refused) {
            boolean password = refused.code() != ApiProblemCode.TWO_FACTOR_REQUIRED;
            // Without a code this is only the first of the two steps.
            if (password || input.code() != null && !input.code().isBlank()) {
                signIns.refused(input.email(), password ? "PASSWORD" : "CODE", request.getRemoteAddr());
            }
            throw refused;
        }
        return open(principal, twoFactor.setupMissing(principal.userId(), principal.role()), request, response);
    }

    /** DEC-SUPERADMIN-COMPANY-ACCESS-001: the one-time link from the owner's console, made after a fresh two-factor code. */
    @PostMapping("/entry")
    ResponseEntity<CurrentSessionResponse> enter(@Valid @RequestBody EntryRequest input, HttpServletRequest request,
            HttpServletResponse response) {
        return open(accounts.acceptEntry(input.token()), false, request, response);
    }

    private ResponseEntity<CurrentSessionResponse> open(UsiSessionPrincipal principal, boolean setupRequired,
            HttpServletRequest request, HttpServletResponse response) {
        List<String> effectivePermissions = setupRequired ? List.of() : permissions.sessionPermissions(principal.userId());

        HttpSession existingSession = request.getSession(false);
        if (existingSession == null) {
            request.getSession(true);
        } else {
            request.changeSessionId();
        }
        TwoFactorSetupLock.set(request.getSession(), setupRequired);

        UsernamePasswordAuthenticationToken authenticated =
                new UsernamePasswordAuthenticationToken(
                        principal,
                        null,
                        principal.authorities(effectivePermissions));
        SecurityContext context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(authenticated);
        SecurityContextHolder.setContext(context);
        securityContexts.saveContext(context, request, response);

        signIns.signedIn(principal, request.getRemoteAddr());
        return ResponseEntity.ok(CurrentSessionResponse.from(principal, effectivePermissions, setupRequired,
                profiles.pictureUrl(principal.userId())));
    }

    @GetMapping("/me")
    CurrentSessionResponse current(Authentication currentAuthentication, HttpServletRequest request) {
        if (currentAuthentication == null
                || !currentAuthentication.isAuthenticated()
                || !(currentAuthentication.getPrincipal() instanceof UsiSessionPrincipal principal)) {
            throw ApiProblemException.authenticationRequired();
        }
        boolean locked = TwoFactorSetupLock.held(request);
        return CurrentSessionResponse.from(
                principal,
                locked ? List.of() : permissions.sessionPermissions(principal.userId()),
                locked,
                profiles.pictureUrl(principal.userId()));
    }

    record EntryRequest(@NotNull @jakarta.validation.constraints.Size(min = 16, max = 256) String token) {
    }

    record LoginRequest(@NotNull String email, @NotNull String password,
            @jakarta.validation.constraints.Size(max = 64) String code) {
    }
}
