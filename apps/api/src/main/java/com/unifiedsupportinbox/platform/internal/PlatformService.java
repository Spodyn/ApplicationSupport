package com.unifiedsupportinbox.platform.internal;

import com.unifiedsupportinbox.ApiProblemException;
import com.unifiedsupportinbox.audit.AuditActorType;
import com.unifiedsupportinbox.audit.AuditEventStore;
import com.unifiedsupportinbox.mail.AccountMailer;
import com.unifiedsupportinbox.mail.PlatformMail;
import com.unifiedsupportinbox.mail.MailSecretProtector;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * DEC-PLATFORM-001: the owner's list of company environments. This service only records what should happen; the
 * server agent carries it out, so the web application never holds access to Docker or to another company's data.
 */
@Service
class PlatformService {
    static final String LINK_PURPOSE = "platform-activation-link";
    private static final String CODE_PURPOSE = "platform-deletion-code";
    private static final Duration CODE_LIFETIME = Duration.ofMinutes(5);
    private static final int CODE_ATTEMPTS = 5;
    private static final SecureRandom RANDOM = new SecureRandom();
    /** Deleting earlier needs the e-mailed code; extending the archive does not move this date. */
    private static final Duration PROTECTED_PERIOD = Duration.ofDays(30);
    private static final int LEASE_MINUTES = 10;
    private static final Set<String> COMMANDS = Set.of("START", "STOP", "UPDATE", "ROLLBACK", "BACKUP");

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final MailSecretProtector protector;
    private final AuditEventStore audit;
    private final AccountMailer mailer;
    private final PlatformMail ownMail;
    private final String deletionEmail;
    private final int firstPort;
    private final String urlTemplate;

    PlatformService(JdbcTemplate jdbc, ObjectMapper json, MailSecretProtector protector, AuditEventStore audit,
            AccountMailer mailer, PlatformMail ownMail, @Value("${usi.platform.deletion-email:${usi.platform.owner-email:}}") String deletionEmail,
            @Value("${usi.platform.first-port:8201}") int firstPort,
            @Value("${usi.platform.environment-url:http://{slug}.localhost:{port}}") String urlTemplate) {
        this.jdbc = jdbc;
        this.json = json;
        this.protector = protector;
        this.audit = audit;
        this.mailer = mailer;
        this.ownMail = ownMail;
        this.deletionEmail = deletionEmail.strip();
        this.firstPort = firstPort;
        this.urlTemplate = urlTemplate;
    }

    @Transactional(readOnly = true)
    Overview overview() {
        var agent = jdbc.query("SELECT seen_at, releases::text FROM platform_agent_state WHERE id = 1",
                (rs, row) -> new Agent(instant(rs, "seen_at"), releases(rs.getString(2)))).stream().findFirst()
                .orElse(new Agent(null, List.of()));
        boolean online = agent.seenAt() != null && agent.seenAt().isAfter(Instant.now().minusSeconds(60));
        return new Overview(online, agent.releases(), jdbc.query(ENVIRONMENTS + " ORDER BY e.archived_at IS NOT NULL, e.name, e.slug",
                this::environment), !deletionEmail.isEmpty() && ownMail.available());
    }

    @Transactional
    EnvironmentView create(UUID actor, String name, String slug, String adminEmail, String adminName) {
        String address = slug.strip().toLowerCase(Locale.ROOT);
        if (!address.matches("[a-z][a-z0-9-]{1,29}[a-z0-9]")) {
            throw ApiProblemException.validationFailed("The address may contain 3 to 31 lowercase letters, digits and hyphens.");
        }
        String release = overview().releases().stream().findFirst()
                .orElseThrow(() -> ApiProblemException.conflict("The server agent has not reported any version yet."));
        jdbc.queryForList("SELECT pg_advisory_xact_lock(hashtext('platform-ports'))");
        Integer port = jdbc.queryForObject("SELECT COALESCE(max(port) + 1, ?) FROM platform_environments", Integer.class, firstPort);
        UUID id;
        try {
            id = jdbc.queryForObject("INSERT INTO platform_environments (slug, name, port, public_url, release) VALUES (?, ?, ?, ?, ?) RETURNING id",
                    UUID.class, address, name.strip(), port,
                    urlTemplate.replace("{slug}", address).replace("{port}", String.valueOf(port)), release);
        } catch (DuplicateKeyException taken) {
            throw ApiProblemException.conflict("This address is already taken.");
        }
        queue(actor, id, "CREATE", Map.of("release", release));
        invite(actor, id, adminEmail, adminName);
        record(actor, id, "PLATFORM_ENVIRONMENT_CREATED", Map.of("slug", address));
        return view(id);
    }

    @Transactional
    EnvironmentView command(UUID actor, UUID id, String command) {
        if (!COMMANDS.contains(command)) throw ApiProblemException.validationFailed("Unknown command.");
        EnvironmentView current = lock(id);
        requireIdle(current);
        Map<String, String> payload = Map.of();
        if (command.equals("UPDATE")) {
            String newest = overview().releases().stream().findFirst().orElse(null);
            if (newest == null || newest.equals(current.release())) throw ApiProblemException.conflict("The newest version is already installed.");
            payload = Map.of("release", newest);
        }
        if (command.equals("ROLLBACK")) {
            if (current.previousRelease() == null) throw ApiProblemException.conflict("There is no previous version.");
            payload = Map.of("release", current.previousRelease());
        }
        if (Set.of("UPDATE", "ROLLBACK", "BACKUP").contains(command) && !current.state().equals("RUNNING")) {
            throw ApiProblemException.conflict("Start the environment first.");
        }
        // A failed installation is continued from where it stopped.
        String kind = command.equals("START") && current.state().equals("FAILED") ? "CREATE" : command;
        if (kind.equals("CREATE")) payload = Map.of("release", current.release());
        queue(actor, id, kind, payload);
        if (kind.equals("CREATE")) {
            // The invitations of an interrupted installation were lost with it.
            jdbc.query("SELECT email, display_name FROM platform_environment_admins WHERE environment_id = ? AND invited_at IS NULL ORDER BY created_at",
                    (rs, row) -> List.of(rs.getString(1), rs.getString(2)), id).forEach(admin -> invite(actor, id, admin.get(0), admin.get(1)));
        }
        record(actor, id, "PLATFORM_ENVIRONMENT_" + command, payload);
        return view(id);
    }

    @Transactional
    EnvironmentView inviteAdmin(UUID actor, UUID id, String email, String name) {
        lock(id);
        invite(actor, id, email, name);
        record(actor, id, "PLATFORM_ADMIN_INVITED", Map.of());
        return view(id);
    }

    /** Shows the activation link once; a new invitation replaces it. */
    @Transactional
    ActivationLink takeLink(UUID actor, UUID id, String email) {
        byte[] link = jdbc.query("""
                SELECT activation_link FROM platform_environment_admins
                WHERE environment_id = ? AND email = ? AND link_expires_at > CURRENT_TIMESTAMP FOR UPDATE
                """, (rs, row) -> rs.getBytes(1), id, normalized(email)).stream().filter(java.util.Objects::nonNull).findFirst()
                .orElseThrow(() -> ApiProblemException.notFound("There is no unread activation link. Invite the administrator again."));
        jdbc.update("UPDATE platform_environment_admins SET activation_link = NULL WHERE environment_id = ? AND email = ?", id, normalized(email));
        record(actor, id, "PLATFORM_ADMIN_LINK_SHOWN", Map.of());
        return new ActivationLink(new String(protector.reveal(LINK_PURPOSE, link), StandardCharsets.UTF_8));
    }

    // ---- removing a company (DEC-COMPANY-DELETION-001) ----------------------------------------------------------

    @Transactional(readOnly = true)
    void requireName(UUID id, String typed) {
        if (typed == null || !view(id).name().equals(typed.strip())) {
            throw ApiProblemException.validationFailed("Type the exact company name.");
        }
    }

    /** The company stops at once. Everything stays on the server and can be restored for 30 days. */
    @Transactional
    void archive(UUID actor, UUID id) {
        EnvironmentView current = lock(id);
        requireIdle(current);
        if (current.state().equals("RUNNING")) queue(actor, id, "STOP", Map.of());
        jdbc.update("""
                UPDATE platform_environments SET archived_at = CURRENT_TIMESTAMP, delete_at = CURRENT_TIMESTAMP + (? * INTERVAL '1 day')
                WHERE id = ?
                """, PROTECTED_PERIOD.toDays(), id);
        record(actor, id, "PLATFORM_ENVIRONMENT_ARCHIVED", Map.of("slug", current.slug()));
    }

    @Transactional
    EnvironmentView restore(UUID actor, UUID id) {
        EnvironmentView current = lockArchived(id);
        jdbc.update("""
                UPDATE platform_environments SET archived_at = NULL, delete_at = NULL, deletion_code = NULL,
                    deletion_code_expires_at = NULL, deletion_code_attempts = 0 WHERE id = ?
                """, id);
        if (current.state().equals("STOPPED")) queue(actor, id, "START", Map.of());
        record(actor, id, "PLATFORM_ENVIRONMENT_RESTORED", Map.of("slug", current.slug()));
        return view(id);
    }

    /** Keeps an archived company longer; at most three years from now. */
    @Transactional
    EnvironmentView extend(UUID actor, UUID id, int months) {
        lockArchived(id);
        if (jdbc.update("""
                UPDATE platform_environments SET delete_at = delete_at + (? * INTERVAL '1 month')
                WHERE id = ? AND delete_at + (? * INTERVAL '1 month') <= CURRENT_TIMESTAMP + INTERVAL '3 years'
                """, months, id, months) == 0) {
            throw ApiProblemException.conflict("The archive can be kept for at most three years.");
        }
        record(actor, id, "PLATFORM_ENVIRONMENT_RETENTION_EXTENDED", Map.of("months", months));
        return anyView(id);
    }

    @Transactional
    EnvironmentView aiLimit(UUID actor, UUID id, int cents) {
        int before = lock(id).aiLimitCents();
        jdbc.update("UPDATE platform_environments SET ai_limit_cents = ? WHERE id = ?", cents, id);
        record(actor, id, "PLATFORM_ENVIRONMENT_AI_LIMIT_CHANGED", Map.of("before", before, "after", cents));
        return view(id);
    }

    @Transactional
    EnvironmentView sharedMail(UUID actor, UUID id, boolean enabled) {
        lock(id);
        jdbc.update("UPDATE platform_environments SET shared_mail = ? WHERE id = ?", enabled, id);
        record(actor, id, "PLATFORM_ENVIRONMENT_SHARED_MAIL_CHANGED", Map.of("enabled", enabled));
        return view(id);
    }

    // ---- entering a company (DEC-SUPERADMIN-COMPANY-ACCESS-001) -------------------------------------------------

    /** The caller has already confirmed with a fresh code. */
    @Transactional
    void enter(UUID actor, UUID id) {
        EnvironmentView current = lock(id);
        requireIdle(current);
        if (!current.state().equals("RUNNING")) throw ApiProblemException.conflict("Start the environment first.");
        String name = jdbc.queryForObject("SELECT display_name FROM users WHERE id = ?", String.class, actor);
        jdbc.update("UPDATE platform_environments SET entry_link = NULL, entry_expires_at = NULL, entry_user_id = ? WHERE id = ?", actor, id);
        queue(actor, id, "ENTER", Map.of("personId", actor.toString(), "name", name));
        record(actor, id, "PLATFORM_ENVIRONMENT_ENTERED", Map.of("slug", current.slug()));
    }

    /** Null while the agent is still working. */
    @Transactional
    ActivationLink takeEntry(UUID actor, UUID id) {
        EnvironmentView current = lock(id);
        byte[] link = jdbc.query("""
                SELECT entry_link FROM platform_environments
                WHERE id = ? AND entry_user_id = ? AND entry_link IS NOT NULL AND entry_expires_at > CURRENT_TIMESTAMP
                """, (rs, row) -> rs.getBytes(1), id, actor).stream().findFirst().orElse(null);
        if (link == null) {
            if (current.job() != null && current.job().kind().equals("ENTER") && Set.of("QUEUED", "RUNNING").contains(current.job().status())) return null;
            throw ApiProblemException.notFound("There is no entry link. Ask for a new one.");
        }
        jdbc.update("UPDATE platform_environments SET entry_link = NULL, entry_expires_at = NULL WHERE id = ?", id);
        return new ActivationLink(new String(protector.reveal(LINK_PURPOSE, link), StandardCharsets.UTF_8));
    }

    @Transactional
    DeletionCode sendDeletionCode(UUID actor, UUID id) {
        EnvironmentView current = lockArchived(id);
        if (!current.deletionNeedsEmailCode()) throw ApiProblemException.conflict("The e-mail code is no longer needed.");
        if (deletionEmail.isEmpty() || !ownMail.available()) {
            throw ApiProblemException.conflict("The superadmin mail is not configured, so the code cannot be sent.");
        }
        Boolean justSent = jdbc.queryForObject("""
                SELECT COALESCE(deletion_code_expires_at > CURRENT_TIMESTAMP + INTERVAL '4 minutes', FALSE)
                FROM platform_environments WHERE id = ?
                """, Boolean.class, id);
        if (Boolean.TRUE.equals(justSent)) throw ApiProblemException.rateLimited("Wait a minute before sending another code.");
        String code = String.format(Locale.ROOT, "%06d", RANDOM.nextInt(1_000_000));
        Instant expiresAt = Instant.now().plus(CODE_LIFETIME);
        if (!mailer.queue(new AccountMailer.AccountEmail(AccountMailer.Kind.COMPANY_DELETION_CODE, actor, deletionEmail,
                current.name(), code, expiresAt))) {
            throw ApiProblemException.conflict("The superadmin mail is not configured, so the code cannot be sent.");
        }
        jdbc.update("""
                UPDATE platform_environments SET deletion_code = ?, deletion_code_expires_at = ?, deletion_code_attempts = 0 WHERE id = ?
                """, protector.protect(CODE_PURPOSE, code.getBytes(StandardCharsets.UTF_8)), expiresAt.atOffset(ZoneOffset.UTC), id);
        record(actor, id, "PLATFORM_ENVIRONMENT_DELETION_CODE_SENT", Map.of());
        return new DeletionCode(expiresAt);
    }

    @Transactional(readOnly = true)
    boolean needsEmailCode(UUID id) {
        EnvironmentView current = anyView(id);
        if (current.archivedAt() == null) throw ApiProblemException.conflict("Archive the company first.");
        return current.deletionNeedsEmailCode();
    }

    /** Uses the code up; every attempt counts, also a wrong one, so this commits before the caller refuses. */
    @Transactional
    boolean acceptDeletionCode(UUID id, String typed) {
        lockArchived(id);
        byte[] expected = jdbc.query("""
                UPDATE platform_environments SET deletion_code_attempts = deletion_code_attempts + 1
                WHERE id = ? AND deletion_code IS NOT NULL AND deletion_code_expires_at > CURRENT_TIMESTAMP AND deletion_code_attempts < ?
                RETURNING deletion_code
                """, (rs, row) -> rs.getBytes(1), id, CODE_ATTEMPTS).stream().findFirst().orElse(null);
        if (expected == null || !MessageDigest.isEqual(protector.reveal(CODE_PURPOSE, expected),
                typed.replaceAll("\\s", "").getBytes(StandardCharsets.UTF_8))) {
            return false;
        }
        jdbc.update("UPDATE platform_environments SET deletion_code = NULL, deletion_code_expires_at = NULL WHERE id = ?", id);
        return true;
    }

    /** The caller has already confirmed. The server agent then removes the data, files and backups. */
    @Transactional
    void delete(UUID actor, UUID id) {
        EnvironmentView current = lockArchived(id);
        queue(actor, id, "DELETE", Map.of());
        record(actor, id, "PLATFORM_ENVIRONMENT_DELETION_REQUESTED", Map.of("slug", current.slug()));
    }

    /** Archived companies whose time has passed; after a failure the next attempt waits an hour. */
    @Scheduled(fixedDelayString = "${usi.platform.deletion-check-interval:10m}", initialDelayString = "${usi.platform.deletion-check-interval:10m}")
    @Transactional
    void requestDueDeletions() {
        // A removed company must not stay reachable because one attempt to stop it failed.
        jdbc.update("""
                INSERT INTO platform_jobs (environment_id, kind)
                SELECT e.id, 'STOP' FROM platform_environments e
                WHERE e.archived_at IS NOT NULL AND e.state = 'RUNNING'
                  AND NOT EXISTS (SELECT 1 FROM platform_jobs j WHERE j.environment_id = e.id AND j.status IN ('QUEUED', 'RUNNING'))
                """);
        jdbc.update("""
                INSERT INTO platform_jobs (environment_id, kind)
                SELECT e.id, 'DELETE' FROM platform_environments e
                WHERE e.archived_at IS NOT NULL AND e.delete_at <= CURRENT_TIMESTAMP
                  AND NOT EXISTS (SELECT 1 FROM platform_jobs j WHERE j.environment_id = e.id
                      AND (j.status IN ('QUEUED', 'RUNNING') OR (j.kind = 'DELETE' AND j.created_at > CURRENT_TIMESTAMP - INTERVAL '1 hour')))
                """);
    }

    /** Every running environment gets a daily backup; after a failure the next attempt waits an hour. */
    @Scheduled(fixedDelayString = "${usi.platform.backup-check-interval:10m}", initialDelayString = "${usi.platform.backup-check-interval:10m}")
    @Transactional
    void requestDueBackups() {
        jdbc.update("""
                INSERT INTO platform_jobs (environment_id, kind)
                SELECT e.id, 'BACKUP' FROM platform_environments e
                WHERE e.state = 'RUNNING' AND e.archived_at IS NULL
                  AND COALESCE(e.last_backup_at, e.created_at) < CURRENT_TIMESTAMP - INTERVAL '24 hours'
                  AND NOT EXISTS (SELECT 1 FROM platform_jobs j WHERE j.environment_id = e.id
                      AND (j.status IN ('QUEUED', 'RUNNING') OR (j.kind = 'BACKUP' AND j.created_at > CURRENT_TIMESTAMP - INTERVAL '1 hour')))
                """);
    }

    // ---- server agent -------------------------------------------------------------------------------------------

    @Transactional
    Wanted heartbeat(List<String> releases, List<Observation> observations) {
        jdbc.update("""
                INSERT INTO platform_agent_state (id, seen_at, releases) VALUES (1, CURRENT_TIMESTAMP, ?::jsonb)
                ON CONFLICT (id) DO UPDATE SET seen_at = EXCLUDED.seen_at, releases = EXCLUDED.releases
                """, json.writeValueAsString(releases));
        for (Observation seen : observations) {
            jdbc.update("""
                    UPDATE platform_environments SET healthy = ?, active_users = COALESCE(?, active_users),
                        connected_providers = COALESCE(?, connected_providers),
                        ai_cost_micro_usd = COALESCE(?, ai_cost_micro_usd), observed_at = CURRENT_TIMESTAMP
                    WHERE slug = ? AND state = 'RUNNING'
                    """, seen.healthy(), seen.activeUsers(), seen.connectedProviders(), seen.aiCostMicroUsd(), seen.slug());
        }
        // An environment the agent does not know, for example after moving the console, must not look as if it worked.
        jdbc.update("""
                UPDATE platform_environments SET healthy = FALSE WHERE state = 'RUNNING' AND healthy IS DISTINCT FROM FALSE
                    AND COALESCE(observed_at, created_at) < CURRENT_TIMESTAMP - INTERVAL '5 minutes'
                """);
        Map<String, Integer> limits = new HashMap<>();
        Map<String, String> mailVersions = new HashMap<>();
        observations.stream().filter(seen -> seen.providedMail() != null).forEach(seen -> mailVersions.put(seen.slug(), seen.providedMail()));
        Map<String, PlatformMail.ProvidedServer> mail = new HashMap<>();
        String current = ownMail.providedVersion();
        jdbc.query("SELECT slug, ai_limit_cents, shared_mail FROM platform_environments WHERE state = 'RUNNING'", rs -> {
            limits.put(rs.getString(1), rs.getInt(2));
            String wanted = rs.getBoolean(3) ? current : PlatformMail.ProvidedServer.OFF;
            // The password leaves this service only for a company that does not have the current server yet.
            String has = mailVersions.get(rs.getString(1));
            if (has != null && !has.equals(wanted)) {
                mail.put(rs.getString(1), rs.getBoolean(3) ? ownMail.provided() : PlatformMail.ProvidedServer.off());
            }
        });
        return new Wanted(limits, mail);
    }

    /** The oldest waiting job, or one whose agent stopped answering. An environment runs one job at a time. */
    @Transactional
    Work claim() {
        UUID token = UUID.randomUUID();
        var claimed = jdbc.query("""
                UPDATE platform_jobs SET status = 'RUNNING', claim_token = ?, step = NULL,
                    lease_until = CURRENT_TIMESTAMP + (? * INTERVAL '1 minute')
                WHERE id = (
                    SELECT j.id FROM platform_jobs j
                    WHERE (j.status = 'QUEUED' OR (j.status = 'RUNNING' AND j.lease_until < CURRENT_TIMESTAMP))
                      AND NOT EXISTS (SELECT 1 FROM platform_jobs earlier WHERE earlier.environment_id = j.environment_id
                          AND earlier.id <> j.id AND earlier.status IN ('QUEUED', 'RUNNING')
                          AND (earlier.created_at, earlier.id) < (j.created_at, j.id))
                    ORDER BY j.created_at, j.id FOR UPDATE SKIP LOCKED LIMIT 1)
                RETURNING id, environment_id, kind, payload::text
                """, (rs, row) -> new Object[] {rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3), rs.getString(4)},
                token, LEASE_MINUTES).stream().findFirst().orElse(null);
        if (claimed == null) return null;
        return jdbc.queryForObject("SELECT slug, name, port, public_url, release FROM platform_environments WHERE id = ?",
                (rs, row) -> new Work((UUID) claimed[0], token, (String) claimed[2], rs.getString("slug"), rs.getString("name"),
                        rs.getInt("port"), rs.getString("public_url"), rs.getString("release"), json.readTree((String) claimed[3])),
                claimed[1]);
    }

    @Transactional
    void progress(UUID jobId, UUID token, String step) {
        int updated = jdbc.update("""
                UPDATE platform_jobs SET step = ?, lease_until = CURRENT_TIMESTAMP + (? * INTERVAL '1 minute')
                WHERE id = ? AND claim_token = ? AND status = 'RUNNING'
                """, step, LEASE_MINUTES, jobId, token);
        if (updated != 1) throw ApiProblemException.conflict("The job belongs to another agent run.");
    }

    @Transactional
    void finish(UUID jobId, UUID token, boolean succeeded, String errorCode, String activationToken, Instant expiresAt) {
        var job = jdbc.query("""
                UPDATE platform_jobs SET status = ?, error_code = ?, finished_at = CURRENT_TIMESTAMP, claim_token = NULL, lease_until = NULL
                WHERE id = ? AND claim_token = ? AND status = 'RUNNING' RETURNING environment_id, kind, payload::text
                """, (rs, row) -> new Finished(rs.getObject(1, UUID.class), rs.getString(2), json.readTree(rs.getString(3))),
                succeeded ? "DONE" : "FAILED", succeeded ? null : errorCode, jobId, token).stream().findFirst()
                .orElseThrow(() -> ApiProblemException.conflict("The job belongs to another agent run."));
        if (!succeeded) {
            // A failed update or backup leaves the previous version serving, so only an installation can break the state.
            if (job.kind().equals("CREATE")) setState(job.environment(), "FAILED");
            return;
        }
        switch (job.kind()) {
            case "CREATE", "START" -> setState(job.environment(), "RUNNING");
            case "STOP" -> setState(job.environment(), "STOPPED");
            case "DELETE" -> {
                String slug = jdbc.queryForObject("SELECT slug FROM platform_environments WHERE id = ?", String.class, job.environment());
                // Its jobs and invitations go with it; the audit history keeps who removed the company and when.
                jdbc.update("DELETE FROM platform_environments WHERE id = ?", job.environment());
                audit.append(AuditActorType.SYSTEM, null, "PLATFORM_ENVIRONMENT_DELETED", "PLATFORM_ENVIRONMENT", job.environment(),
                        null, Map.of("slug", slug));
            }
            case "UPDATE", "ROLLBACK" -> jdbc.update("""
                    UPDATE platform_environments SET previous_release = release, release = ?, last_backup_at = CURRENT_TIMESTAMP WHERE id = ?
                    """, job.payload().path("release").asString(), job.environment());
            case "BACKUP" -> jdbc.update("UPDATE platform_environments SET last_backup_at = CURRENT_TIMESTAMP WHERE id = ?", job.environment());
            case "INVITE_ADMIN" -> {
                String base = jdbc.queryForObject("SELECT public_url FROM platform_environments WHERE id = ?", String.class, job.environment());
                jdbc.update("""
                        UPDATE platform_environment_admins SET activation_link = ?, link_expires_at = ?, invited_at = CURRENT_TIMESTAMP
                        WHERE environment_id = ? AND email = ?
                        """, protector.protect(LINK_PURPOSE, (base + "/activate#invitation=" + activationToken).getBytes(StandardCharsets.UTF_8)),
                        expiresAt == null ? null : expiresAt.atOffset(ZoneOffset.UTC), job.environment(), job.payload().path("email").asString());
            }
            case "ENTER" -> jdbc.update("""
                    UPDATE platform_environments SET entry_link = ?, entry_expires_at = ? WHERE id = ? AND entry_user_id = ?::uuid
                    """, protector.protect(LINK_PURPOSE, (jdbc.queryForObject("SELECT public_url FROM platform_environments WHERE id = ?",
                            String.class, job.environment()) + "/entry#token=" + activationToken).getBytes(StandardCharsets.UTF_8)),
                    expiresAt == null ? null : expiresAt.atOffset(ZoneOffset.UTC), job.environment(), job.payload().path("personId").asString());
            default -> throw new IllegalStateException("Unknown job kind");
        }
    }

    // ---- helpers ------------------------------------------------------------------------------------------------

    private void invite(UUID actor, UUID id, String email, String name) {
        jdbc.update("""
                INSERT INTO platform_environment_admins (environment_id, email, display_name) VALUES (?, ?, ?)
                ON CONFLICT (environment_id, email) DO UPDATE SET display_name = EXCLUDED.display_name, activation_link = NULL,
                    link_expires_at = NULL
                """, id, normalized(email), name.strip());
        boolean mail = Boolean.TRUE.equals(jdbc.queryForObject("SELECT shared_mail FROM platform_environments WHERE id = ?", Boolean.class, id))
                && ownMail.available();
        // A new company gets the mail server first, so the invitation can also go out by e-mail.
        queue(actor, id, "INVITE_ADMIN", Map.of("email", normalized(email), "name", name.strip(), "mail", String.valueOf(mail)));
    }

    private void queue(UUID actor, UUID id, String kind, Map<String, String> payload) {
        // clock_timestamp keeps the order of jobs queued in one transaction.
        jdbc.update("INSERT INTO platform_jobs (environment_id, kind, payload, created_by, created_at) VALUES (?, ?, ?::jsonb, ?, clock_timestamp())",
                id, kind, json.writeValueAsString(payload), actor);
    }

    private void setState(UUID id, String state) {
        jdbc.update("UPDATE platform_environments SET state = ?, healthy = NULL WHERE id = ?", state, id);
    }

    private EnvironmentView lock(UUID id) {
        jdbc.query("SELECT id FROM platform_environments WHERE id = ? FOR UPDATE", rs -> { }, id);
        return view(id);
    }

    private EnvironmentView lockArchived(UUID id) {
        jdbc.query("SELECT id FROM platform_environments WHERE id = ? FOR UPDATE", rs -> { }, id);
        EnvironmentView current = anyView(id);
        if (current.archivedAt() == null) throw ApiProblemException.conflict("Archive the company first.");
        requireIdle(current);
        return current;
    }

    private static void requireIdle(EnvironmentView current) {
        if (current.job() != null && Set.of("QUEUED", "RUNNING").contains(current.job().status())) {
            throw ApiProblemException.conflict("Another operation is still running in this environment.");
        }
    }

    private EnvironmentView view(UUID id) {
        EnvironmentView found = anyView(id);
        if (found.archivedAt() != null) throw ApiProblemException.notFound("The environment was not found.");
        return found;
    }

    private EnvironmentView anyView(UUID id) {
        return jdbc.query(ENVIRONMENTS + " WHERE e.id = ?", this::environment, id).stream().findFirst()
                .orElseThrow(() -> ApiProblemException.notFound("The environment was not found."));
    }

    private void record(UUID actor, UUID id, String action, Map<String, ?> details) {
        audit.append(AuditActorType.ADMIN, actor, action, "PLATFORM_ENVIRONMENT", id, null, details);
    }

    private List<String> releases(String document) {
        List<String> values = new ArrayList<>();
        for (JsonNode value : json.readTree(document)) values.add(value.asString());
        return List.copyOf(values);
    }

    private static String normalized(String email) {
        return email.strip().toLowerCase(Locale.ROOT);
    }

    private static final String ENVIRONMENTS = """
            SELECT e.*, j.kind, j.status, j.step, j.error_code, j.created_at AS job_created_at
            FROM platform_environments e
            LEFT JOIN LATERAL (
                SELECT * FROM platform_jobs WHERE environment_id = e.id
                ORDER BY CASE status WHEN 'RUNNING' THEN 0 WHEN 'QUEUED' THEN 1 ELSE 2 END,
                    CASE WHEN status = 'QUEUED' THEN created_at END, created_at DESC LIMIT 1
            ) j ON TRUE
            """;

    private EnvironmentView environment(ResultSet rs, int row) throws SQLException {
        UUID id = rs.getObject("id", UUID.class);
        var admins = jdbc.query("""
                SELECT email, display_name, invited_at, activation_link IS NOT NULL AND link_expires_at > CURRENT_TIMESTAMP AS link_ready
                FROM platform_environment_admins WHERE environment_id = ? ORDER BY created_at, email
                """, (admin, n) -> new AdminView(admin.getString("email"), admin.getString("display_name"),
                instant(admin, "invited_at"), admin.getBoolean("link_ready")), id);
        String kind = rs.getString("kind");
        Instant archivedAt = instant(rs, "archived_at");
        return new EnvironmentView(id, rs.getString("slug"), rs.getString("name"), rs.getString("public_url"), rs.getString("state"),
                rs.getObject("healthy", Boolean.class), rs.getString("release"), rs.getString("previous_release"),
                rs.getObject("active_users", Integer.class), rs.getObject("connected_providers", Integer.class),
                instant(rs, "last_backup_at"), instant(rs, "created_at"),
                kind == null ? null : new JobView(kind, rs.getString("status"), rs.getString("step"), rs.getString("error_code"),
                        instant(rs, "job_created_at")), admins, archivedAt, instant(rs, "delete_at"),
                archivedAt != null && archivedAt.plus(PROTECTED_PERIOD).isAfter(Instant.now()),
                rs.getInt("ai_limit_cents"), rs.getObject("ai_cost_micro_usd", Long.class), rs.getBoolean("shared_mail"));
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }

    record Overview(boolean agentOnline, List<String> releases, List<EnvironmentView> environments, boolean deletionCodeAvailable) { }
    record EnvironmentView(UUID id, String slug, String name, String url, String state, Boolean healthy, String release,
            String previousRelease, Integer activeUsers, Integer connectedProviders, Instant lastBackupAt, Instant createdAt,
            JobView job, List<AdminView> admins,
            Instant archivedAt,
            Instant deleteAt,
            boolean deletionNeedsEmailCode,
            int aiLimitCents,
            Long aiCostMicroUsd,
            boolean sharedMail) { }
    record DeletionCode(Instant expiresAt) { }
    record JobView(String kind, String status, String step, String errorCode, Instant createdAt) { }
    record AdminView(String email, String fullName, Instant invitedAt, boolean linkReady) { }
    record ActivationLink(String url) { }
    record Observation(String slug, boolean healthy, Integer activeUsers, Integer connectedProviders, Long aiCostMicroUsd,
            String providedMail) { }
    /** By address: limits in cents, and the mail server of companies that do not have the current one. */
    record Wanted(Map<String, Integer> aiLimits, Map<String, PlatformMail.ProvidedServer> mail) { }
    record Work(UUID jobId, UUID claimToken, String kind, String slug, String name, int port, String publicUrl, String release,
            JsonNode payload) { }
    private record Agent(Instant seenAt, List<String> releases) { }
    private record Finished(UUID environment, String kind, JsonNode payload) { }
}
