export const snoozeMinutePresets = [1, 5, 15, 30, 60] as const

/** datetime-local uses the viewer's civil time, retaining seconds at short deadlines. */
export function localSnoozeDateTime(value: Date): string {
  const offset = value.getTimezoneOffset() * 60_000
  return new Date(value.getTime() - offset).toISOString().slice(0, 19)
}

/** Tomorrow/next week preserve local clock time across DST rather than adding 24h. */
export function snoozeCalendarDeadline(now: Date, days: number): string {
  const deadline = new Date(now)
  deadline.setDate(deadline.getDate() + days)
  return localSnoozeDateTime(deadline)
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
