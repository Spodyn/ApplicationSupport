import type { ScheduleException, WorkScheduleSettings } from "./administration"

/**
 * DEC-SCREEN-REVIEW-P2-001 (#39–#41): helpers behind the work-schedule editor. They only shape what the
 * administrator saves; the backend still validates and stores one exception per date.
 */

const fallbackZones = ["UTC", "Europe/Warsaw", "Europe/London", "Europe/Berlin", "Europe/Kyiv", "America/New_York", "Asia/Tokyo"]

/** Every IANA zone the browser knows, UTC first, always including the saved one. */
export function timeZoneOptions(current?: string): string[] {
  const supported = typeof Intl.supportedValuesOf === "function" ? Intl.supportedValuesOf("timeZone") : fallbackZones
  const zones = new Set(["UTC", ...supported])
  if (current) zones.add(current)
  return [...zones].sort((a, b) => a === "UTC" ? -1 : b === "UTC" ? 1 : a.localeCompare(b))
}

const workdays = ["tue", "wed", "thu", "fri"] as const

/** Copies Monday's mode, hours and break to Tuesday–Friday; weekends stay as they are. */
export function copyMondayToWorkdays(schedule: WorkScheduleSettings): WorkScheduleSettings {
  const monday = schedule.days.find((day) => day.key === "mon")
  if (!monday) return schedule
  return {
    ...schedule,
    days: schedule.days.map((day) => (workdays as readonly string[]).includes(day.key)
      ? { ...day, enabled: monday.enabled, start: monday.start, end: monday.end, breakEnabled: monday.breakEnabled, breakStart: monday.breakStart, breakEnd: monday.breakEnd }
      : day),
  }
}

function isoDate(year: number, month: number, day: number) {
  return `${year}-${String(month).padStart(2, "0")}-${String(day).padStart(2, "0")}`
}

/** Gregorian Easter Sunday (anonymous algorithm). */
export function easterSunday(year: number): string {
  const a = year % 19, b = Math.floor(year / 100), c = year % 100
  const d = Math.floor(b / 4), e = b % 4, f = Math.floor((b + 8) / 25), g = Math.floor((b - f + 1) / 3)
  const h = (19 * a + b - d - g + 15) % 30, i = Math.floor(c / 4), k = c % 4
  const l = (32 + 2 * e + 2 * i - h - k) % 7, m = Math.floor((a + 11 * h + 22 * l) / 451)
  const month = Math.floor((h + l - 7 * m + 114) / 31), day = ((h + l - 7 * m + 114) % 31) + 1
  return isoDate(year, month, day)
}

function addDays(date: string, days: number) {
  const value = new Date(`${date}T12:00:00Z`)
  value.setUTCDate(value.getUTCDate() + days)
  return value.toISOString().slice(0, 10)
}

/** Statutory public holidays in Poland (non-working days under the Polish act on holidays), names in Polish. */
export function polishPublicHolidays(year: number): Array<{ date: string; name: string }> {
  const easter = easterSunday(year)
  const holidays = [
    { date: isoDate(year, 1, 1), name: "Nowy Rok" },
    { date: isoDate(year, 1, 6), name: "Święto Trzech Króli" },
    { date: easter, name: "Wielkanoc" },
    { date: addDays(easter, 1), name: "Poniedziałek Wielkanocny" },
    { date: isoDate(year, 5, 1), name: "Święto Pracy" },
    { date: isoDate(year, 5, 3), name: "Święto Konstytucji 3 Maja" },
    { date: addDays(easter, 49), name: "Zielone Świątki" },
    { date: addDays(easter, 60), name: "Boże Ciało" },
    { date: isoDate(year, 8, 15), name: "Wniebowzięcie Najświętszej Maryi Panny" },
    { date: isoDate(year, 11, 1), name: "Wszystkich Świętych" },
    { date: isoDate(year, 11, 11), name: "Narodowe Święto Niepodległości" },
    ...(year >= 2025 ? [{ date: isoDate(year, 12, 24), name: "Wigilia Bożego Narodzenia" }] : []),
    { date: isoDate(year, 12, 25), name: "Boże Narodzenie (pierwszy dzień)" },
    { date: isoDate(year, 12, 26), name: "Boże Narodzenie (drugi dzień)" },
  ]
  return holidays.sort((a, b) => a.date.localeCompare(b.date))
}

/** Adds closed exceptions for the year's holidays that are not already listed. */
export function withPolishHolidays(exceptions: ScheduleException[], year: number, nextId: (index: number) => string): ScheduleException[] {
  const taken = new Set(exceptions.map((item) => item.date))
  const added = polishPublicHolidays(year).filter((holiday) => !taken.has(holiday.date))
    .map((holiday, index) => ({ id: nextId(index), date: holiday.date, name: holiday.name, closed: true }))
  return [...exceptions, ...added].sort((a, b) => a.date.localeCompare(b.date))
}

export const maxExceptionRangeDays = 31

/** Dates from start to end inclusive; undefined when the range is reversed or longer than the limit. */
export function dateRange(start: string, end?: string): string[] | undefined {
  if (!end || end === start) return [start]
  if (end < start) return undefined
  const dates = [start]
  while (dates[dates.length - 1] < end) {
    dates.push(addDays(dates[dates.length - 1], 1))
    if (dates.length > maxExceptionRangeDays) return undefined
  }
  return dates
}
