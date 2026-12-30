package com.unifiedsupportinbox.identity.internal;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * DEC-PLATFORM-001: what the server agent may do inside one company's environment. Off without a token file
 * (see ServiceTokenConfiguration).
 * It invites administrators and reports counts; it cannot read conversations, users or settings.
 */
@RestController
@RequestMapping("/api/v1/provisioning")
class ProvisioningController {
    private final UserAdministrationService users;
    private final JdbcTemplate jdbc;

    ProvisioningController(UserAdministrationService users, JdbcTemplate jdbc) {
        this.users = users;
        this.jdbc = jdbc;
    }

    @PostMapping("/admins")
    UserAdministrationService.CredentialToken inviteAdministrator(
            @Valid @RequestBody AdminRequest input) {
        return users.inviteAdministrator(input.email(), input.fullName());
    }

    @GetMapping("/status")
    Status status() {
        return jdbc.queryForObject("""
                SELECT (SELECT count(*) FROM users WHERE active) AS users,
                       (SELECT count(DISTINCT provider) FROM integrations WHERE status = 'ENABLED') AS providers,
                       s.monthly_limit_cents, coalesce(u.cost_micro_usd, 0) AS ai_cost
                FROM ai_settings s LEFT JOIN ai_usage u ON u.month = date_trunc('month', now() AT TIME ZONE 'UTC')::date
                WHERE s.id = 1
                """, (rs, row) -> new Status(rs.getInt("users"), rs.getInt("providers"), rs.getInt("monthly_limit_cents"), rs.getLong("ai_cost")));
    }

    record AdminRequest(@Email @NotBlank @Size(max = 320) String email, @NotBlank @Size(max = 200) String fullName) { }
    record Status(int activeUsers, int connectedProviders, int aiLimitCents, long aiCostMicroUsd) { }
}
