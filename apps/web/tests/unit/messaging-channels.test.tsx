import { fireEvent, render, screen } from "@testing-library/react"
import { useState } from "react"
import { QueryClient, QueryClientProvider } from "@tanstack/react-query"
import { describe, expect, it, vi } from "vitest"
import type { ApiTransport, ApiTransportRequest } from "@usi/api-client/generated"
import { Composer } from "@/components/cases/composer"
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
    })
    const number = await channels.updateWhatsAppNumber("i1", { displayName: " Infolinia ", phoneNumberId: "106540352242922", defaultCustomerId: "c1", accessToken: "", appSecret: "  " })
    expect(requests[0]).toMatchObject({ method: "PUT", body: { displayName: "Infolinia", accessToken: null, appSecret: null, defaultCustomerId: "c1" } })
    expect(number).toMatchObject({ status: "enabled", webhookUrl: expect.stringContaining("/whatsapp/i1"), verifyToken: "verify" })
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
