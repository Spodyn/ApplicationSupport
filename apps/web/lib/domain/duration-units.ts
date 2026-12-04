/** DEC-SCREEN-REVIEW-P2-001 (#44): SLA times are entered in minutes, hours or days and stored in minutes. */
export type DurationUnit = "minutes" | "hours" | "days"

export const durationUnitMinutes: Record<DurationUnit, number> = { minutes: 1, hours: 60, days: 1440 }

/** The largest unit that represents the stored minutes exactly. */
export function splitDuration(minutes: number): { value: number; unit: DurationUnit } {
  if (minutes >= 1440 && minutes % 1440 === 0) return { value: minutes / 1440, unit: "days" }
  if (minutes >= 60 && minutes % 60 === 0) return { value: minutes / 60, unit: "hours" }
  return { value: minutes, unit: "minutes" }
}

/** Minutes for a typed value; fractions of an hour or day round to whole minutes, never below one. */
export function toMinutes(value: number, unit: DurationUnit): number {
  if (!Number.isFinite(value)) return 1
  return Math.max(1, Math.round(value * durationUnitMinutes[unit]))
}
