import { QueryClient, QueryClientProvider } from "@tanstack/react-query"
import { render, screen, waitFor } from "@testing-library/react"
import { beforeEach, describe, expect, it, vi } from "vitest"
import EntryPage from "@/app/entry/page"
import { MailSettingsPanel } from "@/components/settings/mail-settings-panel"
import { LanguageProvider } from "@/lib/i18n/provider"
import { serviceRegistry } from "@/lib/services/registry"

const router = { replace: vi.fn() }
vi.mock("next/navigation", () => ({ useRouter: () => router }))
const wrap = (node: React.ReactNode) => render(
  <QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>
    <LanguageProvider initialLanguage="en">{node}</LanguageProvider>
  </QueryClientProvider>)

/** DEC-SUPERADMIN-COMPANY-ACCESS-001 */
describe("entering a company", () => {
  beforeEach(() => { vi.restoreAllMocks(); router.replace.mockReset() })

  it("uses the link once and drops it from the address bar", async () => {
    window.history.replaceState(null, "", "/entry#token=test-only-entry-value")
    const enter = vi.spyOn(serviceRegistry.currentUser, "enter").mockResolvedValue({
      id: "u1", fullName: "Owner", email: "superadmin@hdinbox.invalid", role: "superadmin", presence: "online", createdAt: "2026-12-30T00:00:00Z", effectivePermissions: [] })
    wrap(<EntryPage />)
    await waitFor(() => expect(router.replace).toHaveBeenCalledWith("/cases"))
    expect(enter).toHaveBeenCalledExactlyOnceWith("test-only-entry-value")
    expect(window.location.hash).toBe("")
  })

  it("explains a used or missing link", async () => {
    window.history.replaceState(null, "", "/entry")
    const enter = vi.spyOn(serviceRegistry.currentUser, "enter")
    wrap(<EntryPage />)
    expect(await screen.findByRole("alert")).toHaveTextContent("The link has expired or was already used.")
    expect(enter).not.toHaveBeenCalled()
  })
})

/** DEC-SHARED-MAIL-001 */
it("tells a company that its mail is provided and lets it send a test", async () => {
  vi.restoreAllMocks()
  vi.spyOn(serviceRegistry.mail, "getSettings").mockResolvedValue({
    enabled: false, host: "", port: 587, security: "starttls", username: "", passwordConfigured: false, fromAddress: "", fromName: "", replyTo: "", version: 1, provided: true })
  vi.spyOn(serviceRegistry.mail, "listDeliveries").mockResolvedValue([])
  wrap(<MailSettingsPanel />)
  expect(await screen.findByText("Mail provided by HDInbox")).toBeInTheDocument()
  expect(screen.getByRole("button", { name: "Send test" })).toBeEnabled()
})
