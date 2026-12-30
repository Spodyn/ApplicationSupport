import { fireEvent, render, screen } from "@testing-library/react"
import { useState } from "react"
import { QueryClient, QueryClientProvider } from "@tanstack/react-query"
import { describe, expect, it, vi } from "vitest"
import type { ApiTransport, ApiTransportRequest } from "@usi/api-client/generated"
import { Composer } from "@/components/cases/composer"
import { SenderModeControl } from "@/components/settings/sender-mode-control"
import { LanguageProvider } from "@/lib/i18n/provider"
import {
  acceptsAttachments, discordInstallUrl, isDiscordId, isPhoneNumberId, replyLengthLimit, whatsappWindowClosed,
} from "@/lib/domain/messaging-channels"
import { createMessagingChannelRepository } from "@/lib/services/api/messaging-channels-adapter"

describe("WhatsApp and Discord channel rules (DEC-WHATSAPP-CHANNEL-001, DEC-DISCORD-CHANNEL-001)", () => {
  it("accepts only the numeric identifiers the providers issue", () => {
    expect(isPhoneNumberId("106540352242922")).toBe(true)
    expect(isPhoneNumberId("+48 555 000 111")).toBe(false)
    expect(isDiscordId("123456789012345678")).toBe(true)
    expect(isDiscordId("1234")).toBe(false)
  })

  it("builds the bot invite with the minimal permissions and pins the chosen server", () => {
    expect(discordInstallUrl("", "123456789012345678")).toBeUndefined()
    const url = new URL(discordInstallUrl("223456789012345678", "123456789012345678")!)
    expect(url.origin + url.pathname).toBe("https://discord.com/oauth2/authorize")
    expect(url.searchParams.get("client_id")).toBe("223456789012345678")
    expect(url.searchParams.get("scope")).toBe("bot")
    expect(url.searchParams.get("permissions")).toBe("274877975552")
    expect(url.searchParams.get("guild_id")).toBe("123456789012345678")
  })

  it("keeps replies text-only within the provider limit", () => {
    expect(acceptsAttachments("whatsapp")).toBe(false)
    expect(acceptsAttachments("discord")).toBe(false)
    expect(acceptsAttachments("teams_personal")).toBe(true)
    expect(replyLengthLimit("teams_personal")).toBe(20000)
    expect(acceptsAttachments("slack")).toBe(true)
    expect(replyLengthLimit("whatsapp")).toBe(4096)
    expect(replyLengthLimit("discord")).toBe(2000)
    expect(replyLengthLimit("teams")).toBeUndefined()
  })

  it("closes the WhatsApp window 24 hours after the customer's last message and never for other channels", () => {
    const now = Date.parse("2026-12-04T12:00:00Z")
    expect(whatsappWindowClosed("whatsapp", "2026-12-04T12:30:00Z", now)).toBe(false)
    expect(whatsappWindowClosed("whatsapp", "2026-12-04T11:59:59Z", now)).toBe(true)
    expect(whatsappWindowClosed("whatsapp", undefined, now)).toBe(true)
    expect(whatsappWindowClosed("discord", undefined, now)).toBe(false)
  })
})

describe("messaging channel API adapter", () => {
  function repository(response: unknown) {
    const requests: ApiTransportRequest[] = []
    const transport: ApiTransport = { async request<T>(request: ApiTransportRequest) { requests.push(request); return response as T } }
    return { requests, channels: createMessagingChannelRepository(transport) }
  }

  it("sends a WhatsApp secret only when one was typed and maps the webhook details", async () => {
    const { requests, channels } = repository({
      integrationId: "i1", displayName: "Infolinia", status: "ENABLED", phoneNumberId: "106540352242922", displayPhoneNumber: "+48 555 000 111",
      defaultCustomerId: "c1", accessTokenConfigured: true, appSecretConfigured: true,
      webhookUrl: "https://usi.example.test/api/v1/provider-callbacks/whatsapp/i1", verifyToken: "verify", connectedAt: "2026-12-04T10:00:00Z",
      businessAccountId: "9988776655", webhookRegistered: true,
    })
    const number = await channels.updateWhatsAppNumber("i1", { displayName: " Infolinia ", phoneNumberId: "106540352242922", defaultCustomerId: "c1", accessToken: "", appSecret: "  ", businessAccountId: "9988776655", registrationPin: "" })
    expect(requests[0]).toMatchObject({ method: "PUT", body: { displayName: "Infolinia", accessToken: null, appSecret: null, defaultCustomerId: "c1", businessAccountId: "9988776655", registrationPin: null } })
    expect(number).toMatchObject({ status: "enabled", webhookUrl: expect.stringContaining("/whatsapp/i1"), verifyToken: "verify", webhookRegistered: true })
  })

  it("shows a personal Teams sign-in link only when it is Microsoft's own page", async () => {
    const view = { integrationId: "i3", displayName: "Teams", status: "ENABLED", defaultCustomerId: "c1", available: true, state: "WAIT_CODE",
      accountName: null, loginCode: "ABCD1234", loginUrl: "https://www.microsoft.com/link", lastErrorCode: null }
    expect(await repository(view).channels.getTeamsPersonalAccount("i3")).toMatchObject({ status: "enabled", loginCode: "ABCD1234",
      loginUrl: "https://www.microsoft.com/link", accountName: undefined })
    expect((await repository({ ...view, loginUrl: "https://microsoft.com.example.test/" }).channels.getTeamsPersonalAccount("i3")).loginUrl).toBeUndefined()
  })

  it("maps the Discord gateway state and the discovered channel count", async () => {
    const { channels } = repository({
      integrationId: "i2", displayName: "Społeczność", status: "ENABLED", applicationId: "223456789012345678", guildId: "123456789012345678",
      guildName: null, defaultCustomerId: "c1", botTokenConfigured: true, installUrl: "https://discord.com/oauth2/authorize?client_id=1",
      gatewayConnectedAt: null, lastErrorCode: "DISCORD_MESSAGE_CONTENT_INTENT_DISABLED",
    })
    expect(await channels.getDiscordServer("i2")).toMatchObject({ status: "enabled", guildName: undefined, gatewayConnectedAt: undefined,
      lastErrorCode: "DISCORD_MESSAGE_CONTENT_INTENT_DISABLED" })
    const refresh = repository({ discoveredChannels: 3 })
    expect(await refresh.channels.refreshDiscordChannels("i2")).toBe(3)
    expect(refresh.requests[0]).toMatchObject({ method: "POST" })
  })
})

describe("composer for text-only providers", () => {
  function Harness({ initial = "", canReply = true, ...props }: { initial?: string; canReply?: boolean } & Partial<Parameters<typeof Composer>[0]>) {
    const [draft, setDraft] = useState(initial)
    return (
      <QueryClientProvider client={new QueryClient()}><LanguageProvider initialLanguage="pl">
        <Composer noteMode={false} draft={draft} noteDraft="" files={[]} canReply={canReply} canNote submitting={false} hasContent={Boolean(draft.trim())}
          error={null} replyTarget="Odpowiedź w WhatsApp" onModeChange={vi.fn()} onDraftChange={setDraft} onNoteChange={vi.fn()}
          onAddFiles={vi.fn()} onRemoveFile={vi.fn()} onSend={vi.fn()} {...props} />
      </LanguageProvider></QueryClientProvider>
    )
  }

  it("explains the closed WhatsApp window instead of asking the agent to claim the case", () => {
    render(<Harness canReply={false} replyUnavailable="Okno odpowiedzi zamknięte, możesz odpisać, gdy klient napisze ponownie" attachmentsAllowed={false} />)
    expect(screen.getByRole("status")).toHaveTextContent("Okno odpowiedzi zamknięte, możesz odpisać, gdy klient napisze ponownie")
    expect(screen.getByRole("textbox", { name: "Treść odpowiedzi" })).toBeDisabled()
    expect(screen.getByRole("textbox", { name: "Treść odpowiedzi" })).toHaveAttribute("placeholder", "Odpowiedź niedostępna")
    expect(screen.queryByText("Dodaj pliki")).not.toBeInTheDocument()
  })

  it("counts toward the provider limit and refuses an over-long reply", () => {
    const onSend = vi.fn()
    render(<Harness initial={"a".repeat(1900)} replyLimit={2000} onSend={onSend} />)
    expect(document.querySelector("[data-reply-length]")).toHaveTextContent("1900 / 2000")
    const send = screen.getByRole("button", { name: "Wyślij" })
    expect(send).toBeEnabled()
    fireEvent.change(screen.getByRole("textbox", { name: "Treść odpowiedzi" }), { target: { value: "a".repeat(2001) } })
    expect(send).toBeDisabled()
    fireEvent.keyDown(screen.getByRole("textbox", { name: "Treść odpowiedzi" }), { key: "Enter" })
    expect(onSend).not.toHaveBeenCalled()
  })
})

describe("sender mode control (DEC-SENDER-MODE-001)", () => {
  function renderControl(props: Partial<Parameters<typeof SenderModeControl>[0]> = {}) {
    const actions = { onModeChange: vi.fn(), onConnect: vi.fn(), onDisconnect: vi.fn() }
    render(
      <LanguageProvider initialLanguage="pl">
        <SenderModeControl provider="SLACK" mode="BOT" supportAccountReady={false} canManage pending={false} {...actions} {...props} />
      </LanguageProvider>,
    )
    return actions
  }
  const bot = () => screen.getByRole("radio", { name: "Bot" })
  const supportAccount = () => screen.getByRole("radio", { name: "Wspólne konto supportu" })

  it.each([["SLACK", "Tryb nadawcy Slack"], ["TEAMS", "Tryb nadawcy Teams"]] as const)(
    "shows one %s control with Bot selected and no channel fields", (provider, label) => {
      renderControl({ provider })
      expect(screen.getByRole("radiogroup", { name: label })).toBeInTheDocument()
      expect(screen.getAllByRole("radio")).toHaveLength(2)
      expect(bot()).toBeChecked()
      expect(screen.queryByRole("textbox")).not.toBeInTheDocument()
      expect(screen.queryByRole("combobox")).not.toBeInTheDocument()
      expect(screen.queryByRole("checkbox")).not.toBeInTheDocument()
    })

  it("offers connecting and an early choice while the support account is not authorized", () => {
    const actions = renderControl()
    expect(screen.getByText("Brak autoryzacji")).toBeInTheDocument()
    expect(supportAccount()).toBeEnabled()
    expect(screen.queryByRole("button", { name: "Ponów" })).not.toBeInTheDocument()
    expect(screen.queryByRole("button", { name: "Odłącz" })).not.toBeInTheDocument()
    fireEvent.click(screen.getByRole("button", { name: "Połącz" }))
    expect(actions.onConnect).toHaveBeenCalledTimes(1)
    expect(actions.onModeChange).not.toHaveBeenCalled()
  })

  it("names the authorized account and changes the mode only on an explicit choice", () => {
    const actions = renderControl({ supportAccountReady: true, accountName: "Support Syntetyczny" })
    expect(screen.getByText("Autoryzowano")).toBeInTheDocument()
    expect(screen.getByText("Odpowiada konto: Support Syntetyczny")).toBeInTheDocument()
    expect(bot()).toBeChecked()
    expect(actions.onModeChange).not.toHaveBeenCalled()
    fireEvent.click(supportAccount())
    expect(actions.onModeChange).toHaveBeenCalledExactlyOnceWith("SUPPORT_ACCOUNT")
  })

  it("renews and disconnects the account without changing the mode", () => {
    const actions = renderControl({ mode: "SUPPORT_ACCOUNT", supportAccountReady: true })
    expect(screen.queryByRole("button", { name: "Połącz" })).not.toBeInTheDocument()
    fireEvent.click(screen.getByRole("button", { name: "Ponów" }))
    fireEvent.click(screen.getByRole("button", { name: "Odłącz" }))
    expect(actions.onConnect).toHaveBeenCalledTimes(1)
    expect(actions.onDisconnect).toHaveBeenCalledTimes(1)
    expect(actions.onModeChange).not.toHaveBeenCalled()
  })

  it("keeps a lost account on SUPPORT_ACCOUNT and lets the admin choose Bot", () => {
    const actions = renderControl({ mode: "SUPPORT_ACCOUNT" })
    expect(supportAccount()).toBeChecked()
    expect(screen.getByText("Brak autoryzacji")).toBeInTheDocument()
    expect(actions.onModeChange).not.toHaveBeenCalled()
    fireEvent.click(bot())
    expect(actions.onModeChange).toHaveBeenCalledExactlyOnceWith("BOT")
  })

  it("forbids every action without the integration permission", () => {
    const actions = renderControl({ canManage: false, supportAccountReady: true })
    for (const control of [bot(), supportAccount()]) expect(control).toBeDisabled()
    for (const name of ["Ponów", "Odłącz"]) expect(screen.getByRole("button", { name })).toBeDisabled()
    fireEvent.click(supportAccount())
    fireEvent.click(screen.getByRole("button", { name: "Odłącz" }))
    expect(actions.onModeChange).not.toHaveBeenCalled()
    expect(actions.onDisconnect).not.toHaveBeenCalled()
  })

  it("reports a version conflict and keeps the stored mode", () => {
    const conflict = "Tryb nadawcy zmienił się w międzyczasie. Odśwież i spróbuj ponownie."
    renderControl({ supportAccountReady: true, error: conflict })
    expect(screen.getByRole("alert")).toHaveTextContent(conflict)
    expect(bot()).toBeChecked()
    expect(supportAccount()).not.toBeChecked()
  })
})
