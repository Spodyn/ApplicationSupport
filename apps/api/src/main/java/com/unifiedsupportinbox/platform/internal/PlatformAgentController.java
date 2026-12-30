package com.unifiedsupportinbox.platform.internal;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Used only by the agent program on the server; its bearer token is checked before any handler runs. */
@RestController
@RequestMapping("/api/v1/platform-agent")
class PlatformAgentController {
    private final PlatformService platform;

    PlatformAgentController(PlatformService platform) {
        this.platform = platform;
    }

    /** Answers with the AI limits companies should have and the mail server of those that lack the current one; the agent passes them on. 204 while no company runs. */
    @PostMapping("/heartbeat")
    ResponseEntity<PlatformService.Wanted> heartbeat(@Valid @RequestBody Heartbeat input) {
        var wanted = platform.heartbeat(input.releases(), input.environments().stream().map(seen -> new PlatformService.Observation(
                seen.slug(), seen.healthy(), seen.activeUsers(), seen.connectedProviders(), seen.aiCostMicroUsd(), seen.providedMail())).toList());
        return wanted.aiLimits().isEmpty() ? ResponseEntity.noContent().build() : ResponseEntity.ok(wanted);
    }

    /** 204 when nothing waits. */
    @PostMapping("/jobs/claim")
    ResponseEntity<PlatformService.Work> claim() {
        PlatformService.Work work = platform.claim();
        return work == null ? ResponseEntity.noContent().build() : ResponseEntity.ok(work);
    }

    @PostMapping("/jobs/{jobId}/progress")
    ResponseEntity<Void> progress(@PathVariable UUID jobId, @Valid @RequestBody Progress input) {
        platform.progress(jobId, input.claimToken(), input.step());
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/jobs/{jobId}/finish")
    ResponseEntity<Void> finish(@PathVariable UUID jobId, @Valid @RequestBody Finish input) {
        platform.finish(jobId, input.claimToken(), input.succeeded(), input.errorCode(), input.activationToken(), input.activationExpiresAt());
        return ResponseEntity.noContent().build();
    }

    record Heartbeat(@NotNull @Size(max = 50) List<@NotBlank @Size(max = 64) String> releases,
            @NotNull @Size(max = 1000) List<@Valid @NotNull Environment> environments) { }
    record Environment(@NotBlank @Size(max = 31) String slug, boolean healthy, Integer activeUsers, Integer connectedProviders,
            @PositiveOrZero Long aiCostMicroUsd, @Size(max = 64) String providedMail) { }
    record Progress(@NotNull UUID claimToken, @NotBlank @Pattern(regexp = "[A-Z_]{1,64}") String step) { }
    record Finish(@NotNull UUID claimToken, boolean succeeded, @Pattern(regexp = "[A-Z0-9_]{1,128}") String errorCode,
            @Size(max = 256) String activationToken, Instant activationExpiresAt) { }
}
