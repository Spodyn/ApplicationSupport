# Ignore replay correction — 2026-11-29

Scope: USI-104/USI-105, owner request section 7. Baseline `a9ca64c9816cc872c1b7021d01d5d7160472ef73`; current Jira USI-105 and parent USI-15 were read, including the override fixing the v1 threshold at two. This restores the existing frozen duplicate-success contract, with no new product decision.

The dedicated `CaseIgnoreService` rejected an already active vote as CONFLICT even though `CaseTransitionPolicy` and the frozen contract specified idempotent success. The Case detail projection continued offering IGNORE to the same voter because it loaded lifetime history without current-vote availability. A new PostgreSQL behavioral regression failed with `The current user already has an active Ignore vote for this Case.` before implementation.

The service now validates the actor, locks the Case and checks an existing active vote before the terminal-state gate. A replay returns the current persisted status, score and version without inserting a vote, changing the Case, audit, SLA, outbox or notifications. This also handles terminal replies for an existing voter while denying a new voter in a terminal Case. The original row lock, conditional version update, fixed threshold, weight snapshots, actor checks and lifetime Claim/Reply restrictions remain.

Case detail adds optional OpenAPI `currentUserHasActiveIgnoreVote` and omits IGNORE for that actor while an active vote exists. The UI maps this behind the service boundary and displays disabled **Vote recorded / Głos oddany**, retaining the score. Resetting active votes restores IGNORE while retaining the lifetime Claim/Reply ban. No schema migration, historical rewrite or provider operation is needed; old clients can ignore the additive response field and old server responses default false.

Local checks:

| Check | Result |
| --- | --- |
| Frozen install | PASS |
| PostgreSQL + workflow policy/detail suites | PASS, 100 tests, zero skips |
| Frontend unit | PASS, 155 tests |
| ESLint, TypeScript, production build | PASS |
| OpenAPI lint/generation/client/adapter | PASS |
| EN/PL browser acknowledged vote and reload | PASS, 2 tests, zero retries |
| Inventory / whitespace | PASS |
| Real-stack browser regression | PASS, 1 new scenario across three sessions, zero retries |
| Measured V8 scope | PASS, lines 87.05%, statements 84.90%, functions 83.87%, branches 84.84%; same as baseline |
| Additive OpenAPI compatibility | PASS against baseline |
| Staging/live provider acceptance | NOT RUN by this worker |

The integration tests exercise same-user new-key retries, same-key different-payload conflicts, simultaneous same-user and different-user votes, terminal retry, weight two followed by reconfiguration, reset, inactive actor and unchanged audit/version/outbox counts. Existing stale optimistic version tests are preserved. The real-stack scenario uses disposable PostgreSQL/RabbitMQ/MinIO, synthetic signed Slack HTTP and three authenticated browser sessions; it does not use live Slack or Teams credentials.

Restart: worktree `ApplicationSupport-maintenance-ignore`, branch `codex/USI-104-ignore-replay`. Local red/green logs and browser traces remain in the worktree. Do not mark Jira Done or claim staging acceptance before actual integration and validation.
