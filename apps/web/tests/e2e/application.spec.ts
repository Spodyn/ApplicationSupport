import { readFile } from "node:fs/promises"
import { resolve } from "node:path"
import { expect, test, type Page, type Locator } from "@playwright/test"
import type { CaseOperationalDeadline } from "@usi/api-client/generated"

const localOrigin = "http://127.0.0.1:3100"

const authenticatedSession = {
  id: "018f0000-0000-7000-8000-000000000064",
  email: "anna.kowalska@firma.pl",
  displayName: "Anna Kowalska",
  role: "ADMIN",
  createdAt: "2024-01-12T08:00:00.000Z",
  effectivePermissions: ["manage_users", "manage_integrations", "manage_sla", "manage_schedule", "manage_notifications"],
}

const caseId = "018f0000-0000-7000-8000-000000000201"
const inboundMessageId = "018f0000-0000-7000-8000-000000000202"

// Resolve the browser's actual colors (including OKLCH, transparency and disabled
// opacity) rather than asserting Tailwind class names or fixed palette values.
async function textContrast(control: Locator) {
  return control.evaluate(element => {
    const canvas = document.createElement("canvas")
    canvas.width = canvas.height = 1
    const ctx = canvas.getContext("2d", {willReadFrequently: true})!
    ctx.fillStyle = "white"
    ctx.fillRect(0, 0, 1, 1)
    const ancestors: Element[] = []
    for (let node: Element | null = element; node; node = node.parentElement) ancestors.unshift(node)
    for (const node of ancestors) {
      ctx.globalAlpha = Number(getComputedStyle(node).opacity)
      ctx.fillStyle = getComputedStyle(node).backgroundColor
      ctx.fillRect(0, 0, 1, 1)
    }
    const luminance = (pixels: Uint8ClampedArray) => {
      const rgb = Array.from(pixels.slice(0, 3), n => {
        const c = n / 255
        return c <= .04045 ? c / 12.92 : Math.pow((c + .055) / 1.055, 2.4)
      })
      return rgb[0] * .2126 + rgb[1] * .7152 + rgb[2] * .0722
    }
    const background = luminance(ctx.getImageData(0, 0, 1, 1).data)
    ctx.globalAlpha = Number(getComputedStyle(element).opacity)
    ctx.fillStyle = getComputedStyle(element).color
    ctx.fillRect(0, 0, 1, 1)
    const foreground = luminance(ctx.getImageData(0, 0, 1, 1).data)
    return (Math.max(background, foreground) + .05) / (Math.min(background, foreground) + .05)
  })
}

for (const theme of ["light", "dark"]) {
  test(`bulk controls remain readable in every interaction state in ${theme} mode`, async ({page}) => {
    await preparePage(page, true, {english: true})
    await page.addInitScript(value => localStorage.setItem("support-inbox-theme", value), theme)
    await page.route("**/api/v1/auth/me", route => route.fulfill({json: {...authenticatedSession, effectivePermissions: ["reassign_cases"]}}))
    let release = () => {}
    const gate = new Promise<void>(resolve => { release = resolve })
    await page.goto("/cases")
    await expect(page.locator("html")).toHaveClass(theme === "dark" ? /dark/ : /light/)
    const toggle = page.getByRole("button", {name: "Bulk Actions", exact: true})
    // The header toggle must stay readable while hovered, both off and pressed.
    for (const pressed of ["false", "true"]) {
      await expect(toggle).toHaveAttribute("aria-pressed", pressed)
      await toggle.hover()
      // Measure the settled hover colors, not a frame of the color transition.
      await toggle.evaluate(node => Promise.all(node.getAnimations().map(animation => animation.finished)))
      expect(await textContrast(toggle), `hovered toggle, pressed=${pressed}`).toBeGreaterThanOrEqual(4.5)
      if (pressed === "false") await toggle.click()
    }
    const toolbar = page.getByRole("group", {name: "Bulk Actions", exact: true})
    const resolve = toolbar.getByRole("button", {name: "Resolve", exact: true})
    await expect(resolve).toBeDisabled()
    await page.route("**/api/v1/cases?**", async route => {
      await gate
      await route.fulfill({json: {items: [caseListItem], nextCursor: null}})
    })
    expect(await textContrast(resolve)).toBeGreaterThanOrEqual(4.5)
    await toolbar.getByRole("button", {name: /Select visible/}).click()
    for (const button of await toolbar.getByRole("button").all()) {
      await expect(button).toBeEnabled()
      await page.mouse.move(0, 0)
      expect(await textContrast(button), await button.innerText()).toBeGreaterThanOrEqual(4.5)
      await button.hover()
      await expect.poll(() => textContrast(button)).toBeGreaterThanOrEqual(4.5)
      await page.keyboard.press("Tab")
      await button.focus()
      await expect(button).toBeFocused()
      expect(await button.evaluate(node => getComputedStyle(node).outlineStyle)).not.toBe("none")
      expect(await textContrast(button)).toBeGreaterThanOrEqual(4.5)
      await button.hover()
      await page.mouse.down()
      expect(await textContrast(button)).toBeGreaterThanOrEqual(4.5)
      await page.mouse.move(0, 0)
      await page.mouse.up()
    }
    await toolbar.getByRole("button", {name: "Clear selection", exact: true}).focus()
    await page.keyboard.press("Enter")
    await expect(resolve).toBeDisabled()
    await toolbar.getByRole("button", {name: /Select all matching/}).click()
    const loading = toolbar.getByRole("button", {name: "Loading…", exact: true})
    await expect(loading).toBeDisabled()
    expect(await textContrast(loading)).toBeGreaterThanOrEqual(4.5)
    release()
    await expect(toolbar).toContainText("Selected: 1")
  })
}

for (const english of [true, false]) {
  test(`active Ignore vote is acknowledged and cannot be cast twice in ${english ? "English" : "Polish"}`, async ({page}) => {
    await preparePage(page, true, {english, activeIgnoreVote: true})
    let votes = 0
    await page.route(`**/api/v1/cases/${caseId}/ignore`, async route => { votes++; await route.abort() })
    await page.goto(`/cases?caseId=${caseId}`)
    const button = page.getByRole("button", {name: english ? "Vote recorded (1 of 2)" : "Głos oddany (1 z 2)", exact: true})
    await expect(button).toBeDisabled()
    await page.reload()
    await expect(button).toBeDisabled()
    await expect(page.getByRole("button", {name: english ? "Claim" : "Przejmij", exact: true})).toBeDisabled()
    expect(votes).toBe(0)
  })
}

test("an administrator turns tagging of closed Cases on and statistics show and filter the tags (DEC-AI-CASE-TAGS-001)", async ({ page }) => {
  await preparePage(page, true, { english: true })
  await page.route("**/api/v1/auth/me", route => route.fulfill({ json: { ...authenticatedSession, effectivePermissions: [...authenticatedSession.effectivePermissions, "view_global_statistics"] } }))
  let tagOnClose = false
  const saved: unknown[] = []
  const adminView = () => ({ aiEnabled: false, translationEnabled: false, translationMonthlyLimit: 500000, topics: ["Awaria", "Pytanie"], version: 1,
    aiConfigured: true, aiProvider: "Google Gemini", aiQuotaExhausted: false, translationConfigured: false, translationUsedThisMonth: 0, translationWarning: false, tagOnClose })
  await page.route("**/api/v1/ai/status", (route) => route.fulfill({ json: { aiAvailable: false, aiQuotaExhausted: false,
    translationAvailable: false, translationLimitReached: false, targetLanguage: "pl", topics: ["Awaria", "Pytanie"], caseTagsAvailable: tagOnClose } }))
  await page.route("**/api/v1/admin/ai/settings", (route) => {
    if (route.request().method() === "PUT") {
      saved.push(route.request().postDataJSON())
      tagOnClose = true
    }
    return route.fulfill({ json: adminView() })
  })
  const generatedAt = new Date().toISOString()
  const base = { createdAt: generatedAt, resolvedAt: generatedAt, customerId: "customer", customerName: "Acme", platform: "slack", sourceChannel: "sandbox",
    status: "resolved", workflowStatus: "RESOLVED", statusLabel: "Resolved", priority: "medium", tags: [] as string[], slaState: "met", resolutionReason: "resolved" }
  await page.route("**/api/v1/statistics/records*", (route) => route.fulfill({ json: { generatedAt, global: true, reportingTimezone: "UTC", users: [], records: [
    { ...base, id: "1", tags: tagOnClose ? ["Awaria"] : [] }, { ...base, id: "2", tags: tagOnClose ? ["Awaria"] : [] }, { ...base, id: "3" },
  ] } }))

  await page.goto("/statistics")
  await expect(page.locator("[data-tags-empty]")).toContainText("Tagging is off")

  await page.goto("/settings?tab=ai")
  await page.getByRole("switch", { name: "Tag Cases when they are closed" }).click()
  await page.getByRole("button", { name: "Save changes" }).click()
  await expect.poll(() => saved).toEqual([expect.objectContaining({ tagOnClose: true, aiEnabled: false, topics: ["Awaria", "Pytanie"], version: 1 })])

  await page.goto("/statistics")
  await expect(page.locator("[data-tag-row='Awaria']")).toContainText("2")
  await expect(page.locator("[data-tag-row='']")).toContainText("No tag")
  await page.locator("[data-tag-row='Awaria']").getByRole("button", { name: "Awaria" }).click()
  await expect(page.locator("[data-tag-row]")).toHaveCount(1)
  await expect(page.locator("[data-metric='resolved']")).toContainText("2")
})

for (const english of [true, false]) {
  test(`statistics localizes chart legends and only the unassigned identity in ${english ? "English" : "Polish"}`, async ({ page }) => {
    await preparePage(page, true, { english })
    await page.route("**/api/v1/auth/me", route => route.fulfill({ json: { ...authenticatedSession, effectivePermissions: ["view_global_statistics"] } }))
    const generatedAt = new Date().toISOString()
    const base = { createdAt: generatedAt, customerName: "Nie przypisano", platform: "slack", sourceChannel: "sandbox",
      status: "verification", workflowStatus: "OPEN", statusLabel: "OPEN", priority: "medium", tags: [], slaState: "met" }
    await page.route("**/api/v1/statistics/records*", route => route.fulfill({ json: {
      generatedAt, global: true, reportingTimezone: "UTC", users: [], records: [
        { ...base, id: "unmapped", reference: "CASE-UNMAPPED", customerId: "00000000-0000-0000-0000-000000000000" },
        { ...base, id: "literal", reference: "CASE-LITERAL", customerId: "actual-customer" },
      ],
    } }))
    await page.goto("/statistics")
    await expect(page.locator("[data-statistics-overview] [data-metric]")).toHaveCount(4)
    await page.getByRole("tab", { name: english ? "Details" : "Szczegóły", exact: true }).click()
    const legends = page.locator("[data-chart-legend]")
    for (const label of english ? ["Created", "Resolved", "Average", "Median / P50"] : ["Utworzone", "Rozwiązane", "Średnia", "Mediana / P50"]) {
      await expect(legends.getByText(label, { exact: true }).first()).toBeVisible()
    }
    await expect(page.getByRole("row").filter({ hasText: "CASE-UNMAPPED" })).toContainText(english ? "Unassigned" : "Nie przypisano")
    await expect(page.getByRole("row").filter({ hasText: "CASE-LITERAL" })).toContainText("Nie przypisano")
    await page.getByRole("combobox", { name: english ? "Customer" : "Klient", exact: true }).click()
    await page.getByRole("option", { name: english ? "Unassigned" : "Nie przypisano", exact: true }).first().click()
    await expect(page.getByRole("row").filter({ hasText: "CASE-UNMAPPED" })).toHaveCount(1)
    await expect(page.getByRole("row").filter({ hasText: "CASE-LITERAL" })).toHaveCount(0)
    await page.reload()
    // Statistics reopen on the overview (P2 screen review); the table lives on Details.
    await page.getByRole("tab", { name: english ? "Details" : "Szczegóły", exact: true }).click()
    await expect(page.getByRole("row").filter({ hasText: "CASE-LITERAL" })).toContainText("Nie przypisano")
    // Both formats download exactly the filtered dashboard that is on screen.
    for (const format of ["CSV", "XLSX"] as const) {
      await page.getByRole("button", { name: english ? "Export" : "Eksportuj", exact: true }).click()
      const pending = page.waitForEvent("download")
      await page.getByRole("menuitem", { name: format, exact: true }).click()
      const download = await pending
      expect(download.suggestedFilename()).toMatch(new RegExp(`^usi-.+\\d{4}-\\d{2}-\\d{2}\\.${format.toLowerCase()}$`))
      const content = await readFile((await download.path())!)
      if (format === "CSV") {
        const text = content.toString("utf8")
        expect(text).toContain(english ? "Metrics" : "Wskaźniki")
        expect(text).toContain("CASE-LITERAL")
        expect(text).toContain("CASE-UNMAPPED")
      } else {
        expect(content.subarray(0, 4)).toEqual(Buffer.from([0x50, 0x4b, 0x03, 0x04]))
        expect(content.includes(Buffer.from("xl/workbook.xml"))).toBe(true)
      }
    }
  })
}
const caseListItem = {
  id: caseId, reference: "CASE-00000002", status: "NEW", customerId: "customer",
  customerName: "Slack Test Customer", channelId: "channel", channelName: "new-channel",
  externalChannelId: "C0C6N61M4HZ", provider: "SLACK", ownerUserId: null,
  ownerDisplayName: null, lastMessageId: inboundMessageId, lastMessagePreview: "Hello from Slack - USI test 1",
  unreadForCurrentUser: true, snoozedUntil: null, slaState: "ON_TRACK", slaDueAt: null,
  ignoreScore: 0, waitingUntil: null, createdAt: "2026-10-05T10:00:00Z",
  updatedAt: "2026-10-05T10:00:00Z", lastActivityAt: "2026-10-05T10:00:00Z",
}
const inboundMessage = {
  id: inboundMessageId, kind: "CUSTOMER", body: "Hello from Slack - USI test 1", bodyFormat: "PLAIN_TEXT",
  inbound: true, deliveryStatus: null, replyable: true, providerCreatedAt: caseListItem.createdAt,
  createdAt: caseListItem.createdAt, editedAt: null, deletedAt: null, authorName: "Customer",
  attachments: [] as Array<{
    id: string
    fileName: string
    sizeBytes: number
    contentType: string | null
    detectedContentType: string | null
    scanStatus: string
  }>,
}

/** Seeds an explicit light choice, as stored before accounts saved appearance. */
async function chooseLightTheme(page: Page) {
  await page.addInitScript(() => {
    if (!localStorage.getItem("support-inbox-theme")) localStorage.setItem("support-inbox-theme", "light")
  })
}

async function preparePlatformInbox(page: Page, english = true) {
  await preparePage(page, true, { english })
  let mode = "UNIFIED"
  const requests: URL[] = []
  const bulkRequests: string[][] = []
  const resolvedReadRequests: URL[] = []
  const providers = ["SLACK", "TEAMS", "TELEGRAM"] as const
  const items = providers.flatMap((provider, index) => [0, 1].map((offset) => ({ ...caseListItem,
    id: `018f0000-0000-7000-8000-000000000${301 + index * 2 + offset}`,
    reference: `CASE-00000${301 + index * 2 + offset}`, provider, channelName: provider.toLowerCase() + "-scope-" + offset,
    ownerUserId: authenticatedSession.id, ownerDisplayName: authenticatedSession.displayName,
    status: "VERIFICATION", workflowStatus: "OPEN", availableActions: ["REPLY", "RESOLVE"],
  })))
  await page.route("**/api/v1/**", async (route) => {
    const url = new URL(route.request().url())
    if (url.pathname === "/api/v1/users/me/inbox-preferences") {
      if (route.request().method() === "PUT") mode = route.request().postDataJSON().mode
      return route.fulfill({ json: { mode } })
    }
    if (url.pathname === "/api/v1/cases/filter-options") return route.fulfill({ json: { customers: [], channels: [], owners: [], providers } })
    if (url.pathname === "/api/v1/cases/read/mark-resolved") {
      resolvedReadRequests.push(url)
      return route.fulfill({ json: { updatedCount: 1 } })
    }
    if (url.pathname === "/api/v1/cases/bulk") {
      const ids: string[] = route.request().postDataJSON().caseIds
      bulkRequests.push(ids)
      return route.fulfill({ json: { items: ids.map((caseId) => ({ caseId, status: "SUCCEEDED", code: "OK" })) } })
    }
    if (url.pathname === "/api/v1/cases") {
      requests.push(url)
      const filtered = items.filter((item) => (!url.searchParams.get("provider") || item.provider === url.searchParams.get("provider"))
        && (!url.searchParams.get("search") || item.channelName.includes(url.searchParams.get("search")!)))
      const offset = url.searchParams.get("cursor") ? 1 : 0
      return route.fulfill({ json: { items: filtered.slice(offset, offset + 1), nextCursor: filtered.length > offset + 1 ? "next" : null,
        quickViewCounts: { all: filtered.length, mine: filtered.length, unassigned: 0, sla: 0,
          unread: filtered.filter((item) => item.unreadForCurrentUser).length } } })
    }
    const id = url.pathname.split("/")[4]
    const item = items.find((item) => item.id === id)
    if (!item) return route.fallback()
    if (url.pathname.endsWith("/messages")) return route.fulfill({ json: { items: [{ ...inboundMessage, body: item.channelName }], nextCursor: null } })
    if (url.pathname.endsWith("/activity")) return route.fulfill({ json: { items: [], nextCursor: null } })
    if (url.pathname.endsWith("/read-position")) return route.fulfill({ json: {} })
    return route.fulfill({ json: { ...item,
      customer: { id: "customer", name: "Mapped customer", externalRef: "mapped" },
      owner: { id: authenticatedSession.id, displayName: authenticatedSession.displayName },
      channel: { id: "channel", name: item.channelName, externalChannelId: item.id, groupingStrategy: "SLACK_ROOT_THREAD" },
      integration: { id: "integration", provider: item.provider, displayName: "Integration" },
      relatedCase: { id: null, reference: null }, personalState: { snoozedUntil: null, lastReadMessageId: null },
      sla: null, ignoreScore: 0, waitingUntil: null, resolutionCategory: null, version: 1,
    } })
  })
  return { items, requests, bulkRequests, resolvedReadRequests }
}

test("account inbox modes scope server counters, search, pagination and selections while retaining drafts", async ({ page }) => {
  const fixture = await preparePlatformInbox(page)
  await page.goto("/cases")
  await expect(page.getByRole("group", { name: "Inbox platforms" })).toHaveCount(0)
  await expect(page.locator("button[data-case-id]")).toHaveCount(1)
  expect(fixture.requests[0].searchParams.has("provider")).toBe(false)
  await page.getByRole("button", { name: /Open profile menu:/ }).click()
  await page.getByRole("menuitem", { name: "Inbox preferences", exact: true }).click()
  await page.getByRole("radio", { name: /Separate by platform/ }).click()
  await expect(page.getByRole("radio", { name: /Separate by platform/ })).toBeChecked()
  await page.getByRole("link", { name: "Back to inbox" }).click()
  const tabs = page.getByRole("group", { name: "Inbox platforms" })
  await expect(tabs.getByRole("button", { name: /Slack/ })).toHaveAttribute("aria-pressed", "true")
  const cards = page.locator("button[data-case-id]")
  await expect(cards).toHaveCount(1)
  await expect(cards.first()).toContainText("#slack-scope-0")
  await page.getByRole("textbox", { name: "Reply text" }).fill("Slack unsent")
  await page.locator('input[type="file"]').setInputFiles({ name: "unsent.txt", mimeType: "text/plain", buffer: Buffer.from("draft attachment") })
  await page.getByRole("button", { name: "Load more", exact: true }).click()
  await expect(cards).toHaveCount(2)
  await page.getByRole("button", { name: "Bulk Actions", exact: true }).click()
  await page.getByRole("checkbox").first().check()
  await tabs.getByRole("button", { name: /Microsoft Teams/ }).click()
  await expect(page.getByRole("checkbox").first()).not.toBeChecked()
  await expect(cards).toHaveCount(1)
  await expect(cards.first()).toContainText("teams-scope-0")
  await expect(page.getByRole("textbox", { name: "Reply text" })).toHaveValue("")
  await expect(page.getByRole("group", { name: "Bulk Actions" }).getByRole("button", { name: "Claim", exact: true })).toBeDisabled()
  await page.getByRole("button", { name: "Filters", exact: true }).click()
  await expect(page.getByRole("combobox", { name: "Provider" })).toHaveCount(0)
  page.once("dialog", (dialog) => dialog.accept())
  await page.getByRole("button", { name: "Mark resolved as read", exact: true }).click()
  await expect.poll(() => fixture.resolvedReadRequests.length).toBe(1)
  expect(fixture.resolvedReadRequests[0].searchParams.get("provider")).toBe("TEAMS")
  await page.getByRole("button", { name: "Filters", exact: true }).click()
  await page.getByRole("checkbox").first().check()
  await page.getByRole("group", { name: "Bulk Actions" }).getByRole("button", { name: "Resolve", exact: true }).click()
  await page.getByRole("dialog").getByRole("button", { name: "Confirm", exact: true }).click()
  await expect(page.getByRole("dialog")).toHaveCount(0)
  expect(fixture.bulkRequests).toEqual([[fixture.items[2].id]])
  await page.getByRole("textbox", { name: "Search conversations" }).fill("scope-1")
  await expect(cards.first()).toContainText("teams-scope-1")
  await tabs.getByRole("button", { name: /Slack/ }).click()
  await expect(cards.first()).toContainText("slack-scope-1")
  await expect(page.getByRole("textbox", { name: "Search conversations" })).toHaveValue("scope-1")
  await page.getByRole("textbox", { name: "Search conversations" }).fill("")
  await expect(cards.first()).toContainText("slack-scope-0")
  await cards.first().click()
  await expect(page.getByRole("textbox", { name: "Reply text" })).toHaveValue("Slack unsent")
  await expect(page.getByRole("button", { name: /unsent.txt/ })).toBeVisible()
  expect(fixture.requests.filter((url) => url.searchParams.get("cursor")).every((url) => url.searchParams.get("provider") === "SLACK")).toBe(true)
  expect(fixture.requests.some((url) => url.searchParams.get("provider") === "TEAMS" && url.searchParams.get("search") === "scope-1")).toBe(true)
  await page.reload()
  await expect(tabs).toBeVisible()
})

test("unclaimed Case shows its owner state, allows notes, links earlier history and marks snooze and search hits", async ({ page }) => {
  const snoozedUntil = new Date(Date.now() + 2 * 3_600_000).toISOString()
  await preparePage(page, true, { english: true,
    listExtras: { snoozedUntil, searchMatch: "Invoice 4711 still missing" },
    relatedCase: { id: "018f0000-0000-7000-8000-000000000555", reference: "CASE-00000001", body: "Earlier resolved question" } })
  await page.goto("/cases")
  const card = page.locator("button[data-case-id]").first()
  await expect(card.locator("[data-case-snoozed-until]")).toContainText("Snoozed until")
  await expect(card.locator("[data-case-search-match]")).toContainText("Invoice 4711 still missing")
  await expect(page.locator("header [data-case-owner='unassigned']")).toHaveText("Unassigned")
  await expect(page.getByRole("textbox", { name: "Reply text" })).toBeDisabled()
  await page.getByRole("button", { name: "Internal note", exact: true }).click()
  await expect(page.getByRole("textbox", { name: "Note body" })).toBeEnabled()
  await expect(page.getByText("Earlier resolved question")).toHaveCount(0)
  // The earlier Case sits above the oldest message, so it appears once this Case's history is complete.
  await expect(page.getByRole("button", { name: /Show previous Case history/ })).toHaveCount(0)
  await page.getByRole("button", { name: "Load older messages", exact: true }).click()
  await page.getByRole("button", { name: /Show previous Case history CASE-00000001/ }).click()
  await expect(page.getByText("Earlier resolved question")).toBeVisible()
  await expect(page.getByText("End of previous Case CASE-00000001 · new conversation below")).toBeVisible()
})

test("one credential form completes either token type without asking which one it is", async ({ page }) => {
  await preparePage(page, false, { english: true })
  const bodies: unknown[] = []
  await page.route("**/api/v1/auth/credentials/complete", async (route) => {
    expect(route.request().headers()["x-xsrf-token"]).toBe("e2e-csrf")
    bodies.push(route.request().postDataJSON())
    return route.fulfill({ status: 204 })
  })
  await page.goto("/activate")
  await expect(page.getByRole("button", { name: "Invitation", exact: true })).toHaveCount(0)
  await expect(page.getByRole("button", { name: "Password reset", exact: true })).toHaveCount(0)
  await page.getByLabel("One-time token").fill("  test-only-credential-token  ")
  await page.getByLabel("New password", { exact: true }).fill("test-only-credential-123")
  await page.getByLabel("Confirm password").fill("test-only-credential-123")
  await page.getByRole("button", { name: "Set password", exact: true }).click()
  await expect(page.getByRole("heading", { name: "Password set" })).toBeVisible()
  expect(bodies).toEqual([{ token: "test-only-credential-token", password: "test-only-credential-123" }])
})

test("separated inbox header and rail total every platform while quick views name the active one", async ({ page }) => {
  await preparePlatformInbox(page)
  await page.goto("/preferences")
  await page.getByRole("radio", { name: /Separate by platform/ }).click()
  await expect(page.getByRole("radio", { name: /Separate by platform/ })).toBeChecked()
  await page.getByRole("link", { name: "Back to inbox" }).click()
  await expect(page.getByRole("group", { name: "Inbox platforms" }).getByRole("button", { name: /Slack/ })).toHaveAttribute("aria-pressed", "true")
  await expect(page.locator("[data-header-count]")).toHaveText("6")
  await expect(page.locator("[data-quick-view-count='all']")).toHaveText("2")
  await expect(page.locator("[data-quick-view-platform]")).toHaveText("Slack views")
  await expect(page.getByRole("group", { name: "Quick filters · Slack" })).toBeVisible()
  await expect(page.locator("[data-rail-badge='/cases']")).toHaveText("6")
  await expect(page.locator("#rail-badge-cases")).toHaveText("Unread Cases: 6")
  await expect(page.locator("[data-case-owner]").first()).toBeVisible()
  await expect(page.locator("header [data-case-owner]")).toContainText("Anna Kowalska")
})

async function expectReadablePlatform(button: import("@playwright/test").Locator) {
  const ratio = await button.evaluate((element) => {
    const luminance = (color: string) => {
      const rgb = color.match(/[\d.]+/g)!.slice(0, 3).map(Number).map((value) => {
        const channel = value / 255
        return channel <= 0.04045 ? channel / 12.92 : ((channel + 0.055) / 1.055) ** 2.4
      })
      return rgb[0] * 0.2126 + rgb[1] * 0.7152 + rgb[2] * 0.0722
    }
    const style = getComputedStyle(element)
    const foreground = luminance(style.color), background = luminance(style.backgroundColor)
    return (Math.max(foreground, background) + 0.05) / (Math.min(foreground, background) + 0.05)
  })
  expect(ratio).toBeGreaterThanOrEqual(4.5)
}

test("Polish platform inbox fits a mobile light theme and supports all configured providers", async ({ page }) => {
  await preparePlatformInbox(page, false)
  await chooseLightTheme(page)
  await page.goto("/cases")
  await page.getByRole("button", { name: /Otwórz menu profilu:/ }).click()
  await page.getByRole("menuitem", { name: "Włącz tryb ciemny", exact: true }).click()
  await expect(page.locator("html")).toHaveClass(/dark/)
  await page.goto("/preferences")
  await expect(page.getByRole("heading", { name: "Preferencje skrzynki" })).toBeVisible()
  await page.getByRole("radio", { name: /Osobno według platformy/ }).click()
  await expect(page.getByRole("radio", { name: /Osobno według platformy/ })).toBeChecked()
  await page.getByRole("link", { name: "Wróć do skrzynki" }).click()
  const tabs = page.getByRole("group", { name: "Platformy skrzynki" })
  await expectReadablePlatform(tabs.getByRole("button", { name: /Microsoft Teams/ }))
  await page.getByRole("button", { name: /Otwórz menu profilu:/ }).click()
  await page.getByRole("menuitem", { name: "Włącz tryb jasny", exact: true }).click()
  await expect(page.locator("html")).toHaveClass(/light/)
  await expectReadablePlatform(tabs.getByRole("button", { name: /Microsoft Teams/ }))
  await page.setViewportSize({ width: 390, height: 844 })
  await tabs.getByRole("button", { name: /Telegram/ }).click()
  await expect(page.locator("button[data-case-id]").first()).toContainText("telegram-scope-0")
  await expect(page.locator("html")).toHaveClass(/light/)
  expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBe(390)
  await page.goto("/preferences")
  await page.getByRole("radio", { name: /Wspólna skrzynka/ }).click()
  await expect(page.getByRole("radio", { name: /Wspólna skrzynka/ })).toBeChecked()
  await page.getByRole("link", { name: "Wróć do skrzynki" }).click()
  await expect(tabs).toHaveCount(0)
})

test("separated inbox deep links select the real provider and an empty catalog never fetches an unscoped queue", async ({ page }) => {
  const fixture = await preparePlatformInbox(page)
  await page.route("**/api/v1/users/me/inbox-preferences", (route) => route.fulfill({ json: { mode: "SEPARATE_BY_PLATFORM" } }))
  await page.goto("/cases?caseId=" + fixture.items[2].id)
  await expect(page.getByRole("group", { name: "Inbox platforms" }).getByRole("button", { name: /Microsoft Teams/ })).toHaveAttribute("aria-pressed", "true")
  await expect(page.locator(`button[data-case-id="${fixture.items[2].id}"]`)).toHaveAttribute("aria-pressed", "true")
  // A fresh page isolates the empty catalog from in-flight requests in the deep-link phase.
  const empty = await page.context().newPage()
  try {
    const emptyFixture = await preparePlatformInbox(empty)
    await empty.route("**/api/v1/users/me/inbox-preferences", (route) => route.fulfill({ json: { mode: "SEPARATE_BY_PLATFORM" } }))
    await empty.route("**/api/v1/cases/filter-options", (route) => route.fulfill({ json: { customers: [], channels: [], owners: [], providers: [] } }))
    await empty.goto("/cases")
    await empty.reload()
    await expect(empty.getByText("No platforms configured.", { exact: true })).toBeVisible()
    await expect(empty.locator("button[data-case-id]")).toHaveCount(0)
    expect(emptyFixture.requests).toHaveLength(0)
  } finally { await empty.close() }
})

test("a unified provider filter clears a selected conversation from another platform and retains its draft", async ({ page }) => {
  const fixture = await preparePlatformInbox(page)
  await page.goto("/cases")
  const slack = page.locator(`button[data-case-id="${fixture.items[0].id}"]`)
  await slack.click()
  await page.getByRole("textbox", { name: "Reply text" }).fill("Keep this Slack draft")
  await page.getByRole("button", { name: "Filters", exact: true }).click()
  await page.getByRole("combobox", { name: "Provider", exact: true }).selectOption("teams")
  const conversation = page.getByRole("region", { name: /^Conversation / })
  await expect(conversation.getByRole("heading", { name: "teams-scope-0", exact: true })).toBeVisible()
  await expect(conversation.getByRole("heading", { name: "#slack-scope-0", exact: true })).toHaveCount(0)
  await expect(page.getByRole("textbox", { name: "Reply text" })).toHaveValue("")
  await expect(page).not.toHaveURL(new RegExp("caseId=" + fixture.items[0].id))
  await page.getByRole("combobox", { name: "Provider", exact: true }).selectOption("slack")
  await page.getByRole("button", { name: "Filters", exact: true }).click()
  await slack.click()
  await expect(page.getByRole("textbox", { name: "Reply text" })).toHaveValue("Keep this Slack draft")
  expect(fixture.requests.some(url => url.searchParams.get("provider") === "TEAMS")).toBe(true)
})

test("an administrator reactivates an inactive account and copies a one-time link", async ({ page, context }) => {
  await preparePage(page, true, { english: true })
  await context.grantPermissions(["clipboard-read", "clipboard-write"])
  await page.route("**/api/v1/auth/me", (route) => route.fulfill({ json: { ...authenticatedSession, role: "ADMIN", effectivePermissions: ["manage_users", "manage_integrations", "manage_sla", "manage_schedule", "manage_notifications"] } }))
  const inactiveId = "018f0000-0000-7000-8000-000000000888"
  const account = (id: string, fullName: string, email: string, active: boolean) => ({ id, email, fullName, role: "USER", active,
    presence: "offline", validFrom: null, validUntil: null, lastLoginAt: null, activeAssignedCases: 0, permissions: [],
    createdAt: authenticatedSession.createdAt })
  let reactivated = false
  const saved: unknown[] = []
  await page.route("**/api/v1/admin/users**", async (route) => {
    const url = new URL(route.request().url())
    if (route.request().method() === "PUT" && url.pathname === `/api/v1/admin/users/${inactiveId}`) {
      saved.push(route.request().postDataJSON())
      reactivated = true
      return route.fulfill({ json: account(inactiveId, "Inactive Agent", "inactive@example.invalid", true) })
    }
    if (route.request().method() === "POST" && url.pathname.endsWith("/invitation")) {
      return route.fulfill({ json: { token: "test-only-one-time-token", expiresAt: "2026-12-10T10:00:00Z" } })
    }
    return route.fulfill({ json: { items: [
      { ...account(authenticatedSession.id, authenticatedSession.displayName, authenticatedSession.email, true), role: "ADMIN" },
      account(inactiveId, "Inactive Agent", "inactive@example.invalid", reactivated),
    ], nextCursor: null } })
  })
  await page.goto("/users")
  await page.getByRole("button", { name: "Actions for Inactive Agent" }).click()
  await expect(page.getByRole("menuitem", { name: "Deactivate" })).toHaveCount(0)
  await page.getByRole("menuitem", { name: "Activate" }).click()
  await expect.poll(() => saved.length).toBe(1)
  expect(saved[0]).toMatchObject({ active: true, email: "inactive@example.invalid", fullName: "Inactive Agent", role: "USER" })
  await page.getByRole("button", { name: "Actions for Inactive Agent" }).click()
  await page.getByRole("menuitem", { name: "Generate invitation" }).click()
  const dialog = page.getByRole("dialog")
  await dialog.getByRole("button", { name: "Copy", exact: true }).click()
  await expect(dialog.getByRole("button", { name: "Copied", exact: true })).toBeVisible()
  expect(await page.evaluate(() => navigator.clipboard.readText())).toBe(new URL("/activate#invitation=test-only-one-time-token", page.url()).href)
})

for (const english of [true, false]) {
  test(`short Snooze presets and custom validation preserve intent through failure in ${english ? "English" : "Polish"}`, async ({ page }) => {
    await preparePage(page, true, { english, snooze: true })
    const requests: Array<{body: unknown; key: string | undefined}> = []
    await page.route(`**/api/v1/cases/${caseId}/snooze`, async route => {
      requests.push({body: route.request().postDataJSON(), key: route.request().headers()["idempotency-key"]})
      return route.fulfill({status: requests.length === 1 ? 503 : 200, json: requests.length === 1
        ? {code: "PROVIDER_FAILURE", title: "Unavailable", status: 503}
        : {caseId, snoozedUntil: new Date(Date.now() + 60_000).toISOString()}})
    })
    await page.goto("/cases")
    await page.getByRole("button", {name: english ? "Snooze" : "Odłóż", exact: true}).click()
    const dialog = page.getByRole("dialog")
    for (const label of english ? ["1 minute", "5 minutes", "15 minutes", "30 minutes", "1 hour", "Tomorrow", "Next week", "Custom date and time"]
      : ["1 minuta", "5 minut", "15 minut", "30 minut", "1 godzina", "Jutro", "W przyszłym tygodniu", "Własna data i godzina"]) {
      await expect(dialog.getByRole("button", {name: label, exact: true})).toBeVisible()
    }
    await dialog.getByRole("button", {name: english ? "Custom date and time" : "Własna data i godzina"}).click()
    await dialog.getByLabel(english ? "Snooze end date and time" : "Data i godzina zakończenia odłożenia").fill("2020-01-01T12:00")
    const confirm = dialog.getByRole("button", {name: english ? "Confirm" : "Zatwierdź", exact: true})
    await confirm.click()
    await expect(dialog.getByRole("alert")).toContainText(english ? "Snooze must last from 1 minute to 30 days." : "Odłożenie musi trwać od 1 minuty do 30 dni.")
    expect(requests).toHaveLength(0)
    await dialog.getByRole("button", {name: english ? "1 minute" : "1 minuta", exact: true}).click()
    await confirm.click()
    await expect(dialog.getByRole("alert")).toBeVisible()
    expect(requests[0].body).toEqual({durationMinutes: 1})
    await confirm.click()
    await expect(dialog).toHaveCount(0)
    expect(requests).toHaveLength(2)
    expect(requests[1]).toEqual(requests[0])
    expect(requests[0].key).toBeTruthy()
  })
}

test.describe("Snooze business presets", () => {
  for (const english of [true, false]) {
    test(`Tomorrow and Next week stay selected and send the server-resolved preset in ${english ? "English" : "Polish"}`, async ({page}) => {
      await preparePage(page, true, {english, snooze: true})
      const bodies: unknown[] = []
      await page.route(`**/api/v1/cases/${caseId}/snooze`, async route => {
        bodies.push(route.request().postDataJSON())
        return route.fulfill({status: 200, json: {caseId, snoozedUntil: new Date(Date.now() + 86_400_000).toISOString()}})
      })
      await page.goto("/cases")
      await page.getByRole("button", {name: english ? "Snooze" : "Odłóż", exact: true}).click()
      const dialog = page.getByRole("dialog")
      const nextWeek = dialog.getByRole("button", {name: english ? "Next week" : "W przyszłym tygodniu", exact: true})
      await dialog.getByRole("button", {name: english ? "Tomorrow" : "Jutro", exact: true}).click()
      await nextWeek.click()
      await expect(nextWeek).toHaveAttribute("aria-pressed", "true")
      await expect(dialog.getByRole("button", {name: english ? "Custom date and time" : "Własna data i godzina"})).toHaveAttribute("aria-pressed", "false")
      await expect(dialog.getByLabel(english ? "Snooze end date and time" : "Data i godzina zakończenia odłożenia")).toHaveCount(0)
      await dialog.getByRole("button", {name: english ? "Confirm" : "Zatwierdź", exact: true}).click()
      await expect(dialog).toHaveCount(0)
      expect(bodies).toEqual([{preset: "NEXT_WEEK"}])
    })
  }
})

test("failed preference writes restore the saved mode and display a localized error", async ({ page }) => {
  await preparePlatformInbox(page)
  await page.route("**/api/v1/users/me/inbox-preferences", (route) => route.request().method() === "PUT"
    ? route.fulfill({ status: 503, json: { title: "Unavailable", status: 503 } }) : route.fallback())
  await page.goto("/preferences")
  await page.getByRole("radio", { name: /Separate by platform/ }).click()
  await expect(page.getByRole("alert").filter({ hasText: "Could not save inbox preferences." })).toBeVisible()
  await expect(page.getByRole("radio", { name: /Unified inbox/ })).toBeChecked()
})

async function preparePage(page: Page, initiallyAuthenticated = true, options: {
  incomingBody?: string; customerName?: string; sendGate?: Promise<void>; english?: boolean; fileName?: string;
  caseActions?: boolean; recoverySource?: "manual" | "automatic"; operationalDeadline?: CaseOperationalDeadline;
  provider?: "SLACK" | "TEAMS" | "TELEGRAM" | "WHATSAPP" | "DISCORD"; channelName?: string; customerId?: string;
  replyWindowClosesAt?: string;
  snooze?: boolean;
  activeIgnoreVote?: boolean;
  listExtras?: Record<string, unknown>;
  relatedCase?: { id: string; reference: string; body: string };
} = {}) {
  const incomingMessage = { ...inboundMessage, recoverySource: options.recoverySource, body: options.incomingBody ?? inboundMessage.body }
  const attachmentName = options.fileName ?? "evidence.txt"
  const listItem = { ...caseListItem, customerName: options.customerName ?? caseListItem.customerName,
    provider: options.provider ?? caseListItem.provider,
    channelName: options.channelName ?? caseListItem.channelName,
    customerId: options.customerId ?? caseListItem.customerId }
  const externalRequests: string[] = []
  let authenticated = initiallyAuthenticated
  let claimed = false
  let read = false
  const supportMessages: Array<Omit<typeof inboundMessage, "deliveryStatus"> & { deliveryStatus: string | null; retryAllowed?: boolean }> = []
  const sends: string[] = []
  const replyTargets: Array<string | undefined> = []
  const uploads: string[] = []
  const retries: string[] = []
  const historyBefore: Array<string | null> = []
  if (!options.english) {
    await page.addInitScript((id) => {
      const key = "usi-language:" + id
      if (!localStorage.getItem(key)) localStorage.setItem(key, "pl")
    }, authenticatedSession.id)
  }
  await page.context().addCookies([{ name: "XSRF-TOKEN", value: "e2e-csrf", url: localOrigin }])

  await page.route("**/*", async (route) => {
    const request = route.request()
    const requestUrl = new URL(request.url())
    const isHttp = requestUrl.protocol === "http:" || requestUrl.protocol === "https:"

    if (isHttp && requestUrl.origin !== localOrigin) {
      externalRequests.push(requestUrl.href)
      await route.abort("blockedbyclient")
      return
    }

    if (requestUrl.pathname === "/api/v1/users/me/inbox-preferences") {
      await route.fulfill({ json: { mode: "UNIFIED" } })
      return
    }
    if (requestUrl.pathname === "/api/v1/auth/me") {
      if (authenticated) {
        await route.fulfill({
          status: 200,
          contentType: "application/json",
          body: JSON.stringify(authenticatedSession),
        })
      } else {
        await route.fulfill({
          status: 401,
          contentType: "application/problem+json",
          headers: {
            "set-cookie": "XSRF-TOKEN=e2e-csrf; Path=/; SameSite=Lax",
          },
          body: JSON.stringify({
            code: "AUTHENTICATION_REQUIRED",
            title: "Authentication required",
            status: 401,
            detail: "Authentication is required to access this resource.",
            correlationId: "e2e-correlation",
          }),
        })
      }
      return
    }

    if (requestUrl.pathname === "/api/v1/auth/login" && request.method() === "POST") {
      expect(request.headers()["x-xsrf-token"]).toBe("e2e-csrf")
      expect(requestUrl.search).toBe("")
      expect(request.postDataJSON()).toEqual({ email: "anna.kowalska@firma.pl", password: "test-only-credential" })
      authenticated = true
      await route.fulfill({
        status: 200,
        contentType: "application/json",
        body: JSON.stringify(authenticatedSession),
      })
      return
    }

    if (requestUrl.pathname === "/api/v1/admin/users/current" && request.method() === "GET") {
      await route.fulfill({
        status: 200,
        contentType: "application/json",
        body: JSON.stringify({
          id: authenticatedSession.id,
          fullName: authenticatedSession.displayName,
          email: authenticatedSession.email,
          role: authenticatedSession.role,
          active: true,
          validFrom: authenticatedSession.createdAt,
          validUntil: null,
          lastLoginAt: authenticatedSession.createdAt,
          presence: "online",
          activeAssignedCases: 0,
          permissions: authenticatedSession.effectivePermissions,
        }),
      })
      return
    }

    if (requestUrl.pathname === "/api/v1/admin/users" && request.method() === "GET") {
      await route.fulfill({ status: 200, contentType: "application/json", body: "[]" })
      return
    }

    if (requestUrl.pathname === "/api/v1/auth/logout" && request.method() === "POST") {
      authenticated = false
      await route.fulfill({ status: 204 })
      return
    }

    if (requestUrl.pathname === "/api/v1/cases" && request.method() === "GET") {
      await route.fulfill({ status: 200, contentType: "application/json", body: JSON.stringify({
        items: [{ ...listItem, status: claimed ? "VERIFICATION" : "NEW",
          ownerUserId: claimed ? authenticatedSession.id : null,
          ownerDisplayName: claimed ? authenticatedSession.displayName : null,
          unreadForCurrentUser: !read, operationalDeadline: options.operationalDeadline, ...options.listExtras }], nextCursor: null,
      }) })
      return
    }
    if (requestUrl.pathname === `/api/v1/cases/${caseId}` && request.method() === "GET") {
      await route.fulfill({ status: 200, contentType: "application/json", body: JSON.stringify({
        id: caseId, reference: listItem.reference, status: claimed ? "VERIFICATION" : "NEW",
        customer: { id: listItem.customerId, name: listItem.customerName, externalRef: "slack-test" },
        owner: { id: claimed ? authenticatedSession.id : null, displayName: claimed ? authenticatedSession.displayName : null },
        channel: { id: "channel", name: listItem.channelName, externalChannelId: "C0C6N61M4HZ", groupingStrategy: "SLACK_ROOT_THREAD" },
        integration: { id: "integration", provider: listItem.provider, displayName: "TestApp", workspaceExternalId: "team", workspaceName: "TestApp" },
        relatedCase: options.relatedCase ? { id: options.relatedCase.id, reference: options.relatedCase.reference } : { id: null, reference: null },
        personalState: { lastReadMessageId: read ? inboundMessageId : null, lastReadAt: null, snoozedUntil: null },
        sla: null, ignoreScore: options.activeIgnoreVote ? 1 : 0, currentUserHasActiveIgnoreVote: options.activeIgnoreVote ?? false,
        availableActions: options.activeIgnoreVote ? ["MARK_READ", "SNOOZE"] : [...(claimed ? ["REPLY", "MARK_READ", ...(options.caseActions ? ["RESOLVE", "REASSIGN"] : [])] : ["CLAIM", "MARK_READ"]), ...(options.snooze ? ["SNOOZE"] : [])],
        claimedAt: null, waitingUntil: null, resolvedAt: null, ignoredAt: null, resolutionCategory: null,
        createdAt: listItem.createdAt, updatedAt: listItem.updatedAt, lastActivityAt: listItem.lastActivityAt,
        version: claimed ? 2 : 1, operationalDeadline: options.operationalDeadline,
        replyWindowClosesAt: options.replyWindowClosesAt ?? null,
      }) })
      return
    }
    if (options.relatedCase && requestUrl.pathname === `/api/v1/cases/${options.relatedCase.id}/messages`) {
      await route.fulfill({ json: { items: [{ ...inboundMessage, id: "018f0000-0000-7000-8000-000000000777", body: options.relatedCase.body }], nextCursor: null } })
      return
    }
    if (requestUrl.pathname === `/api/v1/cases/${caseId}/messages` && request.method() === "GET") {
      const before = requestUrl.searchParams.get("before")
      historyBefore.push(before)
      if (before === "older-cursor") {
        const olderMessage = {
          ...incomingMessage,
          id: "018f0000-0000-7000-8000-000000000199",
          body: "Older persisted message",
          providerCreatedAt: "2026-10-05T09:00:00Z",
          createdAt: "2026-10-05T09:00:00Z",
        }
        await route.fulfill({
          status: 200,
          contentType: "application/json",
          body: JSON.stringify({ items: [incomingMessage, olderMessage], nextCursor: null }),
        })
        return
      }
      await route.fulfill({
        status: 200,
        contentType: "application/json",
        body: JSON.stringify({
          items: [...supportMessages].reverse().concat(incomingMessage),
          nextCursor: "older-cursor",
        }),
      })
      return
    }
    if (requestUrl.pathname === `/api/v1/cases/${caseId}/read-position` && request.method() === "PUT") {
      read = true
      await route.fulfill({ status: 200, contentType: "application/json", body: JSON.stringify({ caseId, messageId: inboundMessageId, readAt: new Date().toISOString() }) })
      return
    }
    if (requestUrl.pathname === `/api/v1/cases/${caseId}/claim` && request.method() === "POST") {
      expect(request.headers()["idempotency-key"]).toMatch(/^[0-9a-f-]{36}$/)
      expect(request.headers()["x-xsrf-token"]).toBe("e2e-csrf")
      claimed = true
      await route.fulfill({ status: 200, contentType: "application/json", body: JSON.stringify({ caseId, status: "VERIFICATION", ownerUserId: authenticatedSession.id, version: 2 }) })
      return
    }
    if (requestUrl.pathname === `/api/v1/cases/${caseId}/attachments` && request.method() === "POST") {
      expect(request.headers()["x-xsrf-token"]).toBe("e2e-csrf")
      expect(request.headers()["content-type"]).toContain("multipart/form-data")
      uploads.push("evidence.txt")
      await route.fulfill({
        status: 201,
        contentType: "application/json",
        body: JSON.stringify({
          attachmentId: "018f0000-0000-7000-8000-000000000205",
          filename: attachmentName,
          contentType: "text/plain",
          sizeBytes: 4,
          scanStatus: "CLEAN",
          scanError: null,
        }),
      })
      return
    }
    if (requestUrl.pathname === `/api/v1/cases/${caseId}/attachments/018f0000-0000-7000-8000-000000000205` && request.method() === "DELETE") {
      await route.fulfill({ status: 204 })
      return
    }
    if (requestUrl.pathname === `/api/v1/cases/${caseId}/messages` && request.method() === "POST") {
      expect(request.headers()["idempotency-key"]).toMatch(/^[0-9a-f-]{36}$/)
      expect(request.headers()["x-xsrf-token"]).toBe("e2e-csrf")
      const body = request.postDataJSON() as { body: string; attachmentIds?: string[]; replyToMessageId?: string }
      sends.push(body.body)
      replyTargets.push(body.replyToMessageId)
      if (options.sendGate) await options.sendGate
      const id = `018f0000-0000-7000-8000-00000000020${3 + supportMessages.length}`
      supportMessages.push({
        ...incomingMessage,
        id,
        kind: "SUPPORT",
        inbound: false,
        body: body.body,
        authorName: authenticatedSession.displayName,
        deliveryStatus: "QUEUED",
        attachments: body.attachmentIds?.map((attachmentId) => ({
          id: attachmentId,
          fileName: attachmentName,
          sizeBytes: 4,
          contentType: "text/plain",
          detectedContentType: "text/plain",
          scanStatus: "CLEAN",
        })) ?? [],
      })
      await route.fulfill({ status: 202, contentType: "application/json", body: JSON.stringify({ messageId: id, deliveryStatus: "QUEUED" }) })
      return
    }
    const retryMatch = requestUrl.pathname.match(/^\/api\/v1\/messages\/([^/]+)\/retry$/)
    if (retryMatch && request.method() === "POST") {
      const messageId = retryMatch[1]
      expect(request.headers()["idempotency-key"]).toMatch(/^[0-9a-f-]{36}$/)
      const message = supportMessages.find((candidate) => candidate.id === messageId)
      if (message) {
        message.deliveryStatus = "QUEUED"
        message.retryAllowed = false
      }
      retries.push(messageId)
      await route.fulfill({
        status: 202,
        contentType: "application/json",
        body: JSON.stringify({ messageId, deliveryStatus: "QUEUED" }),
      })
      return
    }
    await route.continue()
  })

  return { externalRequests, sends, replyTargets, uploads, retries, historyBefore, supportMessages }
}

// Cards name the deadline in plain words; the FRT/NRT abbreviation is only in the hover title.
const deadlineLabel = { FRT: /Pierwsza odpowiedź|First response/, NRT: /Kolejna odpowiedź|Next response/ } as const
for (const [kind, warningSeconds] of [["FRT", 225], ["NRT", 450]] as const) {
  test(`${kind} countdown ticks to the warning and pauses outside business hours`, async ({ page }) => {
    const observed = Date.parse("2026-11-23T10:59:54Z")
    const open = Date.parse("2026-11-23T12:00:00Z")
    const iso = (time: number) => new Date(time).toISOString()
    await page.clock.install({ time: observed })
    const deadline: CaseOperationalDeadline = {
      id: caseId, kind, state: "ON_TRACK", startedAt: iso(observed - 60_000),
      observedAt: iso(observed), warningAt: iso(observed + 3_000),
      dueAt: iso(open + 230_000), clockValidUntil: iso(open + 3_600_000),
      // Twenty seconds above four minutes, with thirty business seconds left before closing.
      remainingMillis: 260_000, targetMillis: warningSeconds * 4_000,
      businessIntervals: [
        { start: iso(observed), end: iso(observed + 30_000) },
        { start: iso(open), end: iso(open + 3_600_000) },
      ],
    }
    await preparePage(page, true, { english: true, operationalDeadline: deadline })
    await page.goto("/cases")
    const tile = page.locator(`button[data-case-id="${caseId}"]`).locator("[data-sla-countdown]")
    await expect(tile).toContainText(deadlineLabel[kind])
    const browserNow = await page.evaluate(() => Date.now())
    await page.clock.pauseAt(browserNow + 500)
    // Unanswered refreshes keep this observation, so only the browser clock can move it.
    await page.route(/\/api\/v1\/cases/, () => {})
    await page.clock.runFor(1_000)
    const before = await tile.textContent()
    await expect(tile).toHaveAttribute("data-sla-tone", "ok")
    const onTrack = await tile.evaluate(node => getComputedStyle(node).color)
    expect(before).not.toMatch(/sec/)
    const bar = page.locator(`button[data-case-id="${caseId}"] .usi-slabar > i`)
    const used = () => bar.evaluate(node => Number(/scaleX\(([^)]+)\)/.exec((node as HTMLElement).style.transform)![1]))
    const usedBefore = await used()
    await page.clock.runFor(1_000)
    expect(await used()).toBeGreaterThan(usedBefore)
    await page.clock.runFor(4_000)
    await expect(tile).toHaveAttribute("data-sla-tone", "warning")
    expect(await tile.evaluate(node => getComputedStyle(node).color)).not.toBe(onTrack)
    await page.clock.runFor(30_000)
    await expect(tile).not.toHaveText(before!)
    await expect(tile).toContainText("4 min")
    const afterClose = await tile.textContent()
    const usedAfterClose = await used()
    await page.clock.runFor(120_000)
    await expect(tile).toHaveText(afterClose!)
    expect(await used()).toBe(usedAfterClose)
  })
}

for (const english of [true, false]) {
  test(`unmapped customer details use the interface language in ${english ? "English" : "Polish"}`, async ({page}) => {
    await preparePage(page, true, {english, customerId: "00000000-0000-0000-0000-000000000000", customerName: "Nie przypisano"})
    await page.goto("/cases")
    const details = page.getByRole("complementary", {name: english ? "Case details" : "Szczegóły sprawy"})
    const customer = details.locator("dt").filter({hasText: new RegExp(`^${english ? "Customer" : "Klient"}$`)}).locator("xpath=following-sibling::dd[1]")
    await expect(customer).toHaveText(english ? "Unassigned" : "Nie przypisano")
    await page.reload()
    await expect(customer).toHaveText(english ? "Unassigned" : "Nie przypisano")
  })
}

test("mapped customer names remain literal even when matching a translation key", async ({page}) => {
  await preparePage(page, true, {english: true, customerId: "customer", customerName: "Nie przypisano"})
  await page.goto("/cases")
  const details = page.getByRole("complementary", {name: "Case details"})
  const customer = details.locator("dt").filter({hasText: /^Customer$/}).locator("xpath=following-sibling::dd[1]")
  await expect(customer).toHaveText("Nie przypisano")
})

for (const kind of ["FRT", "NRT"] as const) {
  for (const english of [true, false]) {
    test(`${kind} overdue clock keeps ticking after closing in ${english ? "English" : "Polish"} across all Case surfaces`, async ({ page }) => {
      const observed = Date.parse("2026-03-29T10:00:00Z")
      const due = Date.parse("2026-03-27T16:00:00Z")
      await page.clock.install({ time: observed })
      const iso = (time: number) => new Date(time).toISOString()
      const deadline: CaseOperationalDeadline = {
        id: caseId, kind, state: "BREACHED", startedAt: iso(due - 900_000),
        observedAt: iso(observed), warningAt: iso(due - 225_000), dueAt: iso(due),
        clockValidUntil: iso(observed + 86_400_000), remainingMillis: due - observed,
        businessIntervals: [],
      }
      await preparePage(page, true, { english, operationalDeadline: deadline })
      await page.setViewportSize({ width: 1440, height: 900 })
      await page.goto("/cases")
      const tile = page.locator(`button[data-case-id="${caseId}"]`)
      await tile.click()
      const badges = [tile, page.getByRole("region", { name: english ? /^Conversation / : /^Rozmowa / }),
        page.getByRole("complementary", { name: english ? "Case details" : "Szczegóły sprawy" })]
        .map(surface => surface.locator("[data-sla-countdown]"))
      for (const badge of badges) {
        await expect(badge).toContainText(deadlineLabel[kind])
        await expect(badge).toContainText("42")
      }
      const browserNow = await page.evaluate(() => Date.now())
      await page.clock.pauseAt(browserNow + 500)
      await page.clock.runFor(1_000)
      for (const badge of badges) await expect(badge).not.toContainText(/\d\s*(sec|sek|s\b)/)
      const minutes = (text: string) => text.match(/\d+/g)!.map(Number).reduce((total, part) => total * 60 + part, 0)
      const before = await Promise.all(badges.map(async badge => minutes((await badge.textContent())!)))
      const requests: string[] = []
      page.on("request", request => { if (request.url().includes("/api/v1/")) requests.push(request.url()) })
      await page.clock.runFor(3_000)
      expect(requests).toHaveLength(0)
      // Unanswered refreshes keep this observation, so only the browser clock can move it.
      await page.route(/\/api\/v1\/cases/, () => {})
      await page.clock.runFor(180_000)
      for (const [index, badge] of badges.entries()) {
        await expect.poll(async () => minutes((await badge.textContent())!)).toBe(before[index] + 3)
        // P2 screen review: the badge says which response is late and by how much (DEC-SCREEN-REVIEW-P2-001).
        await expect(badge).toContainText(english ? "late by" : "spóźniona o")
      }
    })
  }
}

for (const provider of ["SLACK", "TEAMS", "TELEGRAM"] as const) {
  for (const mapped of [true, false]) {
    test(`${provider} ${mapped ? "mapped" : "unmapped"} Case card uses its provider channel title`, async ({ page }) => {
      const channelName = provider === "SLACK" ? "customer-support" : provider === "TEAMS" ? "support-test" : "Group / Help topic"
      const title = provider === "SLACK" ? "#" + channelName : channelName
      await preparePage(page, true, { english: true, provider, channelName, customerName: "Different mapped customer",
        customerId: mapped ? "customer" : "00000000-0000-0000-0000-000000000000" })
      await page.goto("/cases")
      const card = page.locator(`button[data-case-id="${caseId}"]`)
      await expect(card.locator("span[title]").first()).toHaveText(title)
      await expect(card).not.toContainText("Different mapped customer")
      if (mapped) {
        await card.click()
        await expect(page.getByRole("complementary", { name: "Case details" }).getByText("Different mapped customer", { exact: true })).toBeVisible()
      }
    })
  }
}

for (const english of [true, false]) {
  test(`missing channel title has a safe ${english ? "English" : "Polish"} fallback`, async ({ page }) => {
    await preparePage(page, true, { english, channelName: "   ", customerName: "Different mapped customer" })
    await page.goto("/cases")
    const card = page.locator(`button[data-case-id="${caseId}"]`)
    await expect(card.locator("span[title]").first()).toHaveText(english ? "Channel name unavailable" : "Nazwa kanału niedostępna")
    await expect(card).not.toContainText(/undefined|null|Different mapped customer/)
  })
}

test("long provider channel title stays truncated with the full name available", async ({ page }) => {
  const title = "support-".repeat(30)
  await preparePage(page, true, { english: true, provider: "TEAMS", channelName: title })
  await page.setViewportSize({width: 390, height: 844})
  await page.goto("/cases")
  const card = page.locator(`button[data-case-id="${caseId}"]`)
  const label = card.locator("span[title]").first()
  await expect(label).toHaveText(title)
  await expect(label).toHaveAttribute("title", title)
  await expect(label).toHaveClass(/truncate/)
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= window.innerWidth)).toBe(true)
})

async function prepareSettingsApi(page: Page, options: { forbidden?: boolean; provider?: "SLACK" | "TEAMS" } = {}) {
  const writes: Array<{ method: string; path: string; body?: unknown }> = []
  let integration = {
    id: "018f0000-0000-7000-8000-000000000301",
    provider: options.provider ?? "SLACK",
    displayName: "Acme integration",
    status: "ENABLED",
    health: "UNKNOWN",
    workspaceExternalId: "T-ACME",
    workspaceName: "Acme Workspace",
    secretConfigured: true,
    secretRef: "sandbox-secret-must-not-be-rendered",
    lastEventAt: null,
    lastErrorCode: null,
    createdAt: "2026-10-01T08:00:00Z",
    updatedAt: "2026-10-01T08:00:00Z",
  }
  let automaticDiscovery = true

  await page.route("**/api/v1/admin/**", async (route) => {
    const request = route.request()
    const path = new URL(request.url()).pathname
    const method = request.method()

    if (path === "/api/v1/admin/integrations/setup") {
      await route.fulfill({json:["SLACK","TEAMS"].map((provider)=>({provider,callbackUrl:`https://instance.example.test/${provider.toLowerCase()}/events`,botConfigured:true,clientId:"33333333-3333-4333-8333-333333333333"}))});return
    }
    if (path === "/api/v1/admin/teams-conversation-settings") {
      await route.fulfill({json: integration.provider === "TEAMS" ? [{integrationId: integration.id,defaultMode:"THREAD_BASED",revision:0,channels:[]}] : []});return
    }
    if (path.endsWith(`/integrations/${integration.id}/onboarding`) || path.endsWith(`/integrations/${integration.id}/onboarding/discover`)) {
      if(method === "PUT") {automaticDiscovery=request.postDataJSON().automaticDiscovery;writes.push({method,path,body:request.postDataJSON()})}
      if(method === "POST") writes.push({method,path})
      await route.fulfill({json:{integrationId:integration.id,automaticDiscovery,state:"READY",botConfigured:true,callbackUrl:`https://instance.example.test/${integration.provider.toLowerCase()}/events`,teamId:"11111111-1111-4111-8111-111111111111",discoveredChannels:0}});return
    }

    if (path === "/api/v1/admin/settings" && method === "GET") {
      await route.fulfill({ status: 200, contentType: "application/json", body: JSON.stringify({
        general: { organizationName: "Test organization", interfaceLanguage: "pl", compactMode: false },
        rolePermissions: [{ role: "admin", permissions: ["manage_users", "manage_integrations"] }, { role: "user", permissions: [] }],
        warningBeforeDeadlineMinutes: 15, businessHoursOnly: true, twoFactorPolicy: "OFF",
      }) })
      return
    }
    if (["/api/v1/admin/customers", "/api/v1/admin/notifications/deliveries"].includes(path) && method === "GET") {
      await route.fulfill({ status: 200, contentType: "application/json", body: "[]" })
      return
    }
    if (path === "/api/v1/admin/out-of-office/preview" && method === "GET") {
      await route.fulfill({ status: 200, contentType: "application/json", body: JSON.stringify({ message: "Poza biurem", timezone: "Europe/Warsaw" }) })
      return
    }
    if (path === "/api/v1/admin/integrations" && method === "GET") {
      if (options.forbidden) {
        await route.fulfill({
          status: 403,
          contentType: "application/problem+json",
          body: JSON.stringify({ code: "ACCESS_DENIED", title: "Access denied", status: 403 }),
        })
        return
      }
      await route.fulfill({ status: 200, contentType: "application/json", body: JSON.stringify([integration]) })
      return
    }
    if (path.endsWith(`/integrations/${integration.id}/status`) && method === "PATCH") {
      const body = request.postDataJSON() as { status: "ENABLED" | "DISABLED" }
      writes.push({ method, path, body })
      integration = { ...integration, status: body.status, updatedAt: "2026-10-01T08:05:00Z" }
      await route.fulfill({ status: 200, contentType: "application/json", body: JSON.stringify(integration) })
      return
    }
    if (path.endsWith(`/integrations/${integration.id}/test`) && method === "POST") {
      writes.push({ method, path })
      integration = { ...integration, health: "HEALTHY", updatedAt: "2026-10-01T08:06:00Z" }
      await route.fulfill({ status: 200, contentType: "application/json", body: JSON.stringify({ integration, outcome: "SUCCESS", errorCode: null }) })
      return
    }
    if (path === "/api/v1/admin/channels" && method === "GET") {
      await route.fulfill({ status: 200, contentType: "application/json", body: "[]" })
      return
    }
    if (path === "/api/v1/admin/business-hours" && method === "GET") {
      await route.fulfill({ status: 200, contentType: "application/json", body: JSON.stringify({
        id: "018f0000-0000-7000-8000-000000000302", timezone: "Europe/Warsaw", active: true,
        intervals: [], updatedBy: authenticatedSession.id, updatedAt: "2026-10-01T08:00:00Z",
      }) })
      return
    }
    if (path === "/api/v1/admin/notifications/destinations" && method === "GET") {
      await route.fulfill({ status: 200, contentType: "application/json", body: "[]" })
      return
    }
    if (path === "/api/v1/admin/notifications/rules" && method === "GET") {
      await route.fulfill({ status: 200, contentType: "application/json", body: "[]" })
      return
    }
    if (path === "/api/v1/admin/out-of-office" && method === "GET") {
      await route.fulfill({ status: 200, contentType: "application/json", body: JSON.stringify({
        enabled: false, template: "Poza biurem", sendOncePerClosure: true, version: 1,
        updatedAt: "2026-10-01T08:00:00Z", updatedBy: authenticatedSession.id,
      }) })
      return
    }
    if (path === "/api/v1/admin/sla-policy" && method === "GET") {
      await route.fulfill({ status: 200, contentType: "application/json", body: JSON.stringify({
        id: "018f0000-0000-7000-8000-000000000303", name: "Default", firstResponseMinutes: 30,
        unclaimedWarningMinutes: 10, unclaimedBreachMinutes: 30, inProgressWarningMinutes: 60,
        inProgressBreachMinutes: 120, pauseWaiting: true, version: 1, updatedAt: "2026-10-01T08:00:00Z",
      }) })
      return
    }
    await route.fallback()
  })

  return { writes }
}

const smokeRoutes = [
  { path: "/cases", heading: "Sprawy" },
  { path: "/statistics", heading: "Statystyki" },
  { path: "/users", heading: "Użytkownicy" },
  { path: "/settings", heading: "Ustawienia" },
] as const

for (const english of [true, false]) {
  test(`Teams conversation defaults and channel inheritance persist and explain conflicts in ${english ? "English" : "Polish"}`, async ({page}) => {
    await preparePage(page, true, {english})
    await prepareSettingsApi(page, {provider: "TEAMS"})
    const id = "018f0000-0000-7000-8000-000000000301", channel = "018f0000-0000-7000-8000-000000000305"
    let mode = "THREAD_BASED", selection = "INHERIT", revision = 0, refuse = false
    const state = () => ({integrationId:id, defaultMode:mode, revision, channels:[{channelId:channel,selection,effectiveMode:selection === "INHERIT" ? mode : selection}]})
    await page.route("**/api/v1/admin/teams-conversation-settings", route => route.fulfill({json:[state()]}))
    await page.route("**/api/v1/admin/channels", route => route.fulfill({json:[{id:channel,integrationId:id,provider:"TEAMS",externalChannelId:"stable-source",name:"Teams routing sandbox",customerId:null,customerName:null,ignored:false,groupingStrategy:"TEAMS_ROOT_REPLIES",active:true,lastMessageAt:null}]}))
    await page.route("**/teams-conversation-mode", async route => {
      const input = route.request().postDataJSON()
      expect(input.revision).toBe(revision)
      if (refuse) { await route.fulfill({status:409,json:{code:"TEAMS_CONVERSATION_MODE_AMBIGUOUS",status:409,title:"Conversation mode conflict",detail:"Multiple active Cases",correlationId:"mode-test"}}); return }
      if (route.request().url().includes("/integrations/")) mode = input.mode
      else selection = input.selection
      revision++
      await route.fulfill({json:state()})
    })
    await page.goto("/settings")
    await page.getByRole("tab",{name:english?"Integrations":"Integracje",exact:true}).click()
    // Provider internals sit under "Advanced" since the P1 screen review.
    await page.locator("[data-integration-advanced] > summary").click()
    const defaults = page.getByRole("combobox",{name:english?"Default conversation mode":"Domyślny tryb konwersacji"})
    await expect(defaults).toContainText(english?"Thread-based":"Wątki")
    await defaults.click();await page.getByRole("option",{name:english?"Channel-based":"Cały kanał",exact:true}).click()
    await expect(defaults).toContainText(english?"Channel-based":"Cały kanał")
    await expect(page.getByText(english?/One active Case per channel/:/Jedna aktywna sprawa na kanał/)).toBeVisible()
    await page.reload();await page.getByRole("tab",{name:english?"Integrations":"Integracje",exact:true}).click()
    await page.locator("[data-integration-advanced] > summary").click()
    await expect(defaults).toContainText(english?"Channel-based":"Cały kanał")
    await page.getByRole("tab",{name:english?"Channels":"Kanały",exact:true}).click()
    const override=page.getByRole("combobox",{name:english?"Conversation mode":"Tryb konwersacji"})
    await expect(override).toContainText(english?"Inherit integration settings":"Dziedzicz ustawienia integracji")
    await override.click();await page.getByRole("option",{name:english?"Thread-based":"Wątki",exact:true}).click()
    await expect.poll(()=>selection).toBe("THREAD_BASED")
    await page.reload();await page.getByRole("tab",{name:english?"Channels":"Kanały",exact:true}).click()
    await expect(override).toContainText(english?"Thread-based":"Wątki")
    // The longest label must remain fully visible while the current value is short.
    await override.click()
    const inherit=page.getByRole("option",{name:english?"Inherit integration settings":"Dziedzicz ustawienia integracji",exact:true})
    await expect(inherit).toBeVisible()
    await inherit.evaluate(node=>Promise.all(node.closest('[data-slot="select-content"]')!.getAnimations().map(animation=>animation.finished)))
    expect(await inherit.evaluate(option=>{
      const popup=option.closest('[data-slot="select-content"]')!.getBoundingClientRect()
      const text=document.createRange();text.selectNodeContents(option)
      return Math.ceil(text.getBoundingClientRect().right-popup.right)
    })).toBeLessThanOrEqual(0)
    await inherit.click()
    await expect.poll(()=>selection).toBe("INHERIT")
    refuse=true
    await override.click();await page.getByRole("option",{name:english?"Channel-based":"Cały kanał",exact:true}).click()
    await expect(page.getByText(english?"The channel has multiple active Cases. Resolve them before changing conversation mode.":"Kanał ma kilka aktywnych zgłoszeń. Rozwiąż je przed zmianą trybu konwersacji.",{exact:true})).toBeVisible()
    await expect(override).toContainText(english?"Inherit integration settings":"Dziedzicz ustawienia integracji")
  })
}

for (const english of [true, false]) {
  test(`business hours preserves All day, Closed and Custom across save and reload in ${english ? "English" : "Polish"}`, async ({page}) => {
    await preparePage(page, true, {english})
    await prepareSettingsApi(page)
    let schedule = {id: "schedule", timezone: "Europe/Warsaw", active: true,
      intervals: [1, 2, 3, 4, 5].map(dayOfWeek => ({dayOfWeek, start: "09:00", end: "17:00"})),
      exceptions: [], updatedBy: authenticatedSession.id, updatedAt: "2026-11-29T00:00:00Z"}
    await page.route("**/api/v1/admin/business-hours{,/exceptions}", async route => {
      if (route.request().method() === "PUT" && !route.request().url().endsWith("/exceptions")) {
        schedule = {...schedule, ...route.request().postDataJSON()}
      }
      await route.fulfill({json: schedule})
    })
    await page.goto("/settings")
    await page.getByRole("tab", {name: english ? "Business hours" : "Godziny pracy"}).click()
    const monday = page.getByRole("combobox", {name: english ? "Monday: day mode" : "Poniedziałek: tryb dnia"})
    await expect(monday).toContainText(english ? "Custom working hours" : "Własne godziny pracy")
    await page.getByRole("button", {name: english ? "Set all days to All day (24/7)" : "Ustaw wszystkie dni na Cały dzień (24/7)"}).click()
    await page.getByRole("button", {name: english ? "Save changes" : "Zapisz zmiany", exact: true}).click()
    await expect.poll(() => schedule.intervals).toEqual([1, 2, 3, 4, 5, 6, 7].map(dayOfWeek => ({dayOfWeek, start: "00:00", end: "24:00"})))
    await page.reload()
    await page.getByRole("tab", {name: english ? "Business hours" : "Godziny pracy"}).click()
    await expect(monday).toContainText(english ? "All day" : "Cały dzień")
    await monday.click()
    await page.getByRole("option", {name: english ? "Closed" : "Zamknięte", exact: true}).click()
    const tuesday = page.getByRole("combobox", {name: english ? "Tuesday: day mode" : "Wtorek: tryb dnia"})
    await tuesday.click()
    await page.getByRole("option", {name: english ? "Custom working hours" : "Własne godziny pracy"}).click()
    await page.getByRole("switch", {name: english ? "Tuesday: break" : "Wtorek: przerwa"}).click()
    await page.getByRole("button", {name: english ? "Save changes" : "Zapisz zmiany", exact: true}).click()
    await expect.poll(() => schedule.intervals.filter(interval => interval.dayOfWeek === 2)).toEqual([
      {dayOfWeek: 2, start: "09:00", end: "12:00"}, {dayOfWeek: 2, start: "13:00", end: "17:00"},
    ])
    expect(schedule.intervals.some(interval => interval.dayOfWeek === 1)).toBe(false)
    await page.reload()
    await page.getByRole("tab", {name: english ? "Business hours" : "Godziny pracy"}).click()
    await expect(monday).toContainText(english ? "Closed" : "Zamknięte")
    await expect(tuesday).toContainText(english ? "Custom working hours" : "Własne godziny pracy")
    await expect(page.getByRole("combobox", {name: english ? "Sunday: day mode" : "Niedziela: tryb dnia"})).toContainText(english ? "All day" : "Cały dzień")
  })
}

test("Settings explains provider setup and links to the source of credentials", async ({ page }) => {
  await preparePage(page, true, { english: true })
  await prepareSettingsApi(page)
  await page.route("**/api/v1/admin/integrations/telegram/availability", (route) =>
    route.fulfill({ json: { available: true, credentialsConfigured: false } }))
  await page.goto("/settings")
  await page.getByRole("tab", { name: "Connection guide", exact: true }).click()
  const guide = page.getByRole("tabpanel", { name: "Connection guide" })
  for (const channel of ["slack", "teams", "telegram", "whatsapp", "email", "discord", "teams_personal"]) {
    await guide.locator(`[data-guide-channel='${channel}']`).click()
    await expect(guide.locator("[data-setup-guide]").first()).toBeVisible()
  }
  await guide.locator("[data-guide-channel='slack']").click()
  await expect(guide.getByRole("heading", { name: "Slack", exact: true })).toBeVisible()
  await guide.getByText("Requirements and help", { exact: true }).click()
  await expect(guide.getByRole("heading", { name: "Required permissions" })).toBeVisible()
  await expect(guide.getByRole("heading", { name: "Common problems" })).toBeVisible()
  await expect(guide.getByRole("link", { name: "Slack apps" })).toHaveAttribute("href", "https://api.slack.com/apps")
  await guide.locator("[data-guide-channel='teams']").click()
  await expect(guide.getByRole("heading", { name: "Microsoft Teams", exact: true })).toBeVisible()
  await expect(guide.getByRole("link", { name: "Teams Developer Portal" })).toHaveAttribute("href", "https://dev.teams.microsoft.com/")
  await expect(guide.getByRole("link", { name: "IDs and secret in Microsoft Entra" })).toHaveAttribute("href", "https://entra.microsoft.com/")
  await page.getByRole("tab", { name: "Integrations", exact: true }).click()
  await page.getByRole("button", { name: "Add communication channel" }).click()
  await page.locator("[data-wizard-provider='telegram']").click()
  await page.getByRole("radio", { name: /^Shared support account/ }).click()
  await page.getByRole("button", { name: "Next: Telegram application details" }).click()
  const credentials = page.getByRole("dialog", { name: "Telegram application credentials" })
  await expect(credentials.getByRole("link", { name: "Telegram API development tools" })).toHaveAttribute("href", "https://my.telegram.org/apps")
})

for (const look of ["VIOLET", "PRECISION"] as const) {
  for (const theme of ["LIGHT", "DARK"] as const) {
    test(`Message context menu and connection guide stay readable in ${look} ${theme}`, async ({ page }) => {
      await preparePage(page, true, { english: true })
      await prepareSettingsApi(page)
      await page.route("**/api/v1/users/me/appearance-preferences", (route) =>
        route.fulfill({ json: { look, mode: theme, saved: true } }))
      await page.goto("/cases")
      await expect(page.locator("html")).toHaveAttribute("data-look", look.toLowerCase())
      const conversation = page.getByRole("region", { name: "Conversation Slack Test Customer" })
      await conversation.getByText("Hello from Slack - USI test 1", { exact: true }).click({ button: "right" })
      const menu = page.getByRole("menu", { name: "Message actions" })
      await expect(menu.getByRole("menuitem", { name: "Copy text" })).toBeVisible()
      await expect(menu).toBeInViewport()
      expect(await menu.evaluate((element) => {
        const style = getComputedStyle(element)
        return style.backgroundColor !== "rgba(0, 0, 0, 0)" && style.backgroundColor !== style.color
      })).toBe(true)
      await page.screenshot({ path: `test-results/browser/context-menu-${look}-${theme}.png` })
      await page.keyboard.press("Escape")
      await page.goto("/settings")
      await page.getByRole("tab", { name: "Connection guide", exact: true }).click()
      await expect(page.locator("[data-setup-guide]").first()).toBeVisible()
      await page.screenshot({ path: `test-results/browser/guide-${look}-${theme}.png` })
    })
  }
}

test("Teams onboarding saves team and customer with automatic discovery on, while Slack shows its callback", async ({page}) => {
  await preparePage(page)
  const {writes}=await prepareSettingsApi(page)
  await page.route("**/api/v1/admin/customers",route=>route.fulfill({json:[{id:"018f0000-0000-7000-8000-000000000399",name:"Teams Sandbox",active:true}]}))
  let saved: Record<string,unknown> | undefined
  await page.route("**/api/v1/admin/integrations/teams",async route=>{
    saved=route.request().postDataJSON()
    await route.fulfill({json:{id:"018f0000-0000-7000-8000-000000000398",provider:"TEAMS",displayName:saved!.displayName,status:"CONFIGURING",health:"UNKNOWN",secretConfigured:false}})
  })
  await page.goto("/settings")
  await page.getByRole("tab",{name:"Integracje",exact:true}).click()
  // Discovery, callback and resync details live under the card's "Zaawansowane" section (P2 #32).
  await page.locator('[data-integration="slack"]').getByText("Zaawansowane",{exact:true}).click()
  await expect(page.getByRole("textbox",{name:"Adres odbioru"})).toHaveValue("https://instance.example.test/slack/events")
  await expect(page.getByText("Zaproś bota do kanału w Slacku")).toBeVisible()
  await page.getByRole("switch",{name:"Automatycznie wykrywaj kanały",exact:true}).click()
  await expect.poll(()=>writes.some(w=>w.method==="PUT" && (w.body as {automaticDiscovery:boolean}).automaticDiscovery===false)).toBe(true)
  // One "Dodaj kanał komunikacji" entry point with a provider choice (P2 #34, connection wizard).
  await page.getByRole("button",{name:"Dodaj kanał komunikacji",exact:true}).click()
  await page.getByRole("dialog",{name:"Dodaj kanał komunikacji"}).getByRole("button",{name:/^Microsoft Teams/}).click()
  await page.getByRole("button",{name:"Dalej: wybierz zespół i klienta",exact:true}).click()
  const dialog=page.getByRole("dialog",{name:"Dodaj Teams",exact:true})
  await expect(dialog.getByRole("switch",{name:"Automatycznie wykrywaj kanały",exact:true})).toBeChecked()
  await dialog.getByRole("textbox",{name:"Nazwa połączenia",exact:true}).fill("Staging Teams")
  await dialog.getByRole("textbox",{name:/^Link do zespołu Teams lub Team ID/}).fill("11111111-1111-4111-8111-111111111111")
  await dialog.getByRole("combobox",{name:"Domyślny klient",exact:true}).click()
  await page.getByRole("option",{name:"Teams Sandbox",exact:true}).click()
  await dialog.getByRole("button",{name:"Zapisz konfigurację",exact:true}).click()
  await expect(dialog).not.toBeVisible()
  expect(saved).toEqual({displayName:"Staging Teams",team:"11111111-1111-4111-8111-111111111111",defaultCustomerId:"018f0000-0000-7000-8000-000000000399",automaticDiscovery:true})
})

for (const route of smokeRoutes) {
  test(`${route.path} ładuje główny widok`, async ({ page }) => {
    const { externalRequests } = await preparePage(page)

    await page.goto(route.path)

    await expect(page.getByRole("heading", { level: 1, name: route.heading })).toBeVisible()
    expect(externalRequests).toEqual([])
  })
}

test("niezalogowany użytkownik trafia na login i może utworzyć sesję", async ({ page }) => {
  const { externalRequests } = await preparePage(page, false)

  await page.goto("/cases")
  await expect(page).toHaveURL(/\/login$/)
  await expect(page.getByRole("heading", { name: "Sign in" })).toBeVisible()

  await page.getByLabel("Email").fill("anna.kowalska@firma.pl")
  await page.getByLabel("Password").fill("test-only-credential")
  await page.getByRole("button", { name: "Sign in" }).click()

  await expect(page).toHaveURL(/\/cases$/)
  await expect(page.getByRole("heading", { level: 1, name: "Sprawy" })).toBeVisible()
  expect(externalRequests).toEqual([])
})

test("real API Case opens, is marked read, claimed, and receives one persisted support reply", async ({ page }) => {
  const { externalRequests, sends, replyTargets } = await preparePage(page)
  await page.goto("/cases")
  const chat = page.locator(`button[data-case-id="${caseId}"]`)
  await expect(chat).toContainText("Hello from Slack - USI test 1")
  await chat.click()
  await expect(chat.getByLabel("Nieodczytane")).toHaveCount(0)
  const conversation = page.getByRole("region", { name: "Rozmowa Slack Test Customer" })
  await expect(conversation.getByText("Hello from Slack - USI test 1")).toBeVisible()
  await conversation.getByRole("button", { name: "Przejmij" }).click()
  await expect(page.getByRole("complementary", { name: "Szczegóły sprawy" }).locator("[data-case-detail-owner]")).toHaveText("Anna Kowalska")
  await conversation.getByText("Hello from Slack - USI test 1", { exact: true }).click({ button: "right" })
  await page.getByRole("menuitem", { name: "Odpowiedz na wiadomość", exact: true }).click()
  await expect(conversation.getByLabel("Treść odpowiedzi")).toBeFocused()
  await expect(conversation.locator("[data-quoted-message]")).toContainText("Hello from Slack - USI test 1")
  await conversation.getByLabel("Treść odpowiedzi").fill("USI test reply")
  await conversation.getByRole("button", { name: "Wyślij" }).click()
  await expect(conversation.locator(".usi-body").filter({hasText:/^USI test reply$/})).toBeVisible()
  expect(sends).toEqual(["USI test reply"])
  expect(replyTargets).toEqual([inboundMessageId])
  await expect(conversation.locator("[data-quoted-message]")).toHaveCount(0)
  expect(externalRequests).toEqual([])
})

test("conversation lazy-loads older history without duplicating overlapping messages", async ({ page }) => {
  const { historyBefore } = await preparePage(page)
  await page.goto("/cases")
  const conversation = page.getByRole("region", { name: "Rozmowa Slack Test Customer" })
  await conversation.getByRole("button", { name: "Wczytaj starsze wiadomości" }).click()
  await expect(conversation.getByText("Older persisted message")).toBeVisible()
  await expect(conversation.getByText("Hello from Slack - USI test 1")).toHaveCount(1)
  expect(historyBefore).toContain("older-cursor")
})

test("current owner uploads an attachment and sends it with the persisted message", async ({ page }) => {
  const { uploads } = await preparePage(page)
  await page.goto("/cases")
  const conversation = page.getByRole("region", { name: "Rozmowa Slack Test Customer" })
  await conversation.getByRole("button", { name: "Przejmij" }).click()

  // Claim finishes asynchronously through authoritative detail refetch. Unlike a
  // real file-picker interaction, setInputFiles can target a disabled input.
  await expect(conversation.locator('input[type="file"]')).toBeEnabled()
  await conversation.locator('input[type="file"]').setInputFiles({
    name: "evidence.txt",
    mimeType: "text/plain",
    buffer: Buffer.from("test"),
  })
  await expect(conversation.getByText("evidence.txt")).toBeVisible()
  await conversation.getByLabel("Treść odpowiedzi").fill("Reply with evidence")
  await conversation.getByRole("button", { name: "Wyślij" }).click()

  await expect(conversation.getByText("Reply with evidence")).toBeVisible()
  await expect(conversation.getByRole("link", { name: /evidence\.txt/ })).toHaveAttribute(
    "href",
    `/api/v1/cases/${caseId}/attachments/018f0000-0000-7000-8000-000000000205`,
  )
  expect(uploads).toEqual(["evidence.txt"])
})

test("changing attachments after a failed send uses a fresh idempotency key", async ({ page }) => {
  await preparePage(page)
  const sendKeys: string[] = []
  let rejectFirstSend = true
  await page.route(`**/api/v1/cases/${caseId}/messages`, async (route) => {
    const request = route.request()
    if (request.method() !== "POST") {
      await route.fallback()
      return
    }
    sendKeys.push(request.headers()["idempotency-key"] ?? "")
    if (!rejectFirstSend) {
      await route.fallback()
      return
    }
    rejectFirstSend = false
    await route.fulfill({
      status: 503,
      contentType: "application/problem+json",
      body: JSON.stringify({
        code: "APPLICATION_FAILURE",
        title: "Unavailable",
        status: 503,
        detail: "Message send failed",
        correlationId: "e2e-send-retry",
      }),
    })
  })

  await page.goto("/cases")
  const conversation = page.getByRole("region", { name: "Rozmowa Slack Test Customer" })
  await conversation.getByRole("button", { name: "Przejmij" }).click()
  await conversation.getByLabel("Treść odpowiedzi").fill("Retry with evidence")
  await conversation.getByRole("button", { name: "Wyślij" }).click()
  await expect(conversation.getByText("Nie udało się wykonać żądania. Spróbuj ponownie.")).toBeVisible()

  await conversation.locator('input[type="file"]').setInputFiles({
    name: "evidence.txt",
    mimeType: "text/plain",
    buffer: Buffer.from("test"),
  })
  await conversation.getByRole("button", { name: "Wyślij" }).click()
  // The editor still contains this text while the asynchronous upload/send runs.
  // Wait for the persisted conversation message, not the textarea's text node.
  await expect(conversation.locator(".usi-body").filter({ hasText: "Retry with evidence" })).toBeVisible()

  await expect.poll(() => sendKeys.length).toBe(2)
  expect(sendKeys[0]).toMatch(/^[0-9a-f-]{36}$/)
  expect(sendKeys[1]).toMatch(/^[0-9a-f-]{36}$/)
  expect(sendKeys[1]).not.toBe(sendKeys[0])
})

test("failed outbound message can be retried without creating duplicate content", async ({ page }) => {
  const { retries, supportMessages } = await preparePage(page)
  const failedId = "018f0000-0000-7000-8000-000000000204"
  supportMessages.push({
    ...inboundMessage,
    id: failedId,
    kind: "SUPPORT",
    inbound: false,
    body: "Retry me",
    authorName: authenticatedSession.displayName,
    deliveryStatus: "FAILED", retryAllowed: true,
    attachments: [],
  })

  await page.goto("/cases")
  const conversation = page.getByRole("region", { name: "Rozmowa Slack Test Customer" })
  await conversation.getByRole("button", { name: "Przejmij" }).click()
  await expect(conversation.getByText("Retry me")).toBeVisible()
  await conversation.getByRole("button", { name: "Ponów" }).click()
  await expect(conversation.getByRole("button", { name: "Ponów" })).toHaveCount(0)
  await expect(conversation.getByText(/W kolejce/)).toBeVisible()
  expect(retries).toEqual([failedId])
})

test("message API failure renders the conversation error state", async ({ page }) => {
  await preparePage(page)
  await page.route("**/api/v1/cases/*/messages*", async (route) => {
    await route.fulfill({
      status: 503,
      contentType: "application/problem+json",
      body: JSON.stringify({
        code: "APPLICATION_FAILURE",
        title: "Unavailable",
        status: 503,
        detail: "Messages unavailable",
        correlationId: "e2e-message-error",
      }),
    })
  })
  await page.goto("/cases")
  const conversation = page.getByRole("region", { name: "Rozmowa Slack Test Customer" })
  await expect(conversation.getByText("Nie udało się wczytać wiadomości.")).toBeVisible()
})

test("empty persisted conversation renders an empty state", async ({ page }) => {
  await preparePage(page)
  await page.route("**/api/v1/cases/*/messages*", async (route) => {
    await route.fulfill({ status: 200, contentType: "application/json", body: JSON.stringify({ items: [], nextCursor: null }) })
  })
  await page.goto("/cases")
  const conversation = page.getByRole("region", { name: "Rozmowa Slack Test Customer" })
  await expect(conversation.getByText("Brak wiadomości.")).toBeVisible()
  await expect(conversation.getByText("Nie udało się wczytać wiadomości.")).toHaveCount(0)
})

test("deleted provider message remains muted with its text, author and clean document", async ({ page }) => {
  await preparePage(page, true, { english: true })
  await page.route("**/api/v1/cases/*/messages*", async (route) => {
    await route.fulfill({ status: 200, contentType: "application/json", body: JSON.stringify({ items: [{
      ...inboundMessage, body: "Retained accepted information", deletedAt: "2026-11-19T18:00:00Z", authorName: "Retained author",
      attachments: [{ id: "018f0000-0000-7000-8000-000000000205", fileName: "retained.pdf", sizeBytes: 100,
        contentType: "application/pdf", detectedContentType: "application/pdf", scanStatus: "CLEAN" }],
    }], nextCursor: null }) })
  })
  await page.goto("/cases")
  const deleted = page.getByRole("article", { name: "Deleted message", exact: true })
  await expect(deleted).toHaveAttribute("data-message-deleted", "true")
  await expect(deleted).toHaveClass(/grayscale/)
  await expect(deleted.getByText("This message was deleted.", { exact: true })).toBeVisible()
  await expect(deleted.getByText("Retained accepted information", { exact: true })).toBeVisible()
  await expect(deleted.getByText("Retained author", { exact: true })).toBeVisible()
  await expect(deleted.getByRole("link", { name: /retained.pdf/ })).toHaveAttribute("href", /\/attachments\//)
})

test("files open in the built-in viewer and can be downloaded", async ({ page }) => {
  await preparePage(page, true)
  await page.addInitScript(() => Object.defineProperty(navigator, "pdfViewerEnabled", { get: () => true }))
  const violations: string[] = []
  page.on("console", (message) => { if (/Content Security Policy/i.test(message.text())) violations.push(message.text()) })
  const office = "application/vnd.openxmlformats-officedocument."
  const samples = [
    ["umowa.pdf", "application/pdf", "sample.pdf"], ["zdjecie.png", "image/png", "sample.png"],
    ["pismo.docx", `${office}wordprocessingml.document`, "sample.docx"],
    ["dane.xlsx", `${office}spreadsheetml.sheet`, "sample.xlsx"],
    ["lista.csv", "text/plain", "imię;kwota\nŁucja;12"], ["notatka.txt", "text/plain", "<b>zwykły tekst</b>"],
    ["prezentacja.pptx", `${office}presentationml.presentation`, "sample.pptx"],
  ]
  await page.route("**/api/v1/cases/*/messages*", (route) => route.fulfill({ json: { items: [{ ...inboundMessage,
    attachments: samples.map(([fileName, type], index) => ({ id: `018f0000-0000-7000-8000-00000000030${index}`, fileName,
      sizeBytes: 2048, contentType: type, detectedContentType: type, scanStatus: "CLEAN" })),
  }], nextCursor: null } }))
  let failNext = false
  await page.route("**/api/v1/cases/*/attachments/**", async (route) => {
    if (failNext) { failNext = false; return route.fulfill({ status: 503, body: "" }) }
    const [, type, sample] = samples[Number(/0030(\d)/.exec(route.request().url())![1])]
    const body = sample.startsWith("sample.")
      ? await readFile(resolve(__dirname, "../../../api/src/test/resources/attachments/preview-fixtures", sample)) : sample
    await route.fulfill({ contentType: type, body })
  })
  await page.goto("/cases")
  await page.locator(`button[data-case-id="${caseId}"]`).click()

  await expect(page.getByRole("link", { name: "Pobierz umowa.pdf", exact: true })).toHaveAttribute("download", "")
  await page.getByRole("button", { name: "Otwórz umowa.pdf", exact: true }).click()
  const viewer = page.getByRole("dialog")
  await expect(viewer.getByRole("heading", { name: "umowa.pdf" })).toBeVisible()
  await expect(viewer.locator("iframe")).toHaveAttribute("src", /\/attachments\/018f0000-0000-7000-8000-000000000300\/pdf\/umowa\.pdf#/)
  await expect(viewer.getByRole("link", { name: "Pobierz oryginał" })).toHaveAttribute("href", /\/attachments\/018f0000-0000-7000-8000-000000000300$/)
  await expect(viewer.getByText("1 / 7")).toBeVisible()

  await viewer.getByRole("button", { name: "Następny plik" }).click()
  await expect(viewer.getByRole("img", { name: "zdjecie.png" })).toBeVisible()
  await viewer.getByRole("button", { name: "Powiększ" }).click()
  await expect(viewer.getByRole("button", { name: "Dopasuj" })).toHaveAttribute("aria-pressed", "false")
  await viewer.getByRole("button", { name: "Następny plik" }).click()
  await expect(viewer.getByText("Uproszczony podgląd. Układ strony może się różnić od oryginału.")).toBeVisible()
  await viewer.getByRole("button", { name: "Następny plik" }).click()
  await expect(viewer.getByRole("table")).toBeVisible()
  await viewer.getByRole("button", { name: "Następny plik" }).click()
  await expect(viewer.getByRole("cell", { name: "Łucja" })).toBeVisible()
  failNext = true
  await viewer.getByRole("button", { name: "Następny plik" }).click()
  await expect(viewer.getByText("Nie udało się otworzyć pliku")).toBeVisible()
  await viewer.getByRole("button", { name: "Spróbuj ponownie" }).click()
  await expect(viewer.getByText("<b>zwykły tekst</b>")).toBeVisible()
  await viewer.getByRole("button", { name: "Następny plik" }).click()
  await expect(viewer.getByText("Tego pliku nie da się pokazać w aplikacji")).toBeVisible()
  await page.keyboard.press("Escape")
  await expect(viewer).toHaveCount(0)
  await expect(page.getByRole("button", { name: "Otwórz prezentacja.pptx" })).toHaveCount(0)

  await page.setViewportSize({ width: 390, height: 844 })
  await page.getByRole("button", { name: "Otwórz dane.xlsx", exact: true }).click()
  await expect(viewer.getByRole("table")).toBeVisible()
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= window.innerWidth)).toBe(true)
  expect(violations).toEqual([])
})

test("a rejected file explains its type mismatch and has no download link", async ({page}) => {
  await preparePage(page,true,{english:true})
  await page.route("**/api/v1/cases/*/messages*",route=>route.fulfill({json:{items:[{...inboundMessage,
    attachments:[{id:"018f0000-0000-7000-8000-000000000206",fileName:"invalid.pdf",sizeBytes:142,
      contentType:"application/pdf",detectedContentType:"image/png",scanStatus:"ERROR",errorCode:"POLICY_MIME_MISMATCH",failureStage:"DOWNLOAD"}],
  }],nextCursor:null}}))
  await page.goto("/cases")
  await expect(page.getByText("invalid.pdf · The file type does not match its contents.",{exact:true})).toBeVisible()
  await expect(page.getByRole("link",{name:/invalid.pdf/})).toHaveCount(0)
})

test("API user directory opens a fresh account editor for an authorized administrator", async ({ page }) => {
  const { externalRequests } = await preparePage(page)
  // Exercise the real editor under an administrator allowed to manage users.
  await page.route("**/api/v1/auth/me", async (route) => {
    await route.fulfill({
      status: 200,
      contentType: "application/json",
      body: JSON.stringify({
        ...authenticatedSession,
        role: "ADMIN",
        effectivePermissions: ["manage_users", "manage_integrations", "manage_sla", "manage_schedule", "manage_notifications"],
      }),
    })
  })
  await page.route("**/api/v1/admin/users**", async (route) => {
    await route.fulfill({
      status: 200,
      contentType: "application/json",
      body: JSON.stringify({
        items: [{
          id: authenticatedSession.id,
          email: authenticatedSession.email,
          fullName: authenticatedSession.displayName,
          role: "ADMIN",
          active: true,
          presence: "online",
          validFrom: null,
          validUntil: null,
          lastLoginAt: null,
          activeAssignedCases: 0,
          createdAt: authenticatedSession.createdAt,
        }],
        nextCursor: null,
      }),
    })
  })
  await page.goto("/users")
  const addUserButton = page.getByRole("banner").getByRole("button", { name: "Dodaj użytkownika" })

  await addUserButton.click()
  const dialog = page.getByRole("dialog", { name: "Dodaj użytkownika" })
  await expect(dialog).toBeVisible()

  await dialog.getByLabel("Imię i nazwisko").fill("Test tymczasowy")
  await dialog.getByLabel("E-mail").fill("test@example.invalid")
  await dialog.getByRole("button", { name: "Anuluj" }).click()

  await addUserButton.click()
  const reopenedDialog = page.getByRole("dialog", { name: "Dodaj użytkownika" })
  await expect(reopenedDialog.getByLabel("Imię i nazwisko")).toHaveValue("")
  await expect(reopenedDialog.getByLabel("E-mail")).toHaveValue("")
  expect(externalRequests).toEqual([])
})

for (const english of [true, false]) {
  test(`Settings customer names survive mapping changes and reload in ${english ? "English" : "Polish"}`, async ({ page }) => {
    await preparePage(page, true, {english})
    await prepareSettingsApi(page, {provider: "TEAMS"})
    const customerId = "018f0000-0000-7000-8000-000000000401"
    const replacementId = "018f0000-0000-7000-8000-000000000402"
    const customers = [{id: customerId, name: "Mapped sandbox customer", active: true},
      {id: replacementId, name: "Replacement sandbox customer", active: true}]
    const channels = [
      {id: "018f0000-0000-7000-8000-000000000501", integrationId: "018f0000-0000-7000-8000-000000000301",
        provider: "TEAMS", externalChannelId: "external-team", name: "mapped-channel", customerId,
        customerName: customers[0].name, ignored: false, groupingStrategy: "TEAMS_ROOT_REPLIES", active: true, lastMessageAt: null},
      {id: "018f0000-0000-7000-8000-000000000502", integrationId: "018f0000-0000-7000-8000-000000000301",
        provider: "SLACK", externalChannelId: "external-slack", name: "unmapped-channel", customerId: null,
        customerName: null, ignored: false, groupingStrategy: "SLACK_ROOT_THREAD", active: true, lastMessageAt: null},
    ]
    const writes: unknown[] = []
    await page.route("**/api/v1/admin/customers", route => route.fulfill({json: customers}))
    await page.route("**/api/v1/admin/channels**", async route => {
      if (route.request().method() === "PATCH") {
        const body = route.request().postDataJSON()
        writes.push(body)
        channels[0].customerId = body.customerId
        channels[0].customerName = customers.find(customer => customer.id === body.customerId)!.name
        return route.fulfill({json: channels[0]})
      }
      return route.fulfill({json: channels})
    })
    await page.goto("/settings")
    await page.getByRole("tab", {name: english ? "Channels" : "Kanały", exact: true}).click()
    const mapped = page.getByRole("combobox", {name: `${english ? "Customer" : "Klient"}: mapped-channel`, exact: true})
    await expect(mapped.locator('[data-slot="select-value"]')).toHaveText("Mapped sandbox customer")
    await expect(page.getByRole("combobox", {name: `${english ? "Customer" : "Klient"}: unmapped-channel`, exact: true}).locator('[data-slot="select-value"]'))
      .toHaveText(english ? "Unassigned" : "Nie przypisano")
    await mapped.click()
    await page.getByRole("option", {name: "Replacement sandbox customer", exact: true}).click()
    await expect(mapped.locator('[data-slot="select-value"]')).toHaveText("Replacement sandbox customer")
    expect(writes).toEqual([{customerId: replacementId, ignored: false, groupingStrategy: "TEAMS_ROOT_REPLIES"}])
    await page.reload()
    await page.getByRole("tab", {name: english ? "Channels" : "Kanały", exact: true}).click()
    await expect(mapped.locator('[data-slot="select-value"]')).toHaveText("Replacement sandbox customer")
    await page.getByRole("tab", {name: "SLA", exact: true}).click()
    const panel = page.getByRole("tabpanel", {name: "SLA"})
    await expect(panel).toContainText(english ? /Mon.*16:30/ : /pon.*16:30/)
    if (english) await expect(panel).not.toContainText("pon.")
  })
}

for (const look of ["VIOLET", "PRECISION"] as const) {
  for (const theme of ["LIGHT", "DARK"] as const) {
    test(`Telegram account QR and two-step authorization use the established Settings design in ${look} ${theme}`, async ({ page }) => {
      await preparePage(page, true, { english: true })
      await prepareSettingsApi(page)
      const integrationId = "018f0000-0000-7000-8000-000000000311"
      let state = "WAIT_LOGIN"
      let created = false
      let updatedCredentials = false
      const integration = { id: integrationId, provider: "TELEGRAM", displayName: "Telegram", status: "CONFIGURING",
        health: "UNKNOWN", workspaceExternalId: "tdlib-account", workspaceName: "Telegram", secretConfigured: true }
      await page.route("**/api/v1/users/me/appearance-preferences", (route) =>
        route.fulfill({ json: { look, mode: theme, saved: true } }))
      await page.route("**/api/v1/admin/integrations", (route) => route.fulfill({ json: created ? [integration] : [] }))
      await page.route("**/api/v1/admin/integrations/telegram/availability", (route) =>
        route.fulfill({ json: { available: true, credentialsConfigured: true } }))
      await page.route("**/api/v1/admin/integrations/telegram/credentials", (route) => {
        expect(route.request().postDataJSON()).toEqual({ apiId: 2, apiHash: "a".repeat(32) })
        updatedCredentials = true
        return route.fulfill({ json: { available: true, credentialsConfigured: true } })
      })
      await page.route("**/api/v1/admin/integrations/telegram", (route) => {
        expect(created).toBe(false)
        created = true
        return route.fulfill({ status: 201, json: integration })
      })
      const view = () => ({ state, qrUrl: state === "WAIT_QR" ? "tg://login?token=synthetic-fixture" : null,
        connected: state === "READY", discovering: false, discoveredAt: null, automaticDiscovery: true })
      await page.route(`**/api/v1/admin/integrations/${integrationId}/telegram-account`, (route) =>
        route.fulfill({ json: view() }))
      await page.route(`**/api/v1/admin/integrations/${integrationId}/telegram-account/authorize`, (route) => {
        const { action } = route.request().postDataJSON()
        state = action === "qr" ? "WAIT_QR" : "READY"
        return route.fulfill({ json: view() })
      })
      await page.route(`**/api/v1/admin/integrations/${integrationId}/telegram-account/disconnect`, (route) => {
        state = "WAIT_LOGIN"
        return route.fulfill({ json: view() })
      })

      await page.goto("/settings")
      await page.getByRole("tab", { name: "Integrations", exact: true }).click()
      await page.getByRole("button", { name: "Add communication channel" }).click()
      await page.locator("[data-wizard-provider='telegram']").click()
      await page.getByRole("radio", { name: /^Shared support account/ }).click()
      await page.getByRole("button", { name: "Next: Telegram application details" }).click()
      const dialog = page.getByRole("dialog", { name: "Telegram account" })
      await dialog.getByRole("button", { name: "Connect with QR code" }).click()
      await expect(dialog.getByRole("img", { name: "Telegram sign-in QR code" })).toBeVisible()
      state = "WAIT_PASSWORD"
      const password = dialog.getByLabel("Two-step verification password")
      await password.fill("synthetic-passphrase")
      await dialog.getByRole("button", { name: "Confirm" }).click()
      await expect(dialog.getByText("Account authorized")).toBeVisible()
      await expect(page.locator("html")).toHaveAttribute("data-look", look.toLowerCase())
      await expect(page.locator("html")).toHaveClass(new RegExp(theme.toLowerCase()))
      await expect(dialog.getByRole("button", { name: "Change Telegram application credentials" })).toHaveCount(0)
      await dialog.getByRole("button", { name: "Disconnect Telegram account" }).click()
      await page.getByRole("alertdialog").getByRole("button", { name: "Confirm" }).click()
      await dialog.getByRole("button", { name: "Change Telegram application credentials" }).click()
      const credentials = page.getByRole("dialog", { name: "Telegram application credentials" })
      await credentials.getByLabel("api_id").fill("2")
      await credentials.getByLabel("api_hash").fill("a".repeat(32))
      await credentials.getByRole("button", { name: "Save" }).click()
      await expect(dialog.getByRole("button", { name: "Connect with QR code" })).toBeVisible()
      expect(updatedCredentials).toBe(true)
    })
  }
}

test("Telegram phone authorization waits for the code result and allows resend or restart", async ({ page }) => {
  await preparePage(page, true, { english: true })
  await prepareSettingsApi(page)
  const integrationId = "018f0000-0000-7000-8000-000000000311"
  const integration = { id: integrationId, provider: "TELEGRAM", displayName: "Telegram", status: "CONFIGURING",
    health: "UNKNOWN", workspaceExternalId: "tdlib-account", workspaceName: "Telegram", secretConfigured: true }
  const actions: string[] = []
  let state = "WAIT_LOGIN"
  let authorizing = false
  let authorizationIssue: string | null = null
  let resendInSeconds: number | null = null
  const view = () => ({ state, authorizing, authorizationIssue, resendInSeconds,
    codeDelivery: state === "WAIT_CODE" ? "TELEGRAM" : null, qrUrl: null,
    connected: false, discovering: false, discoveredAt: null, automaticDiscovery: true })
  await page.route("**/api/v1/admin/integrations", (route) => route.fulfill({ json: [integration] }))
  await page.route("**/api/v1/admin/integrations/telegram/availability", (route) =>
    route.fulfill({ json: { available: true, credentialsConfigured: true } }))
  const accountPath = `**/api/v1/admin/integrations/${integrationId}/telegram-account`
  await page.route(accountPath, (route) => route.fulfill({ json: view() }))
  await page.route(accountPath + "/authorize", (route) => {
    const { action } = route.request().postDataJSON()
    actions.push(action)
    if (action === "phone") {
      state = "WAIT_CODE"
      resendInSeconds = 12
    } else if (action === "code") {
      authorizing = true
    } else if (action === "resend") {
      resendInSeconds = null
      authorizationIssue = null
    } else if (action === "restart") {
      state = "WAIT_LOGIN"
    }
    return route.fulfill({ json: view() })
  })

  await page.goto("/settings")
  await page.getByRole("tab", { name: "Integrations", exact: true }).click()
  await page.getByRole("button", { name: "Telegram account", exact: true }).click()
  const dialog = page.getByRole("dialog", { name: "Telegram account" })
  const phone = dialog.getByLabel("Phone number in international format")
  await phone.fill("+9996610000")
  await dialog.getByRole("button", { name: "Send code", exact: true }).click()
  await expect(dialog.getByRole("button", { name: "Resend code in 12 s" })).toBeDisabled()
  await expect(dialog.getByText(/Check the message from Telegram/)).toBeVisible()

  const code = dialog.getByLabel("Telegram login code")
  await code.fill("12345")
  await dialog.getByRole("button", { name: "Confirm", exact: true }).click()
  await expect(dialog.getByText("Waiting for Telegram to respond…")).toBeVisible()
  await expect(code).toBeVisible()
  await expect(dialog.getByRole("button", { name: "Start sign-in over" })).toBeDisabled()
  authorizing = false
  authorizationIssue = "INVALID_CODE"
  resendInSeconds = 0
  await expect(dialog.getByRole("alert")).toContainText("Telegram rejected the code")
  const resend = dialog.getByRole("button", { name: "Resend code", exact: true })
  await resend.click()
  await expect(resend).toBeDisabled()
  await dialog.getByRole("button", { name: "Start sign-in over" }).click()
  await expect(phone).toBeVisible()
  expect(actions).toEqual(["phone", "code", "resend", "restart"])
})

test("Settings disables Telegram monitoring only for chats selected by the administrator", async ({ page }) => {
  await preparePage(page, true, { english: true })
  await prepareSettingsApi(page, { provider: "TEAMS" })
  const integrationId = "018f0000-0000-7000-8000-000000000311"
  const customerId = "018f0000-0000-7000-8000-000000000411"
  const first = "018f0000-0000-7000-8000-000000000511"
  const second = "018f0000-0000-7000-8000-000000000512"
  const channels = [[first, "Customer support"], [second, "Team discussion"]].map(([id, name]) => ({
    id, integrationId, provider: "TELEGRAM", name, externalChannelId: id, customerId, customerName: "Sandbox",
    ignored: false, groupingStrategy: "TELEGRAM_CHAT_ACTIVE_CASE", active: true, lastMessageAt: null,
  }))
  const writes: unknown[] = []
  await page.route("**/api/v1/admin/customers", (route) =>
    route.fulfill({ json: [{ id: customerId, name: "Sandbox", active: true }] }))
  await page.route("**/api/v1/admin/channels", (route) => route.fulfill({ json: channels }))
  await page.route("**/api/v1/admin/channels/telegram/monitoring", (route) => {
    const body = route.request().postDataJSON()
    writes.push(body)
    for (const channel of channels.filter(({ id }) => body.channelIds.includes(id))) channel.ignored = !body.monitored
    return route.fulfill({ json: { updatedCount: 1 } })
  })

  await page.goto("/settings")
  await page.getByRole("tab", { name: "Channels", exact: true }).click()
  const chatSearch = page.getByRole("textbox", { name: "Search channels" })
  await chatSearch.fill("customer")
  await page.getByRole("checkbox", { name: "Select visible channels" }).check()
  await page.getByRole("button", { name: "Disable monitoring for selected", exact: true }).click()
  const confirmation = page.getByRole("alertdialog")
  await expect(confirmation).toContainText("Selected channels: 1")
  await confirmation.getByRole("button", { name: "Confirm" }).click()
  await expect(page.getByRole("row", { name: /Customer support/ }).locator("[data-channel-state]")).toHaveText("Monitoring disabled")
  await chatSearch.clear()
  await expect(page.getByRole("row", { name: /Team discussion/ }).locator("[data-channel-state]")).toHaveText("Ready to receive")
  expect(writes).toEqual([{ integrationId, channelIds: [first], monitored: false }])
})

test("Settings creates a disabled notification destination using a real configured Teams identity", async ({page}) => {
  await preparePage(page, true, {english: true})
  await prepareSettingsApi(page, {provider: "TEAMS"})
  const destinations: Record<string, unknown>[] = [], rules: Record<string, unknown>[] = []
  const writes: {path: string; body: Record<string, unknown>}[] = []
  await page.route("**/api/v1/admin/notifications/**", async route => {
    const path = new URL(route.request().url()).pathname
    const items = path.endsWith("/destinations") ? destinations : path.endsWith("/rules") ? rules : null
    if (!items) return route.fallback()
    if (route.request().method() === "POST") {
      const body = route.request().postDataJSON()
      writes.push({path, body})
      const item = {...body, id: path.endsWith("/destinations") ? "018f0000-0000-7000-8000-000000000601" : "018f0000-0000-7000-8000-000000000602",
        version: 0, secretConfigured: false, configConfigured: false, createdAt: "2026-11-28T10:00:00Z", updatedAt: "2026-11-28T10:00:00Z"}
      items.push(item)
      return route.fulfill({status: 201, json: item})
    }
    return route.fulfill({json: items})
  })
  await page.goto("/settings")
  await page.getByRole("tab", {name: "Notifications", exact: true}).click()
  await page.getByRole("button", {name: "Add destination", exact: true}).click()
  const dialog = page.getByRole("dialog", {name: "Add notification destination", exact: true})
  await expect(dialog.getByRole("combobox").locator('[data-slot="select-value"]')).toHaveText("Microsoft Teams · Acme Workspace")
  await dialog.getByRole("textbox", {name: "Name", exact: true}).fill("Sandbox alert destination")
  await dialog.getByRole("textbox", {name: "Destination channel", exact: true}).fill("sandbox-channel")
  await dialog.getByRole("switch").click()
  await dialog.getByRole("button", {name: "Save", exact: true}).click()
  await expect(dialog).toBeHidden()
  await expect(page.getByRole("row").filter({hasText: "Sandbox alert destination"})).toBeVisible()
  expect(writes[0]).toEqual({path: "/api/v1/admin/notifications/destinations", body: {
    name: "Sandbox alert destination", provider: "TEAMS", integrationId: "018f0000-0000-7000-8000-000000000301",
    targetRef: "sandbox-channel", enabled: false,
  }})
  expect(writes).toHaveLength(2)
  await page.reload()
  await page.getByRole("tab", {name: "Notifications", exact: true}).click()
  await expect(page.getByRole("row").filter({hasText: "Sandbox alert destination"})).toContainText("Disabled")
})

test("Settings używa realnego common API do testowania i zmiany statusu integracji", async ({ page }) => {
  const { externalRequests } = await preparePage(page)
  const { writes } = await prepareSettingsApi(page)

  await page.goto("/settings")
  await page.getByRole("tab", { name: "Integracje" }).click()
  await expect(page.getByText("Konfiguracja chroniona")).toHaveCount(0)

  await expect(page.getByText("Acme Workspace").first()).toBeVisible()
  await expect(page.getByText("sandbox-secret-must-not-be-rendered")).toHaveCount(0)
  await expect(page.getByRole("button", { name: "Konfiguruj", exact: true })).toBeVisible()

  await page.getByRole("button", { name: "Testuj" }).click()
  await expect.poll(() => writes.some((write) => write.method === "POST" && write.path.endsWith("/test"))).toBe(true)

  await page.getByRole("button", { name: "Wyłącz" }).click()
  await page.getByRole("alertdialog", { name: "Wyłączyć integrację?" }).getByRole("button", { name: "Wyłącz" }).click()
  await expect(page.getByRole("button", { name: "Włącz" })).toBeVisible()
  expect(writes).toContainEqual(expect.objectContaining({ method: "PATCH", body: { status: "DISABLED" } }))

  await page.getByRole("button", { name: "Włącz" }).click()
  await expect(page.getByRole("button", { name: "Wyłącz" })).toBeVisible()
  expect(writes).toContainEqual(expect.objectContaining({ method: "PATCH", body: { status: "ENABLED" } }))
  expect(externalRequests).toEqual([])
})

test("Settings pokazuje stan błędu, gdy backend odmawia dostępu do konfiguracji integracji", async ({ page }) => {
  await preparePage(page)
  await prepareSettingsApi(page, { forbidden: true })

  await page.goto("/settings")

  await expect(page.getByText("Wystąpił błąd")).toBeVisible()
  await expect(page.getByRole("button", { name: "Spróbuj ponownie" })).toBeVisible()
})

test("mobilny widok czatów przechodzi z listy do rozmowy i wraca", async ({ page }) => {
  await page.setViewportSize({ width: 390, height: 844 })
  const { externalRequests } = await preparePage(page)
  await page.goto("/cases")

  const chatList = page.getByRole("region", { name: "Lista spraw" })
  await expect(chatList).toBeVisible()
  await page.locator(`button[data-case-id="${caseId}"]`).click()

  const conversation = page.getByRole("region", { name: "Rozmowa Slack Test Customer" })
  await expect(conversation).toBeVisible()
  await conversation.getByRole("button", { name: "Wróć do listy" }).click()

  await expect(chatList).toBeVisible()
  expect(externalRequests).toEqual([])
})

test("language switches immediately, survives reload and leaves customer and provider content untouched", async ({ page }) => {
  const errors: string[] = []
  page.on("pageerror", (error) => errors.push(error.message))
  await preparePage(page, true, { customerName: "Nowe", incomingBody: "Rozwiązane — treść klienta" })
  await prepareSettingsApi(page)
  await page.goto("/cases")
  await page.getByRole("button", { name: /Otwórz menu profilu/ }).click()
  const languageMenu = page.getByRole("menuitem", { name: /Język interfejsu/ })
  await languageMenu.focus()
  await page.keyboard.press("ArrowRight")
  await page.getByRole("menuitemradio", { name: "English", exact: true }).click()
  await expect(page.getByRole("heading", { name: "Cases", exact: true })).toBeVisible()
  await expect(page.getByRole("region", { name: "Conversation Nowe" })).toBeVisible()
  await expect(page.getByText("Rozwiązane — treść klienta", { exact: true })).toBeVisible()
  await expect(page.locator(`button[data-case-id="${caseId}"] span[title="#new-channel"]`)).toHaveText("#new-channel")
  await expect(page.getByRole("complementary", { name: "Case details" }).getByText("Nowe", { exact: true })).toBeVisible()
  await page.reload()
  await expect(page.locator("html")).toHaveAttribute("lang", "en")
  await expect(page.getByRole("heading", { name: "Cases", exact: true })).toBeVisible()
  await page.getByRole("link", { name: "Settings", exact: true }).click()
  await expect(page.getByRole("heading", { name: "Settings", exact: true })).toBeVisible()
  await expect(page.getByRole("tab", { name: "Integrations", exact: true })).toBeVisible()
  await page.getByLabel("Interface language").selectOption("pl")
  await expect(page.getByRole("heading", { name: "Ustawienia", exact: true })).toBeVisible()
  expect(errors).toEqual([])
})

test("public authentication defaults to English on the server and does not persist a temporary switch", async ({ page }) => {
  await preparePage(page, false)
  await page.goto("/login")
  await page.getByLabel("Interface language").selectOption("pl")
  await expect(page.getByRole("button", { name: "Zaloguj się", exact: true })).toBeVisible()
  await page.reload()
  await expect(page.getByRole("button", { name: "Sign in", exact: true })).toBeVisible()
  await expect(page.locator('link[rel="manifest"]')).toHaveAttribute("href", "/pwa/manifest/en")
  const manifest = await (await page.request.get("/pwa/manifest/en")).json()
  expect(manifest.lang).toBe("en")
  expect(manifest.description).toBe("A unified support inbox for Slack, Microsoft Teams and Telegram.")
  await page.reload()
  await expect(page.getByLabel("Password").and(page.locator("input[type=password]"))).toBeVisible()
  const html = await (await page.request.get("/login")).text()
  expect(html).toContain('lang="en"')
  expect(html).toContain("Sign in")
  await page.getByRole("link", { name: "Set password", exact: true }).click()
  await expect(page.getByLabel("New password", { exact: true })).toBeVisible()
})

test("composer Enter sends once with attachments, Shift+Enter preserves newlines, IME and blank Enter do not send", async ({ page }) => {
  let release = () => {}
  const gate = new Promise<void>((resolve) => { release = resolve })
  const state = await preparePage(page, true, { sendGate: gate })
  await page.goto("/cases")
  const panel = page.getByRole("region", { name: "Rozmowa Slack Test Customer" })
  await panel.getByRole("button", { name: "Przejmij", exact: true }).click()
  const composer = panel.getByLabel("Treść odpowiedzi")
  await expect(composer).toBeEnabled()
  await composer.fill("   ")
  await composer.press("Enter")
  expect(state.sends).toEqual([])
  await composer.fill("Pierwszy wiersz")
  await composer.press("Shift+Enter")
  await composer.press("End")
  await composer.type("Drugi wiersz")
  await expect(composer).toHaveValue("Pierwszy wiersz\nDrugi wiersz")
  await composer.dispatchEvent("compositionstart")
  await composer.dispatchEvent("keydown", { key: "Enter", code: "Enter", isComposing: true, bubbles: true })
  await composer.dispatchEvent("compositionend")
  await composer.dispatchEvent("keydown", { key: "Enter", code: "Enter", keyCode: 229, bubbles: true })
  expect(state.sends).toEqual([])
  await panel.locator('input[type="file"]').setInputFiles({name:"evidence.txt",mimeType:"text/plain",buffer:Buffer.from("test")})
  await composer.press("Enter")
  await expect.poll(() => state.sends.length).toBe(1)
  await composer.dispatchEvent("keydown", { key: "Enter", bubbles: true })
  await composer.dispatchEvent("keydown", { key: "Enter", repeat: true, bubbles: true })
  await expect(composer).toBeDisabled()
  expect(state.sends).toEqual(["Pierwszy wiersz\nDrugi wiersz"])
  release()
  await expect(composer).toHaveValue("")
  await expect(panel.getByRole("link", {name:/evidence.txt/})).toBeVisible()
  expect(state.uploads).toEqual(["evidence.txt"])
  expect(state.sends).toHaveLength(1)
})

test("a picture that loads late keeps the newest message in view unless the agent reads history", async ({ page }) => {
  await preparePage(page, true, { incomingBody: "Wiersz\n".repeat(120) })
  await page.goto("/cases")
  await page.locator(`button[data-case-id="${caseId}"]`).click()
  const scroller = page.locator("[data-conversation-scroller]")
  await expect(scroller.locator('[data-message-kind="customer"]')).toHaveCount(1)
  const loadPicture = () => scroller.evaluate((element) => new Promise<number>((resolve) => {
    const picture = document.createElement("img")
    picture.onload = () => requestAnimationFrame(() => resolve(element.scrollHeight - element.scrollTop - element.clientHeight))
    picture.style.cssText = "display:block;flex:none"
    picture.src = `data:image/svg+xml,${encodeURIComponent('<svg xmlns="http://www.w3.org/2000/svg" width="40" height="400"/>')}`
    element.firstElementChild!.prepend(picture)
  }))
  expect(await loadPicture()).toBeLessThan(2)
  await scroller.evaluate((element) => { element.scrollTop = 0 })
  await page.waitForTimeout(100)
  expect(await loadPicture()).toBeGreaterThan(300)
})

for (const width of [1440, 820, 390, 320]) {
  test(`long incoming and outgoing messages wrap without page overflow at ${width}px`, async ({ page }, testInfo) => {
    await page.setViewportSize({ width, height: 900 })
    const link = `https://example.test/${"identifier".repeat(140)}`
    const long = `Zażółć 📨 東京\n${"A".repeat(5000)}\nhttps://example.test/${"identifier".repeat(400)}\n${"Natural paragraph with spaces. ".repeat(120)}\n[${link}](${link})\nLast line`
    const fileName = "filename".repeat(28) + ".txt"
    await preparePage(page, true, { incomingBody: long, fileName })
    await page.goto("/cases")
    await page.locator(`button[data-case-id="${caseId}"]`).click()
    const panel = page.getByRole("region", {name:"Rozmowa Slack Test Customer"})
    await panel.getByRole("button", {name:"Przejmij",exact:true}).click()
    await expect(panel.getByLabel("Treść odpowiedzi")).toBeEnabled()
    await panel.getByLabel("Dodaj pliki").setInputFiles({ name: fileName, mimeType: "text/plain", buffer: Buffer.from("example") })
    const file = panel.getByRole("button", {name: fileName, exact: true})
    await expect(file).toBeVisible()
    expect(await file.evaluate((node) => node.scrollWidth <= node.clientWidth + 1)).toBe(true)
    await panel.getByLabel("Treść odpowiedzi").fill(long)
    await panel.getByRole("button", {name:"Wyślij",exact:true}).click()
    await expect(panel.locator('[data-message-kind="support"]')).toHaveCount(1)
    await panel.getByLabel("Treść odpowiedzi").fill("Second consecutive message\nWith another line")
    await panel.getByLabel("Treść odpowiedzi").press("Enter")
    await expect(panel.locator('[data-message-kind="support"]')).toHaveCount(2)
    expect(await page.evaluate(() => document.documentElement.scrollWidth <= window.innerWidth)).toBe(true)
    const savedAttachment = panel.getByRole("link", {name: new RegExp(fileName.replace(".", "\\."))})
    await expect(savedAttachment).toHaveCount(1)
    expect(await savedAttachment.evaluate(node => node.scrollWidth <= node.clientWidth + 1)).toBe(true)
    const actionFits = await panel.locator("header").evaluate(header => {
      return [...header.querySelectorAll("button")].every(button =>
        button.getBoundingClientRect().bottom <= header.getBoundingClientRect().bottom)
    })
    expect(actionFits).toBe(true)
    for (const kind of ["customer", "support"]) {
      const text = panel.locator(`[data-message-kind="${kind}"] .usi-body`).first()
      await expect(text).toHaveText(long.replace(`[${link}](${link})`, link))
      expect(await text.evaluate((node) => node.scrollWidth <= node.clientWidth + 1)).toBe(true)
      expect(await text.evaluate((node) => getComputedStyle(node).whiteSpace)).toBe("pre-wrap")
      // A bare address is a link too, not only one with its own label.
      await expect(text.getByRole("link")).toHaveCount(2)
      await expect(text.getByRole("link").last()).toHaveAttribute("href", link)
    }
    await page.screenshot({ path: testInfo.outputPath("wrapped-incoming.png") })
    await panel.locator('[data-message-kind="support"]').last().scrollIntoViewIfNeeded()
    await page.screenshot({ path: testInfo.outputPath("wrapped-outgoing.png") })
    const bubbles = await panel.locator('[data-message-kind="support"]').evaluateAll((nodes) => nodes.map((node) => ({top:node.getBoundingClientRect().top,bottom:node.getBoundingClientRect().bottom})))
    expect(bubbles[1].top).toBeGreaterThanOrEqual(bubbles[0].bottom)
  })
}

test("Case filters offer customer/channel, keep quick views out of the panel, retain SLA filtering and buttons show hover and focus feedback", async ({ page }) => {
  await preparePage(page)
  const queries: string[] = []
  page.on("request", (request) => { const url = new URL(request.url()); if(url.pathname === "/api/v1/cases") queries.push(url.search) })
  await page.goto("/cases")
  const sla = page.getByRole("button", {name:"SLA",exact:true})
  await expect(sla.locator("svg")).toHaveCount(0)
  await sla.click()
  await expect.poll(() => queries.some((query) => query.includes("quickView=SLA"))).toBe(true)
  await expect(sla).toHaveAttribute("aria-pressed", "true")
  await page.getByRole("button", {name:"Wszystkie",exact:true}).click()
  await expect(sla).toHaveAttribute("aria-pressed", "false")
  await page.getByRole("button", {name:"Filtry",exact:true}).click()
  // DEC-SCREEN-REVIEW-P2-001 supersedes the earlier "no customer/channel filter" rule.
  await expect(page.getByLabel("Klient", {exact:true})).toBeVisible()
  await expect(page.getByLabel("Kanał", {exact:true})).toBeVisible()
  await expect(page.locator(".usi-menu").getByRole("button", {name:"Moje",exact:true})).toHaveCount(0)
  await expect(page.getByLabel("Dostawca", {exact:true})).toBeVisible()
  await page.keyboard.press("Escape")
  const button = page.getByRole("region", {name:"Rozmowa Slack Test Customer"}).getByRole("button", {name:"Przejmij",exact:true})
  const normal = await button.evaluate((node) => getComputedStyle(node).filter)
  await button.hover()
  await expect.poll(() => button.evaluate((node) => getComputedStyle(node).filter)).not.toBe(normal)
  await button.focus()
  expect(await button.evaluate((node) => getComputedStyle(node).outlineStyle)).not.toBe("none")
})

for (const width of [1440, 390]) {
  test("Case administration and resolution have pointer feedback at " + width + "px", async ({page}) => {
    await page.setViewportSize({width, height: 850})
    await preparePage(page, true, {caseActions: true})
    await page.goto("/cases")
    await page.locator(`button[data-case-id="${caseId}"]`).click()
    const panel = page.getByRole("region", {name: "Rozmowa Slack Test Customer"})
    await panel.getByRole("button", {name: "Przejmij", exact: true}).click()
    for (const name of ["Rozwiąż", "Przypisz innemu agentowi…"]) {
      const button = panel.getByRole("button", {name, exact: true})
      await expect(button).toBeEnabled()
      const resting = await button.evaluate(node => getComputedStyle(node).boxShadow)
      await button.hover()
      await expect.poll(() => button.evaluate(node => getComputedStyle(node).boxShadow)).not.toBe(resting)
    }
  })
}

test("bulk selection spans pages, distinguishes all matching, confirms and reports each real outcome", async ({ page }) => {
  await preparePage(page)
  const ids = [caseId, "018f0000-0000-7000-8000-000000000211", "018f0000-0000-7000-8000-000000000212"]
  const items = ids.map((id,index) => ({...caseListItem,id,reference:`CASE-0000000${index+2}`}))
  await page.route("**/api/v1/cases?**", async (route) => {
    const url = new URL(route.request().url())
    if(url.pathname !== "/api/v1/cases") return route.fallback()
    await route.fulfill({json:{items:url.searchParams.has("cursor")?[items[0],...items.slice(1)]:items.slice(0,1),nextCursor:url.searchParams.has("cursor")?null:"page-2"}})
  })
  const writes: Array<{body:unknown;key:string}> = []
  let release = () => {}
  const gate = new Promise<void>((resolve) => {release=resolve})
  await page.route("**/api/v1/cases/bulk", async (route) => {
    writes.push({body:route.request().postDataJSON(),key:route.request().headers()["idempotency-key"]})
    await gate
    await route.fulfill({json:{items:ids.map((id,index)=>({caseId:id,status:["SUCCEEDED","SKIPPED","FAILED"][index],code:["OK","ACTION_UNAVAILABLE","APPLICATION_FAILURE"][index]}))}})
  })
  await page.goto("/cases")
  const bulkMode = page.getByRole("button", { name: "Operacje zbiorcze", exact: true })
  await expect(bulkMode).toBeVisible()
  await expect(bulkMode).toHaveAttribute("aria-pressed", "false")
  await expect(page.getByRole("checkbox", { name: /Zaznacz CASE-/ })).toHaveCount(0)
  await bulkMode.click()
  await expect(bulkMode).toHaveAttribute("aria-pressed", "true")
  await page.getByRole("button", {name:/Zaznacz widoczne/}).click()
  const toolbar = page.getByLabel("Operacje zbiorcze",{exact:true})
  await expect(toolbar).toContainText("Zaznaczono: 1")
  await expect(toolbar.getByRole("button",{name:"Przypisz",exact:true})).toHaveCount(0)
  await page.getByRole("button",{name:"Wczytaj więcej",exact:true}).click()
  await expect(page.getByLabel("Zaznacz CASE-00000004",{exact:true})).toBeVisible()
  await expect(page.getByLabel("Zaznacz CASE-00000002",{exact:true})).toHaveCount(1)
  await page.getByLabel("Zaznacz CASE-00000003",{exact:true}).focus()
  await page.keyboard.press("Space")
  await expect(toolbar).toContainText("Zaznaczono: 2")
  await toolbar.getByRole("button",{name:"Wyczyść zaznaczenie"}).click()
  await page.getByRole("button",{name:"Zaznacz wszystkie pasujące (do 1000)",exact:true}).click()
  await expect(toolbar).toContainText("Zaznaczono: 3")
  await toolbar.getByRole("button",{name:"Rozwiąż",exact:true}).click()
  const dialog = page.getByRole("dialog")
  await expect(dialog).toContainText("Zaznaczone sprawy: 3")
  await dialog.getByRole("button",{name:"Anuluj",exact:true}).click()
  expect(writes).toEqual([])
  await toolbar.getByRole("button",{name:"Rozwiąż",exact:true}).click()
  await dialog.getByRole("button",{name:"Zatwierdź",exact:true}).click()
  await expect.poll(()=>writes.length).toBe(1)
  await expect(dialog.getByRole("button",{name:"Zapisywanie…",exact:true})).toBeDisabled()
  release()
  await expect(page.getByRole("status").filter({hasText:"Wynik:"})).toContainText("wykonano: 1; pominięto: 1; błędy: 1")
  expect(writes).toHaveLength(1)
  expect(writes[0].body).toEqual({caseIds:ids,action:"RESOLVE",targetUserId:null})
  await expect(page.getByLabel("Zaznacz CASE-00000002",{exact:true})).not.toBeChecked()
  await expect(page.getByLabel("Zaznacz CASE-00000003",{exact:true})).not.toBeChecked()
  await bulkMode.click()
  await expect(page.getByRole("checkbox", { name: /Zaznacz CASE-/ })).toHaveCount(0)
})

test("bulk retry after a lost response keeps the frozen selection and idempotency key", async ({page}) => {
  await preparePage(page)
  const writes: Array<{body:unknown;key:string}> = []
  await page.route("**/api/v1/cases/bulk", async route => {
    writes.push({body:route.request().postDataJSON(),key:route.request().headers()["idempotency-key"]})
    if(writes.length===1) return route.abort("connectionreset")
    await route.fulfill({json:{items:[{caseId,status:"SUCCEEDED",code:"OK"}]}})
  })
  await page.goto("/cases")
  await page.getByRole("button", { name: "Operacje zbiorcze", exact: true }).click()
  await page.getByLabel("Zaznacz CASE-00000002",{exact:true}).check()
  await page.getByLabel("Operacje zbiorcze",{exact:true}).getByRole("button",{name:"Ignoruj",exact:true}).click()
  const dialog=page.getByRole("dialog")
  await dialog.getByRole("button",{name:"Zatwierdź",exact:true}).click()
  await expect(dialog.getByRole("alert")).toContainText("Ponów tę samą operację")
  await page.reload()
  await expect(dialog).toBeVisible()
  await dialog.getByRole("button",{name:"Ponów",exact:true}).click()
  await expect(dialog).not.toBeVisible()
  expect(writes).toHaveLength(2)
  expect(writes[1]).toEqual(writes[0])
})

test("changing Case filters clears a previous explicit selection", async ({page}) => {
  await preparePage(page)
  await page.goto("/cases")
  await page.getByRole("button", { name: "Operacje zbiorcze", exact: true }).click()
  await page.getByLabel("Zaznacz CASE-00000002",{exact:true}).check()
  await page.getByRole("button",{name:"Moje",exact:true}).click()
  await expect(page.getByRole("group", {name:"Operacje zbiorcze",exact:true})).toContainText("Zaznaczono: 0")
  await page.getByRole("button",{name:"Wszystkie",exact:true}).click()
  await expect(page.getByLabel("Zaznacz CASE-00000002",{exact:true})).not.toBeChecked()
})

test("bulk Assign uses an eligible-user picker and the protected bulk contract", async ({page}) => {
  await preparePage(page)
  await page.route("**/api/v1/auth/me", route=>route.fulfill({json:{...authenticatedSession,effectivePermissions:["manage_users","reassign_cases"]}}))
  await page.route(`**/api/v1/admin/cases/${caseId}/assignees`, route=>route.fulfill({json:[{id:authenticatedSession.id,displayName:"Anna Kowalska",eligible:true,ignoreWeight:1,ignoreWeightValidUntil:null}]}))
  const writes: unknown[] = []
  await page.route("**/api/v1/cases/bulk", async route=>{
    writes.push(route.request().postDataJSON())
    expect(route.request().headers()["x-xsrf-token"]).toBe("e2e-csrf")
    await route.fulfill({json:{items:[{caseId,status:"SUCCEEDED",code:"OK"}]}})
  })
  await page.goto("/cases")
  await page.getByRole("button", { name: "Operacje zbiorcze", exact: true }).click()
  await page.getByLabel("Zaznacz CASE-00000002",{exact:true}).check()
  await page.getByLabel("Operacje zbiorcze",{exact:true}).getByRole("button",{name:"Przypisz",exact:true}).click()
  const dialog = page.getByRole("dialog")
  await dialog.getByLabel("Agent",{exact:true}).selectOption(authenticatedSession.id)
  await dialog.getByRole("button",{name:"Zatwierdź",exact:true}).click()
  await expect(dialog).not.toBeVisible()
  expect(writes).toEqual([{caseIds:[caseId],action:"ASSIGN",targetUserId:authenticatedSession.id}])
})

test("resolved Case indicators use neutral gray without changing the workflow enum", async ({page})=>{
  await preparePage(page)
  await page.route("**/api/v1/cases?**", route=>route.fulfill({json:{items:[{...caseListItem,status:"RESOLVED"}],nextCursor:null}}))
  await page.goto("/cases")
  const list = page.locator(`button[data-case-id="${caseId}"]`)
  await expect(list).toHaveAttribute("data-tone", "terminal")
  await expect(list.getByText("SLA -", {exact: true})).toHaveAttribute("data-sla-tone", "paused")
  const status = page.getByRole("region", { name: /Rozmowa Slack Test Customer/ })
    .getByText("Rozwiązane", {exact: true})
  await expect(status).toHaveAttribute("data-status-tone", "terminal")
  // Closed work is drawn with the neutral token, never the breach or accent colours.
  const neutral = await page.evaluate(() => {
    const probe = document.createElement("span")
    probe.className = "usi-chip usi-c-pa"
    document.body.append(probe)
    const color = getComputedStyle(probe).color
    probe.remove()
    return color
  })
  expect(await status.evaluate(node => getComputedStyle(node).color)).toBe(neutral)
})

test("selection limit is explicit and never silently truncates loaded rows or checkbox additions", async ({page}) => {
  await preparePage(page)
  const items=Array.from({length:1001},(_,index)=>({...caseListItem,
    id:index===0?caseId:`00000000-0000-4000-8000-${index.toString(16).padStart(12,"0")}`,
    reference:`CASE-${String(index+2).padStart(8,"0")}`,
  }))
  await page.route("**/api/v1/cases?**", async route=>{
    const url=new URL(route.request().url())
    if(url.pathname!=="/api/v1/cases") return route.fallback()
    await route.fulfill({json:{items:url.searchParams.has("cursor")?items.slice(1000):items.slice(0,1000),nextCursor:url.searchParams.has("cursor")?null:"last"}})
  })
  await page.goto("/cases")
  await page.getByRole("button", { name: "Operacje zbiorcze", exact: true }).click()
  const visible=page.getByRole("button",{name:/^Zaznacz widoczne/})
  await visible.click()
  const toolbar=page.getByLabel("Operacje zbiorcze",{exact:true})
  await expect(toolbar).toContainText("Zaznaczono: 1000")
  await page.getByRole("button",{name:"Wczytaj więcej",exact:true}).click()
  await expect(visible).toBeDisabled()
  await expect(visible).toContainText("1001")
  await expect(page.getByRole("status").filter({hasText:"Limit zaznaczenia:"})).toBeVisible()
  const extra=page.getByLabel("Zaznacz CASE-00001002",{exact:true})
  await expect(extra).toBeDisabled()
  await expect(extra).not.toBeChecked()
  await page.getByLabel("Zaznacz CASE-00000002",{exact:true}).uncheck()
  await expect(extra).toBeEnabled()
  await extra.check()
  await expect(toolbar).toContainText("Zaznaczono: 1000")
  await expect(page.locator('input[type="checkbox"]:checked')).toHaveCount(1000)
})

for (const english of [true, false]) {
  for (const [code, expected] of [
    ["TEAMS_HISTORY_BOT_ROUTE_MISSING", english ? /authenticated bot route.*public callback.*run resync again/ : /uwierzytelnionej trasy bota.*publiczny callback.*resync ponownie/],
    ["TEAMS_BOT_NOT_INSTALLED", english ? /removed from the selected Teams team.*Reinstall.*RSC/ : /usunięty z wybranego zespołu Teams.*Zainstaluj ponownie.*RSC/],
    ["TEAMS_TEAM_NOT_SELECTED", english ? /selected Teams team.*refresh the channel list/ : /wybranego zespołu Teams.*odśwież listę kanałów/],
  ] as const) {
    test(`Teams resync explains ${code} and the repair action in ${english ? "English" : "Polish"}`, async ({page}) => {
      await preparePage(page, true, {english})
      await prepareSettingsApi(page, {provider: "TEAMS"})
      const writes: string[] = []
      await page.route("**/api/v1/admin/integrations/*/resync", async route => {
        if (route.request().method() !== "GET") writes.push(route.request().method())
        await route.fulfill({json: {settings: {enabled: true, automatic: false, intervalMinutes: 30, lookbackMinutes: 60},
          runs: [{id: "run", source: "manual", until: "2026-11-19T12:00:00Z", channels: [{channelId: "channel", channelName: "support-test",
            status: "INCOMPLETE", added: 0, scanned: 1, pending: 0, errorCode: code}]}]}})
      })
      for (let view = 0; view < 2; view++) {
        if (view === 0) await page.goto("/settings")
        else await page.reload()
        await page.getByRole("tab", {name: english ? "Integrations" : "Integracje", exact: true}).click()
        await page.locator("[data-integration-advanced] > summary").click()
        const panel = page.getByRole("region", {name: english ? "Message recovery (resync)" : "Odzyskiwanie wiadomości (resync)", exact: true})
        await expect(panel.getByText(expected)).toContainText(code)
      }
      expect(writes).toEqual([])
    })
  }
}

for (const provider of ["SLACK", "TEAMS"] as const) {
  test(`${provider} resync settings, manual ranges and partial channel result`, async ({ page }) => {
    await preparePage(page)
    await prepareSettingsApi(page, { provider })
    let settings = { enabled: false, automatic: false, intervalMinutes: 30, lookbackMinutes: 2880 }
    const starts: Array<{ mode: string; from?: string }> = []
    await page.route("**/api/v1/admin/integrations/*/resync", async (route) => {
      const method = route.request().method()
      if (method === "PUT") settings = route.request().postDataJSON()
      if (method === "POST") starts.push(route.request().postDataJSON())
      const body = method === "PUT" ? settings : method === "POST" ? { id: "run" } : { settings, runs: starts.length ? [{
        id: "run", source: "manual", until: "2026-11-20T10:30:00Z", createdAt: "2026-11-20T10:30:00Z",
        channels: [{ channelId: "channel", channelName: "support", status: "INCOMPLETE", scanned: 20, added: 3, pending: 0, errorCode: "HISTORY_HTTP_403" }],
      }] : [] }
      await route.fulfill({ status: 200, contentType: "application/json", body: JSON.stringify(body) })
    })
    await page.goto("/settings")
    await page.getByRole("tab", { name: "Integracje", exact: true }).click()
    await page.locator("[data-integration-advanced] > summary").click()
    const panel = page.getByRole("region", { name: "Odzyskiwanie wiadomości (resync)" })
    await expect(panel.getByRole("switch", { name: "Włącz resync", exact: true })).not.toBeChecked()
    await panel.getByRole("switch", { name: "Włącz resync", exact: true }).click()
    await panel.getByRole("switch", { name: "Automatyczny resync", exact: true }).click()
    await panel.getByRole("button", { name: "Zapisz ustawienia resyncu" }).click()
    await expect.poll(() => settings.automatic).toBe(true)
    await panel.locator('input[type="datetime-local"]').fill("2026-11-18T10:30")
    await panel.getByRole("button", { name: "Uruchom resync", exact: true }).click()
    await expect(panel.getByText(/Synchronizacja niepełna: Brak uprawnień do odczytu kanału/)).toBeVisible()
    await panel.getByRole("radio", { name: "Od początku dostępnej historii" }).check()
    await panel.getByRole("button", { name: "Uruchom resync", exact: true }).click()
    await expect.poll(() => starts.length).toBe(2)
    expect(starts[0]).toMatchObject({ mode: "from_date" })
    expect(starts[0].from).toMatch(/^2026-11-18T/)
    expect(starts[1]).toEqual({ mode: "all_history" })
    await page.reload()
    await page.getByRole("tab", { name: "Integracje", exact: true }).click()
    await page.locator("[data-integration-advanced] > summary").click()
    await expect(panel.getByRole("switch", { name: "Automatyczny resync", exact: true })).toBeChecked()
  })
}
test("recovered messages display an orange provenance badge in the conversation", async ({ page }) => {
  await preparePage(page, true, { recoverySource: "manual" })
  await page.goto("/cases")
  await expect(page.getByText("Pominięta wiadomość · odzyskana przez resync", { exact: true })).toBeVisible()
  const badge = page.getByText("Pominięta wiadomość · odzyskana przez resync", { exact: true })
  await expect(badge).toHaveAttribute("data-recovery-source", "manual")
  // Violet Aura dark draws recovered messages with the orange token (#FB923C).
  await expect(badge).toHaveCSS("color", "rgb(251, 146, 60)")
})

for (const english of [true, false]) {
  test(`message actions preserve confirmed content, copy, cancellation and deletion confirmation in ${english ? 'English desktop dark' : 'Polish mobile light'}`, async ({page}, testInfo) => {
    await preparePage(page, true, {english})
    await chooseLightTheme(page)
    await page.context().grantPermissions(['clipboard-read', 'clipboard-write'])
    const id = '018f0000-0000-7000-8000-000000000299'
    let body = 'Editable provider text', revision = 0, deletedAt: string | null = null, editedAt: string | null = null
    let operation: string | null = null, action: 'EDIT' | 'DELETE' | null = null
    const commands: unknown[] = []
    await page.route(`**/api/v1/cases/${caseId}/messages*`, async route => {
      if (route.request().method() !== 'GET') return route.fallback()
      await route.fulfill({json: {items: [{...inboundMessage, id, kind: 'SUPPORT', inbound: false, body, authorName: authenticatedSession.displayName,
        deliveryStatus: 'SENT', editedAt, deletedAt, mutation: {isAuthor: true, canEdit: !deletedAt, canDelete: !deletedAt, canRetry: false,
          editUnavailable: null, deleteUnavailable: null, revision, operationId: operation, action, state: operation ? 'CONFIRMED' : null, errorCode: null}}], nextCursor: null}})
    })
    await page.route(`**/api/v1/messages/${id}/mutations`, async route => {
      expect(route.request().headers()['idempotency-key']).toMatch(/^[0-9a-f-]{36}$/)
      const input = route.request().postDataJSON()
      expect(input.expectedRevision).toBe(revision)
      commands.push(input);operation = '018f0000-0000-7000-8000-000000000298';action = input.action;revision++
      // This UI fixture represents a final positive provider receipt before REST reconciliation.
      if (action === 'EDIT') {body = input.body;editedAt = new Date().toISOString()} else deletedAt = new Date().toISOString()
      await route.fulfill({status: 202, json: {operationId: operation, state: 'QUEUED'}})
    })
    await page.goto('/cases?caseId=' + caseId)
    if (english) {
      await page.getByRole('button', {name: /Open profile menu:/}).click()
      await page.getByRole('menuitem', {name: 'Switch to dark mode', exact: true}).click()
      await expect(page.locator('html')).toHaveClass(/dark/)
    } else {
      await expect(page.locator('html')).toHaveClass(/light/)
      await page.setViewportSize({width: 390, height: 844})
    }
    const message = page.locator(`[data-message-id="${id}"]`)
    const actions = message.getByRole('button', {name: english ? 'Message actions' : 'Akcje wiadomości'})
    await expect(message).toContainText('Editable provider text')
    // Keyboard access does not depend on hover.
    await actions.focus();await page.keyboard.press('Enter')
    await page.getByRole('menuitem', {name: english ? 'Copy text' : 'Kopiuj tekst', exact: true}).click()
    expect(await page.evaluate(() => navigator.clipboard.readText())).toBe('Editable provider text')
    if (english) await message.getByText('Editable provider text', {exact:true}).click({button:'right'})
    else await actions.click()
    await page.getByRole('menuitem', {name: english ? 'Edit message' : 'Edytuj wiadomość', exact: true}).click()
    const editor = message.getByRole('textbox', {name: english ? 'New message text' : 'Nowa treść wiadomości'})
    await editor.fill('Discard this draft')
    await message.getByRole('button', {name: english ? 'Cancel' : 'Anuluj', exact: true}).click()
    expect(commands).toEqual([]);await expect(message).toContainText('Editable provider text')
    await actions.click();await page.getByRole('menuitem', {name: english ? 'Edit message' : 'Edytuj wiadomość', exact: true}).click()
    await editor.fill('Provider confirmed replacement')
    await message.getByRole('button', {name: english ? 'Save changes' : 'Zapisz zmiany'}).click()
    await expect(message.locator('[data-message-editor]')).toHaveCount(0)
    await expect(message).toContainText('Provider confirmed replacement')
    await expect(message).toContainText(english ? 'Edited' : 'Edytowano')
    if (english) await message.getByText('Provider confirmed replacement', {exact:true}).click({button:'right'})
    else await actions.click()
    await page.getByRole('menuitem', {name: english ? 'Delete message' : 'Usuń wiadomość', exact: true}).click()
    let dialog = page.getByRole('dialog')
    await dialog.getByRole('button', {name: english ? 'Cancel' : 'Anuluj', exact: true}).click()
    expect(commands).toHaveLength(1);expect(deletedAt).toBeNull()
    await actions.click();await page.getByRole('menuitem', {name: english ? 'Delete message' : 'Usuń wiadomość', exact: true}).click()
    dialog = page.getByRole('dialog')
    await dialog.getByRole('button', {name: english ? 'Delete message' : 'Usuń wiadomość', exact: true}).click()
    await expect(message).toHaveAttribute('data-message-deleted', 'true')
    await expect(message).toContainText(english ? 'This message was deleted.' : 'Wiadomość została usunięta.')
    await expect(message).toContainText('Provider confirmed replacement')
    expect(commands).toEqual([{action: 'EDIT', body: 'Provider confirmed replacement', bodyFormat: 'PLAIN_TEXT', expectedRevision: 0}, {action: 'DELETE', body: null, expectedRevision: 1}])
    expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true)
    await page.screenshot({path: testInfo.outputPath(english ? 'message-actions-dark.png' : 'message-actions-mobile-light.png'), animations: 'disabled'})
  })
}

test("Settings configures system e-mail with a write-only password, a test send and an SLA rule", async ({ page }) => {
  const { externalRequests } = await preparePage(page, true, { english: true })
  await prepareSettingsApi(page)
  let settings: Record<string, unknown> = { enabled: false, host: null, port: 587, security: "STARTTLS", username: null,
    passwordConfigured: false, fromAddress: null, fromName: null, replyTo: null, lastTestAt: null, lastTestOutcome: null,
    lastTestErrorCode: null, version: 1, updatedAt: "2026-12-03T09:00:00Z" }
  let rules: Record<string, unknown>[] = []
  const writes: { path: string; body: unknown }[] = []
  await page.route("**/api/v1/admin/mail/**", async (route) => {
    const request = route.request()
    const path = new URL(request.url()).pathname
    if (request.method() !== "GET") {
      expect(request.headers()["x-xsrf-token"]).toBe("e2e-csrf")
      writes.push({ path, body: request.postDataJSON() })
    }
    if (path.endsWith("/settings") && request.method() === "PUT") {
      const body = request.postDataJSON() as Record<string, unknown>
      settings = { ...settings, ...body, password: undefined, clearPassword: undefined, passwordConfigured: Boolean(body.password),
        version: Number(body.version) + 1 }
      return route.fulfill({ json: settings })
    }
    if (path.endsWith("/settings")) return route.fulfill({ json: settings })
    if (path.endsWith("/test")) {
      settings = { ...settings, lastTestAt: "2026-12-03T09:05:00Z", lastTestOutcome: "SENT" }
      return route.fulfill({ json: { outcome: "SENT", errorCode: null, testedAt: "2026-12-03T09:05:00Z" } })
    }
    if (path.endsWith("/notification-rules") && request.method() === "PUT") {
      rules = (request.postDataJSON() as Record<string, unknown>[]).map((rule, index) => ({ ...rule,
        id: "018f0000-0000-7000-8000-00000000070" + index, enabled: rule.enabled ?? true, updatedAt: "2026-12-03T09:06:00Z" }))
      return route.fulfill({ json: rules })
    }
    if (path.endsWith("/notification-rules")) return route.fulfill({ json: rules })
    if (path.endsWith("/deliveries")) return route.fulfill({ json: [] })
    return route.fallback()
  })

  await page.goto("/settings?tab=mail")
  await expect(page.getByRole("heading", { name: "System mail (SMTP)" })).toBeVisible()
  await expect(page.getByRole("button", { name: "Add rule" })).toHaveCount(0)
  await page.getByRole("radio", { name: "Microsoft 365" }).click()
  await expect(page.getByLabel("SMTP server")).toHaveValue("smtp.office365.com")
  await page.getByLabel("Username").fill("support@acme.test")
  await page.getByLabel("Password").and(page.locator("input[type=password]")).fill("test-only-smtp-credential")
  await page.getByLabel("Sender address").fill("support@acme.test")
  await page.getByRole("switch", { name: /Send e-mail/ }).click()
  await page.getByRole("button", { name: "Save changes" }).click()
  await expect(page.getByText("A password is stored encrypted. Enter a new one to change it.")).toBeVisible()
  expect(writes[0]).toEqual({ path: "/api/v1/admin/mail/settings", body: {
    enabled: true, host: "smtp.office365.com", port: 587, security: "STARTTLS", username: "support@acme.test",
    password: "test-only-smtp-credential", clearPassword: false, fromAddress: "support@acme.test", fromName: null, replyTo: null, version: 1,
  } })
  await expect(page.getByLabel("Password").and(page.locator("input[type=password]"))).toHaveValue("")

  await page.getByRole("button", { name: "Send test" }).click()
  await expect(page.getByText("Test message sent")).toBeVisible()
  expect(writes[1]).toEqual({ path: "/api/v1/admin/mail/test", body: { recipient: null } })

  // E-mail rules sit with the channel notification targets (DEC-SCREEN-REVIEW-P2-001).
  await page.goto("/settings?tab=notifications")
  await page.getByRole("button", { name: "Add rule" }).click()
  const dialog = page.getByRole("dialog", { name: "Add e-mail rule" })
  await dialog.getByRole("textbox", { name: "Name", exact: true }).fill("SLA breach")
  await dialog.getByRole("checkbox", { name: "All active administrators" }).check()
  await dialog.getByRole("textbox", { name: "Additional addresses" }).fill("oncall@acme.test")
  await dialog.getByRole("button", { name: "Save", exact: true }).click()
  await expect(dialog).toBeHidden()
  await expect(page.getByRole("row").filter({ hasText: "SLA breach" })).toContainText("oncall@acme.test")
  expect(writes[2]).toEqual({ path: "/api/v1/admin/mail/notification-rules", body: [{ id: null, name: "SLA breach", enabled: true,
    eventTypes: ["sla_breached"], severityFilters: [], recipients: [{ type: "CASE_OWNER" }, { type: "ADMINS" }, { type: "ADDRESS", value: "oncall@acme.test" }] }] })
  expect(externalRequests).toEqual([])
})

test("Settings connects a support mailbox with a write-only password and reports a rejected login", async ({ page }) => {
  const { externalRequests } = await preparePage(page, true, { english: true })
  await prepareSettingsApi(page)
  const customer = { id: "018f0000-0000-7000-8000-000000000501", name: "Acme Retail", active: true }
  const mailboxId = "018f0000-0000-7000-8000-000000000502"
  const writes: { path: string; body: unknown }[] = []
  let connected = false
  let attempts = 0
  await page.route("**/api/v1/admin/customers", (route) => route.fulfill({ json: [customer] }))
  await page.route("**/api/v1/admin/integrations", (route) => route.fulfill({ json: connected ? [{
    id: mailboxId, provider: "EMAIL", displayName: "Support", status: "ENABLED", health: "UNKNOWN",
    workspaceExternalId: "support@acme.test", workspaceName: "support@acme.test", secretConfigured: true, secretRef: "email/mailbox",
    lastEventAt: null, lastErrorCode: null, createdAt: "2026-12-03T09:00:00Z", updatedAt: "2026-12-03T09:00:00Z",
  }] : [] }))
  await page.route("**/api/v1/admin/integrations/email", async (route) => {
    const request = route.request()
    expect(request.headers()["x-xsrf-token"]).toBe("e2e-csrf")
    writes.push({ path: new URL(request.url()).pathname, body: request.postDataJSON() })
    attempts += 1
    if (attempts === 1) {
      return route.fulfill({ status: 400, contentType: "application/problem+json",
        body: JSON.stringify({ code: "VALIDATION_FAILED", title: "Validation failed", status: 400, detail: "Mailbox connection failed: IMAP_AUTH_FAILED" }) })
    }
    connected = true
    return route.fulfill({ status: 201, json: { integrationId: mailboxId, displayName: "Support", status: "ENABLED",
      address: "support@acme.test", imapHost: "imap.gmail.com", imapPort: 993, imapSecurity: "SSL_TLS", smtpHost: "smtp.gmail.com",
      smtpPort: 465, smtpSecurity: "SSL_TLS", username: "support@acme.test", passwordConfigured: true, folder: "INBOX",
      defaultCustomerId: customer.id, monitoringSince: "2026-12-03T09:00:00Z", lastPollAt: null, lastErrorCode: null, version: 0 } })
  })

  await page.goto("/settings")
  await page.getByRole("tab", { name: "Integrations" }).click()
  await page.getByRole("button", { name: "Add communication channel" }).click()
  await page.locator("[data-wizard-provider='email']").click()
  await page.getByRole("button", { name: "Next: mailbox details" }).click()
  const dialog = page.getByRole("dialog", { name: "Add e-mail mailbox" })
  await expect(dialog.getByText("A new e-mail creates a new case")).toBeVisible()
  await expect(dialog.getByLabel("IMAP server")).toHaveValue("imap.gmail.com")
  await dialog.getByRole("textbox", { name: "Mailbox address", exact: true }).fill("support@acme.test")
  await dialog.getByRole("textbox", { name: /^Sender name/ }).fill("Support")
  await dialog.getByLabel(/^Password/).fill("test-only-mailbox-credential")
  await expect(dialog.getByRole("combobox", { name: "Default customer for new senders" })).toContainText("Acme Retail")

  await dialog.getByRole("button", { name: "Connect mailbox" }).click()
  await expect(page.getByText("The IMAP server rejected the login or password.")).toBeVisible()
  await expect(dialog.getByLabel(/^Password/)).toHaveValue("")
  expect(writes[0]).toEqual({ path: "/api/v1/admin/integrations/email", body: {
    displayName: "Support", address: "support@acme.test", imapHost: "imap.gmail.com", imapPort: 993, imapSecurity: "SSL_TLS",
    smtpHost: "smtp.gmail.com", smtpPort: 465, smtpSecurity: "SSL_TLS", username: null, password: "test-only-mailbox-credential",
    folder: "INBOX", defaultCustomerId: customer.id, version: null,
  } })

  await dialog.getByLabel(/^Password/).fill("test-only-mailbox-credential-2")
  await dialog.getByRole("button", { name: "Connect mailbox" }).click()
  await expect(dialog).toBeHidden()
  await expect(page.getByText("Mailbox connected")).toBeVisible()
  await expect(page.getByRole("button", { name: "Configure mailbox" })).toBeVisible()
  await expect(page.getByText("test-only-mailbox-credential")).toHaveCount(0)
  expect(writes).toHaveLength(2)
  expect(externalRequests).toEqual([])
})

test("forgot password sends a neutral request and an e-mailed link prefills the reset form from the URL fragment", async ({ page }) => {
  const { externalRequests } = await preparePage(page, false)
  const requests: unknown[] = []
  // The single credential endpoint (QA decision) completes both invitation and reset tokens.
  await page.route(/\/api\/v1\/auth\/(password-reset\/request|credentials\/complete)$/, async (route) => {
    expect(route.request().headers()["x-xsrf-token"]).toBe("e2e-csrf")
    const body = route.request().postDataJSON()
    requests.push({ path: new URL(route.request().url()).pathname, body })
    // The account has two-factor sign-in on: the link alone is not enough, and a wrong code keeps it usable.
    if (body.token && body.twoFactorCode !== "654321") return route.fulfill({ status: body.twoFactorCode ? 400 : 401,
      contentType: "application/problem+json", json: { code: body.twoFactorCode ? "TWO_FACTOR_CODE_INVALID" : "TWO_FACTOR_REQUIRED", title: "Code", status: body.twoFactorCode ? 400 : 401 } })
    await route.fulfill({ status: new URL(route.request().url()).pathname.endsWith("/request") ? 202 : 204 })
  })
  await page.goto("/login")
  await page.getByRole("link", { name: "Forgot your password?" }).click()
  await expect(page).toHaveURL(/\/forgot-password$/)
  await page.getByLabel("E-mail address").fill(" anna.kowalska@firma.pl ")
  await page.getByRole("button", { name: "Send link" }).click()
  await expect(page.getByRole("heading", { name: "Check your inbox" })).toBeVisible()

  const token = "test-only-reset-link-0123456789"
  await page.goto("/activate#reset=" + token)
  await expect(page.getByText("Type a new password for your account.")).toBeVisible()
  await expect(page.getByLabel("One-time token")).toHaveCount(0)
  expect(new URL(page.url()).hash).toBe("")
  await page.getByLabel("New password", { exact: true }).fill("test-only-credential-123")
  await page.getByLabel("Confirm password").fill("test-only-credential-123")
  await page.getByRole("button", { name: "Set password" }).click()
  await page.getByLabel("Code from the app").fill("111111")
  await page.getByRole("button", { name: "Set password" }).click()
  await expect(page.getByRole("alert").filter({ hasText: "code" })).toBeVisible()
  await page.getByLabel("Code from the app").fill("654321")
  await page.getByRole("button", { name: "Set password" }).click()
  await expect(page.getByRole("heading", { name: "Password set" })).toBeVisible()
  expect(requests).toEqual([
    { path: "/api/v1/auth/password-reset/request", body: { email: "anna.kowalska@firma.pl" } },
    { path: "/api/v1/auth/credentials/complete", body: { token, password: "test-only-credential-123" } },
    { path: "/api/v1/auth/credentials/complete", body: { token, password: "test-only-credential-123", twoFactorCode: "111111" } },
    { path: "/api/v1/auth/credentials/complete", body: { token, password: "test-only-credential-123", twoFactorCode: "654321" } },
  ])
  expect(externalRequests).toEqual([])
})

test("Push notifications are turned on per device with per-kind choices and never cache the API (DEC-WEB-PUSH-001)", async ({ page }) => {
  const { externalRequests } = await preparePage(page, true, { english: true })
  // Playwright blocks service workers and headless Chromium has no push service (FCM is outside CI): the permission is
  // granted and a fake registration's PushManager returns a subscription with encryption keys.
  await page.addInitScript(() => {
    Object.defineProperty(Notification, "permission", { configurable: true, get: () => "granted" })
    Notification.requestPermission = async () => "granted"
    let current: unknown = null
    const subscription = {
      endpoint: "https://fcm.googleapis.com/fcm/send/e2e-device",
      toJSON: () => ({ endpoint: "https://fcm.googleapis.com/fcm/send/e2e-device", keys: { p256dh: "BPk-e2e", auth: "e2e-auth" } }),
      unsubscribe: async () => { current = null; return true },
    }
    const registration = { pushManager: { getSubscription: async () => current, subscribe: async () => (current = subscription) } }
    const container = navigator.serviceWorker
    container.register = async () => registration as unknown as ServiceWorkerRegistration
    container.getRegistration = async () => registration as unknown as ServiceWorkerRegistration
    Object.defineProperty(container, "ready", { configurable: true, get: () => Promise.resolve(registration) })
  })
  let configured = false
  let preferences = { newCase: true, assigned: true, customerReply: true, slaWarning: true }
  let subscriptions = 0
  const writes: Array<{ method: string; path: string; body: unknown }> = []
  await page.route("**/api/v1/users/me/push**", async (route) => {
    const request = route.request()
    const path = new URL(request.url()).pathname
    if (request.method() === "GET") return route.fulfill({ json: configured
      ? { enabled: true, publicKey: "BAEC_w", subscriptionCount: subscriptions, preferences } : { enabled: false, subscriptionCount: 0, preferences } })
    writes.push({ method: request.method(), path, body: request.postDataJSON() })
    if (path.endsWith("/preferences")) {
      preferences = request.postDataJSON()
      return route.fulfill({ json: preferences })
    }
    subscriptions += path.endsWith("/remove") ? -1 : 1
    return route.fulfill({ status: 204 })
  })

  await page.goto("/settings")
  await page.getByRole("tab", { name: "Inbox preferences" }).click()
  const card = page.locator("[data-push-notifications]")
  await expect(card).toContainText("Push notifications are not configured on the server.")

  configured = true
  await page.reload()
  await page.getByRole("tab", { name: "Inbox preferences" }).click()
  await expect(card).toContainText("Off for this device.")
  await card.getByRole("button", { name: "Turn on for this device" }).click()
  await expect(card).toContainText("On for this device.")
  expect(writes[0]).toEqual({ method: "POST", path: "/api/v1/users/me/push/subscriptions",
    body: { endpoint: "https://fcm.googleapis.com/fcm/send/e2e-device", keys: { p256dh: "BPk-e2e", auth: "e2e-auth" } } })
  await expect(card).toContainText("Registered devices: 1.")

  await card.getByRole("checkbox", { name: /Customer reply/ }).uncheck()
  await expect(card.getByRole("checkbox", { name: /Customer reply/ })).not.toBeChecked()
  expect(writes[1]).toEqual({ method: "PUT", path: "/api/v1/users/me/push/preferences",
    body: { newCase: true, assigned: true, customerReply: false, slaWarning: true } })

  await card.getByRole("button", { name: "Turn off on this device" }).click()
  await expect(card).toContainText("Off for this device.")
  expect(writes[2]).toEqual({ method: "POST", path: "/api/v1/users/me/push/subscriptions/remove",
    body: { endpoint: "https://fcm.googleapis.com/fcm/send/e2e-device" } })
  expect(externalRequests).toEqual([])
})

test("Routing rules are added, reordered and skip people who set an absence (DEC-ROUTING-RULES-001)", async ({ page }) => {
  const { externalRequests } = await preparePage(page, true, { english: true })
  await prepareSettingsApi(page)
  const customer = { id: "018f0000-0000-7000-8000-000000000601", name: "Acme Retail", active: true }
  const bartek = "018f0000-0000-7000-8000-000000000602"
  const people = [
    { id: authenticatedSession.id, displayName: authenticatedSession.displayName, assignable: true },
    { id: bartek, displayName: "Bartek Nowak", assignable: true, awayUntil: "2099-01-01T08:00:00Z" },
  ]
  let rules = [{ id: "018f0000-0000-7000-8000-000000000610", position: 0, name: "Everyone else", enabled: true, channelIds: [], customerIds: [],
    phrases: [], targetType: "ROUND_ROBIN", targetUserIds: [bartek, authenticatedSession.id], lastAssignedUserId: null, version: 0 }]
  const writes: Array<{ method: string; path: string; body: unknown }> = []
  let awayUntil: string | undefined
  await page.route("**/api/v1/admin/customers", (route) => route.fulfill({ json: [customer] }))
  await page.route("**/api/v1/admin/assignment-rules**", async (route) => {
    const request = route.request()
    const path = new URL(request.url()).pathname
    if (request.method() === "GET") return route.fulfill({ json: { rules, people } })
    writes.push({ method: request.method(), path, body: request.postDataJSON() })
    if (path.endsWith("/order")) {
      const ids: string[] = request.postDataJSON().ruleIds
      rules = ids.map((id, position) => ({ ...rules.find((rule) => rule.id === id)!, position }))
      return route.fulfill({ json: { rules, people } })
    }
    const created = { ...request.postDataJSON(), id: "018f0000-0000-7000-8000-000000000611", position: rules.length, lastAssignedUserId: null, version: 0 }
    rules = [...rules, created]
    return route.fulfill({ status: 201, json: created })
  })
  await page.route("**/api/v1/users/me/away", async (route) => {
    if (route.request().method() === "PUT") {
      awayUntil = route.request().postDataJSON().awayUntil
      writes.push({ method: "PUT", path: "/api/v1/users/me/away", body: route.request().postDataJSON() })
    }
    return route.fulfill({ json: awayUntil ? { awayUntil } : {} })
  })

  await page.goto("/settings")
  await page.getByRole("tab", { name: "Rules", exact: true }).click()
  const list = page.getByRole("list", { name: "Rule order" })
  await expect(list.locator("[data-routing-rule='Everyone else']")).toContainText("When: every new case")
  await expect(list.locator("[data-routing-rule='Everyone else']")).toContainText("Bartek Nowak (away until")
  await expect(list.locator("[data-routing-rule='Everyone else']")).toContainText(`next: ${authenticatedSession.displayName}`)

  await page.getByRole("button", { name: "New rule" }).click()
  const dialog = page.getByRole("dialog", { name: "New rule" })
  await dialog.getByRole("textbox", { name: "Name", exact: true }).fill("Invoices")
  await dialog.getByRole("group", { name: "Rule customers" }).getByRole("checkbox", { name: "Acme Retail" }).check()
  await dialog.getByRole("textbox", { name: "Text contains a phrase" }).fill("invoice, Invoice\nrefund")
  await expect(dialog.getByRole("button", { name: "Add rule" })).toBeDisabled()
  await dialog.getByRole("group", { name: "Rule people" }).getByRole("radio", { name: authenticatedSession.displayName }).check()
  await dialog.getByRole("button", { name: "Add rule" }).click()
  await expect(dialog).toBeHidden()
  expect(writes[0]).toEqual({ method: "POST", path: "/api/v1/admin/assignment-rules", body: { name: "Invoices", enabled: true, channelIds: [],
    customerIds: [customer.id], phrases: ["invoice", "refund"], topics: [], targetType: "USER", targetUserIds: [authenticatedSession.id] } })
  await expect(list.locator("[data-routing-rule='Invoices']")).toContainText("When: Acme Retail or „invoice” or „refund”")

  await page.getByRole("button", { name: "Move up: Invoices" }).click()
  await expect(list.locator("li").first()).toHaveAttribute("data-routing-rule", "Invoices")
  expect(writes[1]).toEqual({ method: "PUT", path: "/api/v1/admin/assignment-rules/order",
    body: { ruleIds: ["018f0000-0000-7000-8000-000000000611", "018f0000-0000-7000-8000-000000000610"] } })

  await page.getByRole("tab", { name: "Inbox preferences" }).click()
  const away = page.locator("[data-away-status]")
  await expect(away).toContainText("You are available to routing rules.")
  await away.getByLabel("Away until").fill("2099-03-02T09:30")
  await away.getByRole("button", { name: "Set absence" }).click()
  await expect(away).toContainText("You are away until")
  expect((writes[2].body as { awayUntil: string }).awayUntil).toBe(new Date("2099-03-02T09:30").toISOString())
  await away.getByRole("button", { name: "I'm back" }).click()
  await expect(away).toContainText("You are available to routing rules.")
  expect(writes[3].body).toEqual({})
  expect(externalRequests).toEqual([])
})

test("AI summary, reply suggestion, urgency and on-click translation go through the server only (DEC-AI-GEMINI-001, DEC-TRANSLATION-001)", async ({ page }) => {
  const { externalRequests, sends, supportMessages } = await preparePage(page, true, { english: true, incomingBody: "Hello, our invoice export stopped working this morning." })
  const calls: Array<{ method: string; path: string; body: unknown }> = []
  let quotaExhausted = false
  let origin: { messageId: string; originalText: string; targetLanguage: string } | undefined
  await page.route("**/api/v1/ai/status", (route) => route.fulfill({ json: { aiAvailable: true, aiQuotaExhausted: quotaExhausted,
    translationAvailable: true, translationLimitReached: false, targetLanguage: "pl", topics: ["Awaria", "Inne"] } }))
  await page.route("**/api/v1/cases/ai-insights**", (route) => route.fulfill({ json: [{ caseId, topic: "Awaria", urgent: true }] }))
  await page.route(`**/api/v1/cases/${caseId}/translations`, (route) => route.fulfill({ json: { targetLanguage: "pl", items: [
    { messageId: inboundMessageId, direction: "INBOUND", sourceLanguage: "en" },
    ...(origin ? [{ messageId: origin.messageId, direction: "OUTBOUND", targetLanguage: origin.targetLanguage, text: origin.originalText }] : []),
  ] } }))
  await page.route((url) => /^\/api\/v1\/(cases|messages|translations)\/.*\/?(ai\/summary|ai\/reply-suggestion|translation|translation-origin|preview)$/.test(url.pathname), async (route) => {
    const request = route.request()
    const path = new URL(request.url()).pathname
    calls.push({ method: request.method(), path, body: request.postDataJSON() })
    if (path.endsWith("/ai/summary")) {
      if (calls.filter((call) => call.path.endsWith("/ai/summary")).length > 1) {
        quotaExhausted = true
        return route.fulfill({ status: 429, contentType: "application/problem+json",
          json: { code: "RATE_LIMITED", title: "Too many requests", status: 429, detail: "AI limit reached.", correlationId: "e2e-ai" } })
      }
      return route.fulfill({ json: { text: "Klient zgłasza, że eksport faktur przestał działać rano." } })
    }
    if (path.endsWith("/ai/reply-suggestion")) return route.fulfill({ json: { text: "Thank you, we are checking the invoice export now." } })
    if (path.endsWith("/translation-origin")) {
      origin = { messageId: path.split("/")[4], ...request.postDataJSON() }
      return route.fulfill({ status: 204 })
    }
    if (path.endsWith("/translation")) return route.fulfill({ json: { messageId: inboundMessageId, direction: "INBOUND", sourceLanguage: "en",
      targetLanguage: "pl", text: "Dzień dobry, nasz eksport faktur przestał dziś rano działać." } })
    return route.fulfill({ json: { text: "Thank you, we are already checking the invoice export." } })
  })

  await page.goto(`/cases?caseId=${caseId}`)
  const card = page.locator(`button[data-case-id="${caseId}"]`)
  await expect(card.locator("[data-case-urgent]")).toHaveText("Urgent")
  await expect(card.locator("[data-case-topic]")).toHaveText("Awaria")

  const incoming = page.locator(`[data-message-id="${inboundMessageId}"]`)
  await expect(incoming.locator("[data-message-language='en']")).toContainText("English")
  await incoming.getByRole("button", { name: "Translate" }).click()
  await expect(incoming.locator("[data-message-translation]")).toContainText("nasz eksport faktur przestał dziś rano działać")
  await expect(incoming.getByRole("button", { name: "Translate" })).toHaveCount(0)

  await page.getByRole("button", { name: "Summarize" }).click()
  await expect(page.locator("[data-ai-summary]")).toContainText("eksport faktur przestał działać")
  await page.getByRole("button", { name: "Close summary" }).click()
  await expect(page.locator("[data-ai-summary]")).toHaveCount(0)

  await page.locator("[data-case-action-region]").getByRole("button", { name: "Claim", exact: true }).click()
  const reply = page.getByRole("textbox", { name: "Reply text" })
  await expect(reply).toBeEnabled()
  await reply.fill("Sprawdzamy")
  await page.getByRole("button", { name: "Suggest a reply" }).click()
  await expect(reply).toHaveValue("Thank you, we are checking the invoice export now.")

  await reply.fill("Dziękujemy, sprawdzamy eksport faktur.")
  await page.getByRole("button", { name: "Send in: English" }).click()
  const dialog = page.getByRole("dialog", { name: "Send in: English" })
  const translated = dialog.locator("[data-translated-text]")
  await expect(translated).toHaveValue("Thank you, we are already checking the invoice export.")
  await translated.fill("Thank you, we are checking the invoice export right now.")
  await dialog.getByRole("button", { name: "Send translation" }).click()
  await expect(dialog).toBeHidden()
  expect(sends).toEqual(["Thank you, we are checking the invoice export right now."])
  await expect(reply).toHaveValue("")
  const sentId = supportMessages.at(-1)!.id
  await expect.poll(() => origin).toEqual({ messageId: sentId, originalText: "Dziękujemy, sprawdzamy eksport faktur.", targetLanguage: "en" })
  const sent = page.locator(`[data-message-id="${sentId}"]`)
  await sent.locator("[data-translation-origin] summary").click()
  await expect(sent.locator("[data-translation-origin]")).toContainText("Dziękujemy, sprawdzamy eksport faktur.")

  await page.getByRole("button", { name: "Summarize" }).click()
  await expect(page.locator("[data-ai-summary]")).toContainText("AI limit for today used up")
  await expect(page.locator("[data-ai-quota]")).toHaveText("AI limit for today used up")
  await expect(page.getByRole("button", { name: "Summarize" })).toBeDisabled()

  expect(calls.map((call) => `${call.method} ${call.path}`)).toEqual([
    `POST /api/v1/messages/${inboundMessageId}/translation`,
    `POST /api/v1/cases/${caseId}/ai/summary`,
    `POST /api/v1/cases/${caseId}/ai/reply-suggestion`,
    "POST /api/v1/translations/preview",
    `POST /api/v1/messages/${sentId}/translation-origin`,
    `POST /api/v1/cases/${caseId}/ai/summary`,
  ])
  expect(calls[2].body).toEqual({ draft: "Sprawdzamy" })
  expect(calls[3].body).toEqual({ text: "Dziękujemy, sprawdzamy eksport faktur.", targetLanguage: "en" })
  expect(externalRequests).toEqual([])
})

test("WhatsApp is connected from the wizard with write-only credentials and a closed reply window is explained (DEC-WHATSAPP-CHANNEL-001)", async ({ page }) => {
  const { externalRequests } = await preparePage(page, true, { english: true, provider: "WHATSAPP", channelName: "+48 600 100 200",
    replyWindowClosesAt: "2026-01-01T00:00:00Z" })
  await prepareSettingsApi(page)
  const customer = { id: "018f0000-0000-7000-8000-000000000601", name: "Acme Retail", active: true }
  const numberId = "018f0000-0000-7000-8000-000000000602"
  const writes: unknown[] = []
  const view = { integrationId: numberId, displayName: "Helpline", status: "ENABLED", phoneNumberId: "106540352242922",
    displayPhoneNumber: "+48 555 000 111", defaultCustomerId: customer.id, accessTokenConfigured: true, appSecretConfigured: true,
    webhookUrl: `http://127.0.0.1/api/v1/provider-callbacks/whatsapp/${numberId}`, webhookRegistered: false, verifyToken: "test-only-verify-token", connectedAt: "2026-12-04T09:00:00Z" }
  await page.route("**/api/v1/admin/customers", (route) => route.fulfill({ json: [customer] }))
  await page.route("**/api/v1/admin/integrations/whatsapp", async (route) => {
    expect(route.request().headers()["x-xsrf-token"]).toBe("e2e-csrf")
    writes.push(route.request().postDataJSON())
    return route.fulfill({ status: 201, json: view })
  })
  await page.route(`**/api/v1/admin/integrations/${numberId}/whatsapp-number`, (route) => route.fulfill({ json: view }))

  await page.goto("/settings")
  await page.getByRole("tab", { name: "Integrations" }).click()
  await page.getByRole("button", { name: "Add communication channel" }).click()
  await page.getByRole("button", { name: /^WhatsApp/ }).click()
  await expect(page.locator("[data-wizard-steps='whatsapp']")).toContainText("only within 24 hours")
  await page.getByRole("button", { name: "Next: WhatsApp number details" }).click()

  const dialog = page.getByRole("dialog", { name: "Add WhatsApp number" })
  await dialog.getByRole("textbox", { name: /^Phone number ID/ }).fill("106540352242922")
  await dialog.getByLabel(/^Access token/).fill("test-only-whatsapp-token")
  await dialog.getByLabel(/^App secret/).fill("test-only-whatsapp-app-secret")
  await expect(dialog.getByRole("combobox", { name: "Default customer for new contacts" })).toContainText("Acme Retail")
  await dialog.getByRole("button", { name: "Connect number" }).click()

  const configured = page.getByRole("dialog", { name: "Configure WhatsApp number" })
  await expect(configured.locator("[data-whatsapp-webhook]")).toContainText(`/api/v1/provider-callbacks/whatsapp/${numberId}`)
  await expect(configured.locator("[data-whatsapp-webhook]")).toContainText("test-only-verify-token")
  await expect(configured.getByLabel(/^Access token/)).toHaveValue("")
  expect(writes).toEqual([{ displayName: null, phoneNumberId: "106540352242922", defaultCustomerId: customer.id,
    accessToken: "test-only-whatsapp-token", appSecret: "test-only-whatsapp-app-secret",
    businessAccountId: null, registrationPin: null }])
  await expect(page.getByText("test-only-whatsapp-token")).toHaveCount(0)

  await page.goto(`/cases?caseId=${caseId}`)
  await expect(page.locator("[data-reply-unavailable]")).toHaveText("The reply window is closed. You can reply when the customer writes again")
  await expect(page.getByText("Add files")).toHaveCount(0)
  await expect(page.getByText("Reply in WhatsApp")).toBeVisible()
  expect(externalRequests).toEqual([])
})
