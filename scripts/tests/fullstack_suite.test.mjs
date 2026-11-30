import assert from 'node:assert/strict'
import {mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync} from 'node:fs'
import {spawnSync} from 'node:child_process'
import {tmpdir} from 'node:os'
import {join, resolve} from 'node:path'
import test from 'node:test'
import {parseSuiteArgs, runFullstackSuite} from '../testing/fullstack-suite.mjs'

function fixture(t, overrides = {}) {
  const directory = mkdtempSync(join(tmpdir(), 'usi-fullstack-runner-'))
  t.after(() => {
    assert.ok(resolve(directory).startsWith(resolve(tmpdir()) + '/usi-fullstack-runner-')
      || resolve(directory).startsWith(resolve(tmpdir()) + '\\usi-fullstack-runner-'))
    rmSync(directory, {recursive: true})
  })
  const cli = join(directory, 'playwright-fixture.mjs')
  writeFileSync(cli, `
    import {appendFileSync, existsSync, mkdirSync, unlinkSync, writeFileSync} from 'node:fs'
    import {resolve} from 'node:path'
    const args = process.argv.slice(2)
    const option = name => {const exact = args.indexOf(name);return exact >= 0 ? args[exact + 1] : args.find(a => a.startsWith(name + '='))?.slice(name.length + 1)}
    const list = args.includes('--list')
    const total = Number(process.env.FAKE_COUNT ?? 32)
    const shard = (option('--shard') ?? '1/1').split('/').map(Number)
    let selected = Array.from({length: total}, (_, index) => index + 1)
    if (option('--grep') === 'selected [only]') selected = selected.slice(0, 1)
    if (option('--grep') === 'nothing') selected = []
    selected = selected.slice(Math.floor((shard[0] - 1) * selected.length / shard[1]), Math.floor(shard[0] * selected.length / shard[1]))
    if (process.env.BROKEN_UNION && shard[0] === 2) selected = selected.map(n => n + 1000)
    const specs = selected.map(id => ({id: 'test-' + id, title: 'Workflow ' + id,
      tests: [{projectId: 'chromium', expectedStatus: 'passed'}]}))
    const report = {suites: [{specs}], errors: [], stats: {expected: selected.length, unexpected: 0, skipped: 0, flaky: 0}}
    const log = entry => appendFileSync('calls.jsonl', JSON.stringify(entry) + '\\n')
    if (list) {log({kind: 'list', args});console.log(JSON.stringify(report))}
    else {
      const batch = process.env.USI_FULLSTACK_BATCH
      if (existsSync('stack.lock')) throw Error('Prior disposable stack is still active')
      writeFileSync('stack.lock', String(process.pid), {flag: 'wx'})
      log({kind: 'start', batch, pid: process.pid, args})
      const evidence = resolve('test-results/fullstack', batch)
      mkdirSync(evidence, {recursive: true})
      if (process.env.SKIP_BATCH === batch) {report.stats.skipped = 1; report.stats.expected--}
      if (process.env.FAIL_BATCH === batch) {report.stats.unexpected = 1; report.stats.expected--; process.exitCode = 7}
      if (!process.env.NO_REPORT) writeFileSync(resolve(evidence, 'results.json'), JSON.stringify(report))
      writeFileSync(resolve(evidence, 'trace-preserved.txt'), batch)
      unlinkSync('stack.lock')
      log({kind: 'teardown', batch})
      if (process.env.TEARDOWN_FAIL) process.exitCode = 9
    }
  `)
  return {
    directory,
    cli,
    run: args => runFullstackSuite({args, webRoot: directory, cli, env: {...process.env, ...overrides}}),
    calls: () => readFileSync(join(directory, 'calls.jsonl'), 'utf8').trim().split('\n').map(JSON.parse),
    summary: () => JSON.parse(readFileSync(join(directory, 'test-results/fullstack/suite-summary.json'), 'utf8')),
  }
}

test('32 real process test identities are partitioned once, each stack ends before the next begins', async t => {
  const f = fixture(t)
  assert.equal(await f.run([]), 0)
  assert.equal(f.summary().selectedTests, 32)
  assert.deepEqual(f.summary().results.map(r => r.tests), [10, 11, 11])
  assert.deepEqual(f.summary().results.map(r => r.status), ['PASS', 'PASS', 'PASS'])
  const activity = f.calls().filter(c => c.kind !== 'list')
  assert.deepEqual(activity.map(c => c.kind), ['start', 'teardown', 'start', 'teardown', 'start', 'teardown'])
  assert.equal(new Set(activity.filter(c => c.kind === 'start').map(c => c.pid)).size, 3)
  for (const result of f.summary().results) {
    assert.equal(readFileSync(join(f.directory, 'test-results/fullstack', result.batch, 'trace-preserved.txt'), 'utf8'), result.batch)
  }
})

test('grep and special characters are forwarded exactly and three repetitions create fresh stacks without native repeat', async t => {
  const f = fixture(t)
  assert.equal(await f.run(['--grep', 'selected [only]', '--repeat-each=3']), 0)
  assert.equal(f.summary().repetitions, 3)
  assert.equal(f.summary().batchesPerRepetition, 1)
  const runs = f.calls().filter(c => c.kind === 'start')
  assert.equal(runs.length, 3)
  for (const run of runs) {
    assert.deepEqual(run.args.slice(3, 5), ['--grep', 'selected [only]'])
    assert.ok(run.args.includes('--fully-parallel') && run.args.includes('--workers=1') && run.args.includes('--retries=0'))
    assert.ok(!run.args.some(a => a.startsWith('--repeat-each')))
  }
  assert.equal(new Set(runs.map(r => r.batch)).size, 3)
})

test('a failed batch cannot be hidden by successful later batches and every diagnostic is preserved', async t => {
  const f = fixture(t, {FAIL_BATCH: 'repetition-1-batch-1-of-3'})
  assert.equal(await f.run([]), 7)
  assert.deepEqual(f.summary().results.map(r => r.status), ['FAIL', 'PASS', 'PASS'])
  assert.equal(f.calls().filter(c => c.kind === 'teardown').length, 3)
})

test('missing, skipped and dirty-teardown results fail qualification', async t => {
  for (const env of [{NO_REPORT: '1'}, {SKIP_BATCH: 'repetition-1-batch-1-of-1'}, {TEARDOWN_FAIL: '1'}]) {
    const f = fixture(t, {...env, FAKE_COUNT: '1'})
    assert.notEqual(await f.run([]), 0)
    assert.equal(f.summary().results[0].status, 'FAIL')
  }
})

test('a prior successful report cannot qualify a child that produces no new report', async t => {
  const f = fixture(t, {NO_REPORT: '1', FAKE_COUNT: '1'})
  const evidence = join(f.directory, 'test-results/fullstack/repetition-1-batch-1-of-1')
  mkdirSync(evidence, {recursive: true})
  writeFileSync(join(evidence, 'results.json'), JSON.stringify({suites: [{specs: [{id: 'test-1', tests: [{projectId: 'chromium', expectedStatus: 'passed'}]}]}],
    errors: [], stats: {expected: 1, unexpected: 0, skipped: 0, flaky: 0}}))
  assert.notEqual(await f.run([]), 0)
})

test('a failed batch returns a real nonzero operating-system process exit', t => {
  const f = fixture(t)
  const entry = join(f.directory, 'run.mjs')
  writeFileSync(entry, `import {runFullstackSuite} from ${JSON.stringify(new URL('../testing/fullstack-suite.mjs', import.meta.url).href)}; process.exitCode = await runFullstackSuite({webRoot:${JSON.stringify(f.directory)},cli:${JSON.stringify(f.cli)}});`)
  const result = spawnSync(process.execPath, [entry], {encoding: 'utf8', env: {...process.env, FAKE_COUNT: '1', FAIL_BATCH: 'repetition-1-batch-1-of-1'}})
  assert.equal(result.status, 7, result.stderr)
  assert.equal(f.summary().results[0].status, 'FAIL')
})

test('empty discovery and a wrong shard union fail before any stack is started', async t => {
  for (const [env, args] of [[{}, ['--grep', 'nothing']], [{BROKEN_UNION: '1'}, []]]) {
    const f = fixture(t, env)
    await assert.rejects(() => f.run(args), /No full-stack tests|Shard union/)
    assert.equal(f.calls().filter(c => c.kind === 'start').length, 0)
  }
})

test('list remains read-only and options cannot bypass serial full-suite qualification', async t => {
  const f = fixture(t)
  assert.equal(await f.run(['--list', '--grep', 'selected [only]', '--reporter=json']), 0)
  assert.equal(f.calls().filter(c => c.kind === 'start').length, 0)
  assert.equal(parseSuiteArgs(['--repeat-each', '3']).repetitions, 3)
  assert.deepEqual(parseSuiteArgs(['-g', '--repeat-each=3']).forwarded, ['-g', '--repeat-each=3'])
  assert.equal(parseSuiteArgs(['-g', '--repeat-each=3']).repetitions, 1)
  for (const args of [['--repeat-each=0'], ['--repeat-each=no'], ['--shard=1/2'], ['--retries=1'], ['--workers=2'], ['--config', 'other']]) {
    assert.throws(() => parseSuiteArgs(args))
  }
})
