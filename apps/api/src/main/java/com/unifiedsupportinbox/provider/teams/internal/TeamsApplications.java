package com.unifiedsupportinbox.provider.teams.internal;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** The Microsoft application of each Teams connection: its own one, or the application of this server. */
@Component
class TeamsApplications {

    static final String STORED_ENTRY = "teams-client-secret";

    private final JdbcTemplate jdbc;
    private final Application server;

    @Autowired
    TeamsApplications(JdbcTemplate jdbc, @Value("${usi.providers.teams.client-id:}") String clientId,
            @Value("${usi.providers.teams.tenant-id:}") String tenantId) {
        this.jdbc = jdbc;
        this.server = new Application(clientId == null ? "" : clientId.trim(), tenantId == null ? "" : tenantId.trim());
    }

    TeamsApplications(String clientId, String tenantId) {
        this(null, clientId, tenantId);
    }

    static String secretRef(UUID integrationId) {
        return "installed/teams/" + integrationId;
    }

    Application server() {
        return server;
    }

    Application of(UUID integrationId) {
        if (jdbc == null || integrationId == null) return server;
        return own("WHERE integration_id = ?", integrationId).stream().findFirst().orElse(server);
    }

    /** Applications whose bot may call this server for the tenant; the token audience then selects one. */
    List<Application> ofTenant(String tenantId) {
        var result = new ArrayList<Application>();
        if (server.configured() && server.tenantId().equals(tenantId)) result.add(server);
        if (jdbc != null) result.addAll(own("WHERE tenant_id::text = ?", tenantId));
        return result.stream().distinct().toList();
    }

    void save(UUID integrationId, String clientId, String tenantId) {
        jdbc.update("""
                INSERT INTO teams_applications (integration_id, client_id, tenant_id) VALUES (?, ?::uuid, ?::uuid)
                ON CONFLICT (integration_id) DO UPDATE SET client_id = EXCLUDED.client_id, tenant_id = EXCLUDED.tenant_id,
                    updated_at = now()
                """, integrationId, clientId, tenantId);
    }

    private List<Application> own(String condition, Object value) {
        return jdbc.query("SELECT client_id::text, tenant_id::text FROM teams_applications " + condition,
                (row, index) -> new Application(row.getString(1), row.getString(2)), value);
    }

    record Application(String clientId, String tenantId) {
        boolean configured() {
            return !clientId.isBlank() && !tenantId.isBlank();
        }

        boolean isBot(String id) {
            return configured() && (clientId.equals(id) || ("28:" + clientId).equals(id));
        }
    }
}
