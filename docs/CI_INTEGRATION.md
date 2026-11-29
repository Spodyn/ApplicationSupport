# Owner-approved CI-gated integration

Owner decision **2026-11-29**, superseding Jira/external lease requirements from **USI-247 (2026-10-29)**. [Contract](ORCHESTRATOR_CONTRACT.md). Jira, independent attestation and an external heartbeat are no longer merge prerequisites; no substitute fictional evidence is created. Existing cleanup retention below is unchanged.

## Trusted owner path

Dispatch `.github/workflows/usi-integration.yml` from main with `pr_number`, `expected_head_sha`, `expected_base_sha`, and `operation: dry-run`. It has read-only permissions. GitHub's authenticated run actor and triggering actor must both equal the live repository owner. The guard fetches the actual dispatch identity, current main ref, latest trusted CI runs, all jobs, PR/reviews/threads and effective rules. Branch scope, ancestry, HEAD/base, both eight-job push/PR runs, strict required protection and blockers are checked.

After that exact-revision qualification succeeds, run the trusted-main guard using the existing owner-authenticated GitHub CLI session:

```sh
node scripts/ci_merge.mjs --owner-cli --repository Spodyn/ApplicationSupport --pr NUMBER --head HEAD_SHA --base MAIN_SHA --approval-run RUN_ID
```

The CLI authenticates through `gh api` without extracting tokens or introducing repository secrets. It verifies the authenticated user is the live repository owner and the successful dispatch title binds the exact PR/HEAD/base, then requalifies immediately before the normal expected-HEAD squash endpoint. It refuses to merge inside Actions. A shared git-common-directory exclusive lock serializes local worktrees; an existing lock is never stolen automatically. Strict remote base protection and expected HEAD reject cross-checkout races. Run trusted main code only, with a clean isolated worktree.

**Push-event requirement:** GitHub suppresses downstream workflows for mutations made with `GITHUB_TOKEN`. The first protected integration of #172 exposed this behavior: merge `803006f3` had no main push CI or deployment. Owner-authenticated merging restores genuine push events; no event is fabricated and no deployment gate is relaxed. See [GitHub token security](https://docs.github.com/en/actions/concepts/security/github_token).

Do not set `USI_AUTO_MERGE_ENABLED` or apply `usi/merge-ready`; both are legacy and cannot authorize this workflow. Unapproved unattended merging stays disabled. An owner-authorized agent may perform the dispatch; no independent review is claimed. The initial process PR uses the owner's explicitly authorized normal protected bootstrap after both exact-HEAD CI runs pass, as the old workflow does not contain this path yet.

## Sequential integration

1. Fetch main and inspect the existing PR and clean isolated worktree; merge latest main into its branch without force and preserve all functionality/tests/docs.
2. Wait for both push and PR CI on the final HEAD, all eight jobs (including validate), and current-base protection.
3. Dispatch dry-run for that exact HEAD/base; inspect qualification. Then use the owner CLI with the successful run ID and same values. Qualifications serialize through `usi-main-integration` (no cancellation), and owner CLI operations use the shared-checkout lock. Do not queue multiple merges at once.
4. Verify the merge SHA, main CI, staging deployment and actual application behavior. Any changed HEAD/base requires a new dispatch and new applicable validation. Never mutate Jira Done or invent unavailable acceptance.

## Test contract and safety boundary

`node --test scripts/tests/ci_merge.test.mjs scripts/tests/owner_integration.test.mjs` runs in mandatory configuration and the trusted integration workflow. Tests cover owner provenance, missing/stale approvals, latest trusted push/PR runs, skipped/missing checks, races before mutation, strict main scope, no-op dry-run and exact protected merge. Real GitHub dry-run/merge acceptance is separately recorded after bootstrap. All existing deployment/production protections remain. Local clean-worktree/ref checks, expected SHA, exclusive local lock and serialized qualification workflows replace external lease gating for merge only.

## Automatic cleanup of merged source branches

`.github/workflows/usi-branch-cleanup.yml` listens for a successfully merged PR. It runs **only trusted `main` code** and deletes the feature branch only if `scripts/delete_merged_branch.mjs` confirms:

- the PR is actually closed **and merged** and its source repository is this repository;
- the branch belongs to a recognized USI feature-branch family, not `main` or another protected baseline;
- the existing branch ref still points to the **exact merged PR HEAD SHA**, proving no newer commits were added;
- no other open PR still uses the branch as its **source or base**, preserving stacked PRs;
- the complete open PR set is available; on pagination ambiguity the script fails closed.

**Safety hold (2026-10-29, USI-247):** GitHub PR/ref checks are insufficient to prove that an independent developer worker does not still hold a durable lease/heartbeat. Both the merged-source and historical cleanup paths now **fail closed** without explicit independently verified no-active-lease evidence. No authoritative lease checker is currently wired, so the trusted workflows retain branches even if the PR/ref/age gates pass. Do not substitute CI success, a human-readable comment, or an Actions variable for lease evidence. A later Jira-scoped change must implement a fresh branch/ref-bound lease lookup, negative tests, and a verified end-to-end cleanup before deletion can resume.

The cleanup is designed for newly merged PR branches, **not blind deletion of old agent/feature branches**. Old branches without provable merged PR provenance, or with active leases/work in progress, must be retained until reconciled. The native GitHub `delete_branch_on_merge` setting was observed to be disabled; this workflow provides a guarded alternative.

### Historical merged branches

`.github/workflows/usi-branch-prune.yml` runs after updates to `main` and on a daily schedule. It does **not** blindly delete all `agent/*` branches. Its implementation `scripts/prune_merged_branches.mjs` fetches the complete open and closed PR lists and the branch list, and only removes a branch if all are true:

- it matches the approved `agent/USI-*`, `codex/*`, `usi-*` or `ops/USI-*` feature patterns, is not protected and is not the default branch;
- the matching PR was merged **at least 7 days ago** and the branch still points to **exactly the recorded merged head SHA**;
- no open PR uses the branch as source or as the base of a stacked PR;
- pagination is complete and the branch ref is re-checked just before the deletion;
- no new commits have appeared. A branch that has diverged since merging is retained.

When verified lease evidence is unavailable, the sweep reports `workerLeaseVerification: NOT_RUN` and deletes 0 branches. Once a trustworthy worker-lease check is implemented and tested, the sweep may delete at most 40 branches per run. `workflow_dispatch` defaults to dry run, while post-main-push/scheduled sweeps can request live mode but remain blocked by the mandatory worker-lease safety hold. A separate unit suite `scripts/tests/prune_merged_branches.test.mjs` asserts negative, stale, protected, fork and stacked-PR cases. Failed REST requests do not get interpreted as deletions.

At the 29 October 2026 audit, 70 feature branches met the initial provenance/age/consumer criteria. A branch can have **more than one historical merged PR**: for example, `agent/USI-79` no longer matched merged PR #36, but did match the later merged PR #37. The sweep examines the complete merged PR history and only removes refs whose current HEAD matches a verified merged PR, with no open PR consumer. It never assumes every branch is garbage.
