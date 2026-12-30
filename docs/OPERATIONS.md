# Unified Support Inbox - Operations, Deployment and Reliability

**Status:** FROZEN v1 operational baseline

## 1. Hosting model

- One customer = one dedicated deployment.
- Initial production: dedicated Linux VM/server, no Kubernetes.
- Recommended first provider: Hetzner Cloud, while Terraform/module boundaries preserve provider portability.
- Production region: EU, preferably close to the customer/users.
- Host baseline: Ubuntu 24.04 LTS.
- Initial capacity benchmark: 8 vCPU, 32 GB RAM, fast NVMe. Validated E24 load-test capacity has precedence over this starting benchmark.

## 2. Network and reverse proxy

Public exposure: 443, with 80 only for redirect/ACME where needed; SSH only from trusted IP/VPN/admin network. PostgreSQL, RabbitMQ, MinIO/S3 admin endpoints, Prometheus, Grafana and actuator/admin ports remain private.

Default reverse proxy is Caddy, with same-origin routing:

```text
/       -> Next.js
/api/*  -> Spring Boot
/ws/*   -> Spring Boot WebSocket/STOMP
```

TLS uses ACME, TLS 1.2/1.3 with preference for TLS 1.3 and automatic renewal.

## 3. Release artifact

- Registry: GHCR.
- Production identifies immutable image digest; never deploy mutable `latest`.
- Version: semantic `MAJOR.MINOR.PATCH` plus exact Git SHA/build metadata.
- `main` remains mainline; a release is a concrete commit/tag, not a long-lived production branch.

## 4. Deployment gates

Merging deploys nothing; the operator puts a release on the test server (DEC-STAGING-SERVER-001). Production always requires protected explicit human approval. Codex may prepare artifacts, validation and runbooks but receives no production credentials and cannot perform cutover itself.

Pre-deploy order:

1. CI/security green.
2. Immutable artifact identified.
3. Backup/preflight checks.
4. Migration compatibility validation.
5. Deploy.
6. Readiness passes.
7. Smoke tests pass.

Initial strategy is controlled recreate/rolling on one host with a short maintenance window if required. Do not introduce premature blue/green complexity.

Readiness/smoke failure supports controlled rollback to the previous compatible image/config. DB migrations are not automatically rolled down; schema changes use expand-contract and N-1 application compatibility.

## 5. Database migration operations

- Flyway migrations append-only; never edit an applied migration.
- Schema must support current and immediately previous application version where rollback is expected.
- Destructive removal occurs only after older code no longer depends on the field/table.
- Rename pattern: add -> backfill/migrate -> switch -> cleanup later.
- Default PostgreSQL isolation: READ COMMITTED.
- Provider HTTP calls are outside DB transactions.

Every schema change follows the [migration safety policy](MIGRATION_POLICY.md). The
policy's clean and prior-snapshot upgrade checks are release gates, not optional
operator steps.

## 6. Observability

### Logs
- Production default INFO.
- DEBUG/TRACE only temporarily and per module.
- Online retention 30 days; optional operational archive up to 90 days.
- Logs do not replace business audit.

### Traces
- Staging may sample 100%.
- Production baseline: 10% normal traces plus 100% error/slow traces where telemetry backend supports it.
- Slow API threshold: 2 seconds; provider calls may use vendor-specific thresholds.

### Metrics
- Prometheus scrape baseline: 15 seconds.
- Never use Case/Message/user IDs as high-cardinality labels.

### Health
Liveness means the process is alive; dependency failure must not create restart loops. Readiness is dependency-aware and refuses traffic when safe core operation is impossible. Partial dependency problems are exposed as degraded metrics.

## 7. Alert baseline

| Signal | Warning | Critical |
|---|---|---|
| App readiness unavailable | - | >2 min |
| Application 5xx rate | >2% for 5 min | >5% for 5 min |
| Oldest queue/outbox pending | >2 min | >10 min or growing without drain |
| SLA scheduler lag | >60 sec | >5 min |
| Provider `UNAVAILABLE` | >2 min | >10 min |
| Disk/storage use | 75% | 90% |

Every alert has dedup/cooldown, explicit recovery event and runbook; do not resend the same incident every minute.

## 8. Backup and disaster recovery

### PostgreSQL
- RPO <=5 minutes.
- Continuous WAL/PITR.
- Encrypted full/base backup daily.

### Attachment storage
- Initial v1 RPO <=1 hour.
- Independent/off-host synchronization at least hourly.
- Restore tooling validates DB/object consistency and explicitly reports missing objects; never silently pretend an attachment exists.

### Full deployment
- RTO <=2 hours.
- At least one encrypted backup off-host/in a separate failure domain.
- Encryption in transit and at rest.
- Backup key is not stored in the backup.
- Secret values are not copied into ordinary backup artifacts; back up non-secret config/manifests plus secret references/recovery procedure.

Backup retention default 35 days, configurable 7-90 days. Runtime data purged under retention may remain only until natural backup expiry. After restore, retention/purge is reapplied before normal service resumes.

Restore validation:
- weekly automated restore smoke on isolated non-production sample;
- quarterly full DR drill covering DB/PITR, object storage, application integrity and measured RPO/RTO;
- a green backup job alone does not prove recoverability.

Target PITR, destructive recovery, production secret recovery/rotation, DNS/provider callback cutover and return-to-service require explicit human approval.

## 9. Performance and resilience SLOs

Availability target: 99.9% monthly application availability excluding agreed maintenance windows.

Nominal-load targets:
- normal interactive API p95 <500ms, p99 <1.5s excluding provider latency;
- first Case-list page p95 <500ms;
- local workflow commands not waiting on provider p95 <300ms;
- authenticated provider callback durable-ingest ACK p95 <500ms;
- business commit -> realtime update p95 <1s;
- typical 30-day analytics p95 <2s;
- 366-day analytics p95 <5s;
- steady-state application-generated 5xx <0.5%, provider failures reported separately.

Acceptance-load baseline:
- 200 simultaneously logged-in users;
- 200 WebSocket connections;
- 5,000 Cases/day;
- at least 100 inbound events/second for 60 seconds with no data loss and deterministic backlog drain;
- 24-hour realistic soak with no growing memory/thread/connection/file-handle/queue leak.

Performance tuning is evidence-driven; significant query/index/cache/config tuning requires before/after measurements. Web/API/workers may scale horizontally later, but DB/Rabbit/storage HA is not added without measured need.

## 10. Staging and UAT

The test server, its configuration and checks are described in [STAGING_SERVER.md](STAGING_SERVER.md).

Staging is production-like but isolated: separate DB, object storage, secrets, domain and provider sandbox/test credentials; no production data by default. Staging UI is visibly marked.

UAT covers auth/users, full Case workflow, unread/snooze, SLA/OOO/notifications, all three providers, attachments, statistics/admin/audit and failure/reconnect paths. Critical/High product/security defects block release; Medium requires documented risk and follow-up.

## 11. Pilot and go-live

Initial pilot: approximately 5-10 support users, limited real/controlled channels, minimum five business days unless a blocker stops it earlier.

Immediate stop/rollback criteria include data loss/corruption, incorrect customer delivery, auth/security incident, repeated duplicate messages, or critical workflow/SLA failure.

Go-live requires green CI/security, completed UAT, load/resilience acceptance, restore/DR evidence, provider acceptance, monitoring/alerts/runbooks, no unresolved release blockers and protected human approval for production cutover.

After first go-live: 72 hours heightened monitoring/hypercare, followed by formal release review. Noncritical improvements go to backlog rather than silently expanding v1.


## Local Slack HTTPS tunnel (2026-11-09)

Keep the existing tunnel running against `http://localhost:3000`. Set the exact
HTTPS origin in root `.env` as `USI_PUBLIC_BASE_URL` and its Slack callback as
`USI_SLACK_CALLBACK_URL`; set the same origin in web `.env.local` as the server-only
`USI_DEV_PUBLIC_ORIGIN`. No wildcard origins are needed. Reload the API when its
public origin changes; Next.js reloads its config when changed. The local WebSocket
ingress also permits loopback web port 3000, with authenticated sessions and strict
forwarded-origin validation. Production origin handling is unchanged.

In Slack Event Subscriptions, verification alone does not save a Request URL change:
click Save Changes and reload to verify the persisted Request URL. Required bot
events are `message.channels` and `message.groups`. Existing bot scopes are sufficient
when they include `channels:read`, `channels:history`, `groups:read`, `groups:history`,
`chat:write` and `users:read` (mention/author names; without it mentions keep the raw user ID). Membership reconciliation needs no DM scopes or OAuth onboarding.
It runs every 30 seconds for ENABLED integrations in the local profile and preserves
previous mappings on provider failure. An unknown channel retries until discovery;
check `SLACK_CHANNEL_DISCOVERY_PENDING` if membership/scopes remain unavailable.
The server-side secret resolver remains authoritative; never put provider credentials
in web configuration or chat.

### Development migration reconciliation

The unpublished user-administration migration is numbered `38.1` to preserve the
already published `V38__admin_user_list_indexes.sql`. Fresh databases apply both
normally. A development database that already applied the former local
`V38__user_administration_and_general_settings.sql` must preserve its SQL checksum
and data: back up its Flyway history, verify that exact successful local migration,
then relabel only that history entry to version `38.1` and the corresponding new
filename. Apply the published index migration once with Flyway out-of-order enabled
for that startup, then restore the normal setting. Never relabel the published
index migration or reset application data. Remove any obsolete copy of the old
filename from generated build resources before validating the new migration set.

### Teams file transfer repair

For each supported Teams context, configure `channels.metadata_json.teamsFiles`
with `driveId`, `folderId` and `sharePointHosts` (exact approved SharePoint hostnames).
An administrator first grants Graph application `Sites.Selected` to the bot and
assigns `write` to the specifically approved site. RSC message consent alone does
not authorize document storage. A temporary delegated administration session may
assign the site permission; never give the bot tenant-wide file scopes.

After fixing storage configuration or consent, an authorized USI administrator uses
Settings → Integrations → Retry Teams attachments. `POST
/api/v1/admin/integrations/{integrationId}/teams/attachments/retry` schedules only
existing non-policy failures for that enabled Teams integration and records an audit
event. It never imports provider history, changes Case identity or resets SLA.
Files are unavailable until the normal scanner marks them CLEAN. A MIME mismatch
requires a valid replacement from the sender, rather than a permission bypass.

`teams_attachment_jobs` records bounded transfer attempts and sanitized failure
codes; raw-event expiry removes the retry source after normal retention. No tokens
or provider download URLs are stored in these job tables. `teams_outbound_files`
checkpoints uploaded drive/item identities. HTTP 202 without a provider-assigned ID
is recorded in `teams_outbound_acceptance`: it means Connector accepted processing,
not that a recipient read the file. It finalizes SENT using the existing workflow/SLA
path; a reclaimed worker skips the accepted request and all file uploads. Timeouts,
ambiguous responses and a failed acceptance checkpoint remain
`TEAMS_DELIVERY_UNCONFIRMED` and must not be blindly resent. Inspect the actual
thread before any operator reconciliation; do not fabricate a Microsoft message ID.

## Slack and Teams recovery

Use Settings → Integrations → Message recovery (resync). Enable and save before running manual from-date/all-history recovery; enable Automatic resync with an interval and history window for backend scheduling. Defaults are 30 minutes / 2880 minutes (two days), disabled. Read per-channel results and pending ingestion separately; permission/configuration failures are incomplete recovery, not success. Schedules, cursors, thread tasks and retry deadlines survive process restarts. Automatic recovery catches up each channel from its last fully processed automatic range (DEC-RECOVERY-CATCH-UP-001), so a long outage can widen the scan beyond the configured window. A channel with a permission error or a FAILED/DLQ recovered event keeps its progress point, and its range grows until a scan fully succeeds; fix the reported cause. Turning automatic recovery off discards the progress point. Migration V81 is expand-only. See [setup, permissions and validation](HISTORY_RECOVERY.md).

## Admin provider onboarding

Use [PROVIDER_ONBOARDING.md](PROVIDER_ONBOARDING.md) for per-instance bot setup, protected secret filenames, Teams RSC consent and acceptance. Automatic channel reconciliation is a PostgreSQL-backed worker; restarting the API does not reset due requests or provider cooldowns. Check Settings → Integrations for last/next discovery, discovered count and sanitized failure reason. Manual refresh is queued and respects Retry-After. No provider HTTP request holds a database transaction.

The operational SLA reminder worker claims bounded deadline batches under Case row locks. Response breaches and customer follow-ups appear in the authenticated inbox bell. Each deadline is checkpointed once and recipients are persisted with their read status. The follow-up duration in SLA policy applies to future provider confirmations. The existing waiting scheduler enablement and poll-interval keys control this worker during upgrades.

## Personal inbox modes (owner decision, 2026-11-27)

V58 adds sparse account inbox preferences; no backfill or destructive update is required. Existing accounts retain Unified inbox. Preference changes use the durable application outbox and existing STOMP reverse-proxy path; bounded 30-second preference and 15-second inbox/counter reconciliation remain fallbacks. Disabled configured platforms stay selectable for historical access. No provider or SLA policy setting changes. See [INBOX_PREFERENCES.md](INBOX_PREFERENCES.md).

## Outbound mutation uncertainty

The existing delivery-worker enable flag/poll interval also controls durable mutation dispatch. Known-safe failures use bounded retries; worker lease expiry, timeouts and ambiguous provider results become UNCERTAIN without replay. Investigate the operation ID, sanitized audit outcome and original provider target; preserve original content/history. Do not reset an uncertain operation or fabricate a provider ID. A matching authenticated callback or original fenced late receipt may reconcile it. Missing provider confirmation can leave an operation blocked. [Runbook and limitations](OUTBOUND_MESSAGE_MUTATIONS.md#durable-commands-and-races).

Staging release verification checks API/web container revision labels, public UI/assets and anonymous API denial on every release. See [the test server runbook](STAGING_SERVER.md). Readiness does not certify workflow/provider acceptance. No automatic schema rollback or bootstrap credential reuse is permitted.
## Owner-approved merge operations (2026-11-29)

Use [owner-approved integration](CI_INTEGRATION.md) without Jira or external lease dependency. Both push and PR CI must pass all eight jobs on the exact final HEAD; direct main protection includes web/fullstack with Actions app 15368 and strict current-base checks. Dispatch sequential read-only qualification, then use the owner-authenticated CLI with exact PR HEAD and current main; record the authorization run and actual merge SHA. Do not fabricate Jira completion or acceptance. Staging still requires exact-current-main successful eight-job push CI and its normal protected deployment/smoke path. This grants no production authority.

### Owner integration push-event safety (2026-11-29)

The trusted-main workflow only qualifies (read-only token). Complete protected merges through the existing owner-authenticated `gh` session using `scripts/ci_merge.mjs --owner-cli` and its successful exact-revision qualification run. Actions-token merges are refused because GitHub suppresses their downstream push CI. The CLI rechecks all gates and owner identity, and uses an exclusive git-common-directory lock across local worktrees. No new secret, external lease or deployment bypass is introduced. [Procedure](CI_INTEGRATION.md).

## Personal Snooze wake latency

The accepted normal-operation budget from a personal deadline to its visible expiry is **at most 5 seconds**, with healthy PostgreSQL, broker/outbox and realtime, and at most 100 simultaneously due reminders per worker tick. The existing durable worker polls every second and locks at most 100 rows with `SKIP LOCKED`. It never changes Case workflow, ownership or SLA. The UI/list projection stops treating a reminder as active at its exact deadline; the durable worker records the private expiry and publishes its user-scoped hint. The full-stack regression advances only its disposable fixture's deadline and checks the actual scheduler/outbox/WebSocket/browser flow within that five-second budget.

This is an acceptance budget, not a hard guarantee during outage or arbitrary overload. A backlog adds up to one poll per remaining 100 reminders plus transaction time on one worker. Monitor overdue row age and outbox age; age over five seconds breaches the budget and requires investigation rather than silently dropping reminders. `SKIP LOCKED` permits multiple workers without duplicate effects. PostgreSQL retains deadlines across restart and the worker catches up on startup. Ordinary acceptance does not require re-scheduling each Case or creating a second queue. Controlled PostgreSQL tests verify exact cutoff, restart, bounded batches and concurrent deduplication; production-capacity/load acceptance remains separate.

## Container Maven cache

CI infrastructure restores the existing Maven dependency cache, runs the committed wrapper's packaging command, then prepares a fresh dependency-only context with `scripts/testing/prepare_maven_context.py`. The helper excludes settings and environment files, rejects links and refuses existing/overlapping destinations. BuildKit binds that context read-only into a project-scoped, locked Maven cache; container packaging is offline. The runtime image contains the application JAR, entrypoint and pinned Telegram account runtime. It never contains the Maven dependency context or provider credentials. The default Docker build still supports a cold online local build.

A cache miss may still require normal downloads during the explicit warm-up; failure remains fail-closed. Do not add aggressive retries, disable TLS/checksums, copy Maven credentials or skip a test/security gate to handle HTTP 429. [Sonatype recommends reducing repeated downloads through caching](https://central.sonatype.org/faq/429-error/); [Docker documents named contexts](https://docs.docker.com/reference/cli/docker/buildx/build/#additional-build-contexts---build-context).

## Container TDLib cache

CI infrastructure keeps the output of the Dockerfile `tdlib` stage (the library and its licence) with `actions/cache`. `infra/staging/tdlib_cache.py key` hashes the complete compile stages, which include the base image digest, pinned source commit, packages and build flags, plus the CPU architecture. Only an exact key is restored. `ensure` reuses a directory whose manifest matches that key and the artifact checksums; otherwise it compiles from the pinned source, so an empty or evicted cache costs one cold build. BuildKit receives the directory as the named context `tdlib`. A plain `docker build` without it still compiles from source.

GitHub scopes caches by Git ref: a pull request run can read caches of its base branch but cannot write a cache that `main` restores. Do not add `restore-keys`, a `pull_request_target` build or a registry cache writable by pull requests. Toolchain packages are resolved when the library is compiled; changing any compile stage line, including a comment inside it, creates a new key. Image vulnerability scans run on every final image, cached or not. [GitHub dependency caching reference](https://docs.github.com/en/actions/reference/workflows-and-actions/dependency-caching).


## Teams conversation modes — owner request 2026-11-29

Deploy and verify the Teams routing compatibility image across every writer before the API/UI stage exposes conversation modes. The compatibility image is the safe rollback floor once Channel-based is enabled. Roll back UI/API to that image without removing V60 or modifying active Cases; pre-compatibility binaries are not a valid rollback target while channel mode remains effective. See [the mode and rollout contract](TEAMS_CONVERSATION_MODES.md).

## E-mail support channel

- Connect a mailbox under Settings → Integrations → *Add e-mail*. The save checks IMAP and SMTP sign-in first. For Gmail, enable IMAP and use an app password (2-step verification required). Microsoft 365 needs OAuth, which is a later phase.
- Properties: `usi.email.poller.enabled` (default `true`), `usi.email.poller.interval` (default `60s`) and `usi.email.inbound-worker.enabled` (default `true`). Several nodes may poll at once; the SKIP LOCKED lease lets only one of them read a given mailbox at a time.
- A failing mailbox backs off exponentially up to 30 minutes and reports to integration health; the last error code is shown in the mailbox dialog. Inbound events retry 8 times and then go to the DLQ. Attachment transfers retry up to 7 times within 24 hours.
- Rotating `usi.mail.credential-key` (or the cursor-signing key) requires re-entering every mailbox password (`MAILBOX_PASSWORD_UNREADABLE`). See [EMAIL_CHANNEL.md](EMAIL_CHANNEL.md).

## System e-mail

- Configure SMTP under Settings → Connections → E-mail, save, then *Send test* before enabling. Delivery status and stable error codes are shown under *Recent e-mails*.
- Set SPF, DKIM and DMARC for the sender domain. Rotating `usi.mail.credential-key` (or the cursor-signing key it defaults to) requires re-entering the SMTP password.
- The `usi.mail.worker.enabled` property (default `true`) controls the sender. Failed deliveries are retried 8 times with backoff and then kept as `FAILED` with an error code; no payload is retained. See [SYSTEM_MAIL.md](SYSTEM_MAIL.md).
- Weekly report (DEC-WEEKLY-REPORT-001): `usi.mail.weekly-report.enabled` (default `true`) queues it on Monday from 08:00 in the business-hours time zone for rules that select "Raport tygodniowy"; the deduplication key `weekly-report:<ISO week>|<recipient>` keeps it to one e-mail per week across restarts and instances.

## Personal Teams accounts (DEC-TEAMS-PERSONAL-001)

- Set `USI_TEAMS_PERSONAL_BRIDGE` to the bridge program. Use separate test accounts only: the interface is unofficial and Microsoft may block the account or change it without notice.
- Worker: `usi.teams-personal.worker.enabled` (on by default, idle without the program). A database lease keeps one connection per account; a stopped program is started again after a minute.

## WhatsApp and Discord (DEC-WHATSAPP-CHANNEL-001, DEC-DISCORD-CHANNEL-001)

- **WhatsApp:** the operator needs a Meta Business account with a verified number, a Business app with the WhatsApp product and a permanent system-user token (`whatsapp_business_messaging`). The webhook URL must be publicly reachable over HTTPS. Check with Meta whether the number can also stay in the WhatsApp Business app (coexistence) before moving it. Meta may charge for conversations under its current pricing.
- **Discord:** create an application and bot in the Developer Portal, turn on the Message Content intent and invite the bot with the dialog's link. The application needs outbound WebSocket access to `gateway.discord.gg`. Servers above 100 members require Discord's verification for the intent.
- Workers: `usi.whatsapp.inbound-worker.enabled`, `usi.discord.inbound-worker.enabled` and `usi.discord.gateway.enabled` (all on by default). With several application instances the Gateway lease keeps one connection per server.
- Real-provider acceptance needs a sandbox number/server and stays outside PR CI.

## AI assistance and translation (DEC-AI-GEMINI-001, DEC-TRANSLATION-001)

- Both are off until an administrator turns them on in Settings → AI i tłumaczenie, and each needs a key on the server: Gemini (`usi.ai.gemini-api-key`; locally `USI_GEMINI_API_KEY`) and Google Cloud Translation (`usi.ai.google-translate-api-key`; locally `USI_GOOGLE_TRANSLATE_API_KEY`). In staging and production the keys are files in the core secrets directory (`USI_CORE_SECRETS_DIRECTORY`), never environment variables. Restrict each key in Google Cloud to its one API.
- `USI_GEMINI_MODEL` (default `gemini-3.1-flash-lite`) selects the Gemini model. A model the application does not know is priced as the dearest one (`AiProperties.price`); update the prices there when Google changes them. A request without an answer for 15 seconds is sent once more. `usi.ai.provider` (`gemini`, `fake`, `none`) and `usi.ai.translation-provider` (`google`, `fake`, `none`) select the implementation; tests use `fake`.
- `usi.ai.worker.enabled` (default `true`) classifies new Cases every `usi.ai.worker.poll-interval` (20 s) in batches of five with `SKIP LOCKED` leases; failures retry with backoff and stop after five attempts (`case_ai_insights.last_error_code`). When the daily free limit is used up, the worker and the buttons pause until it renews.
- The same worker switch and interval tag resolved Cases when "Taguj sprawy po zamknięciu" is on (`case_ai_tags`): closures of the last 7 days, ten attempts with a backoff of up to 6 hours, then `FAILED` with `last_error_code`. A used-up free limit does not count as an attempt.
- Monthly AI limit (DEC-AI-LIMIT-001): requests, tokens and estimated cost are in `ai_usage`, the limit in `ai_settings.monthly_limit_cents`. A superadmin changes it in Settings → AI (own installation) or on **Środowiska** → **Limit AI…** (a company; the server agent passes it on within a minute). Google's limits and spending caps apply to a whole Google project, not to one key, so set a cap there too.
- Translation usage is kept per month in `translation_usage`; the administrator sets the monthly limit (1,000–100,000,000 characters, default 500,000).

## Web Push (DEC-WEB-PUSH-001)

- Push stays off until all three values are set: the public key `USI_PUSH_VAPID_PUBLIC_KEY` (base64url, 65-byte uncompressed P-256 point), the contact `USI_PUSH_VAPID_SUBJECT` (`mailto:` or `https:`) and the private key (base64url, 32-byte scalar). Locally the private key may be `USI_PUSH_VAPID_PRIVATE_KEY`; in staging and production it is the file `usi.push.vapid-private-key` in the core secrets directory (`USI_CORE_SECRETS_DIRECTORY`, read through configtree), never an environment variable.
- Generate a key pair once per environment, e.g. `npx web-push generate-vapid-keys`, and store it in the secret manager. Rotating the keys invalidates existing browser subscriptions; people turn push on again.
- `usi.push.worker.enabled` (default `true`) sends pushes every `usi.push.worker.poll-interval` (10 s); `usi.push.event-worker.enabled` (on in local/prod) consumes Case events from the `usi.push.events` queue. Failed pushes retry six times with backoff within 24 hours, then stay `FAILED` with a code in `push_deliveries`.

## Lost phone of the last administrator

Normally another administrator turns the second step off on the Users page. When nobody can sign in, run this on the server against the application database, with the person's e-mail address. The next sign-in needs only the password, and the setup screen appears again if two-factor sign-in is required.

```sql
WITH person AS (SELECT id FROM users WHERE lower(email) = lower('person@example.com')),
     sessions AS (DELETE FROM spring_session WHERE principal_name IN (SELECT id::text FROM person))
DELETE FROM user_two_factor WHERE user_id IN (SELECT id FROM person);
```
