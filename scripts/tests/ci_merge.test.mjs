import test from "node:test";
import assert from "node:assert/strict";
import {checkEligibility, REQUIRED_JOBS, READY_LABEL} from "../ci_merge.mjs";

const sha = "a".repeat(40), base = "b".repeat(40);
const data = () => ({
  pull: {
    number: 42, state: "open", draft: false, mergeable: true,
    labels: [{name: READY_LABEL}],
    base: {ref: "main", sha: base, repo: {full_name: "Spodyn/ApplicationSupport"}},
    head: {sha, repo: {full_name: "Spodyn/ApplicationSupport"}}
  },
  run: {
    event: "pull_request", status: "completed", conclusion: "success",
    head_sha: sha, pull_requests: [{number: 42, head: {sha}, base: {sha: base}}]
  },
  jobs: REQUIRED_JOBS.map(name => ({name, status: "completed", conclusion: "success"})),
  ownerApproval: {number:42, headSha:sha, baseSha:base, ownerId:80603563, actorId:80603563, triggeringActorId:80603563,
    event:"workflow_dispatch", workflowPath:".github/workflows/usi-integration.yml", headBranch:"main", runHeadSha:base,
    repository:"Spodyn/ApplicationSupport", workflowRef:"Spodyn/ApplicationSupport/.github/workflows/usi-integration.yml@refs/heads/main"},
  reviews: [], threads: [], expectedBaseSha: base,
  ruleset: {target:"branch", conditions:{ref_name:{include:["~DEFAULT_BRANCH"],exclude:[]}}, enforcement: "active", rules: [
    {type: "pull_request", parameters: {required_approving_review_count: 0, allowed_merge_methods: ["squash"]}},
    {type: "required_status_checks", parameters: {strict_required_status_checks_policy: true,
      required_status_checks: REQUIRED_JOBS.map(context => ({context, integration_id: 15368}))}}
  ]}
});

test("a ruleset protecting only validate cannot qualify a complete regression gate", () => {
  const d = data(); d.ruleset.rules[1].parameters = {required_status_checks: [{context: 'validate', integration_id: 15368}]}
  assert.match(checkEligibility(d).join(" "), /Required.*protection|strict|up.to.date/i);
});

test("eligible only with complete eight-job exact SHA and owner authorization", () => {
  assert.deepEqual(checkEligibility(data()), []);
});
test("fails closed for a draft, mismatch, and missing owner authorization", () => {
  const d = data();
  d.pull.draft = true;
  d.run.head_sha = "c".repeat(40);
  d.ownerApproval = undefined;
  assert.ok(checkEligibility(d).length >= 3);
});
test("all required jobs, not just validate, must pass", () => {
  const d = data();
  d.jobs.find(j => j.name === "integration").conclusion = "failure";
  assert.match(checkEligibility(d).join(" "), /integration/);
  d.jobs = d.jobs.filter(j => j.name !== "integration");
  assert.match(checkEligibility(d).join(" "), /integration/);
});
test("blocks pending and unrecognized additional failing checks", () => {
  const d = data();
  d.jobs.push({name: "security", status: "completed", conclusion: "failure"});
  assert.match(checkEligibility(d).join(" "), /security/);
});
test("refuses old base, wrong PR or head, and fork", () => {
  const d = data();
  d.run.pull_requests = [{number: 99, head: {sha}}];
  assert.match(checkEligibility(d).join(" "), /not proven/);
  d.run.pull_requests = [{number: 42, head: {sha}, base: {sha: "c".repeat(40)}}];
  assert.match(checkEligibility(d).join(" "), /outdated base/);
  d.pull.head.repo.full_name = "untrusted/fork";
  assert.match(checkEligibility(d).join(" "), /External/);
});
test("fails closed on conflicting or unknown mergeability", () => {
  for (const mergeable of [false, null]) {
    const d = data();
    d.pull.mergeable = mergeable;
    assert.match(checkEligibility(d).join(" "), /mergeability/);
  }
});
test("blocks security, change requests and unresolved discussions", () => {
  const d = data();
  d.pull.labels.push({name: "security-blocker"});
  d.reviews.push({state: "CHANGES_REQUESTED"});
  d.threads.push({isResolved: false, isOutdated: false});
  const all = checkEligibility(d).join(" ");
  assert.match(all, /security-blocker/);
  assert.match(all, /requested changes/);
  assert.match(all, /Unresolved review thread/);
});
test("does not bypass required approvals, missing rules or invalid squash policy", () => {
  const d = data();
  d.ruleset.rules[0].parameters.required_approving_review_count = 1;
  assert.match(checkEligibility(d).join(" "), /approval/);
  d.ruleset.rules[0].parameters.allowed_merge_methods = ["merge"];
  assert.match(checkEligibility(d).join(" "), /Squash/);
  d.ruleset.enforcement = "disabled";
  assert.match(checkEligibility(d).join(" "), /Branch protection/);
});
