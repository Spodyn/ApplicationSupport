import { QueryClient, QueryClientProvider } from "@tanstack/react-query"
import { fireEvent, render, screen, waitFor } from "@testing-library/react"
import { beforeEach, describe, expect, it, vi } from "vitest"
import { AiLimit } from "@/components/settings/ai-limit"
import type { AiAdminSettings } from "@/lib/domain/ai"
import { LanguageProvider } from "@/lib/i18n/provider"
import { serviceRegistry } from "@/lib/services/registry"

const settings: AiAdminSettings = {
  aiEnabled: true, translationEnabled: false, translationMonthlyLimit: 500_000, topics: [], version: 1, aiConfigured: true, aiQuotaExhausted: false,
  translationConfigured: false, translationUsedThisMonth: 0, translationWarning: false, tagOnClose: false, aiLimitCents: 300, aiCostMicroUsd: 2_500_000, aiRequestsThisMonth: 42,
}
const show = (owner: boolean, change: Partial<AiAdminSettings> = {}) => render(
  <QueryClientProvider client={new QueryClient()}><LanguageProvider initialLanguage="en"><AiLimit owner={owner} settings={{ ...settings, ...change }} /></LanguageProvider></QueryClientProvider>)

beforeEach(() => { vi.restoreAllMocks() })

describe("monthly AI limit (DEC-AI-LIMIT-001)", () => {
  it("shows an administrator the cost but no way to change the limit", () => {
    show(false)
    expect(screen.getByRole("progressbar", { name: "AI limit usage" })).toHaveAttribute("aria-valuenow", "83")
    expect(screen.getByText("More than 80% of the monthly AI limit has been used.")).toBeInTheDocument()
    expect(screen.queryByRole("textbox")).toBeNull()
  })

  it("lets the owner save a different valid amount", async () => {
    const save = vi.spyOn(serviceRegistry.ai, "saveOwnLimit").mockResolvedValue()
    show(true)
    const button = screen.getByRole("button", { name: "Save limit" })
    expect(button).toBeDisabled()
    fireEvent.change(screen.getByRole("textbox"), { target: { value: "5" } })
    fireEvent.click(button)
    await waitFor(() => expect(save).toHaveBeenCalledWith(500))
  })

  it("explains a limit of zero", () => {
    show(false, { aiLimitCents: 0, aiCostMicroUsd: 0 })
    expect(screen.getByText("AI is off for this company (limit 0 USD).")).toBeInTheDocument()
  })
})
