package com.unifiedsupportinbox.platform.internal;

import com.unifiedsupportinbox.ApiProblemException;
import com.unifiedsupportinbox.identity.StepUpVerification;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** The owner's console. Authority {@code platform_operator} is required by the security chain. */
@RestController
@RequestMapping("/api/v1/platform")
class PlatformController {
    private final PlatformService platform;
    private final StepUpVerification stepUp;

    PlatformController(PlatformService platform, StepUpVerification stepUp) {
        this.platform = platform;
        this.stepUp = stepUp;
    }

    @GetMapping("/environments")
    PlatformService.Overview environments() {
        return platform.overview();
    }

    @PostMapping("/environments")
    @ResponseStatus(HttpStatus.CREATED)
    PlatformService.EnvironmentView create(@Valid @RequestBody CreateRequest input, Authentication authentication) {
        return platform.create(actor(authentication), input.name(), input.slug(), input.adminEmail(), input.adminName());
    }

    @PostMapping("/environments/{environmentId}/commands")
    PlatformService.EnvironmentView command(@PathVariable UUID environmentId, @Valid @RequestBody CommandRequest input,
            Authentication authentication) {
        return platform.command(actor(authentication), environmentId, input.command());
    }

    @PostMapping("/environments/{environmentId}/admins")
    PlatformService.EnvironmentView inviteAdmin(@PathVariable UUID environmentId, @Valid @RequestBody AdminRequest input,
            Authentication authentication) {
        return platform.inviteAdmin(actor(authentication), environmentId, input.email(), input.fullName());
    }

    @PostMapping("/environments/{environmentId}/admins/link")
    PlatformService.ActivationLink takeLink(@PathVariable UUID environmentId, @Valid @RequestBody LinkRequest input,
            Authentication authentication) {
        return platform.takeLink(actor(authentication), environmentId, input.email());
    }

    /** Removes a company: it stops at once and stays restorable until its data is deleted. */
    @PostMapping("/environments/{environmentId}/archive")
    ResponseEntity<Void> archive(@PathVariable UUID environmentId, @Valid @RequestBody(required = false) ArchiveRequest input,
            Authentication authentication) {
        platform.requireName(environmentId, input == null ? null : input.name());
        stepUp.require(actor(authentication), input == null ? null : input.twoFactorCode());
        platform.archive(actor(authentication), environmentId);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/environments/{environmentId}/restore")
    PlatformService.EnvironmentView restore(@PathVariable UUID environmentId, Authentication authentication) {
        return platform.restore(actor(authentication), environmentId);
    }

    @PostMapping("/environments/{environmentId}/retention")
    PlatformService.EnvironmentView extend(@PathVariable UUID environmentId, @Valid @RequestBody RetentionRequest input,
            Authentication authentication) {
        return platform.extend(actor(authentication), environmentId, input.months());
    }

    /** DEC-AI-LIMIT-001: the company's environment takes the new limit over within a minute. */
    @PutMapping("/environments/{environmentId}/ai-limit")
    PlatformService.EnvironmentView aiLimit(@PathVariable UUID environmentId, @Valid @RequestBody AiLimitRequest input,
            Authentication authentication) {
        return platform.aiLimit(actor(authentication), environmentId, input.limitCents());
    }

    /** DEC-SHARED-MAIL-001: whether this company may send through the owner's mail server. */
    @PutMapping("/environments/{environmentId}/shared-mail")
    PlatformService.EnvironmentView sharedMail(@PathVariable UUID environmentId, @Valid @RequestBody SharedMailRequest input,
            Authentication authentication) {
        return platform.sharedMail(actor(authentication), environmentId, input.enabled());
    }

    /** DEC-SUPERADMIN-COMPANY-ACCESS-001: asks for a one-time link that opens the company with administrator rights. */
    @PostMapping("/environments/{environmentId}/entry")
    ResponseEntity<Void> enter(@PathVariable UUID environmentId, @Valid @RequestBody EntryRequest input, Authentication authentication) {
        UUID actor = actor(authentication);
        stepUp.require(actor, input.twoFactorCode());
        platform.enter(actor, environmentId);
        return ResponseEntity.accepted().build();
    }

    /** 204 while the server is still preparing the link; the person who asked gets it once. */
    @PostMapping("/environments/{environmentId}/entry/link")
    ResponseEntity<PlatformService.ActivationLink> takeEntry(@PathVariable UUID environmentId, Authentication authentication) {
        PlatformService.ActivationLink link = platform.takeEntry(actor(authentication), environmentId);
        return link == null ? ResponseEntity.noContent().build() : ResponseEntity.ok(link);
    }

    /** E-mails the code that allows deletion in the first 30 days; the address is never returned. */
    @PostMapping("/environments/{environmentId}/deletion-code")
    PlatformService.DeletionCode deletionCode(@PathVariable UUID environmentId, Authentication authentication) {
        return platform.sendDeletionCode(actor(authentication), environmentId);
    }

    @PostMapping("/environments/{environmentId}/delete")
    ResponseEntity<Void> delete(@PathVariable UUID environmentId, @Valid @RequestBody DeleteRequest input,
            Authentication authentication) {
        UUID actor = actor(authentication);
        if (platform.needsEmailCode(environmentId)) {
            if (!platform.acceptDeletionCode(environmentId, input.code())) throw ApiProblemException.twoFactorCodeInvalid();
        } else {
            stepUp.require(actor, input.code());
        }
        platform.delete(actor, environmentId);
        return ResponseEntity.accepted().build();
    }

    static UUID actor(Authentication authentication) {
        try {
            return UUID.fromString(authentication.getName());
        } catch (IllegalArgumentException unknown) {
            throw ApiProblemException.authenticationRequired();
        }
    }

    record CreateRequest(@NotBlank @Size(max = 120) String name, @NotBlank @Size(max = 31) String slug,
            @NotBlank @Email @Size(max = 320) String adminEmail, @NotBlank @Size(max = 200) String adminName) { }
    record ArchiveRequest(@Size(max = 120) String name, @Size(max = 64) String twoFactorCode) { }
    record RetentionRequest(@Min(1) @Max(12) int months) { }
    record AiLimitRequest(@NotNull @Min(0) @Max(100_000) Integer limitCents) { }
    record SharedMailRequest(@NotNull Boolean enabled) { }
    record EntryRequest(@Size(max = 64) String twoFactorCode) { }
    record DeleteRequest(@NotBlank @Size(max = 64) String code) { }
    record CommandRequest(@NotBlank @Size(max = 16) String command) { }
    record AdminRequest(@NotBlank @Email @Size(max = 320) String email, @NotBlank @Size(max = 200) String fullName) { }
    record LinkRequest(@NotBlank @Email @Size(max = 320) String email) { }
}
