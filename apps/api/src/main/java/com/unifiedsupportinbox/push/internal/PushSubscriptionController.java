package com.unifiedsupportinbox.push.internal;

import com.unifiedsupportinbox.ApiProblemException;
import com.unifiedsupportinbox.audit.AuditActors;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * DEC-WEB-PUSH-001: each person subscribes their own browsers and chooses which events notify them. The account
 * always comes from the session; the endpoint is a capability URL and is never echoed back.
 */
@RestController
@RequestMapping("/api/v1/users/me/push")
class PushSubscriptionController {

    static final int MAX_SUBSCRIPTIONS = 10;

    private final JdbcTemplate jdbc;
    private final PushProperties properties;

    PushSubscriptionController(JdbcTemplate jdbc, PushProperties properties) {
        this.jdbc = jdbc;
        this.properties = properties;
    }

    @GetMapping
    @Transactional(readOnly = true)
    ResponseEntity<PushStatus> status(Authentication actor) {
        UUID userId = userId(actor);
        Integer count = jdbc.queryForObject("SELECT count(*) FROM push_subscriptions WHERE user_id = ?", Integer.class, userId);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new PushStatus(properties.configured(),
                properties.configured() ? properties.vapidPublicKey() : null, count == null ? 0 : count, preferences(userId)));
    }

    @PutMapping("/preferences")
    @Transactional
    Preferences savePreferences(Authentication actor, @RequestBody Preferences input) {
        UUID userId = userId(actor);
        if (input == null) throw ApiProblemException.validationFailed("Preferences are required.");
        jdbc.update("""
                INSERT INTO push_preferences (user_id, new_case, assigned, customer_reply, sla_warning) VALUES (?, ?, ?, ?, ?)
                ON CONFLICT (user_id) DO UPDATE SET new_case = EXCLUDED.new_case, assigned = EXCLUDED.assigned,
                    customer_reply = EXCLUDED.customer_reply, sla_warning = EXCLUDED.sla_warning, updated_at = now()
                """, userId, input.newCase(), input.assigned(), input.customerReply(), input.slaWarning());
        return preferences(userId);
    }

    @PostMapping("/subscriptions")
    @Transactional
    ResponseEntity<Void> subscribe(Authentication actor, @RequestBody SubscriptionInput input) {
        UUID userId = userId(actor);
        if (!properties.configured()) throw ApiProblemException.conflict("Push notifications are not configured on this server.");
        if (input == null || input.keys() == null || !PushEndpointPolicy.allowed(input.endpoint())) {
            throw ApiProblemException.validationFailed("The browser push subscription is not supported.");
        }
        String p256dh = input.keys().p256dh();
        String auth = input.keys().auth();
        try {
            WebPushCrypto.publicKey(WebPushCrypto.decode(p256dh));
            if (WebPushCrypto.decode(auth).length != 16) throw new IllegalArgumentException("auth");
        } catch (java.security.GeneralSecurityException | RuntimeException invalid) {
            throw ApiProblemException.validationFailed("The browser push keys are invalid.");
        }
        // A browser that switched accounts moves its subscription to the signed-in person.
        jdbc.update("""
                INSERT INTO push_subscriptions (user_id, endpoint, p256dh, auth) VALUES (?, ?, ?, ?)
                ON CONFLICT (endpoint) DO UPDATE SET user_id = EXCLUDED.user_id, p256dh = EXCLUDED.p256dh,
                    auth = EXCLUDED.auth, failure_count = 0
                """, userId, input.endpoint(), p256dh, auth);
        jdbc.update("""
                DELETE FROM push_subscriptions WHERE id IN (
                    SELECT id FROM push_subscriptions WHERE user_id = ? ORDER BY created_at DESC, id DESC OFFSET ?)
                """, userId, MAX_SUBSCRIPTIONS);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/subscriptions/remove")
    @Transactional
    ResponseEntity<Void> unsubscribe(Authentication actor, @RequestBody RemoveInput input) {
        UUID userId = userId(actor);
        if (input == null || input.endpoint() == null) throw ApiProblemException.validationFailed("endpoint is required.");
        jdbc.update("DELETE FROM push_subscriptions WHERE user_id = ? AND endpoint = ?", userId, input.endpoint());
        return ResponseEntity.noContent().build();
    }

    private Preferences preferences(UUID userId) {
        return jdbc.query("SELECT new_case, assigned, customer_reply, sla_warning FROM push_preferences WHERE user_id = ?",
                (rs, row) -> new Preferences(rs.getBoolean(1), rs.getBoolean(2), rs.getBoolean(3), rs.getBoolean(4)), userId)
                .stream().findFirst().orElse(new Preferences(true, true, true, true));
    }

    private static UUID userId(Authentication actor) {
        UUID id = actor == null || !actor.isAuthenticated() ? null : AuditActors.userId(actor);
        if (id == null) throw ApiProblemException.authenticationRequired();
        return id;
    }

    record Keys(String p256dh, String auth) {}
    record SubscriptionInput(String endpoint, Keys keys) {}
    record RemoveInput(String endpoint) {}
    record Preferences(boolean newCase, boolean assigned, boolean customerReply, boolean slaWarning) {}
    record PushStatus(boolean enabled, String publicKey, int subscriptionCount, Preferences preferences) {}
}
