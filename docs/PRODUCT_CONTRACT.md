# HDInbox - Product Contract

**Status:** FROZEN for v1  
**Primary authority:** Jira USI-5 (E00) and later approved freeze/override comments

This document is normative. Words such as **must**, **must not**, **only**, **always** and **never** describe product requirements, not suggestions.

## 1. V1 scope and tenancy

1. V1 supports **Slack, Microsoft Teams and Telegram**.
2. AI assistance and translation are optional, off by default and owner-approved under DEC-AI-GEMINI-001 and DEC-TRANSLATION-001 (see the section below); no other AI functionality is in v1. The e-mail support channel is owner-approved under DEC-EMAIL-CHANNEL-001, and WhatsApp and Discord under DEC-WHATSAPP-CHANNEL-001 and DEC-DISCORD-CHANNEL-001 (see the sections below). Outgoing system e-mail (account and notification messages) is owner-approved under DEC-SYSTEM-MAIL-001 and is not a support channel.
3. Every customer has a separate deployment, PostgreSQL database, object storage, secrets and configuration.
4. Runtime tables do not use a `tenant_id` in v1 and the application exposes no cross-tenant API or tenant selector.
5. The codebase must remain shared: no customer-specific code forks.

## 2. Roles and permissions

Roles are exactly `USER`, `CUSTOM`, `ADMIN` and `SUPERADMIN` (DEC-ROLES-001, 2026-12-30). See [PERMISSION_MATRIX.md](PERMISSION_MATRIX.md).

The granular permission catalog is exactly:

- `manage_users`
- `manage_integrations`
- `manage_sla`
- `manage_schedule`
- `manage_notifications`
- `view_global_statistics`
- `reassign_cases`
- `force_resolve`
- `view_audit`

Rules:

- Administrative capability requires the relevant permission. `ADMIN` and `SUPERADMIN` always hold all of them, `CUSTOM` holds the ticked ones and never `manage_users`, `USER` holds none.
- `USER` plus an admin permission does not grant an admin capability.
- General settings are ADMIN-only and do not introduce another permission.
- New ADMIN accounts receive the complete current permission set by default; an ADMIN with `manage_users` may later reduce it.
- The deployment must always retain at least one active ADMIN with `manage_users`.
- Self-promotion and self-grant of a missing permission are forbidden.

## 3. Authentication contract

- Primary v1 authentication is local e-mail/password.
- Session state is server-side using Spring Session JDBC.
- Cookie name: `USI_SESSION`; `HttpOnly`; `Secure` in staging/production; `SameSite=Lax`; `Path=/`.
- Idle session timeout: 12 hours. No remember-me in v1.
- CSRF protection is mandatory for authenticated state-changing browser requests.
- User e-mail is trimmed, lower-cased before persistence and uniquely constrained in normalized form.
- Password hashing uses Argon2id. Password length is 12-128 Unicode characters. No forced composition rules, periodic rotation or security questions.
- Login failures are generic. Hash parameters are rehashed on successful login when they become outdated.
- Invitation tokens use at least 256 bits of CSPRNG entropy, are stored only as a hash, expire after 24 hours, are one-time-use, and a new invitation invalidates older active invitations for that user.
- Password reset tokens use at least 256 bits of CSPRNG entropy, are stored only as a hash, expire after 5 minutes (DEC-PASSWORD-RESET-001), and a successful reset invalidates all reset tokens and all sessions for that user.
- The first administrator is created by a controlled local/server bootstrap command, not a public endpoint. It only works when no active ADMIN exists; the password must not be placed on the command line or in logs.
- Future OIDC/SSO, if introduced, maps to the same canonical user/session model and must not grant permissions from untrusted identity-provider claims by default.

## 4. Canonical Case state machine

The legacy storage and v1 mutation contracts use the following Case statuses.

`NEW`, `VERIFICATION`, `WAITING_FOR_CUSTOMER`, `PARTIALLY_IGNORED`, `IGNORED`, `RESOLVED`.

Core invariants:

- `VERIFICATION` requires an active owner. `WAITING_FOR_CUSTOMER` retains the owner after a delivered public reply.
- `NEW` and `PARTIALLY_IGNORED` are unassigned. Historical waiting rows can be unassigned.
- `IGNORED` is terminal and has no owner.
- `RESOLVED` is terminal and preserves the last owner if there was one; a force-resolve from an unassigned state leaves owner `null`.
- A customer message after terminal closure uses the active generation or creates one linked Case. An explicit administrative undo may reopen `RESOLVED`. Ignore freezes that generation.
- Workflow state changes are performed through dedicated commands, never a generic `PATCH status`.

The v1 Case projection exposes `NEW`, `OPEN`, `WAITING_ON_CUSTOMER` and `RESOLVED`. Existing v1 commands and the legacy `status` field retain the operational representation above for compatibility. `VERIFICATION` projects as `OPEN`, `WAITING_FOR_CUSTOMER` as `WAITING_ON_CUSTOMER` (displayed as **ASKED** in English and **Oczekuje na klienta** in Polish), and `PARTIALLY_IGNORED` as `NEW` with its vote score. Terminal Ignore projects as `RESOLVED` and has `closureReason: IGNORED`. Simplified inbox views exclude waiting from Unassigned and provide an Archive filter. Statistics group by the simplified state and preserve distinct resolved and ignored totals.

Human-readable Case references are immutable sequential references such as `CASE-00000001`; UUID remains the technical primary identifier.

## 5. Claim, reply, assignment and resolution

- There is no automatic assignment in v1.
- A successful Claim moves an eligible unowned active Case to `VERIFICATION` and sets the current user as owner. An eligible user can explicitly claim a historical unassigned waiting Case from its detail, which clears its deadline and resumes any waiting pause.
- Public replies and internal notes are available to the eligible current owner in `VERIFICATION` and `WAITING_FOR_CUSTOMER`.
- A normal Resolve is available only to the current owner in `VERIFICATION` and `WAITING_FOR_CUSTOMER`.
- `resolution_category` is optional. If provided in v1 it is a controlled code from `SOLVED`, `NO_ACTION_REQUIRED`, `DUPLICATE`, `OTHER`; it is not free text.
- `ADMIN + reassign_cases` may assign an eligible user to `NEW` or `PARTIALLY_IGNORED`, or reassign `VERIFICATION`; the target user must be active and may not be a lifetime ignore voter for that Case. Result: `VERIFICATION` with the target owner.
- Admin unassign moves `VERIFICATION` to `NEW`, clears the owner and retains ownership history in audit.
- `ADMIN + force_resolve` may force-resolve any nonterminal status. The administrator is the audit actor and does not become owner merely by force-resolving.
- `ADMIN + force_resolve` may undo either ordinary or forced resolution. An existing active Case in the same provider context is returned as the target, with the original still archived. Otherwise the original Case returns to `NEW` without an owner, resumes the unclaimed clock from the undo and preserves the first response record and prior SLA in its audit history. The original resolution and undo are auditable.

## 6. Ignore voting

- Ignore threshold is fixed at **2 points** in v1.
- Default effective vote weight is 1.
- `ADMIN + manage_users` may grant temporary weight 2 with optional `valid_until`.
- A vote stores the effective weight as an immutable snapshot. Expiry affects only future votes.
- One active vote per user per Case.
- Repeating Ignore while the same user already has an active vote is idempotent success and never adds points twice.
- Below threshold -> `PARTIALLY_IGNORED`; reaching threshold -> terminal `IGNORED`.
- Claim by another user and a new customer message before threshold deactivate active partial votes while preserving history.
- A user whose vote was reset may vote again.
- **Lifetime restriction:** a user who ever successfully cast an Ignore vote in a Case may never Claim or Reply in that same Case, even after the vote was reset.

## 7. Public replies and waiting

- Provider-confirmed public delivery enters owned WAITING_FOR_CUSTOMER from VERIFICATION. The Case version, ownership and intervening customer activity determine whether confirmation is current.
- A current confirmation begins or restarts the customer-follow-up deadline, default 24 elapsed hours. Further successful replies preserve the status and owner. Queued messages, failures and stale confirmations leave the active deadline intact.
- A new durable customer message replaces the follow-up deadline with a support-response deadline. Owned waiting returns to OPEN with its owner. Historical unassigned waiting returns to NEW. The existing pause and resume bookkeeping continues to feed historical measures.
- Follow-up expiry generates an internal reminder and leaves the Case waiting. An eligible agent can still explicitly claim historical unassigned waiting.
- The deprecated POST /api/v1/cases/{caseId}/ask-customer queues a public reply using its compatibility request and idempotency scope. New replies use the configured waiting duration. Previously queued legacy intents can retain their persisted duration.

## 8. Snooze and read/unread

Snooze:

- Per-user, never a Case status.
- Any active USER/ADMIN who can view a nonterminal Case may snooze it; ownership is not required.
- Range: 1 minute to 30 days, using presets or a custom future time.
- Owner override, 2026-11-29: the minimum is one minute. Presets 1/5/15/30 minutes and one hour use elapsed time from server acceptance. A custom time is an absolute instant and is validated at acceptance.
- Owner override, 2026-12-03 (DEC-SNOOZE-BUSINESS-PRESETS-001): Tomorrow ends at the first business-hours opening on the next calendar day or later; Next week ends at the opening on the next Monday or later (a Monday click goes to the following Monday). The server resolves both from the active organisation business-hours calendar, its timezone and holiday exceptions at acceptance, and rejects the preset when no opening exists. The chosen preset stays selected in the dialog and is never shown as a custom time.
- Snooze marks the Case read for that user, does not alter owner/status, and does not pause SLA.
- Due time or manual cancel ends it. The viewer sees their own Snooze deadlines and recorded end events in Case history.
- New customer message wakes the user immediately.
- `RESOLVED`/`IGNORED` clears all snoozes for that Case.
- Claim by anyone clears existing snoozes to avoid stale reminders.

Read/unread:

- Read state is independent per user and implemented sparsely; the system must not create O(users x cases) state rows for every new Case.
- New users do not inherit the historic backlog as unread.
- New customer messages make the Case unread for every active user allowed to see it; customer edits also cause unread/activity update.
- Human outgoing, system/audit-only events and status-only changes do not make the Case unread for others.
- Opening a Case does not itself mark it read. The read cursor advances only after the frontend actually renders/sees content and acknowledges it.
- Batch marking resolved Cases read affects the current user only and requires confirmation.
- Read position uses stable message ordering/an opaque server cursor, never timestamp alone.
- Personal read/snooze state is private; v1 does not expose per-Case "who read this" to administrators.

## 9. Messages and delivery

- Conversation-visible message authorship is `CUSTOMER`, `SUPPORT` or `SYSTEM`.
- A Case may also contain a text-only internal note. Owner override, 2026-12-03 (DEC-NOTE-ANY-VIEWER-001): any eligible active USER or ADMIN with Case read access can add a note in any Case status, without claiming it. An eligible USER or ADMIN with Case read access can read notes, including in terminal Case history.
- A note records the authenticated author, their display name at creation and the server timestamp. It is stored within USI and does not enter provider delivery, public previews, customer unread state, waiting transitions or FRT/NRT. The dedicated command uses the standard Case-scoped idempotency window.
- Claim, resolve, reassign and internal provider events belong in Activity/audit, not fake chat messages.
- Supported body formats are `PLAIN_TEXT` and `MARKDOWN`. Provider rich content is normalized to safe text/Markdown. Raw executable HTML is never canonical content.
- Owner override, 2026-11-19: a trustworthy provider deletion marks the existing Message deleted without erasing its last accepted text, author, timestamps or attachment metadata/bytes. The feed presents a muted deleted marker alongside retained information; CLEAN attachment access remains subject to normal Case authorization. Stale edits cannot resurrect it. This does not exempt data from retention/purge or legal erasure. Previously erased text is not reconstructed automatically.
- A send command creates a durable local Message plus transactional outbox work; the external provider call is asynchronous.
- `SENT` means the provider accepted the message successfully and supplied its success/provider identifier where applicable.
- `DELIVERED` is used only when the provider supplies a trustworthy delivery acknowledgement. Otherwise `SENT` is the final successful state.
- Transient delivery errors: exponential backoff + jitter, honor `Retry-After`, maximum 8 attempts over 24 hours.
- Permanent errors become `FAILED` without endless automatic retry.
- Retry never creates a second logical customer-facing Message.
- Manual retry is available only for potentially repairable failures and reuses the same Message.

## 10. Attachments

- A public Case reply requires nonblank text, at least one `CLEAN` attachment, or both.
- Max 25 MiB per file, 10 files and 50 MiB total per logical message. A stricter provider limit wins.
- Case attachments support PNG, JPEG, GIF, WebP, AVIF, BMP, TIFF, HEIC/HEIF, PDF, plain text/CSV and validated Office OOXML (`docx`, `xlsx`, `pptx`). General archives, active markup and executable formats are blocked.
- The Case feed can display verified PNG, JPEG, GIF, WebP, AVIF and BMP raster images inline. TIFF and HEIC/HEIF use a download card. The preview and download endpoints require the same Case access and a `CLEAN` scan. Unsent drafts require current Case ownership.
- Executables, scripts and active HTML are blocked by default.
- Both declared and detected MIME are validated.
- Uploads are backend-managed streaming/two-phase uploads; the full file must not be buffered in application memory.
- Pending/orphan uploads are cleaned after 24 hours.
- Normal downloads go through an authorized backend endpoint. A signed URL may be used only as a later optimization after Case authorization and with maximum 5-minute TTL.
- Scan states include `PENDING`, `SCANNING`, `CLEAN`, `INFECTED` and `ERROR`. Only `CLEAN` may be sent, previewed or downloaded. There is no "allow anyway" path for `ERROR` or `INFECTED`.
- Filename is display metadata, max 255 characters; object storage keys are internal/random and never derived directly from filename.

## 11. Case visibility, search and ordering

- Every active USER and ADMIN can view every Case in the deployment. Ownership limits actions, not read access.
- Search v1 covers Case reference, Customer name, Channel name, provider conversation/thread identifiers and display labels.
- Owner override, 2026-12-03 (DEC-SEARCH-MESSAGE-BODY-001): search also matches non-deleted message bodies and internal notes, case-insensitively by substring, backed by trigram indexes. A matching Case returns the matched text as a snippet. A search also finds the searcher's own snoozed Cases; snooze remains private.
- Owner override, 2026-12-03 (DEC-CASE-ORDERING-UNREAD-001): default ordering prioritizes: SLA breached > SLA warning/follow-up due > unread NEW > remaining active work > waiting for customer > terminal. Within a bucket use nearest active operational deadline, then the latest message time (falling back to `last_activity_at`) descending, then `id` as deterministic tie-breaker. Quick View counters include the viewer's unread nonterminal total, which the navigation badge shows.

## 12. SLA and business time

Defaults, in business time:

- First human response (FRT): 15 business minutes by default.
- Next human response (NRT): 30 business minutes by default.
- Each response clock warns when 25% of its business target remains (11m 15s into the default FRT and 22m 30s into the default NRT).
- Unclaimed: warning 5 minutes, breach 15 minutes.
- In-progress: warning 30 minutes, breach 60 minutes.
- `pause_waiting=true` by default.

Rules:

- One active SLA policy per deployment, configured by `ADMIN + manage_sla`.
- A Case snapshots the SLA policy and business calendar at creation. Later SLA policy changes apply to new Cases only.
- Owner decision (2026-11-30, `DEC-SLA-OPEN-CALENDAR-001`): the organization business calendar is global. Saving weekly hours, the timezone or date exceptions applies the new calendar to every open Case from that moment. Business time already consumed is kept; whatever remains of an unexpired response, unclaimed or in-progress deadline is counted under the new calendar, so a paused clock starts and a running clock continues. Expired deadlines, completed responses, recorded breaches, historical measurements and closed Cases are not rewritten. A reopened Case continues under the active calendar, and open Cases still on an earlier calendar join it when the application starts.
- Historical FRT starts at the original provider timestamp and completes with the first provider-confirmed human reply. Historical NRT starts with the first durable customer message in each response cycle. Those anchors, completions, terminal outcomes and recorded breaches remain intact.
- The operational FRT starts with the first customer message. Every subsequent durable customer message resets the operational deadline, using FRT until the first human response and NRT thereafter. The first FRT uses the provider timestamp, bounded by durable intake. Subsequent starts use durable intake order and time. Recovered messages use durable ingestion time throughout.
- Successful, current provider delivery starts a wall-clock customer follow-up. The active SLA policy configures its elapsed minutes. Response deadlines use the Case policy and business calendar snapshot, including holidays and split overnight hours. Warnings start with 25% of the business target remaining.
- The inbox, SLA filter, count, conversation and details use the operational deadline. Due support responses are breaches. Due customer follow-ups appear in attention with their own state and never create a support breach. The server supplies the observation instant, signed remaining time and clipped UTC business windows for a shared client countdown.
- Owner clarification (2026-11-28): before an operational FRT/NRT deadline expires, the remaining countdown consumes only snapshotted business hours and pauses during closures. From the authoritative `dueAt` onward, the displayed overdue duration is elapsed wall time, including nights, weekends and holidays. An unexpired deadline does not accumulate lateness during a closure. This display rule does not change historical FRT/NRT/TTR business-time measurements, breach records or reminder eligibility. Customer follow-up remains an elapsed-time clock.
- Owner clarification (2026-11-30): countdowns show hours and minutes only; time left rounds up and lateness rounds down. The progress indicator advances continuously from millisecond values and stands still while its clock does.
- Each expired operational deadline generates one durable internal reminder per recipient. Route to the active eligible owner, or to eligible support users when the Case has no eligible owner. Delivery to the inbox notification bell uses authenticated, account-scoped reads. Public Case messages are never generated by deadline expiry.
- TTR reports elapsed time from Case creation to resolution and business working time minus accepted waiting pauses and closed periods between resolution and reopening. Historical records without a verifiable calendar preserve wall time and return an unknown working time.
- Unclaimed accumulates business time while active and unowned in `NEW`/`PARTIALLY_IGNORED`; Claim pauses it; later unassign/return from waiting resumes the accumulated time.
- In-progress accumulates business time in `VERIFICATION`; reassign does not reset it; unassign/WAITING pauses; later Claim resumes accumulated time.
- Operational deadline history retains earlier breaches when another message restarts the active countdown. Legacy aging metrics keep their existing reporting and notifications.
- Terminal states end active SLA timers.
- Terminal Cases have a neutral presentation. Prior breaches remain visible in historical details and reports.

## 13. Business hours and Out of Office

- One IANA organization timezone per deployment. Bootstrap default is UTC; production configuration must explicitly choose the intended timezone.
- Default weekly schedule is Monday-Friday 09:00-17:00 in organization timezone. OOO is OFF by default.
- Multiple disjoint intervals per day are supported.
- Closed days have no intervals. All day uses `00:00–24:00`, with an exclusive
  next-local-midnight end; the final minute is included. Seven All day days
  configure 24/7. Optional breaks and date exceptions retain their precedence.
- Overnight hours are represented as two ranges across adjacent days.
- A date-specific exception entirely overrides the weekly schedule for that date.
- Active weekly configuration must contain at least one opening interval. If corrupted configuration yields no future opening, return/report `NO_FUTURE_OPENING`; never invent a date.
- Calculations are timezone-aware and DST-safe.
- One continuous closed interval maps to one `closure_key`; a lunch break may therefore be a separate closure.
- OOO can be sent at most once per Case per closure period, is retry-safe, includes derived next opening when known and does not count as first human response.
- OOO templates allow only safe predefined variables and no executable HTML or arbitrary expression language.

## 14. Notifications and escalations

- No external notification destination/rule is enabled by default.
- Notification metadata may include Case ref, customer, provider/channel, SLA/state/age and a deep link. Full customer message body and attachment content are not sent to escalation channels by default.
- Business-intent deduplication key is `(sourceEventId, ruleId, destinationId)`.
- Transient delivery follows `Retry-After` plus exponential backoff/jitter, max 8 attempts/24h; permanent failures go to failure/DLQ state.
- DLQ/manual replay requires `ADMIN + manage_notifications` and may not duplicate an already successful delivery.
- Test notifications are marked TEST, audited, and create no Case/SLA/analytics business event.
- Pending SLA warning/checking reminder is suppressed if the Case is terminal before the first send; actual breach/too-long notification is still delivered once as a historical incident.
- Personal Snooze reminders are user-scoped/in-app, not broadcast to shared escalation channels by default.
- Before every external send/retry, the rule and destination enabled flags are rechecked. If disabled, the pending delivery becomes canceled/suppressed; re-enabling later does not resurrect it automatically.

## 15. Statistics and admin current work

- Global/team statistics: `ADMIN + view_global_statistics`.
- Every active USER may view only their own statistics without the global-statistics permission.
- `createdCases` uses Case creation date; each linked post-terminal Case counts as a new Case.
- `resolvedCases` counts only `RESOLVED`; `IGNORED` is separate.
- First-response duration uses business time creation -> first successful human `SENT`; no-response Cases are not averaged as zero and remain pending/breached.
- Resolution exposes gross elapsed and business/support time; main UI average is business time honoring waiting-pause policy.
- Per-user attribution: first response -> sender; normal Resolve -> resolving owner; Claim -> only real Claim action; admin assign/reassign is not a Claim.
- Force resolve is flagged `forced=true` and excluded by default from normal agent-performance resolution metrics.
- Duration analytics expose at least count, average, p50, p90, p95.
- Statistics default range: last 30 days; maximum interactive range: 366 days.
- No-data results are null/empty, never synthetic 0ms or 100%.

### Response SLA on the Statistics dashboard

- The first-response chart, breach count, and customer attainment use the same Case-creation cohort and original FRT deadlines. A successful first reply at or before its deadline is on time. A late reply, an unanswered original deadline that has elapsed, or closure without a reply at or after the deadline is a missed deadline. Pending deadlines, unresolved measurement data, and closure before the deadline are excluded from the attainment denominator.
- Historical response breaches count unique Cases with recorded FRT or NRT breaches, including operational support breaches preserved after a deadline restart. Cases with a recorded NRT breach are a subset and count once even across several cycles. Legacy unclaimed/in-progress classifications are not response outcomes.
- Currently overdue support responses and customer follow-ups due show separate active Case counts at the latest server observation. Both respect the selected Case-creation cohort and filters. Only historical cohort metrics are compared to the preceding range of the same length. Customer follow-ups never count as support breaches.
- Dashboard reporting dates use the organization's active IANA timezone. Presets and comparison ranges use reporting dates, and SLA calculations continue to honor each Case's original policy snapshot. The owner filter selects the current Case owner; user first-response results are attributed to the confirmed reply author within the visible cohort. Unanswered Cases and replies without an identifiable author are not attributed to an individual.

Admin current work:

- Lives in `/statistics` as ADMIN-only tab/section **Aktualna praca**; no separate top-level `/current-cases` navigation item.
- Backend: `GET /api/v1/admin/current-cases`.
- Includes all nonterminal statuses: `NEW`, `VERIFICATION`, `WAITING_FOR_CUSTOMER`, `PARTIALLY_IGNORED`.
- Read access requires ADMIN only, not `view_global_statistics`.
- Reassign/unassign still requires `ADMIN + reassign_cases`; force-resolve still requires `ADMIN + force_resolve`.

## 16. Integrations - common contract

- One active integration per `(provider, workspace_external_id)` in a deployment.
- Configuration status is separate from health: `CONFIGURING|ENABLED|DISABLED` vs `UNKNOWN|HEALTHY|DEGRADED|UNAVAILABLE`.
- `DISABLED` preserves historical data; inbound may be authenticated/deduped for technical accounting but creates no Case/Message/SLA; outbound is not delivered.
- Slack intake override approved by the user on 2026-11-09: reconcile authorized bot channel membership automatically; active supported Slack channels without a Customer mapping create visible Cases with a null customer ("Nie przypisano"). Never guess a customer.
- Channel discovery does not hard-delete missing channels; it marks them inactive, and rediscovery reactivates the same identity.
- `channel.ignored=true` is scoped to that Channel record. Future inbound events for it are still authenticated and deduplicated, recorded with technical outcome `IGNORED_BY_CHANNEL`, but create **no Case, Message, SLA or read-state side effect**. Existing Cases/messages are never rewritten by toggling the flag. Because no Message is created, an ignored-channel inbound is not shown as ordinary conversation content in the inbox.
- Manual test-connection timeout is 10 seconds and may update health/sanitized error, never silently enable/disable integration.
- Provider callbacks and delivery operations must be idempotent and concurrency-safe.

### Owner-approved history recovery (2026-11-20)

Slack and Teams integrations offer opt-in recovery in Settings → Integrations. Existing integrations default to disabled. ADMIN with `manage_integrations` may independently enable automatic recovery and configure its interval/history window, or run manual recovery from a selected sent date or from all API-accessible history. This explicitly supersedes the former bounded Slack-only recovery restriction; connecting an integration still does not automatically import history.

Both modes scan active monitored contexts under existing access/mapping rules, including replies sent inside the requested window to older roots. Older roots may be read as context without creating out-of-window business Messages. Results enter the existing Case/unread/attachment pipeline as pages arrive. Provider identity is identical to live intake: a concurrent webhook, rescan or restarted task creates one Message, one Case association and one applicable SLA effect. Already received normal Messages retain provenance and SLA.

Persist `manual|automatic` recovery source, original provider sent time and durable addition time. Display the orange “Pominięta wiadomość · odzyskana przez resync” label. For both modes, new applicable FRT/NRT clocks start at durable insertion into the Case, using existing business hours and cycle rules. Duplicate imports preserve active deadlines and historical cycles. Original sent time remains the conversation timestamp.

Backend scheduling/checkpoints survive restarts. Owner decision, 2026-12-18 (DEC-RECOVERY-CATCH-UP-001): with automatic recovery enabled, each monitored channel catches up by itself from its last successful synchronization. The progress point is the persisted upper boundary (`until`) of the latest automatic scan whose pages, replies and recovered events were all processed; it is neither the completion time nor the last run time, and manual scans never move it. The range starts 5 minutes before that point, or at the configured window when that is wider; without a progress point the configured window applies. It never reaches before recorded monitoring start or before a channel or integration was deliberately re-enabled, and turning recovery or automatic recovery off discards earlier progress points. An in-flight run resumes its captured range, then the backlog follows. Per-channel progress includes scanned/added/pending counts and sanitized reasons for incomplete recovery. API permission failures are visible, never silently reported as complete. No production/sandbox credentials or permission grants are authorized by this product change.

## 17. Retention and legal hold

Per deployment defaults and configuration ranges:

- messages: 730 days, range 30-3650; purge content/PII while retaining a sanitized tombstone/reference where required for integrity.
- inbound provider events: 30 days, range 7-365; hard delete.
- audit events: 2555 days, range 365-3650; controlled hard delete.
- attachment binaries: 730 days, range 30-3650; hard-delete binary and retain only sanitized tombstone metadata when needed.
- backup retention: 35 days, range 7-90; data removed from runtime may remain only until natural backup expiry.

Legal hold is deployment-level operations configuration in v1. It pauses purge and is audited. Per-Case/per-user legal hold is outside v1. After restore, retention/purge must be re-applied before normal service resumes.

## 18. Product boundaries that require human approval to change

Agents must stop and request a human only for a real contract change, including:

- expanding v1 product scope;
- changing the fundamental workflow/state machine;
- adding/changing roles or the permission catalog;
- introducing a new security boundary;
- changing destructive data semantics outside the frozen retention contract;
- introducing a paid third-party service/customer financial commitment;
- using production credentials or executing high-risk production actions;
- pricing/customer commercial commitments;
- legal/compliance requirements not already frozen.

Everything else that is a technically equivalent implementation under this contract is delegated.

## Owner-authorized interface extension (2026-11-10, updated 2026-11-12)

Polish/English interface preferences, bounded bulk Claim/Assign/Resolve/Ignore using existing individual rules, and the eight UX corrections are specified in [UX_BULK_I18N.md](UX_BULK_I18N.md). English is the default. Authenticated users can select Polish independently on each browser. This explicit owner extension changes no CaseStatus, permission, individual workflow rule, provider scope or production authority.

## Owner-authorized private messaging extension (2026-11-12)

Active users can exchange private one-to-one text messages with other active users in the same deployment. Only the two participants can read the conversation or receive its realtime hints. Administrators have the same participant-only access. Account deactivation preserves history for the other participant. Direct Messages are internal to USI and use no provider channels or Case workflow. See [DIRECT_MESSAGES.md](DIRECT_MESSAGES.md).

## Owner-approved provider onboarding (2026-11-20)

Settings → Integrations supports Slack and Teams create/edit, public callback copy, readiness, test and explicit enable. Provider credentials stay in the server secret store. Automatic channel discovery is on for new connections; existing installations preserve their effective setting and individual channel mappings/ignored choices.

Each instance selects exactly one Teams team. Its Graph GUID (`groupId` from a team link) is the authorization boundary before durable inbound activity insertion. The opaque Bot Framework team ID is resolved to `aadGroupId` using authenticated team details when necessary. Tenant membership alone is insufficient. New installation packages use team scope only and RSC `ChannelMessage.Read.Group` plus `ChannelSettings.Read.Group`. This owner request supersedes the earlier group-chat intake scope for this deployment profile; historical conversation data and the old development package remain available.

Initial and periodic Graph reconciliation plus `channelCreated` hints discover standard channels of that team. New channels inherit the chosen default customer and monitoring; existing channel settings survive discovery. Slack membership discovery supports an unassigned customer. A first message preceding discovery is durably retried through the normal pipeline. See [provider onboarding](PROVIDER_ONBOARDING.md).

## Owner-approved Case inbox titles (2026-11-27)

Case card primary titles use the actual provider channel, topic or conversation name for mapped and unmapped Cases. Slack channel names have one leading `#`. A genuinely missing name uses the localized “Channel name unavailable” / “Nazwa kanału niedostępna” fallback. Long names keep the existing truncation and expose the full title. Customer mappings remain visible in Case details and retain existing search and analytics semantics. Discovery renames retain channel/provider/Case identity and publish durable Case refresh hints through the existing outbox and authenticated realtime transport.

## Owner-approved inbox modes (2026-11-27)

Every authenticated account can choose **Unified inbox** (default) or **Separate by platform** in personal Inbox preferences. This personal setting is available to USER and ADMIN without granting administrative settings access, and persists server-side across sessions/devices. Changes apply immediately and synchronize only to that account's other sessions.

Unified mode retains the combined inbox and advanced filters. Separate mode shows configured platforms dynamically, including disabled integrations with historical Cases. The selected platform is the authoritative REST provider filter for queue results, Quick View counters, unread/SLA attention, search, ordering, pagination and bulk matching. Incompatible advanced provider filters are hidden. Platform changes clear selection and conversation action targets; changing the inbox mode retains the current Case and its actual provider. Both scope changes clear bulk selections and scoped bulk dialogs. Account-scoped in-memory Case drafts retain text, notes, Files and retry identities. Inactive-platform realtime hints refresh bounded server counters without mixing Case pages. Grouping, ownership, SLA and provider semantics are unchanged. Details: [INBOX_PREFERENCES.md](INBOX_PREFERENCES.md).

## Owner-approved outbound mutations, 2026-11-28

Active authors can edit/delete eligible delivered Slack/Teams support messages with provider confirmation, durable idempotency and retained history. Backend authorization and capability projections govern actions; no new permission or workflow/SLA effects. Missing Teams activity IDs and incomplete multi-resource deletion remain accurately unavailable. See [Outbound message mutations](OUTBOUND_MESSAGE_MUTATIONS.md).

## Owner-approved Telegram account integration, 2026-11-30

The approved target adds the option of connecting an existing Telegram account through an official user session as an additional integration mode. Bot API integrations retain their existing webhook authentication. The account connection requires explicit owner consent to Telegram's account access and must support protected server-held session persistence, reconnect, reauthorization and revocation. Administration requires both ADMIN and manage_integrations.

Discovery retains only configuration metadata. Account onboarding discovers available chats while business ingestion is paused. Newly discovered Telegram conversations default to Ignored. An administrator must enable monitoring for each selected conversation. Discovery preserves the monitoring configuration of known conversations. Only active conversations mapped to a customer and allowed by current configuration can produce business effects. Monitoring uses the existing channel configuration and stops business processing immediately on disable. It never imports earlier messages on enable. Unmonitored content and attachments must be dropped before durable storage. The existing per-chat and per-topic Case grouping, provider-neutral workflow and self-message exclusion apply. Secret chats, self-deleting content and broadcast channels are excluded.

## Owner-approved operational integration, 2026-11-29

Jira and external lease/heartbeat attestations do not block owner-approved staging integration. Exact-revision owner authorization, complete push and PR CI, strict main protection, concurrency/race checks and deployment gates remain required. Product semantics and production release acceptance are unchanged. [Operational contract](ORCHESTRATOR_CONTRACT.md).


## Teams conversation modes — owner request 2026-11-29

Teams standard channels support Thread-based (unchanged default) or opt-in Channel-based: one active Case across all roots/replies, top-level support posts, terminal-generation linking and no delayed-event reopen. Integration default and per-channel inheritance/override are protected administrative settings. Existing history is never merged. This owner-approved request supersedes the former mandatory root-only standard-channel grouping. Selected-team scope, permissions, Slack and SLA semantics remain unchanged. See [the mode and rollout contract](TEAMS_CONVERSATION_MODES.md).

## Owner-approved interface redesign and personalization (2026-11-30)

The owner's design handoff replaces the earlier visual baseline. Every authenticated account can choose Violet Aura or Azure Precision, each in light or dark, under Settings → Personalization; the choice is stored per account and defaults to Violet Aura dark, preserving explicit earlier light/dark choices. Settings is therefore reachable by USER accounts for personal sections only, with no change to administrative permissions. Statistics gain CSV/XLSX export of already-visible data and two additional filters, and the Direct Messages list shows each conversation's latest message to its participants. CaseStatus, workflow, SLA definitions, roles, permissions and provider scope are unchanged. See [APPEARANCE.md](APPEARANCE.md).

## Owner-approved QA feedback corrections (2026-12-03)

Owner-approved corrections from the QA feedback round. They add no role, permission, provider scope or workflow status.

- **Continuation history** (DEC-CASE-CONTINUATION-HISTORY-001). A customer message after a terminal Case still creates a linked successor. Activity shows the continuation on both Cases. The successor's conversation offers the earlier Case's messages in a collapsed, read-only section.
- **Header totals** (DEC-INBOX-HEADER-TOTAL-001). In Separate mode the Chats header and the navigation badge total every platform. Quick Views and their counters stay scoped to the active platform and name it.
- **Readable mentions.** Slack user, channel, group and link markup, and Teams `<at>` mentions, are stored as readable text; Slack web links become safe Markdown links (`[label](url)`) so they stay clickable without raw-URL linkification. Slack display names are resolved with `users:read` outside the database transaction and cached.
- **Out of Office.** Automatic Out of Office replies are delivered and recorded like support messages. They are not human responses and leave the Case status and SLA unchanged.
- **Accounts.** One credential form accepts either an invitation or a reset token, and the server recognises which it is. Administrators can reactivate an inactive account from the user list.

## Owner-approved system e-mail (2026-12-03)

**DEC-SYSTEM-MAIL-001.** An ADMIN-only, universal SMTP transport sends password-reset links (self-service and administrator-issued), invitation links, administrator test messages and SLA/operational alerts matched by e-mail notification rules. Recipients are the Case owner, all active administrators or fixed addresses. Notification e-mail carries metadata only, as section 14 requires. Delivery uses a durable queue with retries and never runs SMTP inside a database transaction. The SMTP password is write-only and encrypted at rest. One-time links are encrypted while queued and erased once the delivery is terminal. Roles, the permission catalog, workflow, SLA definitions and provider scope are unchanged; no new permission is introduced. The e-mail support channel is approved separately under DEC-EMAIL-CHANNEL-001. See [SYSTEM_MAIL.md](SYSTEM_MAIL.md).

## Owner-approved e-mail support channel (2026-12-03)

**DEC-EMAIL-CHANNEL-001.** E-mail is a fourth support provider (`EMAIL`) beside Slack, Microsoft Teams and Telegram.

- **Connection:** an ADMIN with `manage_integrations` connects an IMAP/SMTP mailbox. The password is write-only, encrypted at rest and accepted only over SSL/TLS or mandatory STARTTLS. Microsoft 365/Google OAuth is a later phase.
- **Reading:** only mail received after connecting is read, read-only and without marking it as read.
- **Cases:** a new e-mail opens a new Case. A reply identified by `In-Reply-To`/`References` joins its thread's conversation, and the existing grouping rules apply; a reply after resolution opens a related new Case.
- **Customers:** each sender address is a channel. It is assigned to the mailbox's default customer until an administrator remaps or ignores it.
- **Ignored:** automatic replies, bounces and the mailbox's own copies create no Case.
- **Replies:** agent replies are threaded, idempotent plain-text SMTP messages from the mailbox.
- **Attachments:** the common attachment limits apply. Files are quarantined and served or forwarded only after a `CLEAN` scan.

Workflow, the six statuses, roles, permissions and SLA definitions are unchanged. See [EMAIL_CHANNEL.md](EMAIL_CHANNEL.md).

## Owner-approved saved replies (2026-12-04)

DEC-SAVED-REPLIES-001 adds saved replies to the reply composer:

- **Scope:** every user manages their own personal replies. Team replies are visible to everyone and written only by ADMIN; their changes are audited without the reply body.
- **Lifecycle:** replies are archived, never deleted. An optional shortcut is unique among active replies of one scope and owner.
- **Insertion:** `/` at the start of an empty reply or the Templates button opens a searchable list with a preview. Variables `{{klient}}`, `{{osoba}}`, `{{agent}}`, `{{kanał}}`, `{{numer_sprawy}}` and `{{godziny_pracy}}` are filled from the Case and the active business hours. A value that is not known stays visible and blocks sending until the agent fills it in.
- **Formatting:** one format (`**bold**`, `- ` lists, `[text](url)`) is sent as Slack mrkdwn or Teams markdown, and as plain text to Telegram and e-mail.
- **Statistics:** usage count and last use are shown in Settings → Gotowe odpowiedzi.

Workflow, the six statuses, roles, permissions and SLA definitions are unchanged.

## Owner-approved customer history and note (2026-12-04)

DEC-CUSTOMER-HISTORY-001 adds customer context to the Case details panel:

- **Previous Cases:** "Poprzednie zgłoszenia tego klienta" lists the customer's other Cases from every channel with channel, date, status and the first line. Each item opens its Case. The list uses the existing case list filtered by customer and its visibility rules.
- **Customer note:** one team note per customer, up to 2000 characters, for example "klient premium, eskalować do Ani". Every authenticated user can read and edit it, like internal Case notes. Edits are protected by a version, show who changed the note and when, and are audited without the note text.

This is not a CRM: no contacts, pipelines or offers. Roles, permissions and workflow are unchanged.

## Owner-approved keyboard shortcuts (2026-12-04)

DEC-SHORTCUTS-001 adds keyboard shortcuts to the Cases screen: J/K for the next and previous Case, R to reply, I for an internal note, E to resolve and ? for the cheat sheet. N keeps opening notifications. They do nothing while the agent is typing, inside a dialog or with a modifier key, and only run actions the server already offers. After resolving, the next open Case in the current list opens. Roles, permissions and workflow are unchanged.

## Owner-approved screen-review P2 fixes (2026-12-04)

DEC-SCREEN-REVIEW-P2-001 applies the P2 items of the screen review:

- **Inbox:** sort by priority (default) or by nearest SLA deadline; filters for customer and channel (this supersedes the earlier decision to hide them); quick views are not repeated in the filter panel.
- **Conversation:** the header wraps instead of truncating; the Case number is a copy button; "Zgłoś do zignorowania (n z m)" explains the vote; the reply field grows with the text; each user may choose Ctrl+Enter sending, Enter stays the default.
- **Administration of a Case:** "Przypisz innemu agentowi…" and "Wymuś rozwiązanie…" are separate actions with their own dialogs.
- **Details and Statistics:** one plain sentence for a missed SLA deadline; Statistics open on an overview with four numbers; status names match the inbox.
- **Settings:** Notifications holds both channel targets and e-mail rules, and a target can receive a test alert without Case data; the SMTP tab is "Poczta systemowa"; channels can be searched, filtered by platform and monitored in bulk on every platform; customers show active channels and open Cases; business hours offer the full time zone list, Polish public holidays in one click, date-range exceptions and copying Monday to weekdays; the out-of-office message uses Polish variable names and may add an English version after the Polish one in the same message; SLA times take minutes, hours or days and are grouped into customer deadlines and team reminders; empty tables say what to do next.

Items 26 (hiding team chat, @mentions in notes) and 37 (one rule for channels without a customer) still need an owner decision. Roles, permissions, workflow statuses and the SLA calculation are unchanged.

## Owner-approved routing rules (2026-12-04)

DEC-ROUTING-RULES-001 lets administrators give new Cases an owner automatically (Settings → Reguły):

- **Conditions:** channel, customer, or a phrase in the customer's first message (case-insensitive). A rule matches when any of its conditions match; a rule without conditions matches every new Case.
- **Order:** rules are checked from the top and can be reordered by dragging or with the arrow buttons. Disabled rules are skipped.
- **Target:** one person, or a group served in turn (round-robin). People who are inactive or have set "Poza biurem do" are skipped; a single-person rule whose person is away passes the Case to the next matching rule.
- **Effect:** the backend applies the first rule with an available person when intake creates the Case, using the same semantics as the administrative assignment (owner set, NEW to VERIFICATION, SLA claim recorded). The change is audited as a SYSTEM action with the rule id. With no matching rule the Case stays NEW for the team to claim.
- **Away:** every user can set a personal "away until" (up to a year ahead) in Preferencje skrzynki and clear it with "Jestem z powrotem". It only affects routing; Cases already assigned stay with their owner.

Rules never set any other status, never re-route follow-up messages and do not change roles or permissions. Creating, editing, reordering and deleting rules is limited to administrators and audited. A rule may also list AI Case topics (DEC-AI-GEMINI-001): that condition is checked when background classification has chosen a topic, a few seconds after intake, and only if the Case is still NEW and unowned.

## Owner-approved Web Push and weekly report (2026-12-04)

DEC-WEB-PUSH-001 adds browser push notifications:

- **Per device:** in Preferencje skrzynki a person turns push on for the current browser ("Włącz na tym urządzeniu") and off again; the browser asks for permission. On iPhone and iPad the app must first be added to the home screen. When the server has no VAPID keys the card says push is not configured.
- **Kinds (per person, all on by default):** a new Case nobody has claimed; a Case someone else assigned to me; a customer reply in my Case (not the first message); an approaching SLA deadline (to the owner, or to everyone for an unclaimed Case).
- **Content:** Case reference, channel, sender and platform only — never a message body — in the organisation's language. Clicking opens the Case in the application.
- **Delivery:** durable, deduplicated per event and person, retried with backoff for 24 hours; subscriptions the push service reports as gone are removed. A person keeps at most ten devices.

DEC-WEEKLY-REPORT-001 adds a weekly summary to system e-mail:

- **Opt-in by rule:** an e-mail rule (Settings → Powiadomienia) selects "Raport tygodniowy". Recipients are administrators and fixed addresses; "Właściciel sprawy" does not apply and the editor says so.
- **When:** Monday from 08:00 in the business-hours time zone, once per ISO week, covering the previous Monday–Sunday.
- **Content:** new, resolved and currently open Cases; median first response; first-response SLA met (met/due); the five busiest channels; the five oldest open Cases with customer and age. Figures, names and Case references only — never conversation text.

Neither feature changes workflow statuses, roles, permissions or SLA calculation.

## Owner-approved AI assistance and translation (2026-12-04)

DEC-AI-GEMINI-001 adds optional AI assistance:

- **Off by default.** An administrator turns it on in Settings → AI i tłumaczenie. It works only when the server has a provider key; without one the settings say so and the conversation shows no AI controls. The default provider is the free Gemini tier; the provider sits behind one server interface and CI uses a deterministic fake.
- **Summary:** "Podsumuj" in the conversation header shows a short summary above the messages until it is closed.
- **Reply suggestion:** "Zaproponuj odpowiedź" next to the templates fills the reply draft (taking what the agent already wrote into account). The agent edits and sends it; AI never sends anything.
- **Topic and urgency:** new Cases are classified in the background into one topic from the administrator's list (up to 30) and an urgency flag. The list and Case details show "Pilne" and the topic. Routing rules may match a topic.
- **Tags of closed Cases (DEC-AI-CASE-TAGS-001):** a separate switch, off by default, makes AI read the whole conversation after a Case is resolved and choose one tag from the same list. The tag replaces the opening topic on the Case and feeds "Tagi zamkniętych spraw" in statistics (count, share, previous period, SLA, resolution time, filter and export). Ignored Cases and Cases without text stay untagged; a reopened Case is tagged again when closed.
- **Data sent:** the conversation text with the labels Customer/Team only — no names, internal notes or attachments — bounded to 60 messages and 15,000 characters.
- **Daily limit:** when the provider's free daily limit is used up, the UI shows "Limit AI na dziś wyczerpany" and the AI buttons stay inactive until it renews; classification resumes afterwards.
- **Monthly limit (DEC-AI-LIMIT-001):** each company has a monthly AI budget in US dollars (3 by default) that only the owner of the service changes. Administrators see the estimated cost; from 80% there is a warning, and at the limit the buttons show "Limit AI na ten miesiąc wyczerpany" and background work waits. Other companies are not affected.

DEC-TRANSLATION-001 adds optional translation (Google Cloud Translation):

- **On click only:** the language of customer messages is detected locally; a message in another language than the organisation's shows e.g. "angielski · Przetłumacz", and the translation appears under the original after the click. Translations are stored and reused.
- **Reply in the customer's language:** "Wyślij po …" translates the draft for review, lets the agent edit the translation, sends only the translated text and keeps the agent's original next to the sent message ("pokaż oryginał").
- **Monthly limit:** characters sent to the provider are counted per calendar month against an administrator-set limit (default 500,000). The settings show usage, warn at 80% and translation is blocked when the limit is reached.

Neither feature changes workflow statuses, roles, permissions or SLA calculation; the settings are ADMIN-only and audited.

## Owner-approved WhatsApp and Discord channels (2026-12-04)

**DEC-WHATSAPP-CHANNEL-001.** WhatsApp Business through Meta's Cloud API is a support provider (`WHATSAPP`).

- **Connection:** an ADMIN with `manage_integrations` enters the Phone number ID, a permanent system-user access token and the app secret. The token is checked against the Graph API before saving; both secrets are write-only and encrypted. After saving, the dialog shows the number's own webhook URL and a generated verify token for the Meta app.
- **Intake:** every webhook must carry a valid `X-Hub-Signature-256`. Each customer phone number is a channel assigned to the number's default customer until remapped, with one active Case per contact. Images, documents and voice notes are recorded as a text placeholder and not imported.
- **24-hour window:** WhatsApp accepts a free-form reply only within 24 hours of the customer's last message. Message templates are not used. Outside the window the server withholds `REPLY` and rejects sending, and the composer shows "Okno odpowiedzi zamknięte, możesz odpisać, gdy klient napisze ponownie". Internal notes stay available.
- **Replies:** plain text up to 4096 characters, without attachments, quoting the customer's message when the agent picks one.

**DEC-DISCORD-CHANNEL-001.** Discord text channels are a support provider (`DISCORD`) through the organisation's own bot.

- **Connection:** an ADMIN with `manage_integrations` enters the Application ID, Server ID and bot token (checked against the server, write-only and encrypted) and adds the bot with the invite link, which asks only for reading channels, sending messages and replying in threads. The bot needs the Message Content intent.
- **Channels:** discovered text and announcement channels start ignored; an administrator turns on the ones that should reach the inbox and maps them to a customer.
- **Cases:** a message posted directly in a channel opens a Case. A reply to it and messages in its thread join the same Case. Bot and webhook messages are skipped; attachments are not imported.
- **Replies:** in the Case's thread when it has one, otherwise as a reply to the first message; plain text up to 2000 characters, never pinging anyone, deduplicated with a nonce. Direct messages are out of scope.

Neither channel changes workflow statuses, roles, permissions or SLA definitions.

## Personal Microsoft Teams accounts (local testing, 2026-12-25)

**DEC-TEAMS-PERSONAL-001.** A personal Microsoft account signed in to Teams ("Teams Free") is a support provider (`TEAMS_PERSONAL`), for local testing with separate test accounts. It uses an unofficial interface; selling it needs a licence and terms review first.

- **Connection:** an ADMIN with `manage_integrations` confirms the unofficial interface, then signs in on Microsoft's own page with a one-time code. The application never asks for the password. A different account cannot replace the one first signed in.
- **Chats:** one-to-one and group chats only; personal Teams has no channels here. A new chat appears in Channels within seconds of its creation and a renamed group is renamed here. Chats arrive switched off. Content of a chat that is off is never stored, and messages from before a chat was turned on are never read into the inbox.
- **Cases:** one active Case per chat. Customer edits and deletions follow. Messages the account itself writes create no Case. Images are downloaded and scanned like other attachments; a file shared from OneDrive is shown with its name and link, any other file as a text placeholder.
- **Replies:** up to 20000 characters with formatting, images in the same message and documents as separate messages after it, sent as the signed-in account, without quoting. The author can edit and delete a text reply; a reply with files can only be deleted, together with its documents. A reply with an unknown result is not resent automatically.
- **Reactions:** current reactions are shown under each message with the names of the people. The Case owner can add or take back 👍 ❤️ 😆 😮 😢 😡 as the connected account. A reaction changes no Case status, SLA or unread state.

## Owner-approved Slack and Teams sender mode (2026-12-18)

**DEC-SENDER-MODE-001.** One installation (one company) has a separate sender mode for Slack and for Teams: `BOT` (default) or `SUPPORT_ACCOUNT`, one shared OAuth account connected by an admin. The operator keeps their own USI session, existing permissions and audit; there is no fallback between modes, and monitoring and discovery are unchanged. Since DEC-MANY-CONNECTIONS-001 the mode belongs to one connection, without channel or customer scope; the per-platform value is only the choice for the next connection. `GET /api/v1/admin/integrations/sender-mode/{provider}` (`SLACK`, `TEAMS`; other providers return 400) returns `provider`, `mode`, `version` and `supportAccountReady` without secrets, for an ADMIN with `manage_integrations` only. `PUT` on the same path changes the mode with the expected `version` (stale version 409) and audits the initiator; `BOT` can always be chosen explicitly, and discovery and history-window settings are not reset. `SUPPORT_ACCOUNT` requires a connected account of the active Integration's workspace/tenant and a fully ready implementation; Slack and Teams are enabled since 2026-12-25. A lost account blocks sending without switching the mode. An ADMIN with `manage_integrations` can connect, renew and disconnect the one shared account through an OAuth flow (Slack user token with `chat:write` and `files:write`; Microsoft Graph delegated `ChannelMessage.Send` and `ChannelMessage.ReadWrite`, the latter only to delete own replies) with a single-use state bound to the session and platform, PKCE where supported, workspace/tenant and identity validation, encrypted credentials and no secret in API responses or logs; connecting changes neither the mode nor the bot credential, and `supportAccountReady` reports only that a credential is stored. Each reply stores the mode, version and identity reference (no tokens) with the Message and in the operator audit; older Messages are `BOT`. Delivery, including every retry, stops without a provider call when the version changed or `SUPPORT_ACCOUNT` has no connection, and never substitutes the bot. A Teams `SUPPORT_ACCOUNT` reply goes through Microsoft Graph under the root of its standard-channel thread; a missing or unknown result is neither confirmed nor resent. A Slack `SUPPORT_ACCOUNT` reply is posted with `chat.postMessage` and the shared user token under the thread root, only when the account belongs to the Integration's workspace; its files are uploaded with the same token when `files:write` was granted, otherwise neither text nor file is sent. Owner override 2026-12-25: the author can edit and delete it, only with the same shared user token. Owner approval 2026-12-25: the author can also delete (not edit) a Teams `SUPPORT_ACCOUNT` reply through Graph `softDelete` when `ChannelMessage.ReadWrite` was granted. A sent `SUPPORT_ACCOUNT` reply that returns through a webhook or history is recognized by its provider message identity and stays one entry, without a new Case or SLA. A Slack webhook that arrives before the send result is bound by the `client_msg_id` USI sent; other messages of the shared account, including manual ones, are never discarded by author. Teams offers no such client identity, so while a Teams `SUPPORT_ACCOUNT` reply is being sent, new messages of that channel wait and are retried until its result is known. N07 catch-up follows its own later decision.

## Formatting and mentions (2026-12-28)

**DEC-RICH-TEXT-001.** Messages keep the formatting they were written with. The server stores one form (USI markdown, `messages.body_format`) for bold, italic, underline, strikethrough, inline code, code blocks, quotes, links and mentions, and translates it from and to Slack, Teams, personal Teams, Telegram and WhatsApp. The composer has a formatting bar and suggests people after @; a chosen person is notified on Slack, Teams, personal Teams and Telegram. Mentions of people, groups and whole channels are highlighted in the conversation. E-mail and Discord replies stay plain text. Text written by a customer is never executed as markup, and unsupported formatting falls back to its words.

## Many connections per platform (2026-12-28)

**DEC-MANY-CONNECTIONS-001.** One installation may connect several workspaces, organisations and accounts of the same platform: Slack workspaces, Teams teams and tenants (a connection may carry its own Microsoft application), Telegram bots and Telegram accounts, WhatsApp numbers, Discord servers, mailboxes and personal Teams accounts. For every Slack and Teams connection the administrator chooses separately whether the bot or its own shared account answers. The choice, its version, the plan and the encrypted account credential belong to that connection only. The choice made in the wizard applies to the next connection. A Telegram account can be connected once. One api_id/api_hash pair serves all Telegram accounts of a server.

## Files and new posts from accounts (2026-12-28)

**DEC-ACCOUNT-FILES-001.** The shared Teams account also starts new posts in channel-based channels, deletes them, and sends any file: images up to 2.9 MB inside the message, other files through the channel folder (delegated Files.ReadWrite.All; without it the reply is refused with SENDER_ACCOUNT_FILES_NOT_AUTHORIZED). A document attached in a channel is received through the same permission, only from the folder of that channel. A personal Teams account sends documents as separate messages after the text; a file a customer shares from OneDrive is shown with its name and link and is not copied. Teams group chats stay out of scope of the business connection.

## Illustrated instructions (2026-12-28)

**DEC-SETUP-GUIDES-001.** Every channel has illustrated step-by-step instructions, the same in the connection wizard and in the guide tab, in Polish and English, in both looks and themes.
