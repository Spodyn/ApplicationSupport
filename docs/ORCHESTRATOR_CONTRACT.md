# Owner-approved integration contract

**Owner decision: 2026-11-29.** Supersedes the Jira/external-lease and separate-integrator requirements of the 2026-10-29 USI-247 process. Product scope and production protections are unchanged. The owner authorized formal process bootstrap, followed by PR #172–177 and necessary regression/conflict fixes. No Jira or lease evidence is fabricated.

## 1. Authorization and ownership

The repository owner authorizes one exact PR HEAD and current main revision through a trusted-main workflow dispatch. The guard verifies the real GitHub workflow run actor and triggering actor against the live repository owner ID; a PR label, CI success or an arbitrary environment flag cannot substitute. The workflow is `.github/workflows/usi-integration.yml` on `main`, defaulting to dry-run. An approved agent may perform this operation on the owner's behalf, including for its own PR; no independent review is claimed.

Jira, its dependencies/status/DoD, and external lease/heartbeat systems do not gate this path. Do przeglądu and Gotowe remain optional truthful Jira bookkeeping. Missing provider/device acceptance is BLOCKED / NOT RUN and remains visible; the owner authorized staging integration with those disclosed limitations, not a production release.

## 2. Mandatory technical merge gate

1. Exact approved HEAD equals live PR HEAD; approved base equals the actual `refs/heads/main`, not merely a cached PR base pointer.
2. The PR branch includes current main. Update through a normal merge, resolve conflicts semantically and rerun validation after every change.
3. The latest genuine `CI` workflow run for **each** push and pull_request is complete and all eight jobs succeed: configuration, backend, integration, infrastructure, openapi, web, fullstack, validate. A newer failure/pending run cannot be replaced by an older green; incomplete or ambiguous provenance fails closed.
4. PR is open, non-Draft, same repository, targets main, mergeable, with no unresolved requested changes, review threads or blocking labels. Effective GitHub main rules must be active, strict, permit squash, directly require all eight GitHub Actions contexts and retain any actual approval requirement.
5. Preserve meaningful tests and security controls. Missing/cancelled/skipped/failed checks are not PASS. Actionable High/Critical findings block integration. Production credentials/actions remain prohibited without separate protected approval.
6. Requalify all facts immediately before normal squash merge using GitHub's expected HEAD comparison. Strict up-to-date branch protection rejects a racing main change. Never use an admin bypass or write directly to main.

## 3. Concurrency, restart and conflicts

All integration runs share `usi-main-integration`, cancel-in-progress false. Dispatch sequentially; GitHub maintains at most one pending run per concurrency group. Record each run, approved HEAD/base and merged SHA. A changed HEAD or base invalidates the dispatch and requires fresh qualification.

Use an isolated clean worktree, inspect remote and local status before writes, preserve other workers' uncommitted work, use ordinary non-force pushes and compare exact refs. These protections replace the external lease/heartbeat merge dependency. Unknown worktree changes block editing that worktree. No branch cleanup is authorized: its existing fail-closed retention remains in place.

## 4. Bootstrap and validation

The owner explicitly authorizes normal protected squash of the policy PR and its push-event correction after exact-HEAD push and PR CI both pass all eight jobs. The old trusted-main workflow cannot execute the new policy before that bootstrap. Do not manufacture its legacy attestation label or disable a protection. Verify normal GitHub protection at bootstrap, then exercise the read-only owner qualification and owner-authenticated merge path before proceeding through the remaining approved PRs.

Unattended, unapproved auto-merging remains disabled. `USI_AUTO_MERGE_ENABLED` and `usi/merge-ready` are legacy, not authorization. The workflow accepts only `operation=dry-run`; the owner-authenticated CLI completes a protected merge using the successful qualification run. Activation does not require a Jira handoff.

## 5. Deployment and completion

Retain exact-current-main successful push CI and all eight jobs before image build, and recheck before staging deployment. Do not weaken environment/SSH/VPN/image digest/migration/smoke protections. After each merge verify main, CI and deployment; repeat relevant real-browser acceptance and record PASS/PARTIAL/FAIL/BLOCKED/NOT RUN accurately. Production/PITR/secret rotation/DNS/provider cutover remain separately protected.

For each approved change record PR, validated source HEAD, base, CI links, workflow authorization/run, actual merge SHA, deployment revision and remaining limitations. Never equate a green workflow with an actual merge or a successful deployment with full live acceptance.

### Owner integration push-event safety (2026-11-29)

The trusted-main workflow only qualifies (read-only token). Complete protected merges through the existing owner-authenticated `gh` session using `scripts/ci_merge.mjs --owner-cli` and its successful exact-revision qualification run. Actions-token merges are refused because GitHub suppresses their downstream push CI. The CLI rechecks all gates and owner identity, and uses an exclusive git-common-directory lock across local worktrees. No new secret, external lease or deployment bypass is introduced. [Procedure](CI_INTEGRATION.md).
