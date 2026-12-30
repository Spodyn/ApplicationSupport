# Architektura Unified Support Inbox

**Stan kontraktu: 24 sierpnia 2026 - FROZEN v1.** Dokument rozdziela aktualny frontend/mock od zamrożonego docelowego baseline produkcyjnego.

## 1. Aktualny frontend i granica danych

Frontend: Next.js 16, React 19, strict TypeScript, Tailwind, istniejący shadcn/base-ui style, TanStack Query, Recharts i PWA.

Obowiązująca granica:

```text
UI
 -> apps/web/lib/services/queries.ts
 -> apps/web/lib/services/registry.ts
 -> typed service interfaces
 -> mock implementation teraz / OpenAPI adapter docelowo
```

`apps/web/app` i `apps/web/components` nie importują bezpośrednio z `apps/web/mocks` ani `packages/api-client`. `apps/web/lib/services/registry.ts` jest composition boundary. Generated DTO w `packages/api-client/src/generated` nie są typami domenowymi.

Układ produkcyjnego monorepo rozdziela odpowiedzialności: `apps/web` zawiera
frontend, `apps/api` backend i backend-owned OpenAPI, `packages/api-client`
wyłącznie generated transport client, a `infra` definicje deployment/IaC.
Konfiguracje i testy specyficzne dla frontendu pozostają w `apps/web`; root
utrzymuje wspólny pnpm workspace, lockfile i komendy jakości.

## 2. Docelowy modularny monolit

```text
Browser / PWA
      |
      | same origin HTTPS
      v
Caddy
  |-- /      -> Next.js
  |-- /api/* -> Spring Boot REST/OpenAPI
  `-- /ws/*  -> Spring Boot WebSocket/STOMP
                     |
       +-------------+-------------+----------------+
       |             |             |                |
   PostgreSQL     RabbitMQ    S3/MinIO        Observability
   + Flyway       async work  attachments     OTel/Micrometer
       |             |                              |
       `---- transactional inbox/outbox ------------'

Slack / Teams / Telegram
       -> authenticated provider adapters
       -> durable inbound events
       -> provider-neutral Case/Message core
```

Backend baseline:
- Java 25 LTS;
- Spring Boot 4.1.x latest compatible stable patch;
- Spring Modulith 2.1.x latest compatible stable patch;
- Maven Wrapper;
- PostgreSQL 18.x + Flyway;
- RabbitMQ 4.3.x;
- S3-compatible object storage / MinIO;
- WebSocket/STOMP;
- OpenTelemetry/Micrometer + Prometheus/Grafana.

No Kubernetes or microservice split in v1 without explicit later contract change.

## 3. Same-origin and API boundary

Public browser routing: `/` -> Next.js, `/api/*` -> Spring Boot, `/ws/*` -> WebSocket. CORS deny/off by default; no wildcard convenience.

OpenAPI is the transport contract. Generated TS client is isolated and mapped to stable frontend domain/view models. API errors use `application/problem+json` with stable problem codes.

Long feeds use signed opaque versioned cursor pagination: default 50, max100, TTL24h. Retryable commands use `Idempotency-Key` max128, scoped by user + command, retained24h. Same key/same canonical request replays same result; same key/different payload ->409.

Valid `X-Correlation-ID` max128 safe ASCII is preserved; malformed/missing input is replaced with UUIDv7 and propagated through request/outbox/jobs/provider calls.

## 4. Persistence and concurrency

- PostgreSQL is authoritative source of truth.
- UUID technical IDs; prefer UUIDv7 for new sortable IDs. Case also has immutable sequence-backed human reference `CASE-00000001` etc.
- Absolute timestamps use timezone-aware semantics/`timestamptz`; DB names snake_case.
- Default isolation `READ COMMITTED`.
- Atomic conditional UPDATE/row locks for workflow races; `FOR UPDATE SKIP LOCKED` for schedulers/workers.
- `SERIALIZABLE` only for a concrete tested invariant.
- Provider HTTP never in an open DB transaction.
- Transactional inbox/outbox protects asynchronous effects.
- Flyway append-only; expand -> backfill/migrate -> switch -> cleanup later; N-1 application compatibility where rollback requires it; executed migrations never edited.

### 4.1 Transaction boundary

The application/service command owns the database transaction. Controllers, provider adapters and message consumers enter a command boundary; they do not keep a transaction open around network I/O. A transaction contains only the reads/locks needed to validate the invariant, the authoritative domain writes and any inbox/outbox/audit rows that must commit atomically with them.

Provider HTTP, RabbitMQ publish and object-storage calls happen after the database transaction commits. When an external effect must follow a domain write, commit an outbox row in the same transaction and let a worker perform the external call outside that transaction. The worker records delivery success/failure in a separate short transaction.

Do not set a global isolation level above PostgreSQL `READ COMMITTED`. A use case that genuinely requires stronger isolation must declare it at that transaction boundary, document the invariant that requires it and include deterministic retry/concurrency tests. `SERIALIZABLE` failures (`SQLSTATE 40001`) may only be retried with a bounded policy around an idempotent command.

### Workflow policy and command boundary (USI-101)

`workflow.CaseTransitionPolicy` owns the frozen transition matrix and derives action
availability from the same eligibility rules used for execution. It is a pure
policy: decisions contain the next state and the required effects; provider I/O,
message delivery, vote storage, SLA and audit effects remain in their dedicated
command handlers. Ask remains owned until provider `SENT`; terminal inbound
activity requests a linked successor. An explicit administrative undo and intake serialize on the same provider context.

`CaseWorkflowTransactions.execute` is an internal application boundary for
human commands. It locks the Case, rejects an outdated version with the existing
`CONFLICT` problem, loads trusted actor/vote/target facts inside that transaction,
applies the policy, and writes state/timestamps/version. The required effect
callback must persist every effect in that same transaction; a failure rolls back
both state and effects. Callbacks must never make provider/network calls. Browser
payloads must not supply policy facts such as permissions or effective vote weight.
Dedicated retryable endpoints must additionally use the existing idempotency
executor. This foundation exposes no generic HTTP status setter or new endpoint.
Individual command endpoints/effects and frontend wiring remain in their owning
E09 tickets; they must consume this policy rather than duplicate its decisions.

### 4.2 Single-row command races

Prefer one atomic conditional statement over read-then-write locking for claim-like state transitions. The predicate contains every state/ownership condition that makes the command legal and the update returns the changed row, for example:

```sql
UPDATE cases
SET owner_user_id = :user_id,
    status = 'VERIFICATION',
    claimed_at = CURRENT_TIMESTAMP,
    updated_at = CURRENT_TIMESTAMP
WHERE id = :case_id
  AND owner_user_id IS NULL
  AND status IN ('NEW', 'PARTIALLY_IGNORED')
RETURNING id, owner_user_id, status, claimed_at, updated_at;
```

Exactly one concurrent caller can win. Zero returned rows means the caller lost the race or the precondition is no longer true: refetch authoritative state and return HTTP `409` using the stable conflict problem contract (`CONFLICT` until an owning workflow ticket defines a more specific stable code). Never convert a lost race into last-write-wins and never blindly retry a business command that changed eligibility.

Use explicit row locks only when one atomic statement cannot protect a multi-row invariant. Lock the smallest possible row set in a deterministic order and keep the transaction free of provider/network calls.

### 4.3 Durable scheduler and worker claims

Workers that claim due rows use `FOR UPDATE SKIP LOCKED` at `READ COMMITTED` so multiple workers can make progress without waiting on the same row. Selection has a deterministic tie-breaker and the claimed state is persisted before any external effect. A representative batch claim is:

```sql
WITH picked AS (
    SELECT id
    FROM outbox_events
    WHERE status = :ready_status
      AND next_attempt_at <= CURRENT_TIMESTAMP
    ORDER BY next_attempt_at, id
    FOR UPDATE SKIP LOCKED
    LIMIT :batch_size
)
UPDATE outbox_events AS event
SET status = :claimed_status
FROM picked
WHERE event.id = picked.id
RETURNING event.*;
```

The concrete ready/claimed states belong to the outbox implementation ticket; the invariant here is atomic, non-blocking ownership of a due row before external I/O. Commit the claim promptly. Publishing to RabbitMQ/provider HTTP happens after commit; completion/retry metadata is persisted in a later transaction. Crash recovery relies on durable status/attempt timestamps and idempotent effects, not on holding a database lock during I/O.

Delivered (`PUBLISHED`) outbox rows are removed 7 days after delivery (`OutboxCleanup`, hourly); undelivered rows are never removed. Periodic discovery emits `application.settings_changed` only for a real change, not for its leases and timestamps (V85).

### 4.4 Isolation policy by use case

| Use case | Isolation / locking | Conflict/retry rule |
| --- | --- | --- |
| Normal CRUD and projections | `READ COMMITTED` | No implicit retry of business commands |
| Claim or single-row state command | `READ COMMITTED` + atomic conditional `UPDATE ... RETURNING` | zero rows -> refetch + stable `409` |
| Multi-row invariant | `READ COMMITTED` + targeted row locks in deterministic order | conflict handled by owning command |
| Due scheduler/outbox worker | `READ COMMITTED` + `FOR UPDATE SKIP LOCKED` | another worker owning a row is normal, not an error |
| Proven invariant impossible to protect above | explicitly scoped `SERIALIZABLE` only | bounded retry on `40001`, only for idempotent work |

Do not use a global `REPEATABLE READ`/`SERIALIZABLE` setting as a substitute for modeling the race at the query/transaction boundary.

### 4.5 Query-shaped indexes

The migration that introduces a table owns the indexes required by its concurrency/query pattern. Do not create placeholder production tables or indexes ahead of the owning domain ticket. At minimum, later migrations must provide query-shaped indexes equivalent to:

- unowned claim candidates: leading status/eligibility fields plus stable `id`, normally with a partial predicate for `owner_user_id IS NULL`;
- due timers: due timestamp followed by stable `id`, with status/active predicates matching the worker query;
- outbox polling: `(status, next_attempt_at, id)` (or an equivalent partial index over unpublished/due rows) matching the exact `SKIP LOCKED` predicate and order.

Index names, UNIQUE constraints and CHECK constraints are explicit in the owning Flyway migration. Concurrency tests must run against PostgreSQL/Testcontainers and must not depend on sleeps for correctness.

## 5. Realtime

Business commit -> transactional outbox -> RabbitMQ -> WebSocket/STOMP. Semantics are at-least-once and duplicate/out-of-order safe. DB/refetch is source of truth; WebSocket is a signal, not durable event store.

Application-wide projections use database-triggered outbox hints so administrative commands and discovery/resync workers share commit semantics. Authenticated user queues carry minimal hints with recipient checks at delivery. The explicit frontend event-to-query mapping batches invalidations and reconciles active scopes after reconnect. Overlapping scopes coalesce by actual query identity. An in-flight request completes without cancellation, followed by one refetch if newer hints dirtied that snapshot, including initial loads. See [routing contract](../apps/api/openapi/v1/realtime-events.md).

Channel discovery name changes write minimal `case.updated` hints for existing Cases referencing that channel in the discovery transaction. Unchanged discovery emits no rename hint. Inbox/detail refetches join the latest channel name without changing Case activity, customer mapping or provider identity.

Heartbeat10s, dead connection about30s. Reconnect roughly1/2/5/10/30s + jitter, followed by bounded list/counter/current-Case/message resync.

Personal unread/Snooze events use backend-controlled user destinations; clients cannot subscribe to arbitrary user IDs.

Interactive statistics retain the canonical historical SLA projection through a bounded one-row-per-Case lookup. This avoids cold-catalog singleton join estimates triggering expensive PostgreSQL JIT compilation without changing metrics or server settings. Selecting a Case retains its existing `caseId` permalink on reload; it does not select another active Case when queue ordering changes.

## 6. Provider adapters

Adapters own authentication/signature mechanics, provider IDs, payload normalization, current vendor API calls/rate limits and provider-specific attachment access. They **do not** own Case workflow, authorization, SLA, read state, retention or audit semantics.

Frozen provider scope:
- Slack public/private/Connect channels, no DM/group DM;
- Teams standard channels + group chats, no private/shared;
- Telegram private chats/groups/supergroups/topics, no broadcast channels.

Exact SDK/API patch details are technical choices based on current official vendor documentation and must not expand product scope.

Telegram account mode runs the pinned TDLib JSON library in a local child process with private stdio and a single file lock per encrypted account session. Authorization and discovery stay in the provider adapter. Approved updates reuse the transactional inbox and shared Case commands. Outbound text and files use durable confirmation checkpoints per provider part and the normal Message delivery worker.

Teams attachment enrichment commits a durable per-message job with the inbound
message, then performs provider/object-store/scanner I/O outside DB transactions.
Provider-owned tables checkpoint file transfers and actual asynchronous HTTP 202
acceptance. They do not introduce a second workflow or SLA engine: accepted outbound
messages finalize through the shared delivery service. Storage is configured per
context and restricted to explicitly approved selected sites; see [INTEGRATIONS.md](INTEGRATIONS.md#teams-attachment-transfer-owner-approved-2026-11-19).

## 7. Security and secrets boundary

Backend rechecks session, role/permission, active account, workflow state and ownership. Browser visibility is never authorization. Provider/customer content is untrusted and sanitized.

Development uses dummy/dev env values and `.env.example`. Production uses runtime secret injection/deployment store and DB stores secret references rather than provider-secret plaintext. Codex/CI never receive production secrets or production DB/storage access.

## 8. Single tenancy

Each customer has separate deployment, PostgreSQL DB, object storage, secrets and config using one shared codebase. Runtime v1 has no `tenant_id`, tenant selector or cross-tenant API.

## 9. Deployment baseline

Initial production baseline is a dedicated EU Linux VM (recommended first provider Hetzner Cloud), Ubuntu24.04 LTS, Caddy, Docker/Compose and immutable GHCR digest. Initial benchmark 8vCPU/32GiB/NVMe; validated performance tests determine actual safe sizing.

The operator updates the test server (DEC-STAGING-SERVER-001). Production cutover requires protected human approval; Codex does not receive production credentials.

## 10. Source hierarchy

For implementation precedence use `AGENTS.md`: current Jira + later final overrides -> `PRODUCT_CONTRACT.md` -> `decision-registry.yaml` -> canonical area docs -> older historical/current-state docs -> code fixtures only where non-conflicting.

Slack Message edits/deletes are applied to the original persisted identity under targeted Case/Message row locks. The same transaction writes sanitized provider audit metadata and a `message.updated` outbox event. The existing per-Case realtime consumer routes that event without content; clients refetch authoritative history. Mutation processing never calls Case creation or provider HTTP.

## Interface and bulk orchestration (owner request, 2026-11-10)

The UI -> query hooks -> registry -> typed repositories -> API adapter boundary also owns bulk commands. OpenAPI defines a bounded explicit-ID request; backend workflow orchestration reuses existing commands and idempotency, with one transaction/Case row lock/result per item and no provider HTTP in transactions. The client enumerates selections and sends bounded batches sequentially. Request-local i18next providers and feature catalogs handle interface language without new routing/authentication boundaries. See [UX_BULK_I18N.md](UX_BULK_I18N.md).

Internal Direct Messages use dedicated Messaging tables and a recipient-scoped STOMP queue. The authenticated REST API is authoritative, and reconnect invalidates private projections. See [DIRECT_MESSAGES.md](DIRECT_MESSAGES.md).

## Durable provider history recovery

`HistoryRecoveryWorker` claims PostgreSQL tasks with `FOR UPDATE SKIP LOCKED` and a per-claim fencing token. Each claim reads one provider page outside the transaction, then atomically writes durable inbound deliveries, provenance, discovered thread tasks and the continuation checkpoint. The normal inbound processor owns Case/Message/unread/SLA and attachment enrichment; no parallel workflow implementation exists. Settings and schedule deadlines live in PostgreSQL; overdue schedules use current time/window, and unfinished scans retain their original range. Inbound event recovery metadata is server-owned and never accepted from webhook JSON. See [HISTORY_RECOVERY.md](HISTORY_RECOVERY.md).

## Durable provider connection discovery

Integration-owned ports define connection configuration, runtime readiness and discovery claims. Provider adapters implement them without an integration-to-provider module dependency. PostgreSQL stores per-integration discovery settings, cooldowns and leased requests; SKIP LOCKED claims and conditional lease tokens fence stale snapshots. A singleton Teams binding protects the selected team. Channel snapshot publication preserves customer/ignored settings and merges provider metadata. Webhooks and discovery share the normal durable inbox/message/attachment/SLA pipeline. See [provider onboarding](PROVIDER_ONBOARDING.md).

## Personal inbox modes (owner decision, 2026-11-27)

Inbox mode is a sparse `user_inbox_preferences` row keyed by authenticated account. GET/PUT `/api/v1/users/me/inbox-preferences` uses the existing session and CSRF controls. Missing rows project Unified. V58 writes commit-bound `application.preferences_changed` hints through the existing outbox; only the affected account receives them on `/user/queue/application`. Reconnect reconciles `inbox-preferences` alongside the other scopes. Query keys include provider and filters. Inactive platform counts reuse GET Cases with `limit=1`; full pages remain provider-scoped. Drafts live in an account-keyed authenticated-shell memory store. See [INBOX_PREFERENCES.md](INBOX_PREFERENCES.md).

The resolved-read batch API retains its global default and accepts an optional provider filter. Provider-scoped requests include that scope in their idempotency fingerprint; existing global fingerprints remain valid.

## Durable outbound mutations

Message mutations reuse authenticated REST, the transactional outbox, Rabbit workers and targeted message.updated/case.updated realtime hints. Separate per-message revisions serialize edits/deletes without changing delivery checkpoints or Case workflow versions. Provider HTTP remains outside database transactions; ambiguous outcomes block replay. V59 is additive and preserves N-1 delivery behavior. [Design](OUTBOUND_MESSAGE_MUTATIONS.md).


## Teams conversation modes — owner request 2026-11-29

Teams mode resolution lives behind the channel domain boundary. Intake/reopen use integration SHARE and channel UPDATE locks; mode administration uses integration UPDATE and locks all affected inherited channels before changing the default. V60 adds a nullable Case routing snapshot and an active channel-mode unique index. Outbound reads that snapshot and preserves actual Connector mutation receipts. Roll out the compatibility writer before exposing mode controls; never enable channel mode with pre-compatibility writers still running. See [the mode and rollout contract](TEAMS_CONVERSATION_MODES.md).

## Saved replies module (DEC-SAVED-REPLIES-001)

`replies` is a Spring Modulith module with its own `saved_replies` table. It reads the active business-hours schedule through the `sla` module's published catalog and writes team-reply changes to the audit store. It does not send messages: the composer inserts text into the ordinary reply path, which sends `MARKDOWN` only for a formatted reply to Slack or Teams and `PLAIN_TEXT` otherwise.
