package com.unifiedsupportinbox.workflow;

import com.unifiedsupportinbox.ApiProblemException;
import com.unifiedsupportinbox.cases.CaseResolutionCategory;
import com.unifiedsupportinbox.cases.CaseStatus;
import com.unifiedsupportinbox.identity.UserRole;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

/**
 * Read model for the Case header.  This deliberately has no join to messages:
 * message history is paged through its own endpoint.
 */
@Service
class CaseDetailService {

    private final JdbcTemplate jdbc;
    private final CaseTransitionPolicy policy;
    private final ObjectMapper json;
    private static final TypeReference<List<ResponseCycle>> RESPONSE_HISTORY = new TypeReference<>() {};

    CaseDetailService(JdbcTemplate jdbc, CaseTransitionPolicy policy, ObjectMapper json) {
        this.jdbc = jdbc;
        this.policy = policy;
        this.json = json;
    }

    CaseDetail detail(UUID caseId, UUID userId) {
        Actor actor = actor(caseId, userId);
        return jdbc.query("""
                SELECT c.id, c.reference, c.status, c.workflow_status, c.owner_user_id, owner.display_name AS owner_display_name,
                       c.claimed_at, c.waiting_until, c.resolved_at, c.ignored_at, c.resolution_category,
                       c.related_case_id, related.reference AS related_case_reference,
                       c.created_at, c.updated_at, c.last_activity_at, c.version,
                       COALESCE(customer.id, '00000000-0000-0000-0000-000000000000'::uuid) AS customer_id, COALESCE(customer.name, 'Nie przypisano') AS customer_name, customer.external_ref AS customer_external_ref,
                       channel.id AS channel_id, channel.name AS channel_name, channel.external_channel_id, channel.grouping_strategy,
                       integration.id AS integration_id, integration.provider, integration.display_name AS integration_display_name,
                       integration.workspace_external_id, integration.workspace_name,
                       COALESCE(votes.points, 0) AS ignore_score,
                       reads.last_read_message_id, reads.last_read_at, snoozes.until_at AS snoozed_until, snoozes.created_at AS snoozed_at,
                       sla.policy_id, sla.first_response_started_at, sla.first_response_due_at, sla.first_response_completed_at,
                       sla.unclaimed_started_at, sla.unclaimed_warning_at, sla.unclaimed_breach_at,
                       sla.in_progress_started_at, sla.in_progress_warning_at, sla.in_progress_breach_at,
                       sla.paused_at, sla.total_paused_seconds, sla.state AS sla_state, sla.unclaimed_completed_at, sla.unclaimed_outcome,
                       response.state AS response_state, response.kind AS response_kind, response.warning_at AS response_warning_at,
                       response.due_at AS response_due_at, (response.historically_breached OR EXISTS (
                           SELECT 1 FROM case_operational_deadlines h WHERE h.case_id = c.id AND h.breached_at IS NOT NULL
                       )) AS historically_breached, response.last_response_sender,
                       op.id AS operational_id, op.kind AS operational_kind, op.state AS operational_state,
                       op.started_at AS operational_started_at, op.warning_at AS operational_warning_at,
                       op.due_at AS operational_due_at, op.schedule::text AS operational_schedule,
                       sla.response_schedule::text, statement_timestamp() AS response_observed_at,
                       sla.response_policy_version, resolution.wall_seconds, resolution.working_seconds, history.cycles::text AS response_history,
                       CASE WHEN integration.provider = 'WHATSAPP' THEN (
                           SELECT max(COALESCE(wm.provider_created_at, wm.created_at)) + interval '24 hours'
                           FROM messages wm JOIN cases wc ON wc.id = wm.case_id
                           WHERE wc.channel_id = c.channel_id AND wm.inbound AND wm.kind = 'CUSTOMER' AND wm.deleted_at IS NULL
                       ) END AS reply_window_closes_at
                FROM cases c
                LEFT JOIN customers customer ON customer.id = c.customer_id
                JOIN channels channel ON channel.id = c.channel_id
                JOIN integrations integration ON integration.id = c.integration_id
                LEFT JOIN users owner ON owner.id = c.owner_user_id
                LEFT JOIN cases related ON related.id = c.related_case_id
                LEFT JOIN case_read_states reads ON reads.case_id = c.id AND reads.user_id = ?
                LEFT JOIN case_snoozes snoozes ON snoozes.case_id = c.id AND snoozes.user_id = ? AND snoozes.until_at > CURRENT_TIMESTAMP
                LEFT JOIN case_sla sla ON sla.case_id = c.id
                JOIN case_response_sla_projection response ON response.case_id = c.id
                LEFT JOIN case_operational_deadline_projection op ON op.case_id = c.id
                LEFT JOIN case_resolution_times resolution ON resolution.case_id = c.id AND resolution.ended_at = c.resolved_at
                LEFT JOIN LATERAL (
                    SELECT COALESCE(jsonb_agg(jsonb_build_object(
                        'id', id, 'startedAt', started_at, 'warningAt', warning_at,
                        'dueAt', due_at, 'endedAt', ended_at, 'outcome', outcome,
                        'breached', COALESCE(ended_at > due_at OR (ended_at = due_at AND outcome <> 'RESPONDED'), FALSE)
                    ) ORDER BY started_at DESC, id DESC), '[]'::jsonb) AS cycles
                    FROM case_next_response_cycles WHERE case_id = c.id
                ) history ON TRUE
                LEFT JOIN LATERAL (
                    SELECT SUM(weight)::int AS points FROM case_ignore_votes
                    WHERE case_id = c.id AND active
                ) votes ON TRUE
                WHERE c.id = ?
                """, (rs, rowNum) -> {
            CaseStatus status = CaseStatus.valueOf(rs.getString("status"));
            CaseTransitionPolicy.State state = new CaseTransitionPolicy.State(
                    status, rs.getObject("owner_user_id", UUID.class), instant(rs, "waiting_until"));
            Set<CaseTransitionPolicy.Action> actions = policy.availableActions(state, actor.policyActor());
            // DEC-WHATSAPP-CHANNEL-001: WhatsApp accepts free-form replies only within 24 hours of the customer's
            // last message (no templates), so outside the window REPLY is not offered.
            boolean whatsapp = "WHATSAPP".equals(rs.getString("provider"));
            Instant replyWindowClosesAt = instant(rs, "reply_window_closes_at");
            if (whatsapp && (replyWindowClosesAt == null || !replyWindowClosesAt.isAfter(instant(rs, "response_observed_at")))) {
                actions = java.util.EnumSet.copyOf(actions.isEmpty() ? java.util.EnumSet.noneOf(CaseTransitionPolicy.Action.class) : actions);
                actions.remove(CaseTransitionPolicy.Action.REPLY);
            }
            return new CaseDetail(
                    rs.getObject("id", UUID.class), rs.getString("reference"), status,
                    CaseWorkflowStatus.valueOf(rs.getString("workflow_status")), status == CaseStatus.IGNORED ? "IGNORED" : null,
                    new Customer(rs.getObject("customer_id", UUID.class), rs.getString("customer_name"), rs.getString("customer_external_ref")),
                    new Owner(rs.getObject("owner_user_id", UUID.class), rs.getString("owner_display_name")),
                    new Channel(rs.getObject("channel_id", UUID.class), rs.getString("channel_name"),
                            rs.getString("external_channel_id"), rs.getString("grouping_strategy")),
                    new Integration(rs.getObject("integration_id", UUID.class), rs.getString("provider"),
                            rs.getString("integration_display_name"), rs.getString("workspace_external_id"), rs.getString("workspace_name")),
                    new RelatedCase(rs.getObject("related_case_id", UUID.class), rs.getString("related_case_reference")),
                    new PersonalState(rs.getObject("last_read_message_id", UUID.class), instant(rs, "last_read_at"), instant(rs, "snoozed_until"), instant(rs, "snoozed_at")),
                    sla(rs), rs.getInt("ignore_score"), availableActions(status, actor, actions),
                    instant(rs, "claimed_at"), instant(rs, "waiting_until"), instant(rs, "resolved_at"), instant(rs, "ignored_at"),
                    enumValue(rs, "resolution_category"), instant(rs, "created_at"), instant(rs, "updated_at"),
                    instant(rs, "last_activity_at"), rs.getLong("version"), CaseResponseSla.read(rs, json), CaseOperationalDeadline.read(rs, json),
                    rs.getObject("response_policy_version", Long.class), json.readValue(rs.getString("response_history"), RESPONSE_HISTORY),
                    rs.getObject("wall_seconds", Long.class), rs.getObject("working_seconds", Long.class), actor.activeIgnoreVoter(),
                    whatsapp ? replyWindowClosesAt : null);
        }, userId, userId, caseId).stream().findFirst().orElseThrow(() -> ApiProblemException.notFound("Case was not found."));
    }

    private static List<String> availableActions(CaseStatus status, Actor actor, Set<CaseTransitionPolicy.Action> actions) {
        var names = new java.util.ArrayList<>(actions.stream().map(Enum::name).toList());
        if (actor.activeIgnoreVoter()) names.remove("IGNORE");
        if (status == CaseStatus.RESOLVED && actor.active() && actor.role() == UserRole.ADMIN
                && actor.permissions().contains("force_resolve")) names.add("REOPEN");
        names.sort(String::compareTo);
        return List.copyOf(names);
    }

    private Actor actor(UUID caseId, UUID userId) {
        return jdbc.query("""
                SELECT u.active
                           AND u.role IN ('USER', 'ADMIN')
                           AND (u.valid_from IS NULL OR u.valid_from <= CURRENT_TIMESTAMP)
                           AND (u.valid_until IS NULL OR u.valid_until > CURRENT_TIMESTAMP) AS eligible,
                       u.role,
                       EXISTS (SELECT 1 FROM case_ignore_votes v WHERE v.case_id = ? AND v.user_id = ?) AS voted,
                       EXISTS (SELECT 1 FROM case_ignore_votes v WHERE v.case_id = ? AND v.user_id = ? AND v.active) AS active_vote
                FROM users u WHERE u.id = ?
                """, (rs, rowNum) -> {
            UserRole role = UserRole.valueOf(rs.getString("role"));
            List<String> permissions = jdbc.query("""
                    SELECT code FROM permissions WHERE ? = 'ADMIN'
                    UNION
                    SELECT permission_code AS code FROM user_permissions WHERE user_id = ?
                    """, (permissionsRs, ignored) -> permissionsRs.getString("code"), role.name(), userId);
            return new Actor(rs.getBoolean("eligible"), role, Set.copyOf(permissions), rs.getBoolean("voted"), userId, rs.getBoolean("active_vote"));
        }, caseId, userId, caseId, userId, userId).stream().findFirst().orElseThrow(ApiProblemException::authenticationRequired);
    }

    private static Sla sla(java.sql.ResultSet rs) throws java.sql.SQLException {
        UUID policyId = rs.getObject("policy_id", UUID.class);
        if (policyId == null) return null;
        return new Sla(policyId, instant(rs, "first_response_started_at"), instant(rs, "first_response_due_at"),
                instant(rs, "first_response_completed_at"), instant(rs, "unclaimed_started_at"),
                instant(rs, "unclaimed_warning_at"), instant(rs, "unclaimed_breach_at"), instant(rs, "in_progress_started_at"),
                instant(rs, "in_progress_warning_at"), instant(rs, "in_progress_breach_at"), instant(rs, "paused_at"),
                rs.getLong("total_paused_seconds"), rs.getString("sla_state"), instant(rs, "unclaimed_completed_at"), rs.getString("unclaimed_outcome"));
    }

    private static Instant instant(java.sql.ResultSet rs, String column) throws java.sql.SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }

    private static CaseResolutionCategory enumValue(java.sql.ResultSet rs, String column) throws java.sql.SQLException {
        String value = rs.getString(column);
        return value == null ? null : CaseResolutionCategory.valueOf(value);
    }

    private record Actor(boolean active, UserRole role, Set<String> permissions, boolean lifetimeIgnoreVoter, UUID id, boolean activeIgnoreVoter) {
        CaseTransitionPolicy.Actor policyActor() {
            return new CaseTransitionPolicy.Actor(id, active, role, permissions, lifetimeIgnoreVoter);
        }
    }

    record CaseDetail(UUID id, String reference, CaseStatus status, CaseWorkflowStatus workflowStatus, String closureReason, Customer customer, Owner owner, Channel channel,
            Integration integration, RelatedCase relatedCase, PersonalState personalState, Sla sla, int ignoreScore,
            List<String> availableActions, Instant claimedAt, Instant waitingUntil, Instant resolvedAt, Instant ignoredAt,
            CaseResolutionCategory resolutionCategory, Instant createdAt, Instant updatedAt, Instant lastActivityAt, long version, CaseResponseSla responseSla,
            CaseOperationalDeadline operationalDeadline,
            Long responsePolicyVersion, List<ResponseCycle> responseCycles, Long resolutionWallSeconds, Long resolutionWorkingSeconds,
            boolean currentUserHasActiveIgnoreVote, Instant replyWindowClosesAt) {}
    record ResponseCycle(UUID id, Instant startedAt, Instant warningAt, Instant dueAt, Instant endedAt,
                         String outcome, boolean breached) {}
    record Customer(UUID id, String name, String externalRef) {}
    record Owner(UUID id, String displayName) {}
    record Channel(UUID id, String name, String externalChannelId, String groupingStrategy) {}
    record Integration(UUID id, String provider, String displayName, String workspaceExternalId, String workspaceName) {}
    record RelatedCase(UUID id, String reference) {}
    record PersonalState(UUID lastReadMessageId, Instant lastReadAt, Instant snoozedUntil, Instant snoozedAt) {}
    record Sla(UUID policyId, Instant firstResponseStartedAt, Instant firstResponseDueAt, Instant firstResponseCompletedAt,
            Instant unclaimedStartedAt, Instant unclaimedWarningAt, Instant unclaimedBreachAt, Instant inProgressStartedAt,
            Instant inProgressWarningAt, Instant inProgressBreachAt, Instant pausedAt, long totalPausedSeconds, String state,
            Instant unclaimedCompletedAt, String unclaimedOutcome) {}
}
