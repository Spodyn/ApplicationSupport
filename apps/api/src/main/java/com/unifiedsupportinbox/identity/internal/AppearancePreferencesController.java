package com.unifiedsupportinbox.identity.internal;

import com.unifiedsupportinbox.ApiProblemException;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Personal interface appearance. It grants no administrative access, and the
 * account identity always comes from the authenticated session, never the body.
 */
@RestController
@RequestMapping("/api/v1/users/me/appearance-preferences")
class AppearancePreferencesController {
    private static final Preferences DEFAULT = new Preferences(Look.VIOLET, Mode.DARK, false);

    private final JdbcTemplate jdbc;

    AppearancePreferencesController(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @GetMapping
    @Transactional(readOnly = true)
    Preferences get(Authentication authentication) {
        UUID userId = userId(authentication);
        return jdbc.query("SELECT look, mode FROM user_appearance_preferences WHERE user_id = ?",
                        (rs, row) -> new Preferences(Look.valueOf(rs.getString("look")),
                                Mode.valueOf(rs.getString("mode")), true), userId)
                .stream().findFirst().orElse(DEFAULT);
    }

    @PutMapping
    @Transactional
    Preferences save(@RequestBody Selection input, Authentication authentication) {
        UUID userId = userId(authentication);
        if (input == null || input.look() == null || input.mode() == null) {
            throw ApiProblemException.validationFailed("Theme and appearance are required.");
        }
        jdbc.update("""
                INSERT INTO user_appearance_preferences(user_id, look, mode) VALUES (?, ?, ?)
                ON CONFLICT (user_id) DO UPDATE SET look = EXCLUDED.look, mode = EXCLUDED.mode
                WHERE (user_appearance_preferences.look, user_appearance_preferences.mode)
                    IS DISTINCT FROM (EXCLUDED.look, EXCLUDED.mode)
                """, userId, input.look().name(), input.mode().name());
        return new Preferences(input.look(), input.mode(), true);
    }

    private static UUID userId(Authentication authentication) {
        if (authentication == null || !authentication.isAuthenticated()
                || !(authentication.getPrincipal() instanceof UsiSessionPrincipal principal)) {
            throw ApiProblemException.authenticationRequired();
        }
        return principal.userId();
    }

    enum Look { VIOLET, PRECISION }
    enum Mode { LIGHT, DARK }
    record Selection(Look look, Mode mode) {}
    record Preferences(Look look, Mode mode, boolean saved) {}
}
