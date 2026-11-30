# Short personal Snooze validation

Baseline: `main@a9ca64c9816cc872c1b7021d01d5d7160472ef73`. Scope: USI-112 follow-up authorized by the owner's 2026-11-29 request, lowering the frozen minimum from five minutes to one minute. Current USI-112, USI-119, USI-37 and E09 comments were read; the explicit owner override is recorded in the canonical docs and decision registry. Existing unrelated draft PRs #132/#133 are unchanged.

## Reproduction and correction

- Before correction, the controlled PostgreSQL one-minute boundary test failed with the old five-minute validation error. The workflow policy test independently failed at the same boundary.
- Client `datetime-local` values previously discarded seconds; an apparent five-minute deadline could reach the server below its minimum after rounding and transport delay. The new API adapter regression initially failed because duration intent was sent as an `until` object.
- The API now accepts exactly one of legacy absolute `until` or integer `durationMinutes` (1–43200). Presets are anchored to the server acceptance clock, with stable intent fingerprints and UI retry keys. Completed replay returns the original result even after expiry/restart.
- UI offers 1/5/15/30 minutes, one hour, Tomorrow, Next week and Custom date and time in PL/EN. Custom values retain seconds and reject invalid local dates/DST gaps. Calendar choices preserve local wall time over 23-hour and 25-hour Warsaw DST days.
- The existing PostgreSQL worker, 100-row `SKIP LOCKED` batches and durable private outbox remain authoritative. One transaction-clock cutoff also makes exact expiry deterministic. No new scheduler, table, permission, global status, ownership or SLA change.

## Local validation

| Check | Result |
| --- | --- |
| Frozen pnpm lockfile install | PASS |
| Backend `verify -Pcoverage -DexcludedGroups=integration` | PASS: 346 tests, zero failures/errors/skips; production JAR built |
| Focused `CaseSnoozeIntegrationTests,CaseTransitionPolicyTests` | PASS: 91 tests (9 disposable PostgreSQL, 82 policy), zero failures/errors/skips |
| Web lint, typecheck, unit suite and production build | PASS: 159 unit/component tests |
| Complete isolated browser suite | PASS: 72 scenarios; includes PL/EN short-preset, invalid custom value and stable-key retry regressions |
| Additional actual Europe/Warsaw DST browser cases | PASS: 2 scenarios covering 23-hour/25-hour days and rejection of the spring gap |
| Real disposable full-stack affected scenario | PASS: three browser sessions, one-minute preset, reload persistence, private real scheduler/outbox/STOMP expiry within five seconds, cancellation, API validation and unchanged SLA/other-user state |
| Configuration suite | PASS: 101 tests |
| OpenAPI lint/generation, client typecheck, adapter smoke and additive compatibility | PASS against baseline above |
| Inventory and diff whitespace review | PASS |
| Secret scan of worktree and available history | PASS |
| npm high/critical audit | PASS: no known vulnerabilities |

Scoped V8 coverage after the change: lines 87.05%, statements 84.90%, functions 83.87%, branches 84.84%, with all existing thresholds intact. This measures the existing six-module scope, not the new UI or whole application. A separate before-change coverage run was not repeated; the historical same-scope measurements in REGRESSION_VALIDATION.md are not relabelled as a fresh baseline. Observational backend unit/module JaCoCo measured 4,785/11,808 lines and 2,147/7,103 branches; this is not integration or whole-feature coverage.

The full-stack clock adjustment exists only in the test-classpath fixture and changes only the selected disposable reminder. It does not change shared staging configuration or production clocks. Controlled tests also cover 105 due reminders, concurrent workers, exact cutoff, restart/replay, active-viewer and terminal-state rejection.

## Remaining acceptance and rollback

Exact-final-HEAD push and PR CI must each pass all eight required jobs before protected integration. The complete full-stack/extended suite and current-main staging deployment remain separate required evidence; the focused local scenario does not claim they ran. Live staging/device/provider acceptance is NOT RUN by this worker and must be recorded accurately after integration.

No Flyway migration is required. Existing reminder rows are unchanged. Previous application images can still process persisted short deadlines; roll back backend and frontend together because an old server does not accept the new relative request field. Absolute `until` clients remain compatible with the new server. The normal-operation five-second expiry budget and backlog/outage limitations are documented in OPERATIONS.md.
