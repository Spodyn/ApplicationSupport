import { render, screen } from "@testing-library/react"
import { describe, expect, it, vi } from "vitest"
import { IntegrationResyncPanel } from "@/components/settings/integration-resync-panel"
import { LanguageProvider } from "@/lib/i18n/provider"

const fixture = vi.hoisted(() => ({ code: "TEAMS_HISTORY_BOT_ROUTE_MISSING" }))
vi.mock("@/lib/services/queries", () => ({
  useIntegrationResync: () => ({ data: {settings: {enabled: true, automatic: false, intervalMinutes: 30, lookbackMinutes: 60},
    runs: [{id: "run", source: "manual", until: "2026-11-19T12:00:00Z", channels: [{channelId: "channel", channelName: "support-test",
      status: "INCOMPLETE", added: 0, scanned: 1, pending: 0, errorCode: fixture.code}]}]} }),
  useIntegrationResyncActions: () => ({save: {isPending: false}, start: {isPending: false}}),
}))

describe("Teams history diagnostics", () => {
  for (const language of ["en", "pl"] as const) {
    it.each([
      ["TEAMS_HISTORY_BOT_ROUTE_MISSING", language === "en" ? /authenticated bot route.*public callback.*run resync again/ : /uwierzytelnionej trasy bota.*publiczny callback.*resync ponownie/],
      ["TEAMS_BOT_NOT_INSTALLED", language === "en" ? /removed from the selected Teams team.*Reinstall.*RSC/ : /usunięty z wybranego zespołu Teams.*Zainstaluj ponownie.*RSC/],
      ["TEAMS_TEAM_NOT_SELECTED", language === "en" ? /selected Teams team.*refresh the channel list/ : /wybranego zespołu Teams.*odśwież listę kanałów/],
    ])("explains %s and the recovery action in " + language, (code, message) => {
      fixture.code = String(code)
      render(<LanguageProvider initialLanguage={language}><IntegrationResyncPanel id="integration" disabled={false} /></LanguageProvider>)
      expect(screen.getByText(message)).toHaveTextContent(String(code))
    })
  }
})
