# ApplicationSupport - Repository Instructions for Codex

## Mission
This repository contains HDInbox (formerly Unified Support Inbox, USI). Preserve the accepted frontend visual language and UX while implementing the frozen v1 product contract and production architecture through small, reviewable Jira-scoped changes.

The product/architecture decision pre-flight for E00-E25 is complete. Do not reopen already frozen decisions merely because an older mock, document, ticket description or historical Jira comment says something different.

## Mandatory source-of-truth order
Before implementing any ticket, resolve requirements in this order:

1. **Current Jira ticket**, including later `FINAL DECISION FREEZE`, `CONTRACT OVERRIDE` and `USER_DECISION_RESOLVED` comments.
2. Frozen E00 decisions and approved parent-epic pre-flight decisions for E01-E25.
3. `docs/PRODUCT_CONTRACT.md` and `docs/decision-registry.yaml`.
4. `docs/PRODUCT_SPEC.md`, `docs/WORKFLOW_MATRIX.md`, `docs/ARCHITECTURE.md`, `docs/INTEGRATIONS.md`, `docs/SECURITY.md`, `docs/OPERATIONS.md`.
5. Older focused documents such as `CASE_WORKFLOW.md`, `CASE_GROUPING.md`, `AUTHENTICATION.md`, `RETENTION.md`, `PERMISSION_MATRIX.md`, `CURRENT_STATE.md`, `DOMAIN_MODEL.md` and `TESTING.md`, but only where they do not conflict with a later source above.
6. Current code/mock behavior only where it does not conflict with the frozen contract.

`docs/OPEN_DECISIONS.md` is not a general ambiguity sink. As of the final decision freeze it contains no known unresolved product/architecture blocker. Create a new human blocker only when the hierarchy above cannot resolve a genuine contract change.

For autonomous lifecycle/dependency/review/merge behavior, `docs/ORCHESTRATOR_CONTRACT.md` and `docs/orchestrator-policy.yaml` are mandatory operational inputs. They do not override product semantics and do not grant production authority.

## Delegated autonomy
Codex may decide normal implementation details without asking the Product Owner, including naming, packages, internal data structures, indexes implied by query/race requirements, targeted locking, retry/backoff implementation, tests, local refactors required by a ticket, provider SDK details compatible with the current official API, and semantic Git-conflict resolution.

A human decision is required only for a real contract change, including: v1 scope expansion, fundamental workflow semantics, new roles/permissions, a new security boundary, destructive data semantics outside the retention contract, a paid third-party service/commercial commitment, production credentials/actions, pricing/customer commitments, or new legal/compliance obligations.

## Current frontend architecture (`apps/web`)
- Next.js 16
- React 19
- strict TypeScript
- Tailwind CSS
- existing shadcn/base-ui style components
- TanStack Query
- Recharts
- PWA/service worker

Data boundary:

`UI -> apps/web/lib/services/queries.ts -> apps/web/lib/services/registry.ts -> typed service interfaces -> mock/API implementations`

Keep this boundary. `apps/web/app` and `apps/web/components` must not import directly from `apps/web/mocks` or `packages/api-client`. Generated OpenAPI DTOs are transport types and must be mapped to stable frontend domain/view models behind the service boundary.

Next.js-specific managed agent instructions live at `apps/web/AGENTS.md`, the Next.js project root. Read that file and the relevant bundled Next.js guide before changing frontend code or configuration.

## Visual contract
Since the owner-approved redesign of 2026-11-30, the baseline is the design handoff described in [docs/APPEARANCE.md](docs/APPEARANCE.md): two looks (Violet Aura, Azure Precision), each light and dark, built from `apps/web/design/tokens.json` and the shared `apps/web/app/design-system.css`. New UI must work in all four.

Treat the current UI as the accepted visual baseline unless the Jira ticket explicitly changes it.

Do not casually redesign layout, navigation, colors, typography, spacing/density, visible labels or component library. When replacing mock behavior with production behavior, preserve the established interaction model and add only states required by the ticket/contract.

## Domain contract
Canonical Case statuses are exactly:
- `new`
- `verification`
- `waiting_for_customer`
- `partially_ignored`
- `ignored`
- `resolved`

Frontend lower-snake values map to persistence/API upper-snake values. Do not add generic states such as `open`, `pending`, `on_hold`, `closed`, `snoozed` or `waiting_team` as CaseStatus. Snooze, unread and analytics dimensions are projections/personal state, not workflow states.

Backend/server projections are authoritative for action availability. The UI must not implement a second state machine.

## Backend baseline
Frozen production baseline:
- Java 25 LTS
- Spring Boot 4.1.x, latest compatible stable patch at implementation time
- Spring Modulith 2.1.x, latest compatible stable patch
- Maven Wrapper in repo
- PostgreSQL 18.x + Flyway
- RabbitMQ 4.3.x
- S3-compatible object storage / MinIO
- WebSocket/STOMP
- OpenTelemetry/Micrometer + Prometheus/Grafana
- modular monolith; no Kubernetes/microservice split without a later explicit contract change

OpenAPI is the frontend/backend transport contract. Generated files stay isolated and are not hand-edited.

## Persistence and concurrency rules
- PostgreSQL is source of truth.
- Default isolation `READ COMMITTED`; use targeted conditional updates/row locks.
- `FOR UPDATE SKIP LOCKED` for durable schedulers/workers where appropriate.
- `SERIALIZABLE` only for a specifically justified invariant with tests.
- Provider HTTP calls never run inside an open DB transaction.
- Retryable business commands are idempotent.
- Transactional outbox/inbox patterns protect async effects.
- Flyway migrations are append-only and use expand/contract with N-1 application compatibility where rollback requires it.

## Security
Never:
- commit `.env` files, credentials or provider secrets;
- expose signing secrets/bot tokens/client secrets in browser bundles;
- use production Slack/Teams/Telegram credentials in tests;
- connect Codex/CI/tests to production DB or object storage;
- cache authenticated API responses in the PWA service worker;
- disable security checks to make CI pass;
- perform production deployment, PITR, destructive recovery, secret rotation or DNS/provider cutover without explicit protected human approval.

Use fake/sandbox providers for automated testing. Actionable Critical/High security findings block merge unless a documented time-bounded suppression exists.

## Provider scope v1
- Slack: public/private/Slack Connect channels available to the app; no DM/group DM.
- Microsoft Teams: standard channels and group chats; no private/shared channels in v1.
- Telegram: private chats, groups/supergroups and forum topics; no broadcast channels.
- E-mail: IMAP/SMTP support mailboxes are owner-approved (DEC-EMAIL-CHANNEL-001, `docs/EMAIL_CHANNEL.md`); OAuth sign-in is a later phase.
- WhatsApp: WhatsApp Business numbers through Meta Cloud API, text replies within the 24-hour window only, no templates (DEC-WHATSAPP-CHANNEL-001).
- Discord: server text channels through the organization's bot; no DMs (DEC-DISCORD-CHANNEL-001).
- AI: only the optional, off-by-default assistance and on-click translation of DEC-AI-GEMINI-001 / DEC-TRANSLATION-001.

Provider-specific API versions/scopes/SDK details may be updated by the agent from current official vendor documentation as long as product scope and security boundaries are preserved.

## Validation
Behavior changes must add or update the feature's regression tests and its mapping in `config/regression-features.json` / `docs/REGRESSION_MATRIX.md`. For a discovered bug, first reproduce it with a failing behavioral test, then verify the fix. Preserve security-audit assertions. Use disposable infrastructure and synthetic provider HTTP; ordinary CI must never read local `.env` files or contact live providers. Do not hide flaky failures with retries, sleeps, removed assertions or shared mutable fixtures.

Follow `docs/TESTING.md` and `docs/REGRESSION_TESTING.md` for exact commands and limitations. The required CI jobs are `configuration`, `backend`, `integration`, `infrastructure`, `openapi`, `web`, `fullstack` and their fail-closed `validate` aggregator. A skipped/cancelled/missing job is not a pass. Keep all gates and the independent integration policy synchronized. Real provider acceptance requires explicit sandbox authorization and remains separate from PR CI.

For every change run the relevant checks. Before completion of a code-bearing ticket, the expected full gate is:
1. install from committed lockfile/wrappers,
2. lint/static analysis,
3. typecheck/compile,
4. unit/component tests,
5. backend/integration tests as relevant,
6. production build,
7. Playwright E2E when affected,
8. security checks required by the ticket/CI.

Do not report completion while a required gate is failing.

Documentation-only changes still require diff review, link/source-precedence review, machine-readable YAML validation where applicable and repository CI configured for the PR.

## Change discipline
- One coherent Jira task per branch/PR unless the ticket explicitly groups work.
- No unrelated redesign or broad dependency upgrades.
- Search references before deleting or renaming public/domain symbols.
- Prefer small reviewable diffs.
- Preserve auditability and stable problem codes.
- At completion report changed files, commands/tests, results and remaining risks.

## Documentation discipline
When behavior changes under an explicitly approved contract change, update the canonical docs and decision registry in the same PR. Normal implementation detail does not require a new product decision entry.

Keep synchronized where relevant:
- `docs/PRODUCT_CONTRACT.md`
- `docs/PRODUCT_SPEC.md`
- `docs/WORKFLOW_MATRIX.md`
- `docs/ARCHITECTURE.md`
- `docs/INTEGRATIONS.md`
- `docs/SECURITY.md`
- `docs/OPERATIONS.md`
- `docs/DECISION_REGISTRY.md`
- `docs/decision-registry.yaml`
- `docs/ORCHESTRATOR_CONTRACT.md`
- `docs/orchestrator-policy.yaml`
- focused legacy/current-state docs affected by the ticket

## Autonomous lifecycle discipline
**Owner decision, 2026-11-29 (supersedes the 2026-10-29 USI-247 integration dependency):** Jira and an external lease/heartbeat attestation are not prerequisites for merge. Use the owner-approved exact-revision path in `docs/CI_INTEGRATION.md`. Do not fabricate Jira completion, lease clearance or an independent review. The owner explicitly authorized the process bootstrap and integration of PR #172–177, including necessary conflict fixes, after all technical gates pass.

The repository owner may authorize an agent to integrate its changes. Use normal protected squash merge, never an administrator bypass. The trusted-main integration workflow verifies owner identity from GitHub, exact approved PR HEAD and live main SHA, independent successful push and PR CI (all eight jobs), branch ancestry, effective protection, conflicts and unresolved review/security blockers. Requalify immediately before mutation. Jira lifecycle remains optional bookkeeping: never mark an unmerged item Gotowe or invent missing acceptance.

Serialize main integration with the GitHub Actions concurrency group. Reconcile remote SHA and local worktree state on restart, use a separate clean worktree, merge current main into the branch, never force-push by default, and let strict branch protection/HEAD compare-and-swap reject concurrent changes. External lease/heartbeat is not required by this path. The separate automated branch-deletion hold remains unchanged.

Unavailable live tenant/device/provider acceptance remains BLOCKED / NOT RUN, never PASS. The owner-approved staging integration may proceed with disclosed environment limitations; production readiness requires its separate acceptance. Preserve production/security boundaries and the full CI/deployment gates.

## Stop conditions
Stop and create a clear blocker only if work would require an actual contract change under the human-decision boundary, production credentials/actions, an unresolved legal/compliance choice, or an irreconcilable conflict between equal/higher-precedence sources. Do not stop for ordinary implementation choices already delegated above.

### Owner integration push-event safety (2026-11-29)

The trusted-main workflow only qualifies (read-only token). Complete protected merges through the existing owner-authenticated `gh` session using `scripts/ci_merge.mjs --owner-cli` and its successful exact-revision qualification run. Actions-token merges are refused because GitHub suppresses their downstream push CI. The CLI rechecks all gates and owner identity, and uses an exclusive git-common-directory lock across local worktrees. No new secret, external lease or deployment bypass is introduced. [Procedure](docs/CI_INTEGRATION.md).
