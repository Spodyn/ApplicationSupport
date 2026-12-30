package com.unifiedsupportinbox.provider.teams.internal;

import com.unifiedsupportinbox.ApiProblemException;
import com.unifiedsupportinbox.integration.IntegrationProvider;
import com.unifiedsupportinbox.integration.ProviderIntegrationCredentialLookup;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.springframework.web.bind.annotation.*;
import tools.jackson.databind.ObjectMapper;

@RestController
@RequestMapping("/api/v1/provider-callbacks/teams")
class TeamsWebhookController {
    private final TeamsJwtAuthenticator authenticator;
    private final TeamsInboundDeliveryService deliveries;
    private final ProviderIntegrationCredentialLookup integrations;
    private final ObjectMapper json;
    private TeamsTeamMembership membership;
    private TeamsApplications applications;
    private com.unifiedsupportinbox.integration.ProviderConnectionConfiguration connections;
    private com.unifiedsupportinbox.channel.ChannelIngestionPolicy channels;
    @org.springframework.beans.factory.annotation.Autowired
    void onboarding(TeamsApplications applications,TeamsTeamMembership membership,com.unifiedsupportinbox.integration.ProviderConnectionConfiguration connections,com.unifiedsupportinbox.channel.ChannelIngestionPolicy channels){this.applications=applications;this.membership=membership;this.connections=connections;this.channels=channels;}
    TeamsWebhookController(TeamsJwtAuthenticator authenticator, TeamsInboundDeliveryService deliveries,
            ProviderIntegrationCredentialLookup integrations, ObjectMapper json) {
        this.authenticator = authenticator; this.deliveries = deliveries; this.integrations = integrations; this.json = json;
    }
    @PostMapping void receive(@RequestHeader(value="Authorization", required=false) String authorization,
            @RequestBody byte[] body) {
        if (body.length > 1048576) throw ApiProblemException.validationFailed("Teams activity exceeds the supported size.");
        tools.jackson.databind.JsonNode activity;
        try { activity = json.readTree(body); }
        catch (RuntimeException malformed) { throw ApiProblemException.validationFailed("Teams activity must be valid JSON."); }
        if (activity == null || !activity.isObject()) throw ApiProblemException.validationFailed("Teams activity must be an object.");
        var application = authenticator.authenticate(authorization, activity);
        String tenant = activity.path("channelData").path("tenant").path("id").asText();
        var matches = integrations.findEnabledForProvider(IntegrationProvider.TEAMS).stream()
                .filter(i -> tenant.equals(i.workspaceExternalId()) && application.equals(applications.of(i.integrationId()))).toList();
        // Several teams of one organisation call the same address; exactly one connection owns the team.
        var target = membership.route(matches.stream().map(ProviderIntegrationCredentialLookup.CredentialReference::integrationId).toList(), activity);
        UUID integration = target.integrationId(), team = target.teamId();
        String channel=activity.path("channelData").path("channel").path("id").asText("");
        if(connections.settings(integration).automaticDiscovery() && ("channelCreated".equals(activity.path("channelData").path("eventType").asText()) || !channel.isBlank() && channels.resolve(integration,channel).isEmpty()))
            connections.requestDiscovery(integration);
        try {
            String id = TeamsActivity.text(activity, "id");
            String conversation = TeamsActivity.text(activity.path("conversation"), "id");
            String type = TeamsActivity.text(activity, "type");
            // IDs are scoped to a conversation. Updates carry a timestamp so they don't dedup with create.
            String identity = conversation + ":" + type + ":" + id
                    + ("messageUpdate".equals(type) ? ":" + TeamsActivity.text(activity, "timestamp") : "");
            String key = java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                    .digest(identity.getBytes(StandardCharsets.UTF_8)));
            deliveries.persistTeamAndWake(integration, team, key,
                    new String(body, StandardCharsets.UTF_8), UUID.randomUUID().toString());
        } catch (IllegalArgumentException malformed) {
            throw ApiProblemException.validationFailed("Teams activity identity is invalid.");
        } catch (java.security.NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }
}
