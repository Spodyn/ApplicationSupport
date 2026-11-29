import {execFileSync} from 'node:child_process';
import {openSync, closeSync, unlinkSync} from 'node:fs';
import {resolve} from 'node:path';
import {parseArgs} from 'node:util';

/**
 * USI exact-SHA CI merge guard.
 * Owner decision 2026-11-29: trusted owner dispatch replaces Jira/lease
 * attestations. Approval is bound to exact PR HEAD and live main revision.
 *
 * This script runs from the trusted default branch. NEVER checkout PR code.
 */
export const REQUIRED_JOBS = Object.freeze(["configuration", "backend", "integration", "infrastructure", "openapi", "web", "fullstack", "validate"]);
// Deprecated compatibility symbol; labels do not authorize owner integration.
export const READY_LABEL = "usi/merge-ready";

export function checkOwnerApproval(approval, expected) {
  if (!approval) return ["Owner approval missing"];
  const errors = [];
  if (!Number.isSafeInteger(approval.ownerId) || approval.actorId !== approval.ownerId || approval.triggeringActorId !== approval.ownerId) errors.push("Dispatch is not authorized by repository owner");
  if (approval.event !== "workflow_dispatch" || approval.workflowPath !== ".github/workflows/usi-integration.yml" ||
      approval.headBranch !== "main" || approval.workflowRef !== expected.repository + "/.github/workflows/usi-integration.yml@refs/heads/main" ||
      approval.repository !== expected.repository) errors.push("Owner approval did not use trusted main workflow");
  if (approval.number !== expected.number || approval.headSha !== expected.headSha || approval.baseSha !== expected.baseSha ||
      approval.runHeadSha !== expected.baseSha) errors.push("Owner approval does not match current PR HEAD and main");
  return errors;
}

export function selectLatestCI(runs, workflowId, event, sha) {
  const candidates = runs.filter(run => run.workflow_id === workflowId && run.event === event && run.head_sha === sha);
  if (candidates.some(run => !Number.isSafeInteger(run.id) || !Number.isFinite(Date.parse(run.created_at)))) throw Error("Ambiguous CI run provenance");
  return candidates.sort((a,b) => Date.parse(b.created_at) - Date.parse(a.created_at) || b.id - a.id)[0];
}

export function checkEligibility({ pull, run, jobs, reviews = [], threads = [], ruleset, expectedBaseSha, ownerApproval }) {
  const errors = [];
  if (!pull || pull.state !== "open" || pull.draft) errors.push("PR is not open and ready");
  if (pull?.base?.ref !== "main") errors.push("PR does not target main");
  if (!pull?.head?.sha || !pull?.head?.repo?.full_name || pull.head.repo.full_name !== pull.base.repo.full_name) errors.push("External or unknown source repository");
  if (pull?.mergeable !== true) errors.push("PR conflicts or mergeability is unknown");
  const labels = new Set((pull?.labels || []).map(x => x.name));
  errors.push(...checkOwnerApproval(ownerApproval, {number:pull?.number, headSha:pull?.head?.sha, baseSha:expectedBaseSha, repository:pull?.base?.repo?.full_name}));
  for (const name of ["do-not-merge", "blocked", "security-blocker"]) {
    if (labels.has(name)) errors.push("Blocked by label: " + name);
  }
  if (!run || run.event !== "pull_request" || run.status !== "completed" || run.conclusion !== "success") errors.push("Exact successful pull_request CI run missing");
  if (run?.head_sha !== pull?.head?.sha) errors.push("CI SHA != current PR HEAD");
  const belongs = (run?.pull_requests || []).some(x => x.number === pull?.number && x.head?.sha === pull.head.sha);
  if (!belongs) errors.push("CI run is not proven to belong to this PR and HEAD");
  if (!run?.pull_requests?.some(x => x.number === pull?.number && x.base?.sha === expectedBaseSha)) errors.push("CI was tested against an outdated base or its base is unknown");
  if (!expectedBaseSha || expectedBaseSha !== pull?.base?.sha) errors.push("Main base changed during qualification");
  for (const job of REQUIRED_JOBS) {
    const hits = (jobs || []).filter(x => x.name === job);
    if (hits.length !== 1 || hits[0].status !== "completed" || hits[0].conclusion !== "success") errors.push("Required job not green: " + job);
  }
  for (const job of jobs || []) {
    if (job.status !== "completed" || job.conclusion !== "success") errors.push("Non-green CI job: " + job.name);
  }
  for (const review of reviews) {
    if (review.state === "CHANGES_REQUESTED" && !review.dismissedAt) errors.push("Unresolved requested changes");
  }
  for (const thread of threads) {
    if (!thread.isResolved && !thread.isOutdated) errors.push("Unresolved review thread");
  }
  const prRule = ruleset?.rules?.find(x => x.type === "pull_request")?.parameters;
  const ciRule = ruleset?.rules?.find(x => x.type === "required_status_checks")?.parameters;
  if (ruleset?.enforcement !== "active" || !prRule) errors.push("Branch protection not verified");
  const selectors = ruleset?.conditions?.ref_name;
  if (ruleset?.target !== "branch" || !selectors?.include?.some(ref => ["~DEFAULT_BRANCH", "~ALL", "refs/heads/main"].includes(ref)) ||
      !Array.isArray(selectors?.exclude) || selectors.exclude.length) errors.push("Ruleset main scope not verified");
  if ((prRule?.required_approving_review_count ?? 1) !== 0) errors.push("An effective human approval is still required");
  if (!prRule?.allowed_merge_methods?.includes("squash")) errors.push("Squash is not permitted");
  for (const context of REQUIRED_JOBS) {
    if (!ciRule?.required_status_checks?.some(x => x.context === context && x.integration_id === 15368)) {
      errors.push("Required check protection missing: " + context);
    }
  }
  if (ciRule?.strict_required_status_checks_policy !== true) errors.push("Strict up-to-date base protection missing");
  return errors;
}

const fetchJson = async (url, auth, opts = {}) => {
  const response = await fetch(url, {
    ...opts,
    headers: {
      Accept: "application/vnd.github+json",
      Authorization: "Bearer " + auth,
      "X-GitHub-Api-Version": "2022-11-28",
      ...opts.headers
    }
  });
  if (!response.ok) throw Error("GitHub HTTP " + response.status + " for " + url);
  return await response.json();
};

export async function qualifyPR({ owner, repo, number, auth, approvalInputs, request = fetchJson }) {
  const asJson = request;
  const api = "https://api.github.com/repos/" + owner + "/" + repo;
  const pull = await asJson(api + "/pulls/" + number, auth);
  const repository = await asJson(api, auth);
  const main = await asJson(api + "/git/ref/heads/main", auth);
  const ancestry = await asJson(api + "/compare/" + main.object.sha + "..." + pull.head.sha, auth);
  const workflow = await asJson(api + "/actions/workflows/ci.yml", auth);
  const allRuns = await asJson(api + "/actions/runs?head_sha=" + encodeURIComponent(pull.head.sha) + "&per_page=100", auth);
  if (!Array.isArray(allRuns.workflow_runs) || allRuns.workflow_runs.length >= 100 || allRuns.total_count > 100) throw Error("CI run pagination incomplete");
  const run = selectLatestCI(allRuns.workflow_runs, workflow.id, "pull_request", pull.head.sha);
  const push = selectLatestCI(allRuns.workflow_runs, workflow.id, "push", pull.head.sha);
  const jobs = run ? (await asJson(api + "/actions/runs/" + run.id + "/jobs?per_page=100", auth)).jobs : [];
  const pushJobs = push ? (await asJson(api + "/actions/runs/" + push.id + "/jobs?per_page=100", auth)).jobs : [];
  const dispatch = approvalInputs?.runId ? await asJson(api + "/actions/runs/" + approvalInputs.runId, auth) : null;
  const ownerApproval = dispatch ? {number, headSha:approvalInputs.headSha, baseSha:approvalInputs.baseSha,
    actorId:dispatch.actor?.id, triggeringActorId:dispatch.triggering_actor?.id, ownerId:repository.owner?.id,
    event:dispatch.event, workflowPath:dispatch.path, workflowRef:approvalInputs.workflowRef,
    headBranch:dispatch.head_branch, runHeadSha:dispatch.head_sha, repository:dispatch.head_repository?.full_name} : undefined;
  const reviews = await asJson(api + "/pulls/" + number + "/reviews?per_page=100", auth);
  const ruleset = await asJson(api + "/rulesets/21055765", auth);
  const graphql = await asJson("https://api.github.com/graphql", auth, {
    method: "POST",
    headers: {"Content-Type": "application/json"},
    body: JSON.stringify({
      query: "query($owner:String!,$repo:String!,$n:Int!){repository(owner:$owner,name:$repo){pullRequest(number:$n){reviewThreads(first:100){pageInfo{hasNextPage}nodes{isResolved isOutdated}}}}}",
      variables: {owner, repo, n: Number(number)}
    })
  });
  if (graphql.errors?.length) throw Error("Cannot verify review threads");
  const threadConnection = graphql.data?.repository?.pullRequest?.reviewThreads;
  if (!threadConnection || threadConnection.pageInfo?.hasNextPage) throw Error("Review-thread inspection incomplete");
  if (reviews.length === 100) throw Error("Review pagination incomplete");
  if (jobs.length >= 100 || pushJobs.length >= 100) throw Error("CI job pagination incomplete");
  const errors = checkEligibility({
    pull, run, jobs, reviews, threads: threadConnection.nodes,
    ruleset, expectedBaseSha: main.object.sha, ownerApproval
  });
  if (repository.default_branch !== "main") errors.push("Repository default branch changed; main ruleset scope must be reverified");
  if (ancestry.merge_base_commit?.sha !== main.object.sha) errors.push("PR branch does not include current main");
  if (!push || push.status !== "completed" || push.conclusion !== "success" || push.head_branch !== pull.head.ref || push.head_repository?.full_name !== pull.head.repo.full_name) errors.push("Exact successful push CI run missing");
  for (const job of REQUIRED_JOBS) {
    const hits = pushJobs.filter(x => x.name === job);
    if (hits.length !== 1 || hits[0].status !== "completed" || hits[0].conclusion !== "success") errors.push("Required push job not green: " + job);
  }
  if (pushJobs.some(job => job.status !== "completed" || job.conclusion !== "success")) errors.push("Non-green push CI job");
  return {errors, pull, run, dispatch, ownerId:repository.owner?.id, mainSha:main.object.sha};
}

export async function main(env = process.env, request = fetchJson) {
  const asJson = request;
  const auth = env.GH_TOKEN;
  const number = Number(env.USI_PR_NUMBER);
  const repository = env.GITHUB_REPOSITORY || "";
  if ((!auth && request === fetchJson) || !Number.isInteger(number) || number <= 0 || !/^[^/]+\/[^/]+$/.test(repository)) throw Error("Missing GitHub inputs");
  const [owner, repo] = repository.split("/");
  if (!["dry-run", "merge"].includes(env.USI_INTEGRATION_OPERATION)) throw Error("Explicit integration operation required");
  if (env.USI_INTEGRATION_OPERATION === "merge" && env.GITHUB_ACTIONS === "true") {
    throw Error("Merge requires owner-authenticated CLI; Actions tokens suppress downstream push CI");
  }
  const approvalInputs = {headSha:env.USI_APPROVED_HEAD_SHA, baseSha:env.USI_APPROVED_BASE_SHA,
    workflowRef:env.GITHUB_WORKFLOW_REF, runId:env.GITHUB_RUN_ID};
  const check = await qualifyPR({owner, repo, number, auth, approvalInputs, request});
  if (check.errors.length) {
    console.log("BLOCKED PR #" + number + ": " + check.errors.join("; "));
    throw Error("Integration qualification failed; no merge performed");
  }
  if (env.USI_INTEGRATION_OPERATION === "dry-run") {
    console.log("QUALIFIED DRY RUN PR #" + number + " " + check.pull.head.sha);
    return;
  }
  const identity = await asJson("https://api.github.com/user", auth);
  if (identity.id !== check.ownerId) throw Error("Merge requires owner-authenticated identity");
  const approvalTitle = `PR #${number} @ ${approvalInputs.headSha} on ${approvalInputs.baseSha}`;
  if (check.dispatch?.status !== "completed" || check.dispatch?.conclusion !== "success" || check.dispatch?.display_title !== approvalTitle) {
    throw Error("Successful exact-revision owner qualification run required");
  }
  // Requalify immediately before mutation to prevent stale HEAD/base/rule races.
  const latest = await qualifyPR({owner, repo, number, auth, approvalInputs, request});
  if (latest.errors.length || latest.pull.head.sha !== check.pull.head.sha || latest.pull.base.sha !== check.pull.base.sha) {
    throw Error("PR changed after gate evaluation; merge refused");
  }
  const api = "https://api.github.com/repos/" + owner + "/" + repo;
  const result = await asJson(api + "/pulls/" + number + "/merge", auth, {
    method: "PUT",
    headers: {"Content-Type": "application/json"},
    body: JSON.stringify({merge_method: "squash", sha: latest.pull.head.sha})
  });
  if (!result.merged || !result.sha) throw Error("GitHub did not confirm merge");
  console.log("MERGED PR #" + number + " " + result.sha + "; owner-approved exact HEAD " + latest.pull.head.sha + " base " + latest.mainSha);
}

// A shared git-directory lock serializes worktrees on this checkout. Never steal
// an existing lock; inspect an interrupted operation before removing it manually.
export async function withIntegrationLock(path, operation) {
  const fd = openSync(path, "wx", 0o600);
  try { return await operation(); }
  finally { closeSync(fd); unlinkSync(path); }
}

export async function ownerCli(args = process.argv.slice(2)) {
  const {values} = parseArgs({args, options:{
    'owner-cli':{type:'boolean'}, repository:{type:'string'}, pr:{type:'string'},
    head:{type:'string'}, base:{type:'string'}, 'approval-run':{type:'string'}
  }});
  if (!values['owner-cli']) throw Error("Explicit --owner-cli required");
  const transport = async (url, _auth, opts = {}) => {
    const cli = ['api',url,'--method',opts.method || 'GET','-H','Accept: application/vnd.github+json','-H','X-GitHub-Api-Version: 2022-11-28'];
    if (opts.body) cli.push('--input','-');
    return JSON.parse(execFileSync('gh',cli,{encoding:'utf8',input:opts.body,stdio:['pipe','pipe','pipe']}));
  };
  const common = execFileSync('git',['rev-parse','--path-format=absolute','--git-common-dir'],{encoding:'utf8'}).trim();
  await withIntegrationLock(resolve(common,'usi-owner-integration.lock'),()=>main({...process.env,
    GITHUB_REPOSITORY:values.repository,USI_PR_NUMBER:values.pr,
    USI_APPROVED_HEAD_SHA:values.head,USI_APPROVED_BASE_SHA:values.base,
    GITHUB_RUN_ID:values['approval-run'],USI_INTEGRATION_OPERATION:'merge',
    GITHUB_WORKFLOW_REF:values.repository+'/.github/workflows/usi-integration.yml@refs/heads/main'
  },transport));
}

if (process.argv[1]?.replaceAll("\\", "/").endsWith("/ci_merge.mjs")) {
  (process.argv.includes('--owner-cli') ? ownerCli() : main()).catch(error => { console.error(error); process.exitCode = 1; });
}
