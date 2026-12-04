import { render, screen, waitFor } from "@testing-library/react"
import userEvent from "@testing-library/user-event"
import { afterEach, describe, expect, it, vi } from "vitest"
import { LanguageProvider } from "@/lib/i18n/provider"
import { TeamsConversationModeControl } from "@/components/settings/teams-conversation-mode"
import { apiAdministrationSettingsRepository } from "@/lib/services/api/administration-settings-adapter"

describe("Teams conversation mode", () => {
  afterEach(() => vi.unstubAllGlobals())
  for (const language of ["en", "pl"] as const) {
    it(`shows inherited effective mode, consequences and choices in ${language}`, async () => {
      const change = vi.fn()
      const user = userEvent.setup()
      render(<LanguageProvider initialLanguage={language}><TeamsConversationModeControl id="channel" selection="INHERIT" effective="CHANNEL_BASED" pending={false} onChange={change} /></LanguageProvider>)
      const label = language === "en" ? "Conversation mode" : "Tryb konwersacji"
      expect(screen.getByRole("combobox", {name: label})).toHaveTextContent(language === "en" ? "Inherit integration settings" : "Dziedzicz ustawienia integracji")
      expect(screen.getByText(language === "en" ? /One active Case per channel/ : /Jedna aktywna sprawa na kanał/)).toBeVisible()
      screen.getByRole("combobox", {name: label}).focus()
      await user.keyboard("[Space]")
      await user.click(await screen.findByRole("option", {name: language === "en" ? "Thread-based" : "Wątki"}))
      await waitFor(() => expect(change).toHaveBeenCalledWith("THREAD_BASED"))
    })
  }
  it("does not offer inheritance for an integration or changes while saving", () => {
    render(<LanguageProvider initialLanguage="en"><TeamsConversationModeControl id="integration" integration selection="THREAD_BASED" effective="THREAD_BASED" pending onChange={vi.fn()} /></LanguageProvider>)
    expect(screen.getByRole("combobox", {name: "Default conversation mode"})).toBeDisabled()
    expect(screen.getByText(/Each new root post creates/)).toBeVisible()
  })
  it("sends exact revision, stable IDs and explicit inheritance to the protected API", async () => {
    const fetch = vi.fn().mockImplementation(() => Promise.resolve(new Response("{}", {headers:{"content-type":"application/json"}})))
    vi.stubGlobal("fetch",fetch)
    await apiAdministrationSettingsRepository.setTeamsConversationMode({integrationId:"integration",mode:"CHANNEL_BASED",revision:4})
    expect(fetch.mock.calls[0][0]).toBe("/api/v1/admin/integrations/integration/teams-conversation-mode")
    expect(JSON.parse(fetch.mock.calls[0][1].body)).toEqual({mode:"CHANNEL_BASED",revision:4})
    await apiAdministrationSettingsRepository.setTeamsConversationMode({channelId:"channel",mode:"INHERIT",revision:5})
    expect(fetch.mock.calls[1][0]).toBe("/api/v1/admin/channels/channel/teams-conversation-mode")
    expect(JSON.parse(fetch.mock.calls[1][1].body)).toEqual({selection:"INHERIT",revision:5})
  })
})
