import { defineConfig, devices } from '@playwright/test'

const port = Number(process.env.USI_TEST_PORT ?? 3190)
const batch = process.env.USI_FULLSTACK_BATCH
if (batch && !/^repetition-[1-9][0-9]*-batch-[1-9][0-9]*-of-[1-9][0-9]*$/.test(batch)) throw Error('Invalid full-stack batch identity')
const evidence = batch ? `test-results/fullstack/${batch}` : 'test-results/fullstack'
const html = batch ? `playwright-report/fullstack/${batch}` : 'playwright-report/fullstack/direct'
export default defineConfig({
  testDir: './tests/fullstack', outputDir: evidence,
  globalTeardown: '../../scripts/testing/fullstack-teardown.mjs',
  fullyParallel: false, workers: 1, retries: 0, forbidOnly: Boolean(process.env.CI),
  timeout: 60_000, expect: {timeout: 15_000},
  use: {baseURL: `http://127.0.0.1:${port}`, serviceWorkers: 'allow', trace: 'retain-on-failure', screenshot: 'only-on-failure'},
  reporter: process.env.CI
    ? [['github'], ['html', {open: 'never', outputFolder: html}], ['junit', {outputFile: `${evidence}/junit.xml`}], ['json', {outputFile: `${evidence}/results.json`}]]
    : [['list'], ['html', {open: 'never', outputFolder: html}], ['junit', {outputFile: `${evidence}/junit.xml`}], ['json', {outputFile: `${evidence}/results.json`}]],
  // Use the pinned full browser's headless mode. Headless Shell crashed with
  // SIGSEGV while creating a peer context on Linux CI (run 46303531673).
  projects: [{name: 'real-stack-chromium', use: {...devices['Desktop Chrome'], channel: 'chromium'}}],
  webServer: {
    command: 'node ../../scripts/testing/fullstack.mjs',
    url: `http://127.0.0.1:${port}/__test/ready`, reuseExistingServer: false,
    timeout: 240_000, stdout: 'pipe', stderr: 'pipe',
  },
})
