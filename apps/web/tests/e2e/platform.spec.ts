import { expect, test, type Page } from "@playwright/test"

const owner = {
  id: "018f0000-0000-7000-8000-000000000064", email: "owner@example.test", displayName: "Owner", role: "ADMIN",
  createdAt: "2026-12-01T08:00:00.000Z", effectivePermissions: ["manage_users", "platform_operator"],
}

test.use({ locale: "en-GB" })

async function answerRest(page: Page, session: object = owner) {
  await page.route("**/api/v1/**", (route) => {
    const path = new URL(route.request().url()).pathname
    if (path === "/api/v1/auth/me") return route.fulfill({ json: session, headers: { "Set-Cookie": "XSRF-TOKEN=test; Path=/" } })
    if (path === "/api/v1/users/me/appearance-preferences") return route.fulfill({ json: { look: "VIOLET", mode: "DARK" } })
    if (path.endsWith("/cases")) return route.fulfill({ json: { items: [], nextCursor: null, quickViewCounts: { all: 0, mine: 0, unassigned: 0, sla: 0, unread: 0 } } })
    return route.fulfill({ status: 404, json: { status: 404, code: "RESOURCE_NOT_FOUND", title: "Not found", detail: "Not found", correlationId: "test" } })
  })
}

test("the owner adds a company, hands over its administrator link once and updates it", async ({ page }) => {
  await answerRest(page)
  const environments: Record<string, unknown>[] = []
  const commands: string[] = []
  await page.route("**/api/v1/platform/**", async (route) => {
    const request = route.request()
    const path = new URL(request.url()).pathname
    if (path.endsWith("/link")) {
      (environments[0].admins as { linkReady: boolean }[])[0].linkReady = false
      return route.fulfill({ json: { url: "http://acme.localhost:8201/invite#token=one-time" } })
    }
    if (path.endsWith("/commands")) {
      const { command } = request.postDataJSON()
      commands.push(command)
      environments[0].job = { kind: command, status: "RUNNING", step: "STARTING_VERSION", errorCode: null }
      return route.fulfill({ status: 202, body: "" })
    }
    if (request.method() === "POST") {
      const input = request.postDataJSON()
      environments.push({ id: "018f0000-0000-7000-8000-000000000901", slug: input.slug, name: input.name, url: `http://${input.slug}.localhost:8201`,
        state: "RUNNING", healthy: true, release: "1.0", previousRelease: null, activeUsers: 1, connectedProviders: 0, lastBackupAt: null,
        createdAt: "2026-12-25T10:00:00Z", job: null, admins: [{ email: input.adminEmail, fullName: input.adminName, invitedAt: "2026-12-25T10:01:00Z", linkReady: true }] })
      return route.fulfill({ status: 201, json: environments[0] })
    }
    return route.fulfill({ json: { agentOnline: true, releases: ["1.1", "1.0"], environments } })
  })

  await page.goto("/environments")
  await page.getByRole("button", { name: "Add environment" }).click()
  const dialog = page.getByRole("dialog")
  await dialog.getByLabel("Company name").fill("Acme")
  await dialog.getByLabel("Administrator's full name").fill("Jan Test")
  await dialog.getByLabel("Administrator's e-mail").fill("jan@acme.test")
  await dialog.getByRole("button", { name: "Create" }).click()
  await expect(page.getByText("http://acme.localhost:8201")).toBeVisible()

  await page.getByRole("button", { name: "Show link" }).click()
  await expect(page.getByRole("textbox", { name: "Activation link" })).toHaveValue(/token=one-time$/)
  await page.getByRole("button", { name: "Done" }).click()
  await expect(page.getByRole("button", { name: "Show link" })).toHaveCount(0)

  await page.getByRole("button", { name: "Update", exact: true }).click()
  await page.getByRole("alertdialog").or(page.getByRole("dialog")).getByRole("button", { name: "Update", exact: true }).click()
  await expect(page.getByText("starting the new version in the background", { exact: false })).toBeVisible()
  expect(commands).toEqual(["UPDATE"])
})

test("two-factor sign-in is turned on in the browser and then asked for at sign-in", async ({ page }) => {
  await answerRest(page)
  let enabled = false
  const sample = "A2".repeat(8)
  await page.route("**/api/v1/users/me/two-factor**", (route) => {
    const path = new URL(route.request().url()).pathname
    if (path.endsWith("/confirm")) { enabled = true; return route.fulfill({ status: 204 }) }
    if (path.endsWith("/setup")) return route.fulfill({ json: { secret: sample, uri: `otpauth://totp/HDInbox:owner?secret=${sample}&issuer=HDInbox` } })
    return route.fulfill({ json: { enabled, required: false } })
  })
  await page.goto("/settings?tab=security")
  await page.getByRole("button", { name: "Turn on two-factor sign-in" }).click()
  await expect(page.getByRole("img", { name: /QR code/ })).toBeVisible()
  await page.getByLabel("Password", { exact: true }).fill("test-only")
  await page.getByLabel("Code from the app").fill("123456")
  await page.getByRole("button", { name: "Enable", exact: true }).click()
  await expect(page.getByRole("button", { name: "Turn off two-factor sign-in" })).toBeVisible()

  await page.unrouteAll()
  let signedIn = false
  await page.route("**/api/v1/**", (route) => {
    const path = new URL(route.request().url()).pathname
    if (path === "/api/v1/auth/login") {
      signedIn = route.request().postDataJSON().code === "654321"
      return signedIn ? route.fulfill({ json: owner })
        : route.fulfill({ status: 401, json: { status: 401, code: "TWO_FACTOR_REQUIRED", title: "Code required", detail: "Code required", correlationId: "test" } })
    }
    // Once signed in, a 401 from any other request would rightly send the browser back to /login.
    if (signedIn) return path === "/api/v1/auth/me" ? route.fulfill({ json: owner })
      : route.fulfill({ status: 404, json: { status: 404, code: "RESOURCE_NOT_FOUND", title: "Not found", detail: "Not found", correlationId: "test" } })
    return route.fulfill({ status: 401, json: { status: 401, code: "AUTHENTICATION_REQUIRED", title: "Sign in", detail: "Sign in", correlationId: "test" },
        headers: { "Set-Cookie": "XSRF-TOKEN=test; Path=/" } })
  })
  await page.goto("/login")
  await page.locator('input[type="email"]').fill("owner@example.test")
  await page.locator('input[type="password"]').fill("test-only")
  await page.locator('button[type="submit"]').click()
  await expect(page.locator("#code")).toBeVisible()
  await page.locator("#code").fill("654321")
  await page.locator('button[type="submit"]').click()
  await expect(page).toHaveURL(/\/cases/)
  await expect(page.getByRole("link", { name: "Cases" }).first()).toBeVisible()
})

test("a required second step replaces the whole application until it is set up", async ({ page }) => {
  let done = false
  const other: string[] = []
  const sample = "A2".repeat(8)
  await page.route("**/api/v1/**", (route) => {
    const path = new URL(route.request().url()).pathname
    if (path === "/api/v1/auth/me" || path === "/api/v1/auth/login") {
      return route.fulfill({ json: { ...owner, twoFactorSetupRequired: !done, effectivePermissions: done ? ["manage_users"] : [] }, headers: { "Set-Cookie": "XSRF-TOKEN=test; Path=/" } })
    }
    if (path === "/api/v1/users/me/two-factor/setup") return route.fulfill({ json: { secret: sample, uri: `otpauth://totp/HDInbox:owner?secret=${sample}&issuer=HDInbox` } })
    if (path === "/api/v1/users/me/two-factor/confirm") {
      expect(route.request().postDataJSON()).toEqual({ password: "test-only", code: "123456" })
      done = true
      return route.fulfill({ status: 204 })
    }
    if (!done) other.push(path)
    if (path === "/api/v1/users/me/appearance-preferences") return route.fulfill({ json: { look: "VIOLET", mode: "DARK" } })
    if (path.endsWith("/cases")) return route.fulfill({ json: { items: [], nextCursor: null, quickViewCounts: { all: 0, mine: 0, unassigned: 0, sla: 0, unread: 0 } } })
    return route.fulfill({ status: 404, json: { status: 404, code: "RESOURCE_NOT_FOUND", title: "Not found", detail: "Not found", correlationId: "test" } })
  })
  await page.goto("/login")
  await page.locator('input[type="email"]').fill("owner@example.test")
  await page.locator('input[type="password"]').fill("test-only")
  await page.locator('button[type="submit"]').click()
  await expect(page.getByRole("heading", { name: "Protect your account" })).toBeVisible()
  for (const path of ["/settings", "/users", "/cases"]) {
    await page.goto(path)
    await expect(page.getByRole("heading", { name: "Protect your account" })).toBeVisible()
    await expect(page.getByRole("link", { name: "Cases" })).toHaveCount(0)
  }
  await expect(page.getByRole("img", { name: /QR code/ })).toBeVisible()
  expect(other).toEqual([])
  await page.getByLabel("Password", { exact: true }).fill("test-only")
  await page.getByLabel("Code from the app").fill("123 456")
  await page.getByRole("button", { name: "Save and open the app" }).click()
  await expect(page.getByRole("link", { name: "Cases" }).first()).toBeVisible()
})
