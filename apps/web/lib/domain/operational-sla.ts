export interface OperationalDeadline {
  id: string
  kind: "FRT" | "NRT" | "FOLLOW_UP"
  state: "ON_TRACK" | "WARNING" | "BREACHED" | "FOLLOW_UP_DUE"
  dueAt: number
  /** Length of the current window in the time it counts; used only to draw how much of it has passed. */
  targetMillis?: number
  warningAt: number | null
  observedAt: number
  receivedAt: number
  clockValidUntil: number
  remainingMillis: number
  businessIntervals: ReadonlyArray<{ start: number; end: number }> | null
}

/** Estimated server time and the signed time still left on an unexpired deadline. */
function readDeadline(deadline: OperationalDeadline, monotonicNow: number) {
  const estimatedNow = deadline.observedAt + Math.max(0, monotonicNow - deadline.receivedAt)
  const now = deadline.businessIntervals === null ? estimatedNow : Math.min(deadline.clockValidUntil, estimatedNow)
  const elapsed = deadline.businessIntervals === null ? now - deadline.observedAt
    : deadline.businessIntervals.reduce((total, interval) =>
      total + Math.max(0, Math.min(now, interval.end) - Math.max(deadline.observedAt, interval.start)), 0)
  return { estimatedNow, now, remainingMillis: Math.max(0, deadline.remainingMillis - elapsed) }
}

export function operationalClock(deadline: OperationalDeadline, monotonicNow: number) {
  const { estimatedNow, now, remainingMillis } = readDeadline(deadline, monotonicNow)
  // Once due, elapsed lateness needs no future business-calendar windows.
  if (estimatedNow >= deadline.dueAt) {
    return { overdue: true, seconds: Math.floor((estimatedNow - deadline.dueAt) / 1_000), warning: false }
  }
  const warning = deadline.warningAt !== null && now >= deadline.warningAt
  return { overdue: false, seconds: Math.ceil(remainingMillis / 1_000), warning }
}

/** Share of the current window already used (0–1), to the millisecond; it stands still while the clock does. */
export function deadlineProgress(deadline: OperationalDeadline, monotonicNow: number): number | undefined {
  const { estimatedNow, remainingMillis } = readDeadline(deadline, monotonicNow)
  if (estimatedNow >= deadline.dueAt) return 1
  if (!deadline.targetMillis || deadline.targetMillis <= 0) return undefined
  return Math.min(1, Math.max(0, 1 - remainingMillis / deadline.targetMillis))
}

const durationFormatters = new Map<string, Intl.NumberFormat[]>()

/**
 * Hours and minutes only. Time left rounds up, so it never reads zero while some remains;
 * lateness rounds down to completed minutes.
 */
export function formatDeadlineDuration(seconds: number, locale: string, overdue = false) {
  let formatters = durationFormatters.get(locale)
  if (!formatters) {
    formatters = (["hour", "minute"] as const).map(unit => new Intl.NumberFormat(locale, { style: "unit", unit, unitDisplay: "short" }))
    durationFormatters.set(locale, formatters)
  }
  const [formatHours, formatMinutes] = formatters
  const total = overdue ? Math.floor(seconds / 60) : Math.ceil(seconds / 60)
  if (overdue && total === 0) return `<${formatMinutes.format(1)}`
  const hours = Math.floor(total / 60)
  return [hours ? formatHours.format(hours) : null, formatMinutes.format(total % 60)].filter(Boolean).join(" ")
}
