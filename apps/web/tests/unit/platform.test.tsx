import { QueryClient, QueryClientProvider } from "@tanstack/react-query"
import { fireEvent, render, screen, waitFor, within } from "@testing-library/react"
import { beforeEach, describe, expect, it, vi } from "vitest"
import { LoginForm } from "@/components/auth/login-form"
import { EnvironmentsPage } from "@/components/platform/environments-page"
import { TwoFactorSetupScreen } from "@/components/auth/two-factor-setup-screen"
import { TwoFactorPanel } from "@/components/settings/two-factor-panel"
import { jobErrorLabels, jobLabels, stepLabels, suggestSlug, updateAvailable, type PlatformEnvironment } from "@/lib/domain/platform"
import { resources } from "@/lib/i18n/catalog"
import { LanguageProvider } from "@/lib/i18n/provider"
import { visibleNavItems } from "@/lib/navigation"
import { TwoFactorRequiredError } from "@/lib/services/current-user"
import { ApiHttpError } from "@/lib/services/api/http-transport"
import { serviceRegistry } from "@/lib/services/registry"

const router = { replace: vi.fn() }
vi.mock("next/navigation", () => ({ useRouter: () => router }))

const user = { id: "u1", fullName: "Ola", email: "ola@example.test", role: "admin" as const, presence: "online" as const, createdAt: "2026-12-01T00:00:00Z" }
const environment: PlatformEnvironment = {
  id: "e1", slug: "acme", name: "Acme", url: "http://acme.localhost:8201", state: "RUNNING", healthy: true, release: "1.0", activeUsers: 4,
  connectedProviders: 2, createdAt: "2026-12-01T00:00:00Z", admins: [{ email: "jan@acme.test", fullName: "Jan", invitedAt: "2026-12-01T00:00:00Z", linkReady: true }],
}
const wrap = (node: React.ReactNode) => render(
  <QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>
    <LanguageProvider initialLanguage="en">{node}</LanguageProvider>
  </QueryClientProvider>)
const as = (...effectivePermissions: string[]) => vi.spyOn(serviceRegistry.currentUser, "get").mockResolvedValue({ ...user, effectivePermissions })

beforeEach(() => { vi.restoreAllMocks(); router.replace.mockReset() })

describe("environment console", () => {
  it("proposes a valid address from a company name", () => {
    expect(suggestSlug("Łódź Meble Sp. z o.o.")).toBe("lodz-meble-sp-z-o-o")
    expect(suggestSlug("123 Go!")).toBe("go")
    expect(suggestSlug("a".repeat(40))).toHaveLength(31)
  })

  it("offers an update only to a running environment that is behind", () => {
    expect(updateAvailable(environment, ["1.1", "1.0"])).toBe(true)
    expect(updateAvailable(environment, ["1.0"])).toBe(false)
    expect(updateAvailable({ ...environment, state: "STOPPED" }, ["1.1"])).toBe(false)
  })

  it("translates every state of a job", () => {
    const known = new Set(Object.values(resources.en).flatMap((messages) => Object.keys(messages)))
    for (const text of [...Object.values(jobLabels), ...Object.values(stepLabels), ...Object.values(jobErrorLabels)]) expect(known.has(text), text).toBe(true)
  })

  it("is hidden from ordinary administrators", async () => {
    const overview = vi.spyOn(serviceRegistry.platform, "overview")
    expect(visibleNavItems({ role: "admin", effectivePermissions: ["manage_users"] }).map((item) => item.href)).not.toContain("/environments")
    expect(visibleNavItems({ role: "admin", effectivePermissions: ["platform_operator"] }).map((item) => item.href)).toContain("/environments")
    as("manage_users")
    wrap(<EnvironmentsPage />)
    expect(await screen.findByText("No access")).toBeInTheDocument()
    expect(overview).not.toHaveBeenCalled()
  })

  it("asks an unprotected owner for two-factor sign-in first", async () => {
    as("platform_operator_setup")
    wrap(<EnvironmentsPage />)
    expect(await screen.findByRole("link", { name: "Turn on two-factor sign-in" })).toHaveAttribute("href", "/settings?tab=security")
  })

  it("updates only after confirmation and shows an activation link once", async () => {
    as("platform_operator")
    vi.spyOn(serviceRegistry.platform, "overview").mockResolvedValue({ agentOnline: true, releases: ["1.1", "1.0"], environments: [environment], deletionCodeAvailable: true })
    const command = vi.spyOn(serviceRegistry.platform, "command").mockResolvedValue()
    vi.spyOn(serviceRegistry.platform, "takeLink").mockResolvedValue("http://acme.localhost:8201/activate#invitation=abc")
    wrap(<EnvironmentsPage />)
    fireEvent.click(await screen.findByRole("button", { name: "Update" }))
    expect(command).not.toHaveBeenCalled()
    fireEvent.click(within(await screen.findByRole("alertdialog")).getByRole("button", { name: "Update" }))
    await waitFor(() => expect(command).toHaveBeenCalledWith("e1", "UPDATE"))
    await waitFor(() => expect(screen.queryByRole("alertdialog")).toBeNull())
    fireEvent.click(await screen.findByRole("button", { name: "Show link" }))
    expect(await screen.findByDisplayValue("http://acme.localhost:8201/activate#invitation=abc")).toBeInTheDocument()
  })

  it("shows a company's AI cost and changes its limit", async () => {
    as("platform_operator")
    vi.spyOn(serviceRegistry.platform, "overview").mockResolvedValue({ agentOnline: true, releases: ["1.0"], deletionCodeAvailable: true,
      environments: [{ ...environment, aiLimitCents: 300, aiCostMicroUsd: 1_230_000 }] })
    const aiLimit = vi.spyOn(serviceRegistry.platform, "aiLimit").mockResolvedValue()
    wrap(<EnvironmentsPage />)
    expect(await screen.findByText(/1\.23 of .*3\.00/)).toBeInTheDocument()
    fireEvent.click(screen.getByRole("button", { name: "Actions for Acme" }))
    fireEvent.click(await screen.findByRole("menuitem", { name: "AI limit…" }))
    const amount = await screen.findByLabelText(/Monthly AI limit/)
    fireEvent.change(amount, { target: { value: "ten" } })
    expect(screen.getByRole("button", { name: "Save limit" })).toBeDisabled()
    fireEvent.change(amount, { target: { value: "2,50" } })
    fireEvent.click(screen.getByRole("button", { name: "Save limit" }))
    await waitFor(() => expect(aiLimit).toHaveBeenCalledWith("e1", 250))
  })

  it("enters a company with a code and a link that opens by the person's own click", async () => {
    as("platform_operator")
    vi.spyOn(serviceRegistry.platform, "overview").mockResolvedValue({ agentOnline: true, releases: ["1.0"], environments: [environment], deletionCodeAvailable: true })
    const enter = vi.spyOn(serviceRegistry.platform, "enter").mockResolvedValue()
    vi.spyOn(serviceRegistry.platform, "takeEntry").mockResolvedValueOnce(undefined).mockResolvedValue("http://acme.localhost:8201/entry#token=abc")
    wrap(<EnvironmentsPage />)
    fireEvent.click(await screen.findByRole("button", { name: "Actions for Acme" }))
    fireEvent.click(await screen.findByRole("menuitem", { name: "Enter company…" }))
    fireEvent.change(await screen.findByLabelText("Your code from the app"), { target: { value: "123456" } })
    fireEvent.click(screen.getByRole("button", { name: "Enter company" }))
    await waitFor(() => expect(enter).toHaveBeenCalledWith("e1", "123456"))
    expect(await screen.findByText(/Preparing the entry/)).toBeInTheDocument()
    expect(await screen.findByRole("link", { name: "Open company" }, { timeout: 4000 })).toHaveAttribute("href", "http://acme.localhost:8201/entry#token=abc")
  })

  it("explains why a company did not open", async () => {
    as("platform_operator")
    vi.spyOn(serviceRegistry.platform, "overview").mockResolvedValue({ agentOnline: true, releases: ["1.0"], deletionCodeAvailable: true,
      environments: [{ ...environment, job: { kind: "ENTER", status: "FAILED", errorCode: "ENTRY_REJECTED" } }] })
    vi.spyOn(serviceRegistry.platform, "enter").mockResolvedValue()
    vi.spyOn(serviceRegistry.platform, "takeEntry").mockRejectedValue(new Error("gone"))
    wrap(<EnvironmentsPage />)
    fireEvent.click(await screen.findByRole("button", { name: "Actions for Acme" }))
    fireEvent.click(await screen.findByRole("menuitem", { name: "Enter company…" }))
    fireEvent.change(await screen.findByLabelText("Your code from the app"), { target: { value: "123456" } })
    fireEvent.click(screen.getByRole("button", { name: "Enter company" }))
    expect((await screen.findAllByText(/The company refused the entry/)).length).toBeGreaterThan(0)
    fireEvent.click(screen.getAllByRole("button", { name: "Close" })[0])
  })

  it("turns the shared mail of a company off", async () => {
    as("platform_operator")
    vi.spyOn(serviceRegistry.platform, "overview").mockResolvedValue({ agentOnline: true, releases: ["1.0"], environments: [{ ...environment, sharedMail: true }], deletionCodeAvailable: true })
    const sharedMail = vi.spyOn(serviceRegistry.platform, "sharedMail").mockResolvedValue()
    wrap(<EnvironmentsPage />)
    fireEvent.click(await screen.findByRole("button", { name: "Actions for Acme" }))
    fireEvent.click(await screen.findByRole("menuitem", { name: "Turn off HDInbox mail" }))
    await waitFor(() => expect(sharedMail).toHaveBeenCalledWith("e1", false))
  })

  it("removes a company only after its name and a code from the phone", async () => {
    as("platform_operator")
    vi.spyOn(serviceRegistry.platform, "overview").mockResolvedValue({ agentOnline: true, releases: ["1.0"], environments: [environment], deletionCodeAvailable: true })
    const archive = vi.spyOn(serviceRegistry.platform, "archive").mockResolvedValue()
    wrap(<EnvironmentsPage />)
    fireEvent.click(await screen.findByRole("button", { name: "Actions for Acme" }))
    fireEvent.click(await screen.findByRole("menuitem", { name: "Remove company…" }))
    const confirm = await screen.findByRole("button", { name: "Remove company" })
    fireEvent.change(screen.getByLabelText("Your code from the app"), { target: { value: "123 456" } })
    expect(confirm).toBeDisabled()
    fireEvent.change(screen.getByLabelText("Type the company name: Acme"), { target: { value: "Acme" } })
    fireEvent.click(confirm)
    await waitFor(() => expect(archive).toHaveBeenCalledWith("e1", "Acme", "123456"))
  })

  it("shows how long an archived company stays and deletes it early only with the e-mailed code", async () => {
    as("platform_operator")
    const archived = { ...environment, state: "STOPPED", archivedAt: new Date().toISOString(), deleteAt: new Date(Date.now() + 29.5 * 86_400_000).toISOString(), deletionNeedsEmailCode: true }
    vi.spyOn(serviceRegistry.platform, "overview").mockResolvedValue({ agentOnline: true, releases: ["1.0"], environments: [archived], deletionCodeAvailable: true })
    const send = vi.spyOn(serviceRegistry.platform, "sendDeletionCode").mockResolvedValue(new Date(Date.now() + 300_000).toISOString())
    const remove = vi.spyOn(serviceRegistry.platform, "deleteNow").mockResolvedValue()
    const restore = vi.spyOn(serviceRegistry.platform, "restore").mockResolvedValue()
    wrap(<EnvironmentsPage />)
    expect(await screen.findByText("The data will be deleted in 30 days.")).toBeInTheDocument()
    fireEvent.click(screen.getByRole("button", { name: "Restore" }))
    await waitFor(() => expect(restore).toHaveBeenCalledWith("e1"))
    fireEvent.click(await screen.findByRole("button", { name: "Delete now…" }))
    fireEvent.click(await screen.findByRole("button", { name: "Send code" }))
    expect(await screen.findByText(/has been sent by e-mail/)).toBeInTheDocument()
    expect(send).toHaveBeenCalledWith("e1")
    fireEvent.change(screen.getByLabelText("6 digits from the e-mail"), { target: { value: "654321" } })
    fireEvent.click(screen.getByRole("button", { name: "Delete for good" }))
    await waitFor(() => expect(remove).toHaveBeenCalledWith("e1", "654321"))
  })

  it("asks for the phone code instead once thirty days have passed", async () => {
    as("platform_operator")
    vi.spyOn(serviceRegistry.platform, "overview").mockResolvedValue({ agentOnline: true, releases: ["1.0"], deletionCodeAvailable: false,
      environments: [{ ...environment, state: "STOPPED", archivedAt: "2026-10-01T00:00:00Z", deleteAt: new Date(Date.now() + 86_400_000 * 50).toISOString(), deletionNeedsEmailCode: false }] })
    wrap(<EnvironmentsPage />)
    fireEvent.click(await screen.findByRole("button", { name: "Delete now…" }))
    expect(await screen.findByLabelText("Your code from the app")).toBeInTheDocument()
    expect(screen.queryByRole("button", { name: "Send code" })).toBeNull()
  })

  it("explains a failed update and a silent agent", async () => {
    as("platform_operator")
    vi.spyOn(serviceRegistry.platform, "overview").mockResolvedValue({ agentOnline: false, releases: ["1.1"], deletionCodeAvailable: true,
      environments: [{ ...environment, job: { kind: "UPDATE", status: "FAILED", errorCode: "VERSION_UNHEALTHY" } }] })
    wrap(<EnvironmentsPage />)
    expect(await screen.findByText(/Customers keep working on the previous one/)).toBeInTheDocument()
    expect(screen.getByText("The server agent is not responding.")).toBeInTheDocument()
  })
})

describe("two-factor sign-in", () => {
  it("asks for a code only after a correct password", async () => {
    const login = vi.spyOn(serviceRegistry.currentUser, "login").mockRejectedValueOnce(new TwoFactorRequiredError())
      .mockRejectedValueOnce(new TwoFactorRequiredError()).mockResolvedValueOnce({ ...user, effectivePermissions: [] })
    wrap(<LoginForm />)
    fireEvent.change(screen.getByLabelText("Email"), { target: { value: user.email } })
    fireEvent.change(screen.getByLabelText("Password"), { target: { value: "test-only" } })
    fireEvent.click(screen.getByRole("button", { name: "Sign in" }))
    const field = await screen.findByLabelText("Code from the app")
    expect(login).toHaveBeenLastCalledWith({ email: user.email, password: "test-only" })
    expect(screen.queryByRole("alert")).toBeNull()
    fireEvent.change(field, { target: { value: "000000" } })
    fireEvent.click(screen.getByRole("button", { name: "Sign in" }))
    expect(await screen.findByRole("alert")).toHaveTextContent("The code does not match")
    fireEvent.change(screen.getByLabelText("Code from the app"), { target: { value: "123456" } })
    fireEvent.click(screen.getByRole("button", { name: "Sign in" }))
    await waitFor(() => expect(router.replace).toHaveBeenCalledWith("/cases"))
    expect(login).toHaveBeenLastCalledWith({ email: user.email, password: "test-only", code: "123456" })
  })

  const setup = { secret: "ABCD", uri: "otpauth://totp/x?secret=ABCD" }
  const problem = (code: "PASSWORD_INCORRECT" | "TWO_FACTOR_CODE_INVALID") =>
    new ApiHttpError(400, { status: 400, code, title: "x", detail: "x", correlationId: "x" })

  it("is turned on with one form: scan, password and code", async () => {
    const status = vi.spyOn(serviceRegistry.twoFactor, "status").mockResolvedValue({ enabled: false, required: false })
    vi.spyOn(serviceRegistry.twoFactor, "begin").mockResolvedValue(setup)
    const confirm = vi.spyOn(serviceRegistry.twoFactor, "confirm").mockImplementation(async () => { status.mockResolvedValue({ enabled: true, required: false }) })
    wrap(<TwoFactorPanel />)
    fireEvent.click(await screen.findByRole("button", { name: "Turn on two-factor sign-in" }))
    fireEvent.change(await screen.findByLabelText("Password"), { target: { value: "test-only" } })
    fireEvent.change(screen.getByLabelText("Code from the app"), { target: { value: "123 456" } })
    fireEvent.click(screen.getByRole("button", { name: "Enable" }))
    expect(await screen.findByRole("button", { name: "Turn off two-factor sign-in" })).toBeInTheDocument()
    expect(confirm).toHaveBeenCalledWith("test-only", "123456")
  })

  it("cannot be turned off while the organization requires it", async () => {
    vi.spyOn(serviceRegistry.twoFactor, "status").mockResolvedValue({ enabled: true, required: true })
    wrap(<TwoFactorPanel />)
    expect(await screen.findByText("Your organization requires it, so it cannot be turned off.")).toBeInTheDocument()
    expect(screen.queryByRole("button", { name: "Turn off two-factor sign-in" })).toBeNull()
  })

  it("the required setup says which field is wrong and clears only that one", async () => {
    vi.spyOn(serviceRegistry.twoFactor, "begin").mockResolvedValue(setup)
    vi.spyOn(serviceRegistry.twoFactor, "confirm").mockRejectedValueOnce(problem("TWO_FACTOR_CODE_INVALID")).mockRejectedValueOnce(problem("PASSWORD_INCORRECT"))
    wrap(<TwoFactorSetupScreen />)
    const password = await screen.findByLabelText("Password")
    const code = screen.getByLabelText("Code from the app")
    const save = screen.getByRole("button", { name: "Save and open the app" })
    fireEvent.change(password, { target: { value: "test-only" } })
    fireEvent.change(code, { target: { value: "000000" } })
    fireEvent.click(save)
    expect(await screen.findByText("The code does not match. Enter the current code from the app.")).toBeInTheDocument()
    expect(password).toHaveValue("test-only")
    expect(code).toHaveValue("")
    fireEvent.change(code, { target: { value: "123456" } })
    fireEvent.click(save)
    expect(await screen.findByText("The password is incorrect.")).toBeInTheDocument()
    expect(password).toHaveValue("")
    expect(code).toHaveValue("123456")
  })
})
