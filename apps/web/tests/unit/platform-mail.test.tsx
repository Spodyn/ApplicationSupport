import { QueryClient, QueryClientProvider } from "@tanstack/react-query"
import { fireEvent, render, screen, waitFor } from "@testing-library/react"
import { beforeEach, describe, expect, it, vi } from "vitest"
import { AdministrationSettingsPage } from "@/components/settings/administration-settings-page"
import { PlatformMailPanel } from "@/components/settings/mail-settings-panel"
import type { MailSettings } from "@/lib/domain/mail"
import { PLATFORM_OPERATOR } from "@/lib/domain/platform"
import { LanguageProvider } from "@/lib/i18n/provider"
import { serviceRegistry } from "@/lib/services/registry"

const settings: MailSettings = {
  enabled: false, host: "", port: 587, security: "starttls", username: "", passwordConfigured: false, fromAddress: "", fromName: "", replyTo: "", version: 1,
}
const wrap = (node: React.ReactNode) => render(
  <QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>
    <LanguageProvider initialLanguage="en">{node}</LanguageProvider>
  </QueryClientProvider>)

/** DEC-PLATFORM-MAIL-001 */
describe("superadmin mail", () => {
  beforeEach(() => {
    vi.restoreAllMocks()
    vi.spyOn(serviceRegistry.mail, "getPlatformSettings").mockResolvedValue(settings)
    vi.spyOn(serviceRegistry.administrationSettings, "get").mockReturnValue(new Promise(() => {}))
  })

  it("shows the tab only to a superadmin", async () => {
    const administrator = wrap(<AdministrationSettingsPage permissions={["manage_users"]} />)
    expect(screen.getByRole("tab", { name: "System mail" })).toBeTruthy()
    expect(screen.queryByRole("tab", { name: "Superadmin mail" })).toBeNull()
    administrator.unmount()
    wrap(<AdministrationSettingsPage permissions={["manage_users", PLATFORM_OPERATOR]} />)
    expect(await screen.findByRole("tab", { name: "Superadmin mail" })).toBeTruthy()
  })

  it("saves through the superadmin endpoint only after a fresh code", async () => {
    const save = vi.spyOn(serviceRegistry.mail, "savePlatformSettings").mockResolvedValue({ ...settings, version: 2 })
    const company = vi.spyOn(serviceRegistry.mail, "saveSettings")
    wrap(<PlatformMailPanel />)
    fireEvent.click(await screen.findByRole("radio", { name: "Resend" }))
    fireEvent.click(screen.getByRole("button", { name: /^Save/ }))
    expect(save).not.toHaveBeenCalled()
    fireEvent.change(await screen.findByLabelText("Your code from the app"), { target: { value: "123456" } })
    const confirm = screen.getAllByRole("button", { name: "Save" }).at(-1)!
    fireEvent.click(confirm)
    await waitFor(() => expect(save).toHaveBeenCalledWith(expect.objectContaining({ host: "smtp.resend.com", username: "resend", port: 587 }), "123456"))
    expect(company).not.toHaveBeenCalled()
  })
})
