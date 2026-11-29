# Regression implementation evidence — 2026-11-10

Implementation available in stacked [PR #148](https://github.com/Spodyn/ApplicationSupport/pull/148). This report records completed checkpoints; the current exact-HEAD CI result is authoritative on the [PR checks page](https://github.com/Spodyn/ApplicationSupport/pull/148/checks). Branch `codex/regression-ci-gates-2026-11-10`, sibling worktree `ApplicationSupport-regression`, baseline security PR #147 HEAD `1791527b16418dfc437142585c3000dd790c1699`. Main/security PR remain unmerged and unchanged.

- [x] Reconcile main, security PR, clean local work and active ruleset.
- [x] Red/green gate-policy regression; currently 71 gate/cleanup/workflow tests pass, including actual nonzero process exit.
- [x] Real Spring route mapping: 83 runtime operations, 77 anonymous denials, 57 ordinary-user denials; filter logout adds operation 84.
- [x] Reconcile OpenAPI to 84 operations/116 schemas; deterministic binary/dictionary generation tests pass; compatibility with exact baseline is additive-only.
- [x] Four real frontend/backend/PostgreSQL/RabbitMQ/MinIO/synthetic-provider HTTP E2E passed; browser reload/reconnect, logout/deactivation, quarantine and archived retry included.
- [x] Add red/green archived retry projection, quarantined download and controlled-clock Snooze replay regressions. Preserve repairable retry policy.
- [x] Scoped V8 coverage: lines 83.78%, statements 81.25%, functions 78.26%, branches 76.84%; measured floors enforced. Changed scoped executable lines covered.
- [x] Nine retry policy assertions pass; three compiling semantic mutations killed. No build error counted as mutation kill.
- [x] 56 configuration/security Python tests pass on Windows and Linux; zero-discovery success is now rejected; real Windows junction preserves alias-boundary assertion.
- [x] Existing browser suite: 18 passed with zero retries. Frontend unit suite: 80 passed; lint/typecheck/build passed with explicit synthetic public environment.
- [x] Frozen install and npm audit passed (no known vulnerabilities). OpenAPI lint/generator/client/adapters and YAML/actionlint passed.
- [x] Wire seven parallel CI jobs + always-running fail-closed validate aggregator; PR/merge_group triggers; separate repeated fake-provider/mutation workflow.
- [x] Strengthen and read back active main ruleset: six existing Actions-bound checks, strict base, no bypass, preserved owner review/squash policy. JSON snapshots retained. Redundant web/fullstack contexts staged until workflows land; autonomous merge remains disabled.
- [x] Final full backend `clean verify -Pcoverage`: 501 tests / 111 suites, zero failures/errors/skips; JAR built; architecture and safe query-parameter 400 regressions pass. Local observational JaCoCo: 6,735/9,079 lines and 2,435/4,658 branches; CI unit-only report has a different scope.
- [x] Final real-stack suite repeated three times: 12/12 passed in 1.5 minutes, zero retries; graceful shutdown removed all three disposable data services.
- [x] Full local `pnpm check` passed with explicit synthetic public environment; full-history secret scan, all config/generator/client/adapter, lint/typecheck/build/unit/UI E2E included.
- [x] Maven OSV scan: 247 packages, no findings.
- [x] Three grouped implementation commits pushed; PR #148 targets security baseline #147. CI run [42727434036](https://github.com/Spodyn/ApplicationSupport/actions/runs/42727434036) on implementation HEAD `78187ff58d5c1cdbd0d5fc2adbb475fcb1130db8`: all eight jobs succeeded; matching push CI succeeded too.
- [x] Traceability checkpoint `fc09cab608e31dff156a1f7753b4eaf5cfe398ba`: PR CI [42728680489](https://github.com/Spodyn/ApplicationSupport/actions/runs/42728680489) and push CI both passed all eight jobs. Later commits require their own checks; a previous green SHA never substitutes for current results.

Known red evidence: initial archived-error UI and quarantine HTTP test failed (2/4); Snooze replay failed after deadline; malformed query parameters and limit=0 returned 500; architecture test rejected an initial root-to-storage exception dependency (moved translation to storage HTTP controller). Existing UI fixture now returns the same server retry availability as the backend after QUEUED. No assertions removed or retries raised.

A complete first backend pass ran all existing/new suites and found only the initial architecture cycle and a test schema-helper nullable-array handling error; these were corrected before final validation. Do not count that run as green. An initial pnpm check without required browser public environment stopped at configuration; explicit-environment build and browser checks pass separately. Final CI remains authoritative.

Remaining limits: not every per-route success/invalid/object-state permutation is covered by HTTP; read/denial coverage supplements feature suites. Full provider sandboxes, deployed ClamAV, load/DR/backup acceptance and physical-device PWA require separate authorized environments. Teams and parts of retention/Telegram outbound remain incomplete on this baseline; see matrix. No live provider test was run or message resent.

Existing owner services/data remain untouched in the original checkout. New real-stack services use disposable Testcontainers and a test-classpath-only HTTP provider. No developer .env/provider account is loaded. Jira connector availability was insufficient for live ticket lookup; current explicit user regression request and frozen repository contracts govern this work.

The additional inventory regression rejects removal of a required feature, an empty inventory and missing/out-of-repository test links; all four workflow/traceability tests also passed in an isolated Linux Node 22 container. Provider documentation distinguishes implemented Telegram inbound from absent outbound/Teams behavior.

Final test review strengthened the service-worker assertion: it waits for an active controller, uses browser fetches (APIRequestContext bypasses workers), verifies the static cache exists, and checks that offline static assets work while authenticated API requests fail rather than returning cached data. All 12 repeated full-stack executions passed after this change, without retries. The production JAR was inspected and contains neither the test HTTP server nor regression fixture classes.

## Statistics presentation audit, 2026-11-28

Live Brave staging at main `1101c14749f88ebda7e0c395b451e80fccb01f64` displayed Polish Created/Resolved/Average/Median legends and the Polish unassigned-customer placeholder in English. Both CSV and XLSX produced only an informational future-endpoint toast; no export was implemented. Two browser regressions reproduced the defects before changes (English legend failure and Polish enabled-export failure).

The correction translates interface labels and only the stable unassigned customer identity. A real customer literally named `Nie przypisano` remains unchanged. The current-work view model carries the already available REST customer ID; filtering, metric calculations, date ranges and histories are unchanged. The existing export menu explicitly reports unavailability and disables CSV/XLSX. This is not delivery of an export feature. Drill-down and additional-filter placeholders also remain unimplemented and are not claimed accepted.

Regression coverage: English and Polish chart legends, current work, real versus unassigned equal names, ID-based filtering, reload and unavailable exports in `application.spec.ts`; stable current-work/customer filtering in `analytics-workflow.test.ts`. Exact-HEAD eight-job push and PR outcomes are recorded on the PR. Post-deployment live acceptance remains NOT TESTED; no shared staging configuration was changed.

## Unassigned customer detail — 2026-11-28

Three browser regressions on main `1101c14749f88ebda7e0c395b451e80fccb01f64`: English unassigned FAIL with Polish fallback; Polish unassigned and literal mapped customer name PASS. The correction localizes only the unassigned sentinel. New browser scenarios belong to the mandatory web suite. No backend/OpenAPI/schema/history change. Actual staging observation is separate from controlled browser verification; post-deployment acceptance remains NOT TESTED until independent integration.

## Settings presentation audit — 2026-11-28

Baseline `1101c14749f88ebda7e0c395b451e80fccb01f64`. The deployed audit exposed customer mapping IDs, a hard-coded nonexistent notification integration and an unlocalized SLA timestamp. Restoring the original component against the new behavioral tests gives 8 failures / 1 pass; the fixed component gives 9 passes.

The existing production-web gate passes lint, strict TypeScript, 147 Vitest tests, production build and 60 browser tests (57 baseline + 3). The complete disposable full-stack suite passes 29 scenarios (28 baseline + 1), with zero retries; the new scenario creates a disabled synthetic destination, verifies actual API/DB identity and rule persistence, reloads and removes only its fixture. Coverage is 85.00% lines, 82.73% statements, 81.48% functions and 82.75% branches in the existing five-module scope; no threshold was reduced.

Nine component + three browser + one full-stack tests added. Both English and Polish labels are asserted. No backend, OpenAPI, schema, provider credentials or shared staging configuration changed. Final push/PR checks are recorded on the PR for its exact HEAD. Staging acceptance after independent integration/deployment remains NOT TESTED.
## 2026-11-28: operational overdue clock stabilization

This entry supplements the historical baseline above. Start revision: `1101c14749f88ebda7e0c395b451e80fccb01f64` (main after #171). The owner clarified that unexpired support deadlines pause outside business hours, but elapsed lateness must continue from `dueAt` during every closure. Historical business-time metrics remain unchanged.

Reproduction: new FRT/NRT frontend tests returned zero rather than two overdue seconds after closing; new backend tests returned zero rather than 42 elapsed hours over the fixed 27–29 March Warsaw DST weekend. Brave staging observations on 28 November showed a frozen `7 hrs 45 mins 0 secs overdue` FRT while customer follow-ups advanced consistently. No shared calendar, policy, clock or credential was changed.

The correction uses elapsed lateness in the operational REST projection and shared frontend clock. Before expiry, server business windows, warning boundaries and the calendar horizon remain authoritative. No migration or historical-record rewrite is needed. OpenAPI descriptions were updated and the client regenerated; DTO signatures are unchanged. Regression references are in the dated SLA section of `REGRESSION_MATRIX.md`.

Local verification: 346 backend unit/module/architecture tests, 354 PostgreSQL/provider integration tests, 144 frontend unit tests and 61 isolated browser scenarios passed. Configuration has 88 tests. Scoped V8 coverage: lines 87.05%, statements 84.90%, functions 83.87%, branches 84.84%; the operational calculator itself has 100% in all four dimensions, now enforced per file. Maven OSV scanned 250 dependencies with no findings; npm audit reported no known vulnerabilities. OpenAPI compatibility and changed executable-line coverage passed. Full-stack includes two new FRT/NRT closed-calendar scenarios (30 scenarios total); its final run and both exact-HEAD eight-job CI runs must be verified and linked in the PR before integration. Earlier failing fixture runs are not counted as passes: browser startup must complete before clock freezing, and NRT must be durably established before test-only expiry.

Post-deployment acceptance of this correction remains **NOT TESTED** until independent integration and staging deployment. A green automated run does not replace that acceptance. This focused fix does not complete the application-wide audit, Settings acceptance, unavailable Jira lookup or real-provider failure/resilience validation.

## Owner integration policy validation, 2026-11-29

Owner explicitly approved a Jira-independent, external-lease-independent merge path and sequential integration of #172–177. Before implementation, new behavioral tests failed because owner authorization was unavailable. Existing safety tests remain; only the obsolete label prerequisite became explicit owner approval. Thirty-two guard tests pass locally, including mock GitHub API end-to-end dry-run/merge, current-base/HEAD races, both CI scopes and fail-closed authorization. Actual GitHub owner dispatch acceptance is performed only after the protected bootstrap merge and recorded with its workflow run; it is not inferred from mocks. No provider/system clock/global staging policy changes.

Protect main #21055765 was updated with owner authorization to require web and fullstack directly (Actions app 15368). Readback confirms all eight contexts, strict mode and all prior rules/bypass actors unchanged. Before/after rule snapshots are retained locally. Final exact-HEAD push/PR CI and actual bootstrap/dispatch/deployment outcomes are recorded on the PR.

## Owner integration CI fixture regression, 2026-11-29

Push CI 46210230207 failed with PostgreSQL 40P01 during InboundOutboxFoundationIntegrationTests.resetDatabase: a background OperationalDeadlineScheduler SELECT acquired tables while Flyway clean acquired schema locks in another order. PR CI at the same HEAD passed, demonstrating schedule sensitivity. Added fixtureSchemaResetHasNoUnrelatedSlaPollingWorker; the unchanged profile reproduced a deterministic failure (9 tests, one assertion failure). The shared test profile now opts out of the unrelated scheduler, matching its existing explicit outbox-worker strategy. The real full-stack harness explicitly opts back in, preserving actual expiry/reminder/realtime coverage. No retries, timing/security assertions, production defaults or business semantics changed.

Owner integration push-event regression: `owner_integration.test.mjs` verifies Actions cannot merge, the CLI identity is the owner, successful qualification binds the exact revision, and an exclusive shared-checkout lock refuses concurrent operations and releases on failure. The prior implementation reproduced the missing rejection (24 pass/1 fail), then passed after the fix. Deployment provenance checks remain unchanged.

Final policy review reproduced duplicate nested automation keys (one of five contract tests failed). The policy now has unique keys and explicit read-only Actions/protected owner transport values; the new regression checks these exact semantics.

## Maven container dependency cache — 2026-11-29

Main CI 46250456373 attempts 1 and 2 failed building the API image before compilation: Maven Central returned HTTP 429 for spring-boot-starter-parent 4.1.2. Both source push/PR runs and the six other execution jobs on main passed; validate correctly failed with infrastructure. Docker used a cold BuildKit Maven cache separate from the existing setup-java cache. No application test assertion failed in those image-build steps. A new regression first rejected the missing warmed-cache binding.

The infrastructure and trusted staging build now warm exact packaging dependencies with the committed wrapper and existing Maven cache, curate only repository artifacts into a fresh named Docker context, and compile the actual API source with Maven offline inside Docker. The wrapper distribution/checksum, versions, backend/integration tests, image scans, eight-job gates and deployment provenance checks remain unchanged. Local/default cold builds remain supported. No retry loop, alternate registry or new credential is introduced.

`test_maven_container_cache.py` covers artifact preservation, settings/environment/failed-download exclusion, missing/empty cache, existing destination and overlapping paths, link rejection and CI/deployment wiring. Mandatory infrastructure builds the real production image in offline Maven mode and runs the existing HTTPS/API/STOMP/persistence and vulnerability checks. This verifies cache completeness without accepting a missing dependency or bypassing source compilation. Exact final-HEAD CI and real deployment are recorded separately on the PR.

Local real-image verification on the cache-fix code `185b3fa7bc9a8ff8f9e64c2f198e83a96f6e16b0`: wrapper warm-up succeeded; a fresh dependency context was bound into the new project-scoped BuildKit cache. Maven compiled **385 actual Java source files** with release 25, returned BUILD SUCCESS in offline mode, and emitted **zero** Maven Central download lines. Docker completed the runtime image; inspection retained USER `10001:10001`. This is local image-build evidence, not a staging deployment or replacement for the required backend/integration/browser/security gates. All 95 Python configuration and 101 Node gate tests pass; final CI must qualify the updated documentation HEAD too.

The first #180 PR browser run independently reproduced the existing attachment-readiness race: `setInputFiles` targeted an input whose trace snapshot still contained `disabled`; its later enabled snapshot had no selected file. Upload assertions were preserved. The complete owner-approved #174 (both final CI scopes 8/8) was integrated as dependency `24fe6a9a110c9f8dcb6ddeed40f8fa3b466f5496`, retaining its readiness assertion, real outbox/STOMP barrier, reports and inventory. #180 now includes latest main and requires both fresh CI scopes. No test retry or duplicate partial fix is substituted for that dependency.

Inventory remains 37 features / 111 scenario definitions; the new cache suite has an explicit configuration mapping. Historical baseline execution descriptions explicitly exclude a claim that later-added suites ran at the older baseline revision; their later exact-HEAD CI is recorded separately.
