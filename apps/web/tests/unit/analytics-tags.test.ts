import { expect, it } from "vitest"
import type { AnalyticsRecord } from "@/lib/domain/analytics"
import { analyticsExportSheets } from "@/components/statistics/export-sheets"
import { buildAnalyticsResult } from "@/lib/services/analytics"

const base: AnalyticsRecord = {
  id: "a", createdAt: "2026-12-20T09:00:00Z", resolvedAt: "2026-12-20T10:00:00Z", customerId: "c", customerName: "Klient",
  platform: "slack", sourceChannel: "support", status: "resolved", workflowStatus: "RESOLVED", statusLabel: "Rozwiązane",
  priority: "medium", tags: ["Awaria"], slaState: "met", firstResponseOutcome: "met", resolutionReason: "resolved",
}
const records: AnalyticsRecord[] = [
  base,
  { ...base, id: "b", resolvedAt: "2026-12-20T12:00:00Z", firstResponseOutcome: "breached" },
  { ...base, id: "c", tags: ["Pytanie"], resolutionReason: "not_applicable" },
  { ...base, id: "d", tags: [] },
  { ...base, id: "spam", status: "ignored", resolutionReason: "spam", tags: [] },
  { ...base, id: "open", status: "verification", workflowStatus: "OPEN", resolvedAt: undefined, tags: [] },
  { ...base, id: "earlier", createdAt: "2026-12-19T09:00:00Z", resolvedAt: "2026-12-19T10:00:00Z", tags: ["Rozliczenia"] },
]
const filters = { dateFrom: "2026-12-20", dateTo: "2026-12-20", comparePrevious: true }

it("counts every resolved Case under exactly one tag, untagged last, and leaves out spam and open Cases", () => {
  const result = buildAnalyticsResult(records, [], filters, "2026-12-20T20:00:00Z")
  expect(result.tagPerformance).toEqual([
    { tag: "Awaria", resolved: 2, share: 0.5, previousResolved: 0, slaPercentage: 0.5, averageResolutionMinutes: 120 },
    { tag: "Pytanie", resolved: 1, share: 0.25, previousResolved: 0, slaPercentage: 1, averageResolutionMinutes: 60 },
    { tag: "Rozliczenia", resolved: 0, share: 0, previousResolved: 1, slaPercentage: null, averageResolutionMinutes: null },
    { tag: undefined, resolved: 1, share: 0.25, previousResolved: 0, slaPercentage: 1, averageResolutionMinutes: 60 },
  ])
  expect(result.tagPerformance.reduce((sum, item) => sum + item.resolved, 0)).toBe(result.kpis.resolved)
  expect(result.options.tags).toEqual(["Awaria", "Pytanie", "Rozliczenia"])
})

it("filters the whole dashboard by tag and exports the tag table", () => {
  const result = buildAnalyticsResult(records, [], { ...filters, comparePrevious: false, tag: "Awaria" }, "2026-12-20T20:00:00Z")
  expect(result.kpis).toMatchObject({ resolved: 2, backlog: 0, averageResolutionMinutes: 120 })
  expect(result.tagPerformance).toHaveLength(1)
  const sheet = analyticsExportSheets(buildAnalyticsResult(records, [], filters, "2026-12-20T20:00:00Z"), (key) => key, (_, name) => name)
    .find((item) => item.name === "Tagi")
  expect(sheet?.rows[0]).toEqual(["Awaria", 2, 0.5, 0, 0.5, 120])
  expect(sheet?.rows.at(-1)?.[0]).toBe("Bez tagu")
})
