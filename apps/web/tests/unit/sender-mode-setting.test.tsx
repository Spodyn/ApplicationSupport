import { fireEvent, render, screen } from "@testing-library/react"
import { afterEach, describe, expect, it, vi } from "vitest"
import { SenderModeSetting } from "@/components/settings/sender-mode-control"
import { LanguageProvider } from "@/lib/i18n/provider"

const fixture = vi.hoisted(() => ({ planned: "BOT", account: undefined as string | undefined, plan: vi.fn() }))

vi.mock("@/lib/services/queries", () => ({
  useSenderMode: () => ({ data: { mode: "BOT", plannedMode: fixture.planned, version: 1, supportAccountReady: Boolean(fixture.account), accountName: fixture.account } }),
  useSenderModeActions: () => {
    const action = { isPending: false, error: null, reset: vi.fn(), mutate: vi.fn() }
    return { change: action, plan: { ...action, mutate: fixture.plan }, connect: action, disconnect: action }
  },
}))

function show(provider: "SLACK" | "TEAMS") {
  render(<LanguageProvider initialLanguage="pl"><SenderModeSetting provider={provider} integrationId={`${provider}-1`} /></LanguageProvider>)
}

describe("result of connecting the shared support account", () => {
  afterEach(() => window.history.replaceState(null, "", "/"))

  it("tells the administrator that connecting this provider failed", () => {
    window.history.replaceState(null, "", "/settings?tab=integrations&senderMode=TEAMS&integration=TEAMS-1&supportAccount=error&reason=EXCHANGE_FAILED")
    show("TEAMS")
    expect(screen.getByRole("alert")).toHaveTextContent("Nie udało się połączyć konta supportu")
  })

  it("shows nothing for another connection", () => {
    window.history.replaceState(null, "", "/settings?tab=integrations&senderMode=TEAMS&integration=TEAMS-1&supportAccount=error&reason=EXCHANGE_FAILED")
    show("SLACK")
    expect(screen.queryByRole("alert")).toBeNull()
  })
})

describe("the account of one connection", () => {
  afterEach(() => { fixture.account = undefined })

  it("names the account that replies", () => {
    fixture.account = "support@acme.example"
    show("SLACK")
    expect(screen.getByText("Odpowiada konto: support@acme.example")).toBeInTheDocument()
  })
})

describe("choosing the shared account before it is connected", () => {
  afterEach(() => { fixture.planned = "BOT"; fixture.plan.mockReset() })

  it("remembers the choice", () => {
    show("SLACK")
    fireEvent.click(screen.getByRole("radio", { name: "Wspólne konto supportu" }))
    expect(fixture.plan).toHaveBeenCalledWith("SUPPORT_ACCOUNT")
  })

  it("says that the bot still replies until the account is connected", () => {
    fixture.planned = "SUPPORT_ACCOUNT"
    show("TEAMS")
    expect(screen.getByRole("radio", { name: "Wspólne konto supportu" })).toBeChecked()
    expect(screen.getByRole("status")).toHaveTextContent("Do tego czasu odpowiada bot")
  })
})
