package com.unifiedsupportinbox.customer.internal;

import com.unifiedsupportinbox.ApiProblemException;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * DEC-SCREEN-REVIEW-P2-001 (#38): how many active channels each customer has and how many of their Cases are
 * still open, for the Settings → Customers table. Counts only; no Case content.
 */
@Service
class CustomerUsageService {

    private static final String MANAGE_INTEGRATIONS = "manage_integrations";

    private final JdbcClient jdbc;

    CustomerUsageService(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional(readOnly = true)
    List<CustomerUsage> list(Authentication actor) {
        boolean admin = actor != null && actor.isAuthenticated()
                && actor.getAuthorities().stream().anyMatch(authority -> MANAGE_INTEGRATIONS.equals(authority.getAuthority()));
        if (!admin) throw ApiProblemException.accessDenied();
        return jdbc.sql("""
                SELECT c.id,
                       (SELECT count(*) FROM channels ch WHERE ch.customer_id = c.id AND ch.active) AS channel_count,
                       (SELECT count(*) FROM cases k WHERE k.customer_id = c.id
                            AND k.status NOT IN ('RESOLVED', 'IGNORED')) AS open_case_count
                FROM customers c
                ORDER BY c.id
                """)
                .query((rs, row) -> new CustomerUsage(rs.getObject("id", UUID.class), rs.getLong("channel_count"),
                        rs.getLong("open_case_count")))
                .list();
    }

    record CustomerUsage(UUID customerId, long channelCount, long openCaseCount) {
    }
}
