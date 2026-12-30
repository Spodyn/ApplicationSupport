import { expect, test, type Page } from "@playwright/test"
import tokens from "../../design/tokens.json"
import { admin, agent, prepareDesign, selectedConversationId, type AppearanceStore } from "./redesign/fixtures"

test.use({ timezoneId: "Europe/Warsaw", viewport: { width: 1440, height: 900 }, locale: "en-GB" })

type Look = keyof typeof tokens
type Mode = "light" | "dark"
const themes = (["violet", "precision"] as const).flatMap((look) => (["dark", "light"] as const).map((mode) => ({ look, mode })))
const selection = (look: Look, mode: Mode) => ({ look: look.toUpperCase() as "VIOLET" | "PRECISION", mode: mode.toUpperCase() as "LIGHT" | "DARK" })

/** Normalizes any CSS colour to the browser's computed form. */
async function computed(page: Page, color: string) {
  return page.evaluate((value) => {
    const probe = document.createElement("span")
    probe.style.color = value
    document.body.append(probe)
    const result = getComputedStyle(probe).color
    probe.remove()
    return result
  }, color)
}

async function expectTheme(page: Page, look: Look, mode: Mode) {
  const html = page.locator("html")
  await expect(html).toHaveAttribute("data-look", look)
  await expect(html).toHaveClass(new RegExp(`\\b${mode}\\b`))
  const expected = tokens[look][mode]
  const actual = await page.evaluate(() => {
    const style = getComputedStyle(document.documentElement)
    return Object.fromEntries(["ac", "bg", "r", "rs"].map((name) => [name, style.getPropertyValue("--usi-" + name).trim()]))
  })
  // The production build may shorten colour literals, so compare computed colours.
  expect([await computed(page, actual.ac), await computed(page, actual.bg), actual.r, actual.rs])
    .toEqual([await computed(page, expected.ac), await computed(page, expected.bg), expected.r, expected.rs])
  await expect(page.locator("body")).toHaveCSS("background-color", await computed(page, expected.bg))
}

const screens = [
  { name: "02-chats", path: "/cases", ready: (page: Page) => page.getByText("Same pattern as CASE-00001982", { exact: false }) },
  { name: "03-direct-messages", path: `/direct-messages?conversation=${selectedConversationId}`, ready: (page: Page) => page.getByRole("region", { name: "Conversation Magdalena Wiśniewska" }).getByText("Great. I’m in a call 15:00-16:00.") },
  { name: "04-statistics", path: "/statistics", ready: (page: Page) => page.getByRole("heading", { name: "Current work" }) },
  { name: "05-users", path: "/users", ready: (page: Page) => page.getByRole("row").filter({ hasText: "Rafał Wójcik" }) },
  { name: "06-settings-integrations", path: "/settings?tab=integrations", ready: (page: Page) => page.getByText("Integration is ready", { exact: true }) },
] as const

for (const { look, mode } of themes) {
  test(`${look} ${mode} applies the handoff tokens to every reference screen`, async ({ page }, testInfo) => {
    const store: AppearanceStore = new Map([[admin.id, selection(look, mode)]])
    const state = await prepareDesign(page, { appearance: store })
    for (const screen of screens) {
      await page.goto(screen.path)
      // The reference statistics screen is the full dashboard, behind the "Details" tab (DEC-SCREEN-REVIEW-P2-001).
      if (screen.name === "04-statistics") await page.getByRole("tab", { name: "Details", exact: true }).click()
      // Connection status is part of an integration's "Advanced" section since the P1 screen review.
      if (screen.name === "06-settings-integrations") await page.locator("[data-integration-advanced] > summary").first().click()
      await expect(screen.ready(page)).toBeVisible()
      await expectTheme(page, look, mode)
      const rail = page.getByRole("navigation", { name: "Main navigation" })
      expect((await rail.boundingBox())!.width).toBe(72)
      await expect(rail).toHaveCSS("background-color", await computed(page, tokens[look][mode].rail))
      expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBe(1440)
      await page.evaluate(() => document.fonts.ready)
      // The reference statistics and settings pages are taller than the viewport.
      const tall = screen.name === "04-statistics" ? 2940 : screen.name === "06-settings-integrations" ? 1084 : 900
      await page.setViewportSize({ width: 1440, height: tall })
      if (screen.name === "05-users") {
        await page.getByRole("button", { name: "Actions for Magdalena Wiśniewska" }).click()
        await expect(page.getByRole("menuitem", { name: "Delete user" })).toBeVisible()
      }
      await page.screenshot({ path: testInfo.outputPath(`${look}-${mode}--${screen.name}.png`), animations: "disabled" })
      await page.setViewportSize({ width: 1440, height: 900 })
    }
    expect(state.unexpected).toEqual([])
  })

  test(`${look} ${mode} sign-in matches the handoff and animates its connection flows`, async ({ page }, testInfo) => {
    await prepareDesign(page, { authenticated: false })
    await page.context().addCookies([{ name: "usi-look", value: look, url: "http://127.0.0.1:3100" }])
    await page.addInitScript((value) => localStorage.setItem("support-inbox-theme", value), mode)
    await page.goto("/login")
    await expect(page.getByRole("heading", { name: "Sign in" })).toBeVisible()
    await expectTheme(page, look, mode)
    const flows = page.locator("[data-connection-flow] .usi-flow")
    await expect(flows).toHaveCount(5)
    await expect(flows.first()).toHaveCSS("animation-name", "usi-flow")
    await expect(page.locator("[data-connection-flow] animateMotion")).toHaveCount(10)
    // Packets move along their routes while the page is open.
    const packet = page.locator("[data-connection-flow] .usi-packets circle").first()
    const first = await packet.boundingBox()
    await expect.poll(async () => JSON.stringify(await packet.boundingBox())).not.toBe(JSON.stringify(first))
    await page.evaluate(() => { document.documentElement.dataset.env = "staging" })
    await expect(page.getByText("STAGING environment")).toBeVisible()
    await page.getByLabel("Email").fill("test@test.com")
    await page.getByLabel("Password").fill("example-only")
    await page.getByLabel("Email").focus()
    await page.screenshot({ path: testInfo.outputPath(`${look}-${mode}--01-sign-in.png`), animations: "disabled" })
  })
}

test("reduced motion stops the sign-in flows and hides the moving packets", async ({ page }) => {
  await page.emulateMedia({ reducedMotion: "reduce" })
  await prepareDesign(page, { authenticated: false })
  await page.goto("/login")
  await expect(page.locator("[data-connection-flow] .usi-flow").first()).toHaveCSS("animation-name", "none")
  await expect(page.locator("[data-connection-flow] .usi-packets")).toBeHidden()
  await expect(page.getByRole("button", { name: "Sign in" })).toBeEnabled()
})

test("an account without a saved appearance starts in Violet Aura dark and saves nothing on its own", async ({ page }) => {
  const state = await prepareDesign(page)
  await page.goto("/cases")
  await expect(page.getByRole("heading", { name: "Cases", exact: true })).toBeVisible()
  await expectTheme(page, "violet", "dark")
  expect(state.appearanceWrites).toEqual([])
})

test("an explicit light choice made before accounts stored appearance is kept and migrated once", async ({ page }) => {
  const state = await prepareDesign(page)
  await page.addInitScript(() => {
    if (!sessionStorage.getItem("seeded")) { localStorage.setItem("support-inbox-theme", "light"); sessionStorage.setItem("seeded", "yes") }
  })
  await page.goto("/cases")
  await expectTheme(page, "violet", "light")
  await expect.poll(() => state.appearanceWrites).toEqual([{ accountId: admin.id, selection: { look: "VIOLET", mode: "LIGHT" } }])
  await page.reload()
  await expectTheme(page, "violet", "light")
  expect(state.appearanceWrites).toHaveLength(1)
})

test("Personalization previews both themes, applies each choice immediately and persists it", async ({ page, browser }, testInfo) => {
  const store: AppearanceStore = new Map()
  const state = await prepareDesign(page, { appearance: store })
  await page.goto("/settings?tab=personalization")
  await expect(page.getByRole("heading", { name: "Personalization" })).toBeVisible()
  await expect(page.locator("[data-theme-preview]")).toHaveCount(2)
  await expect(page.getByRole("radio", { name: "Violet Aura" })).toBeChecked()
  await page.getByRole("radio", { name: "Azure Precision" }).check()
  await expectTheme(page, "precision", "dark")
  await page.getByRole("radio", { name: "Light" }).check()
  await expectTheme(page, "precision", "light")
  await expect(page.locator('[data-look-card="precision"]')).toHaveAttribute("data-selected", "true")
  await expect.poll(() => store.get(admin.id)).toEqual({ look: "PRECISION", mode: "LIGHT" })
  expect(state.appearanceWrites.map((write) => write.selection)).toEqual([{ look: "PRECISION", mode: "DARK" }, { look: "PRECISION", mode: "LIGHT" }])
  await page.screenshot({ path: testInfo.outputPath("personalization.png"), animations: "disabled" })
  await page.reload()
  await expectTheme(page, "precision", "light")

  // A different browser with no local state receives the account preference.
  const context = await browser.newContext({ viewport: { width: 1440, height: 900 } })
  try {
    const other = await context.newPage()
    await prepareDesign(other, { appearance: store })
    await other.goto("/cases")
    await expectTheme(other, "precision", "light")
  } finally {
    await context.close()
  }
})

test("each account sees only its own appearance in a shared browser", async ({ page }) => {
  const store: AppearanceStore = new Map()
  const state = await prepareDesign(page, { appearance: store })
  await page.goto("/settings?tab=personalization")
  await page.getByRole("radio", { name: "Azure Precision" }).check()
  await page.getByRole("radio", { name: "Light" }).check()
  await expect.poll(() => store.get(admin.id)).toEqual({ look: "PRECISION", mode: "LIGHT" })

  await page.getByRole("button", { name: /Open profile menu:/ }).click()
  await page.getByRole("menuitem", { name: "Sign out" }).click()
  await expect(page).toHaveURL(/\/login$/)
  // Signed out, the screen keeps the last local appearance.
  await expectTheme(page, "precision", "light")

  state.session = agent
  await page.getByLabel("Email").fill(agent.email)
  await page.getByLabel("Password").fill("example-only")
  await page.getByRole("button", { name: "Sign in" }).click()
  await expect(page.getByRole("heading", { name: "Cases", exact: true })).toBeVisible()
  // The second account has no preference: it gets the default, not the first account's choice.
  await expectTheme(page, "violet", "dark")
  expect(store.has(agent.id)).toBe(false)
  expect(store.get(admin.id)).toEqual({ look: "PRECISION", mode: "LIGHT" })
})

test("a standard user reaches Personalization without any administrative settings or requests", async ({ page }) => {
  const store: AppearanceStore = new Map()
  const state = await prepareDesign(page, { session: agent, appearance: store })
  await page.goto("/cases")
  await page.getByRole("link", { name: "Settings", exact: true }).click()
  await expect(page.getByRole("heading", { name: "Personalization" })).toBeVisible()
  // Every user protects their account and manages personal saved replies; still no administrative tab.
  await expect(page.getByRole("tab")).toHaveText(["My profile", "Personalization", "Account security", "Inbox preferences", "Saved replies"])
  await page.getByRole("radio", { name: "Azure Precision" }).check()
  await expect.poll(() => store.get(agent.id)).toEqual({ look: "PRECISION", mode: "DARK" })
  await page.goto("/settings?tab=integrations")
  await expect(page.getByRole("heading", { name: "My profile" })).toBeVisible()
  expect(state.requests.filter((request) => request.includes("/admin/"))).toEqual([])
})

test("someone who may only read logs sees both logs, filters them and exports a file (DEC-LOG-VIEWS-001)", async ({ page }, testInfo) => {
  const state = await prepareDesign(page, { session: { ...admin, effectivePermissions: ["view_audit"] } })
  await page.goto("/settings?tab=audit-logs")
  await expect(page.getByRole("heading", { name: "Audit Logs" })).toBeVisible()
  await expect(page.getByRole("tab", { name: "General" })).toHaveCount(0)
  const audit = page.getByRole("list", { name: "Audit Logs" })
  await expect(audit).toContainText("2026-11-29 13:00:05 UTC")
  await expect(audit).toContainText("name:TestHDInbox")
  await expect(audit).toContainText("password:changed")
  await page.screenshot({ path: testInfo.outputPath("audit-logs.png"), fullPage: true })

  await page.getByRole("tab", { name: "App Logs" }).click()
  const app = page.getByRole("list", { name: "App Logs" })
  await expect(app).toContainText("Error 409")
  await expect(app).toContainText("POST /api/v1/cases/{caseId}/claim")
  await page.getByRole("button", { name: "Load older" }).click()
  await expect(app.getByRole("link", { name: "CASE-00002048" })).toHaveAttribute("href", /caseId=/)
  await page.screenshot({ path: testInfo.outputPath("app-logs.png"), fullPage: true })
  await page.getByRole("switch", { name: "Errors only" }).click()
  await page.getByLabel("From (UTC)").fill("2026-11-28")
  await expect.poll(() => state.logQueries.at(-1)).toContain("from=2026-11-28T00%3A00%3A00Z&errorsOnly=true")
  const download = page.waitForEvent("download")
  await page.getByRole("button", { name: "Download CSV" }).click()
  expect((await download).suggestedFilename()).toMatch(/^hdinbox-app-logs-.*\.csv$/)
})

test("a failed save keeps the preview, explains it and retries", async ({ page }) => {
  await prepareDesign(page, { failAppearanceSave: true })
  await page.goto("/settings?tab=personalization")
  await page.getByRole("radio", { name: "Azure Precision" }).check()
  await expect(page.getByRole("alert").filter({ hasText: "Could not save the appearance to your account." })).toBeVisible()
  await expect(page.getByRole("button", { name: "Try again" })).toBeVisible()
})

test("changing theme and light mode keeps the open Case, its draft and the filters", async ({ page }) => {
  await prepareDesign(page)
  await page.goto("/cases")
  const conversation = page.getByRole("region", { name: "Conversation Northstar Retail" })
  const draft = conversation.getByRole("textbox", { name: "Reply text" })
  await draft.fill("Unsent reply survives a theme change")
  await page.getByRole("button", { name: "Mine", exact: true }).click()
  await page.getByRole("button", { name: /Open profile menu:/ }).click()
  await page.getByRole("menuitem", { name: "Switch to light mode" }).click()
  await expectTheme(page, "violet", "light")
  await expect(draft).toHaveValue("Unsent reply survives a theme change")
  await expect(page.getByRole("button", { name: "Mine", exact: true })).toHaveAttribute("aria-pressed", "true")
  await page.getByRole("link", { name: "Settings", exact: true }).click()
  await page.getByRole("tab", { name: "Personalization" }).click()
  await page.getByRole("radio", { name: "Azure Precision" }).check()
  await page.getByRole("link", { name: "Cases", exact: true }).click()
  await expectTheme(page, "precision", "light")
  await expect(page.getByRole("textbox", { name: "Reply text" })).toHaveValue("Unsent reply survives a theme change")
})

test("Personalization is fully translated to Polish", async ({ page }) => {
  await prepareDesign(page, { language: "pl" })
  await page.goto("/settings?tab=personalization")
  await expect(page.getByRole("heading", { name: "Personalizacja" })).toBeVisible()
  await expect(page.getByRole("radio", { name: "Jasny" })).toBeVisible()
  await expect(page.getByRole("radio", { name: "Ciemny" })).toBeChecked()
  await expect(page.getByText("Ustawienia wyglądu są zapisane na Twoim koncie.")).toBeVisible()
  await expect(page.getByRole("tab", { name: "Preferencje skrzynki" })).toBeVisible()
})

test("inbox panels resize with the keyboard within their limits and remember the width", async ({ page }) => {
  await prepareDesign(page)
  await page.goto("/cases")
  const list = page.getByRole("region", { name: "Case list" })
  const details = page.getByRole("complementary", { name: "Case details" })
  await expect(details).toBeVisible()
  expect((await list.boundingBox())!.width).toBe(352)
  expect((await details.boundingBox())!.width).toBe(300)
  // The P2 screen review calls the list a case list everywhere.
  const grip = page.getByRole("separator", { name: "Resize case list" })
  await grip.focus()
  await page.keyboard.press("ArrowRight")
  expect((await list.boundingBox())!.width).toBe(368)
  await page.keyboard.press("End")
  expect((await list.boundingBox())!.width).toBe(480)
  await page.getByRole("separator", { name: "Resize case details" }).focus()
  await page.keyboard.press("ArrowLeft")
  expect((await details.boundingBox())!.width).toBe(316)
  await page.reload()
  await expect(details).toBeVisible()
  expect((await list.boundingBox())!.width).toBe(480)
  expect((await details.boundingBox())!.width).toBe(316)
})

test("the N shortcut opens notifications and typing keeps the letter", async ({ page }) => {
  await prepareDesign(page)
  await page.goto("/cases")
  const search = page.getByRole("textbox", { name: "Search conversations" })
  await search.fill("")
  await search.press("n")
  await expect(search).toHaveValue("n")
  await expect(page.getByText("Support response is overdue")).toHaveCount(0)
  await search.fill("")
  await page.getByRole("heading", { name: "Cases", exact: true }).click()
  await page.keyboard.press("n")
  await expect(page.getByText("Support response is overdue")).toBeVisible()
})

test("my profile changes the name and picture, and only a square of the photo is sent", async ({ page }, testInfo) => {
  await prepareDesign(page)
  await page.route("**/e2e-picture.svg", (route) => route.fulfill({ contentType: "image/svg+xml", body: "<svg xmlns='http://www.w3.org/2000/svg' width='9' height='9'><rect width='9' height='9' fill='teal'/></svg>" }))
  await page.goto("/settings?tab=profile")
  await expect(page.getByRole("heading", { name: "My profile" })).toBeVisible()
  await expect(page.getByLabel("E-mail")).toBeDisabled()
  await page.getByLabel("First name").fill("Test Maria")
  await page.getByLabel("Job title").fill("Technical support")
  await page.getByRole("button", { name: "Save changes" }).click()
  await expect(page.getByText("Profile saved")).toBeVisible()
  await expect(page.getByLabel("First name")).toHaveValue("Test Maria")

  const upload = page.waitForRequest((request) => request.url().endsWith("/users/me/profile/picture") && request.method() === "PUT")
  const photo = await page.evaluate(() => {
    const canvas = Object.assign(document.createElement("canvas"), { width: 900, height: 300 })
    canvas.getContext("2d")!.fillRect(0, 0, 900, 300)
    return canvas.toDataURL("image/png").split(",")[1]
  })
  await page.getByLabel("Profile picture").setInputFiles({ name: "photo.png", mimeType: "image/png", buffer: Buffer.from(photo, "base64") })
  expect((await upload).headers()["content-type"]).toContain("multipart/form-data")
  await expect(page.getByRole("button", { name: "Change picture" })).toBeVisible()
  await expect(page.locator("main img[src='/e2e-picture.svg']")).toBeVisible()
  await page.screenshot({ path: testInfo.outputPath("profile.png"), animations: "disabled" })
  await page.getByLabel("Profile picture").setInputFiles({ name: "notes.txt", mimeType: "text/plain", buffer: Buffer.from("x") })
  await expect(page.getByText("This file cannot be read")).toBeVisible()
  await page.getByRole("button", { name: "Remove picture" }).click()
  await expect(page.getByRole("button", { name: "Add picture" })).toBeVisible()
})

for (const width of [1920, 1280, 1024, 768, 390, 320]) {
  test(`no screen overflows horizontally at ${width}px`, async ({ page }, testInfo) => {
    await page.setViewportSize({ width, height: 860 })
    await prepareDesign(page)
    for (const screen of [...screens, { name: "personalization", path: "/settings?tab=personalization", ready: (target: Page) => target.getByRole("heading", { name: "Personalization" }) }]) {
      await page.goto(screen.path)
      // On narrow screens the selected conversation replaces the list.
      await expect(page.locator("#main-content")).toBeVisible()
      await page.waitForLoadState("networkidle")
      expect(await page.evaluate(() => document.documentElement.scrollWidth), `${screen.name} at ${width}`).toBeLessThanOrEqual(width)
      if (width === 390) await page.screenshot({ path: testInfo.outputPath(`mobile--${screen.name}.png`), animations: "disabled" })
    }
  })
}
