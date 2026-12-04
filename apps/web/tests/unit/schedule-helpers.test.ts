import { describe, expect, it } from "vitest"
import type { WorkScheduleSettings } from "@/lib/domain/administration"
import {
  copyMondayToWorkdays, dateRange, easterSunday, maxExceptionRangeDays, polishPublicHolidays, timeZoneOptions, withPolishHolidays,
} from "@/lib/domain/schedule-helpers"

const day = (key: WorkScheduleSettings["days"][number]["key"], enabled = false) => ({
  key, label: key, enabled, start: "09:00", end: "17:00", breakEnabled: false, breakStart: "12:00", breakEnd: "12:30",
})

describe("work schedule helpers (DEC-SCREEN-REVIEW-P2-001)", () => {
  it("offers every IANA zone with UTC first and keeps an unusual saved zone", () => {
    const zones = timeZoneOptions("Etc/GMT+12")
    expect(zones[0]).toBe("UTC")
    expect(zones).toContain("Europe/Warsaw")
    expect(zones).toContain("America/Sao_Paulo")
    expect(zones).toContain("Etc/GMT+12")
    expect(zones.length).toBeGreaterThan(100)
  })

  it("copies Monday's hours and break to Tuesday–Friday but leaves the weekend alone", () => {
    const schedule: WorkScheduleSettings = { timezone: "Europe/Warsaw", exceptions: [], days: [
      { ...day("mon", true), start: "08:00", end: "16:00", breakEnabled: true },
      day("tue"), day("wed"), day("thu"), day("fri"), day("sat"), day("sun"),
    ] }
    const copied = copyMondayToWorkdays(schedule)
    for (const key of ["tue", "wed", "thu", "fri"]) {
      expect(copied.days.find((item) => item.key === key)).toMatchObject({ enabled: true, start: "08:00", end: "16:00", breakEnabled: true, label: key })
    }
    expect(copied.days.find((item) => item.key === "sat")).toMatchObject({ enabled: false, start: "09:00" })
  })

  it("computes Easter and the movable Polish holidays", () => {
    expect(easterSunday(2026)).toBe("2026-04-05")
    expect(easterSunday(2027)).toBe("2027-03-28")
    const holidays = polishPublicHolidays(2026)
    expect(holidays).toHaveLength(14)
    expect(holidays.find((item) => item.name === "Boże Ciało")?.date).toBe("2026-06-04")
    expect(holidays.find((item) => item.name === "Wigilia Bożego Narodzenia")?.date).toBe("2026-12-24")
    expect(polishPublicHolidays(2024).some((item) => item.date === "2024-12-24")).toBe(false)
  })

  it("adds only holidays that are not already listed, as closed days", () => {
    const existing = [{ id: "x", date: "2026-11-11", name: "Własna nazwa", closed: false, start: "10:00", end: "12:00" }]
    const next = withPolishHolidays(existing, 2026, (index) => `h${index}`)
    expect(next).toHaveLength(14)
    expect(next.find((item) => item.date === "2026-11-11")).toEqual(existing[0])
    expect(next.filter((item) => item.id.startsWith("h")).every((item) => item.closed)).toBe(true)
    expect(next.map((item) => item.date)).toEqual([...next.map((item) => item.date)].sort())
  })

  it("expands a date range inclusively and refuses reversed or overlong ranges", () => {
    expect(dateRange("2026-12-30", "2027-01-02")).toEqual(["2026-12-30", "2026-12-31", "2027-01-01", "2027-01-02"])
    expect(dateRange("2026-05-01")).toEqual(["2026-05-01"])
    expect(dateRange("2026-05-02", "2026-05-01")).toBeUndefined()
    expect(dateRange("2026-01-01", "2026-03-01")).toBeUndefined()
    expect(dateRange("2026-01-01", "2026-01-31")).toHaveLength(maxExceptionRangeDays)
  })
})
