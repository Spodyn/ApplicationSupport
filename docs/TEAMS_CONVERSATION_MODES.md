# Teams conversation modes

Owner-approved extension from the 29 November 2026 maintenance request, scoped to
standard channels in the already selected Teams team. Slack grouping and the
selected-team authorization boundary do not change. No additional Microsoft
permission, tenant-wide message read, delegated send or migration posting is used.

## Behavior

`THREAD_BASED` is the default for existing and new integrations. Each root post
has its own active Case; replies and support messages stay in that thread.

`CHANNEL_BASED` routes all customer roots and replies in one channel to one active
Case. Support sends use Bot Connector `POST /v3/conversations`, with `isGroup`, the
stable channel ID and initial `activity`; they omit `replyToId`. Each support
answer is a new top-level post. The returned conversation ID and `activityId` are
saved separately for later edits and deletions. They are never inferred from a
Case ID. Existing 202/ambiguous-receipt safeguards remain in force.

The integration default applies only to inheriting standard channels. A channel
can select `INHERIT`, `THREAD_BASED` or `CHANNEL_BASED`. Settings expose the
effective mode and its consequences in Polish and English. Only an active ADMIN
with `manage_integrations` can change these settings, using the existing CSRF
boundary. The integration revision rejects stale concurrent administration.
Successful changes emit immutable audit and existing durable settings hints.

## Routing and concurrency

All Teams creation and administrative reopen paths lock the integration in SHARE
mode and the channel row before selecting an active generation. Administration
locks the integration for UPDATE, then affected channels and Cases. Independent
channels can ingest concurrently; a default update is atomic across all inheriting
channels. A partial unique index independently protects active channel-mode rows.
Provider message identity still deduplicates callbacks across Case generations.

One existing active threaded Case can be adopted without rewriting its identity,
messages, customer, owner or SLA. Multiple active Cases reject the change with
`TEAMS_CONVERSATION_MODE_AMBIGUOUS`; no history is merged. A pending/retryable send
in an active Case blocks a destination change. Historical failed sends in terminal
Cases do not lock configuration permanently. A channel Case without a thread must
finish before switching back to threads. Administrative undo redirects to an
already active channel generation instead of opening a second one.

New customer activity after Resolve or terminal Ignore creates one linked Case.
A distinct delayed create whose provider time is at or before a closure attaches
to that terminal generation without reopening it or starting SLA/reminder work.
Recovery retains provider time for this routing decision while new applicable SLA
still starts at durable insertion. Duplicate and edit/delete events retain their
original Message and provider thread. Own-bot messages are filtered by the existing
authenticated Teams adapter. FRT history, NRT, ASKED, ownership and personal Snooze
continue through the shared domain services.

## Two-stage rollout and rollback

1. Deploy the routing compatibility stage, including V60, on every backend and
   durable worker. It exposes no new administrator mode controls. Existing JSON
   settings have no mode value, so all traffic remains thread based. V60 adds only
   a nullable Case snapshot, constraints and an index; it neither rewrites nor
   merges historical Cases.
2. Verify that stage's exact-main CI, staging deployment and running revision.
   Drain all older writers before enabling configuration. Deploy the separate
   API/UI stage. Administrators can then choose modes without environment changes
   or another deployment. Rollback of this stage targets the compatibility image,
   which continues to understand the persisted modes, snapshots and receipts.

Do not roll back an enabled installation to a pre-V60 routing binary or run such
a writer concurrently with channel mode. Its exact-thread queries cannot process
the new grouping contract. To retire the compatibility stage, first finish active
channel Cases, select Thread-based for defaults and overrides, verify no channel
mode is effective and drain outstanding deliveries. Leave the append-only migration
in place. Keeping the compatibility image is the normal non-destructive rollback.

## Regression evidence

Before implementation, separate-root grouping returned a different Case and eight
simultaneous roots created eight Cases. A later behavioral test found that admin
reopen also produced two active Cases; both paths now share channel locking. A
historical failed delivery initially prevented every subsequent mode change.
These red results are retained in the task's local validation logs.

Core regressions: `TeamsInboxIntegrationTests`,
`TeamsConversationConfigurationIntegrationTests`,
`TeamsConversationIsolationIntegrationTests`, `TeamsChannelReopenIntegrationTests`,
`TeamsConnectorClientTests`, `TeamsMessageDeliveryProviderTests` and
`PostgresFlywayLifecycleIntegrationTests`. The API/UI stage adds component,
transport, EN/PL browser and controlled full-stack scenarios with two sessions.
Exact-HEAD CI and actual provider/staging outcomes must be recorded on the PRs;
a linked test or synthetic HTTP result is not live Teams acceptance.

Current scope limits remain explicit: the deployment accepts one selected team,
not two simultaneous live Teams installations. Group-chat history is retained but
the new controls are only for supported standard channels. Missing mutation targets,
unknown provider outcomes and incomplete SharePoint multi-resource deletion remain
unavailable rather than reporting a false success.

Vendor references: [current proactive messaging](https://learn.microsoft.com/en-us/microsoftteams/platform/bots/how-to/conversations/send-proactive-messages),
[linked channel REST example and receipt](https://learn.microsoft.com/en-us/previous-versions/microsoftteams/platform/resources/bot-v3/bot-conversations/bots-conv-proactive#creating-a-channel-conversation).
The current guide links to that REST example; the implementation uses HTTP directly,
not the retired v3 SDK.
