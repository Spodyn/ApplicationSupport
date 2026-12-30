package com.unifiedsupportinbox.platform.internal;

import com.unifiedsupportinbox.ApiProblemException;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** The owner's console. Authority {@code platform_operator} is required by the security chain. */
@RestController
@RequestMapping("/api/v1/platform")
class PlatformController {
    private final PlatformService platform;

    PlatformController(PlatformService platform) {
        this.platform = platform;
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

    @PostMapping("/environments/{environmentId}/archive")
    ResponseEntity<Void> archive(@PathVariable UUID environmentId, Authentication authentication) {
        platform.archive(actor(authentication), environmentId);
        return ResponseEntity.noContent().build();
    }

    private static UUID actor(Authentication authentication) {
        try {
            return UUID.fromString(authentication.getName());
        } catch (IllegalArgumentException unknown) {
            throw ApiProblemException.authenticationRequired();
        }
    }

    record CreateRequest(@NotBlank @Size(max = 120) String name, @NotBlank @Size(max = 31) String slug,
            @NotBlank @Email @Size(max = 320) String adminEmail, @NotBlank @Size(max = 200) String adminName) { }
    record CommandRequest(@NotBlank @Size(max = 16) String command) { }
    record AdminRequest(@NotBlank @Email @Size(max = 320) String email, @NotBlank @Size(max = 200) String fullName) { }
    record LinkRequest(@NotBlank @Email @Size(max = 320) String email) { }
}
