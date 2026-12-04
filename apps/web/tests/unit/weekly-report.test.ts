import { describe, expect, it, vi } from "vitest"
import { weeklyReportReachesNobody } from "@/lib/domain/mail"
import { createMailRepository } from "@/lib/services/api/mail-adapter"

describe("weekly report e-mail rule (DEC-WEEKLY-REPORT-001)", () => {
  it("warns only when the report would go to nobody", () => {
    expect(weeklyReportReachesNobody({ types: ["weekly_report"], recipients: [{ type: "case_owner" }] })).toBe(true)
    expect(weeklyReportReachesNobody({ types: ["weekly_report", "sla_breached"], recipients: [{ type: "case_owner" }] })).toBe(true)
    expect(weeklyReportReachesNobody({ types: ["weekly_report"], recipients: [{ type: "case_owner" }, { type: "admins" }] })).toBe(false)
    expect(weeklyReportReachesNobody({ types: ["weekly_report"], recipients: [{ type: "address", value: "ops@example.test" }] })).toBe(false)
    expect(weeklyReportReachesNobody({ types: ["sla_breached"], recipients: [{ type: "case_owner" }] })).toBe(false)
    expect(weeklyReportReachesNobody({ types: ["weekly_report"], recipients: [] })).toBe(false)
  })

  it("round-trips the weekly_report event and delivery template through the mail API", async () => {
    const request = vi.fn(async ({ method, path }: { method: string; path: string }) => {
      if (method === "PUT") return [{ id: "r1", name: "Monday", enabled: true, eventTypes: ["weekly_report"], severityFilters: [],
        recipients: [{ type: "ADMINS" }] }]
      if (path.endsWith("/deliveries")) return [{ id: "d1", category: "NOTIFICATION", template: "WEEKLY_REPORT", recipient: "ops@example.test",
        status: "SENT", attempts: 1, createdAt: "2026-12-07T07:00:00Z" }]
      return []
    })
    const repository = createMailRepository({ request } as never)
    const saved = await repository.saveRules([{ name: "Monday", enabled: true, types: ["weekly_report"], recipients: [{ type: "admins" }] }])
    expect(request.mock.calls[0][0]).toMatchObject({ method: "PUT", body: [{ name: "Monday", eventTypes: ["weekly_report"], recipients: [{ type: "ADMINS" }] }] })
    expect(saved[0].types).toEqual(["weekly_report"])
    expect((await repository.listDeliveries())[0].template).toBe("weekly_report")
  })
})
