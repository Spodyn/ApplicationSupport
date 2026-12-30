package com.unifiedsupportinbox.identity.internal;

import com.unifiedsupportinbox.ApiProblemException;
import com.unifiedsupportinbox.identity.StepUpVerification;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Each person manages their own two-factor sign-in; an administrator can only switch it off for someone. */
@RestController
@RequestMapping("/api/v1")
class TwoFactorController {
    /** The current code of the person who asks for a dangerous operation. */
    static final String CODE_HEADER = "X-Two-Factor-Code";
    private final TwoFactorService twoFactor;
    private final AuthenticationAbuseGuard abuse;
    private final PlatformOperators operators;
    private final StepUpVerification stepUp;

    TwoFactorController(TwoFactorService twoFactor, AuthenticationAbuseGuard abuse, PlatformOperators operators,
            StepUpVerification stepUp) {
        this.twoFactor = twoFactor;
        this.abuse = abuse;
        this.operators = operators;
        this.stepUp = stepUp;
    }

    @GetMapping("/users/me/two-factor")
    TwoFactorService.Status status(Authentication authentication) {
        return twoFactor.status(principal(authentication));
    }

    @PostMapping("/users/me/two-factor/setup")
    TwoFactorService.Setup setup(Authentication authentication) {
        return twoFactor.begin(principal(authentication).userId());
    }

    @PostMapping("/users/me/two-factor/confirm")
    ResponseEntity<Void> confirm(@Valid @RequestBody ConfirmRequest input, Authentication authentication,
            HttpServletRequest request, HttpServletResponse response) {
        UUID user = guarded(authentication, response);
        HttpSession session = request.getSession(false);
        twoFactor.confirm(user, input.password(), input.code(), session == null ? null : session.getId());
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/users/me/two-factor/disable")
    ResponseEntity<Void> disable(@Valid @RequestBody DisableRequest input, Authentication authentication, HttpServletResponse response) {
        UUID user = guarded(authentication, response);
        twoFactor.disable(user, input.password(), input.code());
        return ResponseEntity.noContent().build();
    }

    @DeleteMapping("/admin/users/{userId}/two-factor")
    ResponseEntity<Void> reset(@PathVariable UUID userId,
            @RequestHeader(name = CODE_HEADER, required = false) String code,
            Authentication authentication) {
        UUID actor = principal(authentication).userId();
        operators.requireMayManage(actor, userId);
        stepUp.require(actor, code);
        twoFactor.reset(actor, userId);
        return ResponseEntity.noContent().build();
    }

    private UUID guarded(Authentication authentication, HttpServletResponse response) {
        UUID user = principal(authentication).userId();
        long retryAfter = abuse.twoFactor(user);
        if (retryAfter > 0) {
            response.setHeader("Retry-After", Long.toString(retryAfter));
            throw ApiProblemException.rateLimited("Too many attempts. Try again later.");
        }
        return user;
    }

    private static UsiSessionPrincipal principal(Authentication authentication) {
        if (authentication == null || !authentication.isAuthenticated()
                || !(authentication.getPrincipal() instanceof UsiSessionPrincipal principal)) {
            throw ApiProblemException.authenticationRequired();
        }
        return principal;
    }

    record ConfirmRequest(@NotNull @Size(max = 128) String password, @NotNull @Size(max = 64) String code) { }
    record DisableRequest(@NotNull @Size(max = 128) String password, @NotNull @Size(max = 64) String code) { }
}
