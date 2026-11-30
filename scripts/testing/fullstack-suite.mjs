import {spawn} from 'node:child_process'
import {mkdir, readFile, rm, writeFile} from 'node:fs/promises'
import {createRequire} from 'node:module'
import {resolve} from 'node:path'
import {fileURLToPath, pathToFileURL} from 'node:url'

const WEB = fileURLToPath(new URL('../../apps/web/', import.meta.url))
const CONFIG = 'playwright.fullstack.config.ts'
const MAX_TESTS = 12

export function parseSuiteArgs(args) {
  const forwarded = []
  let repetitions = 1
  for (let index = 0; index < args.length; index++) {
    const value = args[index]
    if (value === '--') continue
    if (['--grep', '-g', '--grep-invert', '--project'].includes(value)) {
      if (args[index + 1] === undefined) throw Error(`Missing value for ${value}`)
      forwarded.push(value, args[++index])
      continue
    }
    if (value === '--repeat-each' || value.startsWith('--repeat-each=')) {
      const count = value === '--repeat-each' ? args[++index] : value.slice(14)
      if (!/^[1-9][0-9]*$/.test(count ?? '') || Number(count) > 100) throw Error('repeat-each must be between 1 and 100')
      repetitions = Number(count)
    } else {
      if (/^(--shard|--workers|--retries|--config|--output|--reporter|--pass-with-no-tests)(=|$)/.test(value) || value === '-c' || value === '-j') {
        throw Error(`The full-stack runner owns ${value}; use filters/project options to select tests`)
      }
      forwarded.push(value)
    }
  }
  return {forwarded, repetitions}
}

export function reportKeys(report) {
  if (!Array.isArray(report.suites) || report.errors?.length) throw Error('Playwright discovery/report failed')
  const keys = []
  const visit = suite => {
    for (const spec of suite.specs ?? []) for (const test of spec.tests ?? []) {
      if (test.expectedStatus !== 'passed') throw Error(`Skipped/expected-failure test is not qualification: ${spec.title}`)
      if (!spec.id || !test.projectId) throw Error('Playwright test identity is missing')
      keys.push(`${spec.id}:${test.projectId}`)
    }
    for (const nested of suite.suites ?? []) visit(nested)
  }
  report.suites.forEach(visit)
  if (new Set(keys).size !== keys.length) throw Error('Duplicate Playwright test identities')
  return keys.sort()
}

function sameKeys(actual, expected) {
  return actual.length === expected.length && actual.every((key, index) => key === expected[index])
}

async function execute(cli, args, cwd, env, capture = false) {
  return new Promise((resolveResult, reject) => {
    const child = spawn(process.execPath, [cli, 'test', '--config', CONFIG, ...args], {
      cwd, env, stdio: capture ? ['ignore', 'pipe', 'inherit'] : 'inherit', windowsHide: true,
    })
    let stdout = ''
    let interrupted = false
    child.stdout?.on('data', data => { stdout += data })
    const interrupt = signal => { interrupted = true; child.kill(signal) }
    const onInterrupt = () => interrupt('SIGINT')
    const onTerminate = () => interrupt('SIGTERM')
    process.once('SIGINT', onInterrupt)
    process.once('SIGTERM', onTerminate)
    const clean = () => { process.off('SIGINT', onInterrupt); process.off('SIGTERM', onTerminate) }
    child.once('error', error => { clean(); reject(error) })
    child.once('close', (code, signal) => { clean(); resolveResult({code: code ?? 1, signal, stdout, interrupted}) })
  })
}

export async function runFullstackSuite({args = [], webRoot = WEB, cli, env = process.env} = {}) {
  cli ??= createRequire(resolve(webRoot, 'package.json')).resolve('@playwright/test/cli')
  // Native read-only discovery/help remains useful without starting infrastructure.
  if (args.includes('--list') || args.includes('--help') || args.includes('-h')) {
    return (await execute(cli, args, webRoot, env)).code
  }
  const {forwarded, repetitions} = parseSuiteArgs(args)
  const base = [...forwarded, '--fully-parallel', '--workers=1', '--retries=0']
  const discover = async extra => {
    const result = await execute(cli, [...base, ...extra, '--list', '--reporter=json'], webRoot, env, true)
    if (result.code !== 0 || result.signal) throw Error(`Playwright discovery exited ${result.code}`)
    return reportKeys(JSON.parse(result.stdout))
  }
  const expected = await discover([])
  if (!expected.length) throw Error('No full-stack tests matched; nothing was qualified')
  const shards = Math.ceil(expected.length / MAX_TESTS)
  const groups = []
  for (let index = 1; index <= shards; index++) {
    const keys = await discover([`--shard=${index}/${shards}`])
    if (!keys.length || keys.length > MAX_TESTS) throw Error('Shard is empty or exceeds the isolated batch bound; split serial test groups')
    groups.push({shard: index, keys})
  }
  if (!sameKeys(groups.flatMap(group => group.keys).sort(), expected)) throw Error('Shard union does not equal the complete selected suite')

  const summaryFile = resolve(webRoot, 'test-results/fullstack/suite-summary.json')
  await mkdir(resolve(webRoot, 'test-results/fullstack'), {recursive: true})
  const summary = {selectedTests: expected.length, repetitions, batchesPerRepetition: shards, results: []}
  const save = () => writeFile(summaryFile, JSON.stringify(summary, null, 2) + '\n')
  await save()
  let failure = 0
  for (let repetition = 1; repetition <= repetitions; repetition++) for (const group of groups) {
    const batch = `repetition-${repetition}-batch-${group.shard}-of-${shards}`
    const result = {batch, tests: group.keys.length, status: 'RUNNING'}
    summary.results.push(result)
    await save()
    console.log(`Full-stack ${batch}: ${group.keys.length} tests, fresh disposable stack`)
    try {
      const reportFile = resolve(webRoot, `test-results/fullstack/${batch}/results.json`)
      // Only the runner-owned machine receipt is removed. A previous successful
      // report must never substitute for a child that emits no new receipt.
      await rm(reportFile, {force: true})
      const child = await execute(cli, [...base, `--shard=${group.shard}/${shards}`], webRoot,
        {...env, USI_FULLSTACK_BATCH: batch})
      result.exitCode = child.code
      if (child.interrupted || child.signal) {
        result.status = 'CANCELLED'
        await save()
        return 130
      }
      if (child.code !== 0 || child.signal) {
        failure ||= child.code || 1
        result.status = 'FAIL'
      } else {
        const report = JSON.parse(await readFile(reportFile, 'utf8'))
        if (!sameKeys(reportKeys(report), group.keys) || report.stats?.expected !== group.keys.length
            || report.stats?.unexpected !== 0 || report.stats?.skipped !== 0 || report.stats?.flaky !== 0) {
          throw Error('Batch did not execute every planned test successfully without skips/flaky results')
        }
        result.status = 'PASS'
      }
    } catch (error) {
      failure ||= 1
      result.status = 'FAIL'
      result.error = error.message
      console.error(`${batch}: ${error.message}`)
    }
    await save()
  }
  return failure
}

if (process.argv[1] && import.meta.url === pathToFileURL(resolve(process.argv[1])).href) {
  try { process.exitCode = await runFullstackSuite({args: process.argv.slice(2)}) }
  catch (error) { console.error(error.message); process.exitCode = 1 }
}
