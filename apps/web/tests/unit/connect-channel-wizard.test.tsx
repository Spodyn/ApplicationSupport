import { fireEvent, render, screen, waitFor, within } from "@testing-library/react"
import { beforeEach, describe, expect, it, vi } from "vitest"
import { ConnectChannelWizard, teamsScript } from "@/components/settings/connect-channel-wizard"
import { EmailMailboxDialog } from "@/components/settings/email-mailbox-dialog"
import { LanguageProvider } from "@/lib/i18n/provider"
import type { ManagedIntegration } from "@/lib/domain/administration"

const fixture = vi.hoisted(() => ({
  oauthReady: true,
  start: vi.fn(),
  detect: vi.fn(),
}))

vi.mock("@/lib/services/queries", () => ({
  useSlackInstallation: () => ({ data: { manifest: "{\"display_information\":{}}", createAppUrl: "https://api.slack.com/apps?new_app=1&manifest_json=%7B%7D",
    redirectUrl: "https://usi.example.test/api/v1/admin/integrations/slack/oauth/callback", eventsUrl: "https://usi.example.test/api/v1/providers/slack/events",
    oauthReady: fixture.oauthReady }, isError: false }),
  useStartSlackOAuth: () => ({ isPending: false, mutateAsync: fixture.start }),
  useEmailMailbox: () => ({ data: undefined, isError: false }),
  useEmailMailboxActions: () => ({ create: { isPending: false, mutateAsync: vi.fn() }, update: { isPending: false, mutateAsync: vi.fn() } }),
  useEmailProviderDetection: () => ({ isPending: false, mutateAsync: fixture.detect }),
}))

const teams: ManagedIntegration = { id: "t1", platform: "teams", displayName: "Teams", status: "enabled", health: "healthy", workspace: "Acme", workspaceId: "x", hasSecretReference: true }

function wizard(overrides: Partial<Parameters<typeof ConnectChannelWizard>[0]> = {}) {
  const handlers = { onSlackManual: vi.fn(), onTeams: vi.fn(), onTelegram: vi.fn(), onEmail: vi.fn(), onWhatsApp: vi.fn(), onDiscord: vi.fn(), onOpenChange: vi.fn() }
  render(<LanguageProvider initialLanguage="pl"><ConnectChannelWizard open integrations={[]} telegramAvailable
    runtime={[{ platform: "teams", callbackUrl: "https://usi.example.test/api/v1/provider-callbacks/teams", botConfigured: true, clientId: "33333333-3333-4333-8333-333333333333", packageUrl: "/api/v1/admin/integrations/teams/package" }]}
    {...handlers} {...overrides} /></LanguageProvider>)
  return handlers
}

describe("Dodaj kanał komunikacji", () => {
  beforeEach(() => {
    fixture.oauthReady = true
    fixture.start.mockReset()
    fixture.detect.mockReset()
    document.documentElement.lang = "pl"
  })

  it("offers every platform from one entry point and explains why one is unavailable", () => {
    wizard({ integrations: [teams], telegramAvailable: false })
    const dialog = screen.getByRole("dialog", { name: "Dodaj kanał komunikacji" })
    expect(within(dialog).getByRole("button", { name: /^Slack/ })).toBeEnabled()
    expect(within(dialog).getByRole("button", { name: /^Microsoft Teams/ })).toBeDisabled()
    expect(dialog).toHaveTextContent("Ta instancja ma już połączony zespół Teams.")
    expect(within(dialog).getByRole("button", { name: /^Telegram/ })).toBeDisabled()
    expect(within(dialog).getByRole("button", { name: /^E-mail|^Poczta/ })).toBeEnabled()
  })

  it("installs Slack from the manifest and starts OAuth only when the server is ready", async () => {
    fixture.start.mockResolvedValue("https://slack.com/oauth/v2/authorize?client_id=1")
    const assign = vi.fn()
    Object.defineProperty(window, "location", { configurable: true, value: { ...window.location, assign } })
    wizard()
    fireEvent.click(screen.getByRole("button", { name: /^Slack/ }))
    expect(screen.getByRole("link", { name: "Utwórz aplikację Slack" })).toHaveAttribute("href", expect.stringContaining("api.slack.com/apps?new_app=1"))
    fireEvent.click(screen.getByRole("button", { name: "Dodaj do Slacka" }))
    await waitFor(() => expect(assign).toHaveBeenCalledWith("https://slack.com/oauth/v2/authorize?client_id=1"))
  })

  it("keeps Add to Slack disabled and says why when the server has no client secret", () => {
    fixture.oauthReady = false
    wizard()
    fireEvent.click(screen.getByRole("button", { name: /^Slack/ }))
    expect(screen.getByRole("button", { name: "Dodaj do Slacka" })).toBeDisabled()
    expect(screen.getByRole("status")).toHaveTextContent("Serwer nie ma jeszcze Client ID lub Client Secret")
  })

  it("guides Teams through Azure Bot, the package and admin consent before choosing the team", () => {
    const handlers = wizard()
    fireEvent.click(screen.getByRole("button", { name: /^Microsoft Teams/ }))
    expect(screen.getByRole("textbox", { name: "Adres odbioru" })).toHaveValue("https://usi.example.test/api/v1/provider-callbacks/teams")
    expect(screen.getByRole("link", { name: "Pobierz pakiet Teams (.zip)" })).toHaveAttribute("href", "/api/v1/admin/integrations/teams/package")
    expect(screen.getByRole("link", { name: "Otwórz zgodę administratora" })).toHaveAttribute("href",
      "https://login.microsoftonline.com/organizations/adminconsent?client_id=33333333-3333-4333-8333-333333333333")
    fireEvent.click(screen.getByRole("button", { name: "Dalej: wybierz zespół i klienta" }))
    expect(handlers.onTeams).toHaveBeenCalled()
  })

  it("generates an az script with the instance callback and no secret value", () => {
    const script = teamsScript("https://usi.example.test/api/v1/provider-callbacks/teams")
    expect(script).toContain("--endpoint \"https://usi.example.test/api/v1/provider-callbacks/teams\"")
    expect(script).toContain("az bot msteams create")
    expect(script).not.toMatch(/password\s*=|secret\s*=/i)
  })

  it("reminds about Telegram privacy before asking for the application details", () => {
    const handlers = wizard()
    fireEvent.click(screen.getByRole("button", { name: /^Telegram/ }))
    expect(screen.getByRole("note")).toHaveTextContent("Użyj osobnego numeru tylko do wsparcia")
    fireEvent.click(screen.getByRole("button", { name: "Dalej: dane aplikacji Telegram" }))
    expect(handlers.onTelegram).toHaveBeenCalled()
  })

  it("states the WhatsApp 24-hour rule before handing over to the number form", () => {
    const handlers = wizard()
    fireEvent.click(screen.getByRole("button", { name: /^WhatsApp/ }))
    expect(document.querySelector("[data-wizard-steps='whatsapp']")).toHaveTextContent("tylko w ciągu 24 godzin")
    fireEvent.click(screen.getByRole("button", { name: "Dalej: dane numeru WhatsApp" }))
    expect(handlers.onWhatsApp).toHaveBeenCalled()
  })

  it("asks for the Message Content intent before handing over to the Discord bot form", () => {
    const handlers = wizard()
    fireEvent.click(screen.getByRole("button", { name: /^Discord/ }))
    expect(document.querySelector("[data-wizard-steps='discord']")).toHaveTextContent("Message Content Intent")
    fireEvent.click(screen.getByRole("button", { name: "Dalej: dane bota Discord" }))
    expect(handlers.onDiscord).toHaveBeenCalled()
  })
})

describe("E-mail mailbox provider detection", () => {
  beforeEach(() => { fixture.detect.mockReset(); document.documentElement.lang = "pl" })

  it("applies the server-detected preset and shows its app-password instruction", async () => {
    fixture.detect.mockResolvedValue("wp")
    render(<LanguageProvider initialLanguage="pl"><EmailMailboxDialog customers={[{ id: "c1", name: "Acme", active: true }] as never} close={vi.fn()} /></LanguageProvider>)
    const address = screen.getByLabelText("Adres skrzynki")
    fireEvent.change(address, { target: { value: "pomoc@wp.pl" } })
    fireEvent.blur(address)
    await waitFor(() => expect(fixture.detect).toHaveBeenCalledWith("pomoc@wp.pl"))
    expect(await screen.findByText(/W ustawieniach Poczty WP włącz dostęp przez IMAP i SMTP/)).toBeInTheDocument()
    expect(screen.getByDisplayValue("imap.wp.pl")).toBeInTheDocument()
  })

  it("explains that Microsoft-hosted mailboxes need OAuth instead of guessing a server", async () => {
    fixture.detect.mockResolvedValue("microsoft")
    render(<LanguageProvider initialLanguage="pl"><EmailMailboxDialog customers={[{ id: "c1", name: "Acme", active: true }] as never} close={vi.fn()} /></LanguageProvider>)
    const address = screen.getByLabelText("Adres skrzynki")
    fireEvent.change(address, { target: { value: "help@contoso.example" } })
    fireEvent.blur(address)
    expect(await screen.findByText("Microsoft 365 i Outlook.com")).toBeInTheDocument()
  })
})
