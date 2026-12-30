import { describe, expect, it } from "vitest"
import en from "@/lib/i18n/en.json"
import pl from "@/lib/i18n/pl.json"
import { emptyLogFilters, logActionLabel, logActionLabels, logFieldLabels, logTime } from "@/lib/domain/logs"
import { managesSettings } from "@/lib/navigation"
import { createLogRepository, mapLogEntry } from "@/lib/services/api/logs-adapter"

describe("DEC-LOG-VIEWS-001 log views", () => {
  it("shows both values of a change and never a value of a secret", () => {
    const entry = mapLogEntry({ id: "1", occurredAt: "2026-12-30T14:05:12.345Z", action: "GENERAL_SETTINGS_UPDATED", metadataJson: JSON.stringify({
      changes: [{ field: "organizationName", before: "Test", after: "HDInbox" }, { field: "password", hidden: true, after: "must-not-appear" }] }) })
    expect(entry.changes).toEqual([{ field: "organizationName", before: "Test", after: "HDInbox", hidden: false }, { field: "password", hidden: true }])
    expect(logTime(entry.occurredAt)).toBe("2026-12-30 14:05:12 UTC")
  })

  it("reads entries written before the common format and survives broken metadata", () => {
    expect(mapLogEntry({ action: "PERMISSIONS_UPDATED", metadataJson: '{"previousPermissions":["manage_sla"],"newPermissions":["manage_sla","view_audit"]}' }).changes)
      .toEqual([{ field: "permissions", before: "manage_sla", after: "manage_sla, view_audit", hidden: false }])
    expect(mapLogEntry({ action: "X", metadataJson: "{" }).changes).toEqual([])
    expect(logActionLabel("SOMETHING_NEW")).toBe("Something new")
  })

  it("asks for whole UTC days and sends only the filters that are set", async () => {
    const queries: unknown[] = []
    const repository = createLogRepository({ request: async (request: { query?: unknown }) => { queries.push(request.query); return { items: [], nextCursor: null } } } as never)
    await repository.search("app", { ...emptyLogFilters, from: "2026-12-01", to: "2026-12-31", errorsOnly: true })
    expect(queries).toEqual([{ kind: "APP", limit: 50, errorsOnly: true, from: "2026-12-01T00:00:00Z", to: "2027-01-01T00:00:00.000Z" }])
  })

  it("has every label in both languages and opens Settings for someone who only reads logs", () => {
    for (const messages of [pl, en]) {
      const known = Object.assign({}, ...Object.values(messages)) as Record<string, string>
      expect([...Object.values(logActionLabels), ...Object.values(logFieldLabels)].filter((label) => !known[label])).toEqual([])
    }
    expect(managesSettings(["view_audit"])).toBe(true)
  })
})
