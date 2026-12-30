import { fireEvent, render, screen, waitFor } from "@testing-library/react"
import { beforeEach, describe, expect, it, vi } from "vitest"
import { TeamsPersonalDialog } from "@/components/settings/teams-personal-dialog"
import type { TeamsPersonalAccount } from "@/lib/domain/messaging-channels"
import { LanguageProvider } from "@/lib/i18n/provider"

const fixture = vi.hoisted(() => ({ account: undefined as unknown, create: vi.fn(), login: vi.fn(), logout: vi.fn() }))
vi.mock("@/lib/services/queries", () => ({
  useTeamsPersonalAccount: (id?: string) => ({ data: id ? fixture.account : undefined, isError: false }),
  useTeamsPersonalActions: () => ({
    create: { isPending: false, mutateAsync: fixture.create }, update: { isPending: false, mutateAsync: vi.fn() },
    login: { isPending: false, mutateAsync: fixture.login }, logout: { isPending: false, mutateAsync: fixture.logout },
    refreshChats: { isPending: false, mutateAsync: vi.fn() },
  }),
}))

const account: TeamsPersonalAccount = { integrationId: "i1", displayName: "Teams testowe", status: "enabled", defaultCustomerId: "c1", available: true, state: "SIGNED_OUT" }
const customers = [{ id: "c1", name: "Klient", active: true }]

function dialog(integrationId?: string) {
  render(<LanguageProvider initialLanguage="pl"><TeamsPersonalDialog integrationId={integrationId} customers={customers} close={vi.fn()} /></LanguageProvider>)
}

describe("prywatne konto Teams (DEC-TEAMS-PERSONAL-001)", () => {
  beforeEach(() => {
    vi.clearAllMocks()
    fixture.account = account
    fixture.create.mockResolvedValue(account)
    fixture.login.mockResolvedValue(account)
  })

  it("adds an account only after the unofficial connection is acknowledged, then offers sign-in", async () => {
    dialog()
    const next = screen.getByRole("button", { name: "Dalej: logowanie" })
    expect(next).toBeDisabled()
    fireEvent.click(screen.getByRole("checkbox"))
    fireEvent.click(next)
    await waitFor(() => expect(fixture.create).toHaveBeenCalledWith({ displayName: "", defaultCustomerId: "c1", unofficialAcknowledged: true }))
    fireEvent.click(await screen.findByRole("button", { name: "Zaloguj konto" }))
    await waitFor(() => expect(fixture.login).toHaveBeenCalledWith("i1"))
  })

  it("shows the one-time code with Microsoft's page and never asks for a password", () => {
    fixture.account = { ...account, state: "WAIT_CODE", loginCode: "ABCD1234", loginUrl: "https://www.microsoft.com/link" }
    dialog("i1")
    expect(screen.getByText("ABCD1234")).toBeInTheDocument()
    expect(document.querySelector("a[href='https://www.microsoft.com/link']")).not.toBeNull()
    expect(document.querySelector("input[type='password']")).toBeNull()
  })

  it("explains an ended session and a missing bridge program", () => {
    fixture.account = { ...account, available: false, state: "UNAVAILABLE", lastErrorCode: "TEAMS_PERSONAL_SESSION_EXPIRED" }
    dialog("i1")
    expect(screen.getByText(/Microsoft zakończył sesję/)).toBeInTheDocument()
    expect(screen.getByText(/nie zainstalowano programu/)).toBeInTheDocument()
    expect(screen.queryByRole("button", { name: "Zaloguj konto" })).toBeNull()
  })
})
