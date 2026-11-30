# Teams history routing — 2026-11-30

Scope: USI-180/181, owner request sections 3–4. Baseline `a9ca64c9816cc872c1b7021d01d5d7160472ef73`; current Jira USI-180–184 and E18 freeze were read. This is a technical correction within the existing selected-team, opt-in history recovery contract.

## Cause and correction

History enqueue required a route from a human activity in the exact channel. Discovery could list a monitored channel and Graph could read its history, yet recovery returned `TEAMS_HISTORY_BOT_ROUTE_MISSING` because authenticated installation callbacks were discarded before route storage. The new PostgreSQL regression first reproduced that error after a valid signed installation callback followed by recovery in another discovered channel.

V61 records the selected team's service reference atomically with the authenticated raw event and outbox wake. JWT audience/issuer/time, tenant, recipient and service URL binding remain unchanged; selected-team authorization and a shared binding lock precede persistence. Only channel-context activities and installation/bot membership events contribute. Removal wins over old or same-time additions; a newer installation restores the reference. Ordinary member events cannot install/uninstall a bot. A source-event retention deletion clears only its nullable reference, preserving the durable routing snapshot.

Recovery checks/locks the selected team again, uses only that integration/team's reference, and builds the target conversation from the actual Graph channel and root/reply IDs. It never borrows the installation channel's conversation ID, another team's route, or a hardcoded global URL. An observed removal blocks recovery even if an old per-channel route exists. Existing channel routes remain a fallback where no installation state is known. Restart, duplicate intake and recovered-message identity keep existing persistence/idempotency behavior.

Official references checked on 30 November 2026: [Microsoft proactive messaging](https://learn.microsoft.com/en-us/microsoftteams/platform/bots/how-to/conversations/send-proactive-messages) describes retaining incoming activity service/conversation references; [Microsoft conversation event documentation](https://github.com/MicrosoftDocs/msteams-docs/blob/main/msteams-platform/bots/how-to/conversations/subscribe-to-conversation-events.md) documents installation add/remove, upgrade variants and bot membership identity. Existing Graph v1.0 and minimal RSC grants are unchanged. No tenant-wide read grant, SDK upgrade, production configuration or credential change.

Settings retains incomplete status and exact diagnostic codes, with EN/PL guidance for missing authenticated route, removed installation and selected-team mismatch. Viewing diagnostics does not perform recovery or change configuration.

## Validation

| Check | Result |
| --- | --- |
| Signed installation → other discovered channel regression | RED before fix: `TEAMS_HISTORY_BOT_ROUTE_MISSING`; GREEN after fix |
| Backend verify / architecture / policy | PASS, 347 tests, zero skips; production JAR built |
| Teams, history, mutations and Flyway selected suites | PASS, 126 tests, zero skips |
| Prior-schema upgrade and clean migration | PASS; foreign team/tenant, group chat, unsafe URL and malformed timestamp excluded; removal and retention preserved |
| Frozen pnpm install, lint, TypeScript, production web build | PASS |
| Frontend unit | PASS, 160 tests; six new diagnostics assertions failed before their correction |
| Browser | PASS, eight scenarios: six EN/PL diagnostics/reload/no-writes, plus both existing provider settings/range flows; zero retries |
| V8 measured security/transport/SLA scope | PASS; lines 87.05%, statements 84.90%, functions 83.87%, branches 84.84%, unchanged floors |
| Worktree and Git-history secret scan | PASS |
| Real Slack/Teams/staging acceptance | NOT RUN by this worker; synthetic HTTP and signed test JWTs are not live acceptance |

The initial full backend check exposed a convention-test false positive on the JSON field literal `'timestamp'`. The matcher now distinguishes that literal from SQL type declarations; added controls still reject actual bare TIMESTAMP columns, precision forms and casts. No timestamp/security assertion or test was removed. An initial migration fixture lacked `processed_at` for a PROCESSED raw event; its fixture was corrected and the complete migration/provider suites passed.

Existing PR #171 mutation tests were rerun: provider receipt confirmation, identities/attachments, ambiguous 202/5xx, permission failures, authorship, audit and unchanged SLA/workflow are preserved. This does not establish live mutation acceptance. Teams reference/SharePoint attachment deletion remains explicitly unavailable when all provider resources cannot be confirmed deleted (`MULTIPLE_PROVIDER_RESOURCES`); existing inline attachment support is unchanged.

## Migration, rollback and resumption

Integrate **after V60**, before applying V61, to preserve append-only migration ordering. V61 adds only `teams_installation_routes`, backfilled from existing authenticated selected-team/tenant channel events, and changes no Case, Message, secret, channel mapping or recovery opt-in. N-1 ignores this table and can keep using its previous per-channel routes; its missing-route limitation returns after rollback. Do not remove or edit an applied migration. Existing opt-in recovery rollback/drain guidance remains in [HISTORY_RECOVERY.md](HISTORY_RECOVERY.md).

If no usable historical/authenticated reference exists, repair app installation and the public callback, receive a new authenticated selected-team activity, then rerun the incomplete scan. For Graph 403, verify installed-team RSC consent rather than adding global read access. External acceptance requires the designated sandbox, not production channels.

Restart worktree: `ApplicationSupport-maintenance-teams-history`; branch `codex/USI-180-teams-history-routing`. Local red/green, migration, build and browser logs/traces remain in that worktree. Exact-HEAD push/PR CI and actual staging image/SHA acceptance remain separate integration gates.
