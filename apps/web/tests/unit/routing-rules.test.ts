import { describe, expect, it } from "vitest"
import { defaultAwayUntil, isAway, moveItem, nextRoundRobin, parsePhrases, toLocalInput, validateRule, type RoutingPerson } from "@/lib/domain/routing"
import { createRoutingRepository, mapRoutingCatalog } from "@/lib/services/api/routing-adapter"

const now = Date.parse("2026-12-04T12:00:00Z")
const person = (id: string, extra: Partial<RoutingPerson> = {}): RoutingPerson => ({ id, displayName: id.toUpperCase(), assignable: true, ...extra })

describe("routing rules (DEC-ROUTING-RULES-001)", () => {
  it("moves a rule to a new position without mutating the list", () => {
    const ids = ["a", "b", "c", "d"]
    expect(moveItem(ids, 3, 0)).toEqual(["d", "a", "b", "c"])
    expect(moveItem(ids, 0, 2)).toEqual(["b", "c", "a", "d"])
    expect(moveItem(ids, 1, 9)).toEqual(ids)
    expect(ids).toEqual(["a", "b", "c", "d"])
  })

  it("splits phrases on lines and commas and drops blanks and case-insensitive repeats", () => {
    expect(parsePhrases(" Faktura,awaria\n\nFAKTURA \n  pilne  ")).toEqual(["Faktura", "awaria", "pilne"])
  })

  it("previews the next round-robin person like the backend, skipping away and inactive people", () => {
    const people = [person("a", { awayUntil: "2026-12-05T08:00:00Z" }), person("b", { assignable: false }), person("c"), person("d")]
    const rule = { targetUserIds: ["a", "b", "c", "d"], lastAssignedUserId: "c" }
    expect(nextRoundRobin(rule, people, now)).toBe("d")
    expect(nextRoundRobin({ ...rule, lastAssignedUserId: "d" }, people, now)).toBe("c")
    expect(nextRoundRobin({ ...rule, lastAssignedUserId: undefined }, people, now)).toBe("c")
    expect(nextRoundRobin({ targetUserIds: ["a", "b"] }, people, now)).toBeUndefined()
    expect(isAway(person("x", { awayUntil: "2026-12-04T11:00:00Z" }), now)).toBe(false)
  })

  it("validates the name, the people and the phrase length before saving", () => {
    const base = { name: "Faktury", enabled: true, channelIds: [], customerIds: [], phrases: [], topics: [], targetType: "user" as const, targetUserIds: ["a"] }
    expect(validateRule(base)).toBeUndefined()
    expect(validateRule({ ...base, name: "  " })).toBe("Podaj nazwę reguły.")
    expect(validateRule({ ...base, targetUserIds: [] })).toBe("Wybierz co najmniej jedną osobę.")
    expect(validateRule({ ...base, targetUserIds: ["a", "b"] })).toBe("Reguła dla jednej osoby wymaga dokładnie jednej osoby.")
    expect(validateRule({ ...base, targetType: "round_robin", targetUserIds: ["a", "b"] })).toBeUndefined()
    expect(validateRule({ ...base, phrases: ["x".repeat(101)] })).toBe("Fraza może mieć najwyżej 100 znaków.")
  })

  it("defaults an absence to the next working morning and formats it for the date-time input", () => {
    const friday = new Date(2026, 11, 4, 15, 30)
    const until = defaultAwayUntil(friday)
    expect([until.getDay(), until.getHours(), until.getDate()]).toEqual([1, 9, 7])
    expect(toLocalInput(new Date(2026, 0, 2, 3, 4).toISOString())).toBe("2026-01-02T03:04")
  })

  it("maps the transport catalog and sends rules, order and the away time to the API", async () => {
    expect(mapRoutingCatalog({
      rules: [{ id: "r1", position: 0, name: "RR", enabled: true, targetType: "ROUND_ROBIN", targetUserIds: ["a"], version: 2 }, { position: 1, enabled: true, version: 0 }],
      people: [{ id: "a", displayName: "Anna", assignable: true }, { assignable: true }],
    })).toEqual({
      rules: [{ id: "r1", position: 0, name: "RR", enabled: true, channelIds: [], customerIds: [], phrases: [], topics: [], targetType: "round_robin", targetUserIds: ["a"], lastAssignedUserId: undefined, version: 2 }],
      people: [{ id: "a", displayName: "Anna", assignable: true, awayUntil: undefined }],
    })
    const calls: Array<{ method: string; path: string; body?: unknown }> = []
    const repository = createRoutingRepository({
      request: async <T,>(request: { method: string; path: string; body?: unknown }) => {
        calls.push({ method: request.method, path: request.path, body: request.body })
        if (request.path.endsWith("/away")) return { awayUntil: request.method === "PUT" ? (request.body as { awayUntil?: string }).awayUntil : undefined } as T
        if (request.path.endsWith("/order")) return { rules: [], people: [] } as T
        return { id: "r1", position: 0, name: "Faktury", enabled: true, targetType: "USER", targetUserIds: ["a"], version: 0 } as T
      },
    } as never)
    await repository.create({ name: " Faktury ", enabled: true, channelIds: ["c"], customerIds: [], phrases: ["faktura"], topics: ["Awaria"], targetType: "user", targetUserIds: ["a"] })
    await repository.reorder(["r2", "r1"])
    expect(await repository.getAway()).toBeNull()
    expect(await repository.setAway("2026-12-07T08:00:00.000Z")).toBe("2026-12-07T08:00:00.000Z")
    expect(await repository.setAway(undefined)).toBeNull()
    expect(calls).toEqual([
      { method: "POST", path: "/api/v1/admin/assignment-rules", body: { name: "Faktury", enabled: true, channelIds: ["c"], customerIds: [], phrases: ["faktura"], topics: ["Awaria"], targetType: "USER", targetUserIds: ["a"], version: undefined } },
      { method: "PUT", path: "/api/v1/admin/assignment-rules/order", body: { ruleIds: ["r2", "r1"] } },
      { method: "GET", path: "/api/v1/users/me/away", body: undefined },
      { method: "PUT", path: "/api/v1/users/me/away", body: { awayUntil: "2026-12-07T08:00:00.000Z" } },
      { method: "PUT", path: "/api/v1/users/me/away", body: {} },
    ])
  })
})
