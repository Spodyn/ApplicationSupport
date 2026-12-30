import { render, screen } from "@testing-library/react"
import { describe, expect, it, vi } from "vitest"
import { CaseDetails } from "@/components/cases/case-details"
import type { CasePresentation, SlaTone } from "@/components/cases/case-presentation"
import { LanguageProvider } from "@/lib/i18n/provider"
import type { InboxCase } from "@/lib/domain/inbox"

vi.mock("@/components/cases/customer-context", () => ({ CustomerContext: () => null }))

function renderDetails(slaTone: SlaTone) {
  const item = { id: "c", sla: "SLA", slaTone, terminal: false, unassigned: true, owner: "" } as unknown as CasePresentation
  const record = {
    id: "c", platform: "slack", createdAt: "2026-12-24T10:31:25Z", sla: { state: slaTone, previouslyBreached: true },
    ignoreVotes: { current: 0, required: 2, voters: [] }, customer: {}, channel: {},
  } as unknown as InboxCase
  const activity = { isPending: false, isError: false } as unknown as Parameters<typeof CaseDetails>[0]["activity"]
  render(<LanguageProvider initialLanguage="pl"><CaseDetails item={item} record={record} activity={activity} items={[]} /></LanguageProvider>)
}

describe("missed SLA note in Case details", () => {
  it("does not promise a new deadline while the missed one is still the current one", () => {
    renderDetails("breached")
    expect(screen.queryByText(/obowiązuje nowy termin/)).toBeNull()
  })

  it("explains an earlier breach once a newer deadline is running", () => {
    renderDetails("ok")
    expect(screen.getByText(/obowiązuje nowy termin/)).toBeTruthy()
  })
})
