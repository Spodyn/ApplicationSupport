package com.unifiedsupportinbox.identity.internal;

import com.unifiedsupportinbox.ApiProblemException;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * DEC-ROUTING-RULES-001: a person marks themselves away until a time; round-robin routing skips them until then.
 * The account always comes from the authenticated session, never the body.
 */
@RestController
@RequestMapping("/api/v1/users/me/away")
class AwayStatusController {

    static final Duration MAX_AWAY = Duration.ofDays(366);

    private final JdbcTemplate jdbc;

    AwayStatusController(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @GetMapping
    @Transactional(readOnly = true)
    ResponseEntity<AwayStatus> get(Authentication authentication) {
        UUID userId = userId(authentication);
        // away_until is usually NULL, so read the single row without Optional (which rejects null elements).
        java.util.List<OffsetDateTime> rows = jdbc.query("SELECT away_until FROM users WHERE id = ?",
                (rs, row) -> rs.getObject(1, OffsetDateTime.class), userId);
        OffsetDateTime until = rows.isEmpty() ? null : rows.getFirst();
        Instant awayUntil = until == null || !until.toInstant().isAfter(Instant.now()) ? null : until.toInstant();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new AwayStatus(awayUntil));
    }

    @PutMapping
    @Transactional
    AwayStatus save(@RequestBody AwayStatus input, Authentication authentication) {
        UUID userId = userId(authentication);
        Instant until = input == null ? null : input.awayUntil();
        Instant now = Instant.now();
        if (until != null && !until.isAfter(now)) throw ApiProblemException.validationFailed("awayUntil must be in the future.");
        if (until != null && until.isAfter(now.plus(MAX_AWAY))) {
            throw ApiProblemException.validationFailed("awayUntil must be within one year.");
        }
        jdbc.update("UPDATE users SET away_until = ? WHERE id = ?",
                until == null ? null : OffsetDateTime.ofInstant(until, ZoneOffset.UTC), userId);
        return new AwayStatus(until);
    }

    private static UUID userId(Authentication authentication) {
        if (authentication == null || !authentication.isAuthenticated()
                || !(authentication.getPrincipal() instanceof UsiSessionPrincipal principal)) {
            throw ApiProblemException.authenticationRequired();
        }
        return principal.userId();
    }

    record AwayStatus(Instant awayUntil) {}
}
