export const snoozeMinutePresets = [1, 5, 15, 30, 60] as const

/** datetime-local uses the viewer's civil time, retaining seconds at short deadlines. */
export function localSnoozeDateTime(value: Date): string {
  const offset = value.getTimezoneOffset() * 60_000
  return new Date(value.getTime() - offset).toISOString().slice(0, 19)
}

export const snoozeBusinessPresets = ["TOMORROW", "NEXT_WEEK"] as const
export type SnoozeBusinessPreset = (typeof snoozeBusinessPresets)[number]

/**
 * Local preview of a business preset over Monday-Friday 09:00 opening hours.
 * The API resolves the authoritative deadline from the organisation calendar;
 * this helper backs the mock adapter and never decides a production deadline.
 */
export function businessPresetDeadline(now: Date, preset: SnoozeBusinessPreset, openingHour = 9): Date {
  const deadline = new Date(now)
  deadline.setHours(openingHour, 0, 0, 0)
  if (preset === "NEXT_WEEK") {
    deadline.setDate(deadline.getDate() + (((8 - deadline.getDay()) % 7) || 7))
    return deadline
  }
  do deadline.setDate(deadline.getDate() + 1)
  while (deadline.getDay() === 0 || deadline.getDay() === 6)
  return deadline
}

export function validCustomSnooze(value: string, now: number): boolean {
  const parts = /^(\d{4})-(\d{2})-(\d{2})T(\d{2}):(\d{2})(?::(\d{2})(?:\.\d{1,3})?)?$/.exec(value)
  if (!parts) return false
  const deadline = new Date(value)
  // Reject invalid calendar dates and local times skipped by a DST transition.
  if ([deadline.getFullYear(), deadline.getMonth() + 1, deadline.getDate(), deadline.getHours(), deadline.getMinutes(), deadline.getSeconds()]
    .some((part, index) => part !== Number(parts[index + 1] ?? 0))) return false
  const duration = deadline.getTime() - now
  return Number.isFinite(duration) && duration >= 60_000 && duration <= 30 * 86_400_000
}
