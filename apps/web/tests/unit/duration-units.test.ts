import { describe, expect, it } from "vitest"
import { splitDuration, toMinutes } from "@/lib/domain/duration-units"

describe("SLA duration units (DEC-SCREEN-REVIEW-P2-001)", () => {
  it("shows the largest unit that represents the stored minutes exactly", () => {
    expect(splitDuration(45)).toEqual({ value: 45, unit: "minutes" })
    expect(splitDuration(90)).toEqual({ value: 90, unit: "minutes" })
    expect(splitDuration(120)).toEqual({ value: 2, unit: "hours" })
    expect(splitDuration(1440)).toEqual({ value: 1, unit: "days" })
    expect(splitDuration(2160)).toEqual({ value: 36, unit: "hours" })
  })

  it("stores whole minutes and never less than one", () => {
    expect(toMinutes(1.5, "hours")).toBe(90)
    expect(toMinutes(2, "days")).toBe(2880)
    expect(toMinutes(0, "minutes")).toBe(1)
    expect(toMinutes(Number.NaN, "hours")).toBe(1)
  })
})
