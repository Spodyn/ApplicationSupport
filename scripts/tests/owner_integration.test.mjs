import test from 'node:test';
import {mkdtempSync, rmSync, existsSync, readFileSync} from 'node:fs';
import {tmpdir} from 'node:os';
import {join} from 'node:path';
import assert from 'node:assert/strict';
import {checkOwnerApproval, selectLatestCI, qualifyPR, main, REQUIRED_JOBS, withIntegrationLock} from '../ci_merge.mjs';

const head = 'a'.repeat(40), base = 'b'.repeat(40);
const approval = () => ({number: 172, headSha: head, baseSha: base, ownerId: 80603563,
  event: 'workflow_dispatch', actorId: 80603563, triggeringActorId: 80603563,
  workflowPath: '.github/workflows/usi-integration.yml', headBranch: 'main', runHeadSha: base,
  repository: 'Spodyn/ApplicationSupport', workflowRef: 'Spodyn/ApplicationSupport/.github/workflows/usi-integration.yml@refs/heads/main'});

test('owner dispatch authorizes exact PR/head/base without Jira, labels or lease assertions', () => {
  assert.deepEqual(checkOwnerApproval(approval(), {number:172, headSha:head, baseSha:base, repository:'Spodyn/ApplicationSupport'}), []);
});

test('missing, foreign, stale, replayed and untrusted owner approvals fail closed', () => {
  const expected = {number:172, headSha:head, baseSha:base, repository:'Spodyn/ApplicationSupport'};
  assert(checkOwnerApproval(undefined, expected).length);
  for (const change of [
    {number:173}, {headSha:'c'.repeat(40)}, {baseSha:'c'.repeat(40)}, {ownerId:undefined},
    {actorId:1}, {triggeringActorId:1}, {event:'pull_request'}, {headBranch:'feature'},
    {runHeadSha:head}, {workflowPath:'.github/workflows/lookalike.yml'}, {repository:'other/repo'},
    {workflowRef:'Spodyn/ApplicationSupport/.github/workflows/usi-integration.yml@refs/heads/feature'},
  ]) assert(checkOwnerApproval({...approval(),...change},expected).length, JSON.stringify(change));
});

test('newest trusted CI attempt cannot be replaced by an older green or a lookalike workflow', () => {
  const good = {id:1, workflow_id:25, event:'pull_request', head_sha:head, created_at:'2026-11-29T10:00:00Z', conclusion:'success'};
  const failed = {...good,id:2,created_at:'2026-11-29T10:01:00Z',conclusion:'failure',pull_requests:[]};
  const fake = {...good,id:3,workflow_id:26,created_at:'2026-11-29T10:02:00Z'};
  assert.equal(selectLatestCI([fake,good,failed],25,'pull_request',head), failed);
  assert.equal(selectLatestCI([good,fake],25,'push',head), undefined);
  assert.throws(() => selectLatestCI([{...good,created_at:'invalid'}],25,'pull_request',head));
});

function githubFixture(t, override = () => undefined) {
  const repository = 'Spodyn/ApplicationSupport';
  const jobs = REQUIRED_JOBS.map(name => ({name,status:'completed',conclusion:'success'}));
  const pull = {number:172,state:'open',draft:false,mergeable:true,labels:[],
    base:{ref:'main',sha:base,repo:{full_name:repository}},head:{sha:head,ref:'feature',repo:{full_name:repository}}};
  const run = {id:11,workflow_id:25,event:'pull_request',head_sha:head,created_at:'2026-11-29T10:00:00Z',status:'completed',conclusion:'success',
    pull_requests:[{number:172,head:{sha:head},base:{sha:base}}]};
  const push = {...run,id:12,event:'push',head_branch:'feature',head_repository:{full_name:repository}};
  const calls = [];
  t.mock.method(globalThis,'fetch',async (url,options={}) => {
    const path = new URL(url).pathname;
    calls.push({path,method:options.method ?? 'GET',body:options.body});
    const replacement = override({path,options,calls,pull,run,push,jobs});
    if (replacement instanceof Response) return replacement;
    let value = replacement;
    if (value === undefined) {
      if (path === '/repos/'+repository) value={owner:{id:80603563},default_branch:'main'};
      else if (path === '/user') value={id:80603563};
      else if (path.endsWith('/pulls/172')) value=pull;
      else if (path.endsWith('/git/ref/heads/main')) value={object:{sha:base}};
      else if (path.includes('/compare/')) value={merge_base_commit:{sha:base}};
      else if (path.endsWith('/actions/workflows/ci.yml')) value={id:25};
      else if (path.endsWith('/actions/runs')) value={workflow_runs:[run,push],total_count:2};
      else if (path.endsWith('/jobs')) value={jobs};
      else if (path.endsWith('/actions/runs/99')) value={actor:{id:80603563},triggering_actor:{id:80603563},event:'workflow_dispatch',
        status:'completed',conclusion:'success',display_title:`PR #172 @ ${head} on ${base}`,
        path:'.github/workflows/usi-integration.yml',head_branch:'main',head_sha:base,head_repository:{full_name:repository}};
      else if (path.endsWith('/reviews')) value=[];
      else if (path.endsWith('/rulesets/21055765')) value={enforcement:'active',target:'branch',conditions:{ref_name:{include:['~DEFAULT_BRANCH'],exclude:[]}},rules:[
        {type:'pull_request',parameters:{required_approving_review_count:0,allowed_merge_methods:['squash']}},
        {type:'required_status_checks',parameters:{strict_required_status_checks_policy:true,required_status_checks:REQUIRED_JOBS.map(context=>({context,integration_id:15368}))}}]};
      else if (path === '/graphql') value={data:{repository:{pullRequest:{reviewThreads:{pageInfo:{hasNextPage:false},nodes:[]}}}}};
      else if (path.endsWith('/merge')) value={merged:true,sha:'c'.repeat(40)};
      else throw Error('Unexpected GitHub fixture route: '+path);
    }
    return new Response(JSON.stringify(value),{status:200,headers:{'Content-Type':'application/json'}});
  });
  return {calls,env:{GH_TOKEN:'example',USI_PR_NUMBER:'172',GITHUB_REPOSITORY:repository,GITHUB_RUN_ID:'99',
    GITHUB_WORKFLOW_REF:repository+'/.github/workflows/usi-integration.yml@refs/heads/main',
    USI_APPROVED_HEAD_SHA:head,USI_APPROVED_BASE_SHA:base,USI_INTEGRATION_OPERATION:'dry-run'}};
}

test('owner dry-run verifies both CI runs without labels or merge mutation', async t => {
  const f=githubFixture(t);
  await main(f.env);
  assert.equal(f.calls.filter(call=>call.path.endsWith('/merge')).length,0);
  assert.equal(f.calls.filter(call=>call.path.endsWith('/jobs')).length,2);
});

test('owner merge requalifies before protected squash and pins the approved HEAD', async t => {
  const f=githubFixture(t);
  await main({...f.env,USI_INTEGRATION_OPERATION:'merge'});
  assert.equal(f.calls.filter(call=>call.path.endsWith('/pulls/172')).length,2);
  const writes=f.calls.filter(call=>call.method==='PUT');
  assert.equal(writes.length,1);
  assert.deepEqual(JSON.parse(writes[0].body),{merge_method:'squash',sha:head});
  assert(f.calls.every(call=>call.method!=='DELETE'));
});

for (const [label,override] of [
  ['missing owner dispatch',({path})=>path.endsWith('/actions/runs/99') ? {event:'workflow_run'} : undefined],
  ['foreign rerun actor',({path})=>path.endsWith('/actions/runs/99') ? {actor:{id:80603563},triggering_actor:{id:1}} : undefined],
  ['newer failed PR CI',({path,run,push})=>path.endsWith('/actions/runs') ? {workflow_runs:[run,push,{...run,id:13,created_at:'2026-11-29T10:01:00Z',conclusion:'failure',pull_requests:[]}]} : undefined],
  ['incomplete CI pagination',({path,run})=>path.endsWith('/actions/runs') ? {workflow_runs:[run],total_count:101} : undefined],
  ['retargeted default-branch protection',({path})=>path==='/repos/Spodyn/ApplicationSupport' ? {owner:{id:80603563},default_branch:'other'} : undefined],
  ['unknown CI base',({path,run,push})=>path.endsWith('/actions/runs') ? {workflow_runs:[{...run,pull_requests:[{number:172,head:{sha:head}}]},push]} : undefined],
  ['outdated branch ancestry',({path})=>path.includes('/compare/') ? {merge_base_commit:{sha:'d'.repeat(40)}} : undefined],
  ['API authorization failure',({path})=>path.endsWith('/reviews') ? new Response('{}',{status:403}) : undefined],
  ['review pagination',({path})=>path.endsWith('/reviews') ? Array.from({length:100},()=>({state:'COMMENTED'})) : undefined],
  ['incomplete review threads',({path})=>path==='/graphql' ? {data:{repository:{pullRequest:{reviewThreads:{pageInfo:{hasNextPage:true},nodes:[]}}}}} : undefined],
  ['racing HEAD',({path,calls,pull})=>path.endsWith('/pulls/172') && calls.filter(c=>c.path.endsWith('/pulls/172')).length===2 ? {...pull,head:{...pull.head,sha:'d'.repeat(40)}} : undefined],
  ['racing main',({path,calls})=>path.endsWith('/git/ref/heads/main') && calls.filter(c=>c.path.endsWith('/git/ref/heads/main')).length===2 ? {object:{sha:'d'.repeat(40)}} : undefined],
]) test(label+' cannot merge',async t=>{
  const f=githubFixture(t,override);
  await assert.rejects(main({...f.env,USI_INTEGRATION_OPERATION:'merge'}));
  assert.equal(f.calls.filter(call=>call.path.endsWith('/merge')).length,0);
});

for (const status of ['failure','skipped','cancelled','in_progress','missing','duplicate']) {
  test('push '+status+' cannot be hidden by successful PR CI',async t=>{
    const f=githubFixture(t,({path,jobs})=>{
      if (!path.endsWith('/runs/12/jobs')) return undefined;
      let result=structuredClone(jobs);
      if(status==='missing') result=result.filter(job=>job.name!=='web');
      else if(status==='duplicate') result.push({...result[0]});
      else Object.assign(result.find(job=>job.name==='web'),{conclusion:status==='in_progress'?null:status,status:status==='in_progress'?'in_progress':'completed'});
      return {jobs:result};
    });
    await assert.rejects(main({...f.env,USI_INTEGRATION_OPERATION:'merge'}));
    assert.equal(f.calls.filter(call=>call.path.endsWith('/merge')).length,0);
  });
}

test('GitHub strict protection rejection is surfaced without bypass or fallback write',async t=>{
  const f=githubFixture(t,({path})=>path.endsWith('/merge') ? new Response('{}',{status:409}) : undefined);
  await assert.rejects(main({...f.env,USI_INTEGRATION_OPERATION:'merge'}),/409/);
  assert.equal(f.calls.filter(call=>call.method==='PUT').length,1);
});

test('Actions token cannot merge and suppress downstream push CI', async t => {
  const f=githubFixture(t);
  await assert.rejects(main({...f.env,GITHUB_ACTIONS:'true',USI_INTEGRATION_OPERATION:'merge'}),/owner-authenticated/);
  assert.equal(f.calls.filter(call=>call.method==='PUT').length,0);
});

for (const [name, override] of [
  ['foreign CLI identity', ({path})=>path==='/user' ? {id:1} : undefined],
  ['unfinished owner qualification', ({path})=>path.endsWith('/actions/runs/99') ? {actor:{id:80603563},triggering_actor:{id:80603563},event:'workflow_dispatch',path:'.github/workflows/usi-integration.yml',head_branch:'main',head_sha:base,head_repository:{full_name:'Spodyn/ApplicationSupport'},status:'in_progress'} : undefined],
  ['mismatched qualification title', ({path})=>path.endsWith('/actions/runs/99') ? {actor:{id:80603563},triggering_actor:{id:80603563},event:'workflow_dispatch',path:'.github/workflows/usi-integration.yml',head_branch:'main',head_sha:base,head_repository:{full_name:'Spodyn/ApplicationSupport'},status:'completed',conclusion:'success',display_title:'another PR'} : undefined],
]) test(name+' cannot merge',async t=>{
  const f=githubFixture(t,override);
  await assert.rejects(main({...f.env,USI_INTEGRATION_OPERATION:'merge'}));
  assert.equal(f.calls.filter(call=>call.method==='PUT').length,0);
});

test('shared checkout lock refuses concurrent worktrees and releases on failure',async()=>{
  const directory=mkdtempSync(join(tmpdir(),'usi-'));
  const lock=join(directory,'integration.lock');
  try {
    await withIntegrationLock(lock,async()=>{
      assert(existsSync(lock));
      await assert.rejects(withIntegrationLock(lock,async()=>assert.fail('concurrent operation')),/EEXIST/);
    });
    assert.equal(existsSync(lock),false);
    await assert.rejects(withIntegrationLock(lock,async()=>{throw Error('operation failed');}),/operation failed/);
    assert.equal(existsSync(lock),false);
  } finally {rmSync(directory,{recursive:true});}
});

test('trusted owner workflow cannot perform an Actions-token merge',()=>{
  const workflow=readFileSync(new URL('../../.github/workflows/usi-integration.yml',import.meta.url),'utf8');
  assert.match(workflow,/options: \[dry-run\]/);
  assert.doesNotMatch(workflow,/contents: write|pull-requests: write|options:.*merge/);
  assert.match(workflow,/run-name:.*inputs.expected_head_sha.*inputs.expected_base_sha/);
});
