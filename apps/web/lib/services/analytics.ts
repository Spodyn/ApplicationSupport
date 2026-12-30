import { inboxWorkflowStatusLabels } from "@/lib/domain/inbox"
import { channelLabels } from "@/lib/domain/labels"
import type {
  AnalyticsFilters,
  AnalyticsDatePreset,
  AnalyticsKpis,
  AnalyticsRecord,
  AnalyticsResult,
  FirstResponseOutcome,
  BacklogAgePoint,
  ClientPerformance,
  DistributionPoint,
  HeatmapPoint,
  ResponseTimePoint,
  TagPerformance,
  UserPerformance,
} from "@/lib/domain/analytics"
import type { Channel } from "@/lib/domain/shared"

export interface AnalyticsRepository {
  calculate(filters: AnalyticsFilters): Promise<AnalyticsResult>
}

const firstResponseLabels: Record<FirstResponseOutcome, string> = {
  met: "Pierwsza odpowiedź w terminie",
  breached: "Termin pierwszej odpowiedzi przekroczony",
  pending: "Oczekiwanie na pierwszą odpowiedź",
  unmeasured: "Brak wyniku SLA pierwszej odpowiedzi",
}

export function reportingDate(at: string | number, timezone: string) {
  return new Intl.DateTimeFormat("sv-SE", { timeZone: timezone, year: "numeric", month: "2-digit", day: "2-digit" })
    .format(new Date(at))
}

export function analyticsPresetRange(preset: AnalyticsDatePreset, today: string) {
  const end = new Date(`${today}T12:00:00Z`)
  if (preset === "yesterday") {
    end.setUTCDate(end.getUTCDate() - 1)
    const date = end.toISOString().slice(0, 10)
    return { from: date, to: date }
  }
  if (preset === "this_month") return { from: `${today.slice(0, 8)}01`, to: today }
  if (preset === "previous_month") {
    end.setUTCDate(0)
    const to = end.toISOString().slice(0, 10)
    return { from: `${to.slice(0, 8)}01`, to }
  }
  const days = preset === "today" ? 1 : preset === "7days" ? 7 : preset === "30days" ? 30 : 90
  end.setUTCDate(end.getUTCDate() - days + 1)
  return { from: end.toISOString().slice(0, 10), to: today }
}

function firstResponseOutcome(record: AnalyticsRecord, observedAt: number): FirstResponseOutcome {
  if (record.firstResponseOutcome) return record.firstResponseOutcome
  if (!record.slaDeadlineAt) return "unmeasured"
  const due = Date.parse(record.slaDeadlineAt)
  if (record.firstResponseAt) return Date.parse(record.firstResponseAt) <= due ? "met" : "breached"
  if (record.firstResponseStoppedAt) return Date.parse(record.firstResponseStoppedAt) >= due ? "breached" : "unmeasured"
  if (record.status === "resolved" || record.status === "ignored") return "unmeasured"
  return observedAt >= due ? "breached" : "pending"
}

function firstResponseTotals(records: AnalyticsRecord[], outcomes: ReadonlyMap<string, FirstResponseOutcome>) {
  const totals = { met: 0, breached: 0, pending: 0, unmeasured: 0 }
  for (const record of records) totals[outcomes.get(record.id) ?? "unmeasured"] += 1
  return totals
}

function firstResponsePercentage({ met, breached }: { met: number; breached: number }) {
  return met + breached ? met / (met + breached) : null
}

function minutesBetween(from: string, to?: string) {
  if (!to) return undefined
  return Math.max(0, (new Date(to).getTime() - new Date(from).getTime()) / 60_000)
}

/** Business time; Cases older than recorded calendars fall back to elapsed time. */
function firstResponseMinutes(record: AnalyticsRecord) {
  return record.firstResponseWorkingSeconds == null
    ? minutesBetween(record.firstResponseStartedAt ?? record.createdAt, record.firstResponseAt)
    : record.firstResponseWorkingSeconds / 60
}

function claimMinutes(record: AnalyticsRecord) {
  return record.claimWorkingSeconds == null ? minutesBetween(record.createdAt, record.claimedAt) : record.claimWorkingSeconds / 60
}

function resolutionMinutes(record: AnalyticsRecord) {
  return record.resolutionWallSeconds == null ? minutesBetween(record.createdAt, record.resolvedAt) : record.resolutionWallSeconds / 60
}

/** Known durations only: a Case without the event is left out instead of counting as zero. */
function durations(records: AnalyticsRecord[], minutes: (record: AnalyticsRecord) => number | undefined) {
  return records.flatMap((record) => minutes(record) ?? [])
}

function channelKey(record: AnalyticsRecord) {
  return record.channelId ?? record.sourceChannel
}

/** The last moment of a reporting date in the organization's time zone, but never later than the data itself. */
function periodEndMs(date: string, timezone: string, observedAt: number) {
  const wall = Date.parse(`${date}T23:59:59.999Z`)
  const local = new Date(wall).toLocaleString("sv-SE", { timeZone: timezone })
  const offset = Date.parse(`${local.replace(" ", "T")}Z`) - Math.floor(wall / 1_000) * 1_000
  return Math.min(wall - offset, observedAt)
}

function average(values: number[]) {
  return values.length ? values.reduce((sum, value) => sum + value, 0) / values.length : null
}

function percentile(values: number[], position: number) {
  if (!values.length) return null
  const sorted = [...values].sort((a, b) => a - b)
  const index = Math.max(0, Math.ceil(sorted.length * position) - 1)
  return sorted[index]
}

function toDateKey(value: string) {
  return value.slice(0, 10)
}

function enumerateDates(from: string, to: string) {
  const dates: string[] = []
  const cursor = new Date(`${from}T12:00:00.000Z`)
  const end = new Date(`${to}T12:00:00.000Z`)
  while (cursor <= end) {
    dates.push(cursor.toISOString().slice(0, 10))
    cursor.setUTCDate(cursor.getUTCDate() + 1)
  }
  return dates
}

function statusDimension(record: AnalyticsRecord): string {
  return record.workflowStatus ?? record.status
}

function dimensionLabel(record: AnalyticsRecord): string {
  return record.workflowStatus ? inboxWorkflowStatusLabels[record.workflowStatus] : record.statusLabel
}

function matchesDimensions(record: AnalyticsRecord, filters: AnalyticsFilters, outcome?: FirstResponseOutcome) {
  if (filters.userId && record.userId !== filters.userId) return false
  if (filters.customerId && record.customerId !== filters.customerId) return false
  if (filters.platform && record.platform !== filters.platform) return false
  if (filters.sourceChannel && channelKey(record) !== filters.sourceChannel) return false
  if (filters.status && statusDimension(record) !== filters.status) return false
  if (filters.firstResponseOutcome && outcome !== filters.firstResponseOutcome) return false
  if (filters.priority && record.priority !== filters.priority) return false
  if (filters.tag && !record.tags.includes(filters.tag)) return false
  if (filters.team && record.team !== filters.team) return false
  if (filters.resolutionReason && record.resolutionReason !== filters.resolutionReason) return false
  if (filters.deadlineState && record.operationalDeadlineState !== filters.deadlineState) return false
  return true
}

function distribution<TState extends string>(
  states: readonly TState[],
  label: (state: TState) => string,
  count: (state: TState) => number,
): DistributionPoint<TState>[] {
  const values = states.map((state) => ({ state, label: label(state), value: count(state) }))
  const total = values.reduce((sum, item) => sum + item.value, 0)
  return values.map((item) => ({ ...item, percentage: total ? item.value / total : 0 }))
}

function calculateKpis(
  createdRecords: AnalyticsRecord[],
  resolvedRecords: AnalyticsRecord[],
  ignoredRecords: AnalyticsRecord[],
  claimedRecords: AnalyticsRecord[],
  backlogRecords: AnalyticsRecord[],
  outcomes: ReadonlyMap<string, FirstResponseOutcome>,
): AnalyticsKpis {
  const firstResponse = firstResponseTotals(createdRecords, outcomes)

  return {
    created: createdRecords.length,
    resolved: resolvedRecords.length,
    ignored: ignoredRecords.length,
    claimed: claimedRecords.length,
    backlog: backlogRecords.length,
    slaFirstResponsePercentage: firstResponsePercentage(firstResponse),
    breachedSla: firstResponse.breached,
    historicalSupportBreachedCases: createdRecords.filter((record) => record.historicalSupportBreach).length,
    nextResponseBreachedCases: createdRecords.filter((record) => record.historicalNextResponseBreach).length,
    averageClaimMinutes: average(durations(claimedRecords, claimMinutes)),
    averageFirstResponseMinutes: average(durations(createdRecords, firstResponseMinutes)),
    averageResolutionMinutes: average(durations(resolvedRecords, resolutionMinutes)),
    averageWorkingResolutionMinutes: average(resolvedRecords.flatMap((record) =>
      record.resolutionWorkingSeconds == null ? [] : [record.resolutionWorkingSeconds / 60],
    )),
    notApplicable: resolvedRecords.filter((record) => record.resolutionReason === "not_applicable").length,
    spam: ignoredRecords.filter((record) => record.resolutionReason === "spam").length,
  }
}

interface PeriodRecords {
  createdRecords: AnalyticsRecord[]
  claimedRecords: AnalyticsRecord[]
  resolvedRecords: AnalyticsRecord[]
  ignoredRecords: AnalyticsRecord[]
  backlogRecords: AnalyticsRecord[]
}

/** Claims, resolutions and first replies belong to whoever did them, on the day they did them, as in the totals. */
function calculateUserPerformance(
  { createdRecords, claimedRecords, resolvedRecords, ignoredRecords, backlogRecords }: PeriodRecords,
  outcomes: ReadonlyMap<string, FirstResponseOutcome>,
  users: readonly { id: string; fullName: string }[] = [],
  userId?: string,
): UserPerformance[] {
  // Every known agent gets a row, with zeros when they had no work in the period;
  // a record without a denormalised name still counts under the directory name.
  const directory = new Map(users.map((user) => [user.id, user.fullName]))
  const names = new Map<string, string>()
  // Idle agents are listed only when no single user is selected.
  for (const user of users) if (!userId || user.id === userId) names.set(user.id, user.fullName)
  const byPerson = (records: AnalyticsRecord[], person: (record: AnalyticsRecord) => readonly [string | null | undefined, string | null | undefined]) => {
    const grouped = new Map<string, AnalyticsRecord[]>()
    for (const record of records) {
      const [id, name] = person(record)
      if (!id) continue
      const resolvedName = name || directory.get(id)
      if (resolvedName) names.set(id, resolvedName)
      grouped.set(id, [...(grouped.get(id) ?? []), record])
    }
    return (id: string) => grouped.get(id) ?? []
  }
  const owner = (record: AnalyticsRecord) => [record.userId, record.userName] as const
  const performed = (records: AnalyticsRecord[]) => records.filter((record) => !record.excludedFromUserPerformance)
  // Records without the claimer (undefined) fall back to the owner; null means the viewer may not see who it was.
  const claims = byPerson(claimedRecords, (record) => record.claimedById === undefined ? owner(record) : [record.claimedById, record.claimedByName])
  const resolutions = byPerson(performed(resolvedRecords), owner)
  const ignores = byPerson(performed(ignoredRecords), owner)
  const replies = byPerson(createdRecords.filter((record) => record.firstResponseAt), (record) => [record.firstResponderId, record.firstResponderName])
  const assigned = byPerson(backlogRecords, owner)

  return [...names.entries()]
    .map(([userId, userName]) => {
      const claimed = claims(userId)
      const finished = resolutions(userId)
      const ignored = ignores(userId)
      const answered = replies(userId)
      const responseTimes = durations(answered, firstResponseMinutes)
      return {
        userId,
        userName,
        claimed: claimed.length,
        resolved: finished.filter((item) => item.resolutionReason !== "not_applicable").length,
        currentlyAssigned: assigned(userId).length,
        notApplicable: finished.filter((item) => item.resolutionReason === "not_applicable").length,
        spam: ignored.filter((item) => item.resolutionReason === "spam").length,
        averageClaimMinutes: average(durations(claimed, claimMinutes)),
        medianResponseMinutes: percentile(responseTimes, 0.5),
        p90ResponseMinutes: percentile(responseTimes, 0.9),
        averageResolutionMinutes: average(durations(finished, resolutionMinutes)),
        slaPercentage: firstResponsePercentage(firstResponseTotals(answered, outcomes)),
      }
    })
    .sort((a, b) => b.resolved - a.resolved || a.userName.localeCompare(b.userName, "pl"))
}

function calculateBacklogAge(records: AnalyticsRecord[], endMs: number): BacklogAgePoint[] {
  const buckets: BacklogAgePoint[] = [
    { bucket: "0_1h", label: "0-1 godz.", value: 0 },
    { bucket: "1_4h", label: "1-4 godz.", value: 0 },
    { bucket: "4_8h", label: "4-8 godz.", value: 0 },
    { bucket: "8_24h", label: "8-24 godz.", value: 0 },
    { bucket: "1_3d", label: "1-3 dni", value: 0 },
    { bucket: "over_3d", label: "> 3 dni", value: 0 },
  ]
  for (const record of records) {
    const ageHours = Math.max(0, (endMs - new Date(record.createdAt).getTime()) / 3_600_000)
    const index = ageHours <= 1 ? 0 : ageHours <= 4 ? 1 : ageHours <= 8 ? 2 : ageHours <= 24 ? 3 : ageHours <= 72 ? 4 : 5
    buckets[index].value += 1
  }
  return buckets
}

function calculateClientPerformance(
  { createdRecords, resolvedRecords, ignoredRecords }: PeriodRecords,
  outcomes: ReadonlyMap<string, FirstResponseOutcome>,
): ClientPerformance[] {
  const names = new Map([...ignoredRecords, ...resolvedRecords, ...createdRecords].map((record) => [record.customerId, record.customerName]))
  return [...names.entries()]
    .map(([customerId, customerName]) => {
      const own = (records: AnalyticsRecord[]) => records.filter((record) => record.customerId === customerId)
      const created = own(createdRecords)
      const finished = own(resolvedRecords)
      return {
        customerId,
        customerName,
        created: created.length,
        resolved: finished.filter((item) => item.resolutionReason !== "not_applicable").length,
        notApplicable: finished.filter((item) => item.resolutionReason === "not_applicable").length,
        spam: own(ignoredRecords).filter((item) => item.resolutionReason === "spam").length,
        slaPercentage: firstResponsePercentage(firstResponseTotals(created, outcomes)),
        averageResponseMinutes: average(durations(created, firstResponseMinutes)),
        averageResolutionMinutes: average(durations(finished, resolutionMinutes)),
      }
    })
    .sort((a, b) => b.created - a.created || a.customerName.localeCompare(b.customerName, "pl"))
}

/** Every resolved Case counts once, so the rows add up to the "Rozwiązane" total; untagged Cases come last. */
function calculateTagPerformance(
  resolvedRecords: AnalyticsRecord[],
  outcomes: ReadonlyMap<string, FirstResponseOutcome>,
  previousRecords?: AnalyticsRecord[],
): TagPerformance[] {
  const tagOf = (record: AnalyticsRecord): string | undefined => record.tags[0]
  const tags = new Set([...resolvedRecords, ...(previousRecords ?? [])].map(tagOf))
  return [...tags].map((tag) => {
    const own = resolvedRecords.filter((record) => tagOf(record) === tag)
    return {
      tag,
      resolved: own.length,
      share: resolvedRecords.length ? own.length / resolvedRecords.length : 0,
      previousResolved: previousRecords?.filter((record) => tagOf(record) === tag).length,
      slaPercentage: firstResponsePercentage(firstResponseTotals(own, outcomes)),
      averageResolutionMinutes: average(durations(own, resolutionMinutes)),
    }
  }).sort((a, b) => Number(!a.tag) - Number(!b.tag) || b.resolved - a.resolved || (a.tag ?? "").localeCompare(b.tag ?? "", "pl"))
}

function calculateHeatmap(records: AnalyticsRecord[]): HeatmapPoint[] {
  const dayLabels = ["Pon", "Wt", "Śr", "Czw", "Pt", "Sob", "Nd"]
  const hours = [0, 3, 6, 9, 12, 15, 18, 21]
  return dayLabels.flatMap((dayLabel, dayIndex) =>
    hours.map((hour) => ({
      dayIndex,
      dayLabel,
      hour,
      value: records.filter((record) => {
        const date = new Date(record.createdAt)
        const mondayIndex = record.createdDayIndex ?? (date.getUTCDay() + 6) % 7
        return mondayIndex === dayIndex && Math.floor((record.createdHour ?? date.getUTCHours()) / 3) * 3 === hour
      }).length,
    })),
  )
}

function calculateResponseTimeSeries(records: AnalyticsRecord[], dates: string[]): ResponseTimePoint[] {
  return dates.map((date) => {
    const values = records
      .filter((record) => (record.createdDate ?? toDateKey(record.createdAt)) === date)
      .flatMap((record) => {
        const value = firstResponseMinutes(record)
        return value === undefined ? [] : [value]
      })
    return {
      date,
      averageMinutes: average(values),
      medianMinutes: percentile(values, 0.5),
      p90Minutes: percentile(values, 0.9),
    }
  })
}

function calculatePeriod(records: AnalyticsRecord[], filters: AnalyticsFilters, outcomes: ReadonlyMap<string, FirstResponseOutcome>) {
  const dimensionRecords = records.filter((record) => matchesDimensions(record, filters, outcomes.get(record.id)))
  const createdDate = (record: AnalyticsRecord) => record.createdDate ?? toDateKey(record.createdAt)
  const resolvedDate = (record: AnalyticsRecord) => record.resolvedAt
    ? record.resolvedDate ?? toDateKey(record.resolvedAt)
    : undefined
  const createdRecords = dimensionRecords.filter((record) => createdDate(record) >= filters.dateFrom && createdDate(record) <= filters.dateTo)
  const completedInRange = dimensionRecords.filter((record) => {
    const date = resolvedDate(record)
    return date !== undefined && date >= filters.dateFrom && date <= filters.dateTo
  })
  const resolvedRecords = completedInRange.filter((record) => record.status === "resolved")
  const ignoredRecords = completedInRange.filter((record) => record.status === "ignored")
  const claimedRecords = dimensionRecords.filter((record) => {
    const date = record.claimedDate ?? (record.claimedAt ? toDateKey(record.claimedAt) : undefined)
    return date !== undefined && date >= filters.dateFrom && date <= filters.dateTo
  })
  const backlogRecords = dimensionRecords.filter(
    (record) => createdDate(record) <= filters.dateTo && (!record.resolvedAt || (resolvedDate(record) ?? "") > filters.dateTo),
  )
  const dates = enumerateDates(filters.dateFrom, filters.dateTo)
  const timeSeries = dates.map((date) => {
    return {
      date,
      created: dimensionRecords.filter((record) => createdDate(record) === date).length,
      resolved: dimensionRecords.filter((record) => record.status === "resolved" && resolvedDate(record) === date).length,
      backlog: dimensionRecords.filter((record) => createdDate(record) <= date && (!record.resolvedAt || (resolvedDate(record) ?? "") > date)).length,
    }
  })
  const slaTimeSeries = dates.map((date) => ({
    date,
    ...firstResponseTotals(createdRecords.filter((record) => createdDate(record) === date), outcomes),
  }))
  return {
    createdRecords,
    claimedRecords,
    resolvedRecords,
    ignoredRecords,
    backlogRecords,
    kpis: calculateKpis(createdRecords, resolvedRecords, ignoredRecords, claimedRecords, backlogRecords, outcomes),
    timeSeries,
    slaTimeSeries,
    responseTimeSeries: calculateResponseTimeSeries(createdRecords, dates),
  }
}

function previousPeriod(filters: AnalyticsFilters): AnalyticsFilters {
  const from = new Date(`${filters.dateFrom}T12:00:00.000Z`)
  const to = new Date(`${filters.dateTo}T12:00:00.000Z`)
  const days = Math.round((to.getTime() - from.getTime()) / 86_400_000) + 1
  const previousTo = new Date(from)
  previousTo.setUTCDate(previousTo.getUTCDate() - 1)
  const previousFrom = new Date(previousTo)
  previousFrom.setUTCDate(previousFrom.getUTCDate() - (days - 1))
  return {
    ...filters,
    dateFrom: previousFrom.toISOString().slice(0, 10),
    dateTo: previousTo.toISOString().slice(0, 10),
    comparePrevious: false,
  }
}

/** First reporting date the server has to send Cases for; earlier finished Cases cannot change the report. */
export function analyticsRecordsFrom(filters: AnalyticsFilters, now: string) {
  if (filters.datePreset) {
    const range = analyticsPresetRange(filters.datePreset, reportingDate(now, "UTC"))
    filters = { ...filters, dateFrom: range.from, dateTo: range.to }
  }
  const from = new Date(`${(filters.comparePrevious ? previousPeriod(filters) : filters).dateFrom}T12:00:00Z`)
  if (filters.datePreset) from.setUTCDate(from.getUTCDate() - 1)
  return from.toISOString().slice(0, 10)
}

export function buildAnalyticsResult(
  records: AnalyticsRecord[],
  users: { id: string; fullName: string }[],
  filters: AnalyticsFilters,
  generatedAt: string,
  includeCurrentWork = false,
  timezone = "UTC",
): AnalyticsResult {
    const today = reportingDate(generatedAt, timezone)
    if (filters.datePreset) {
      const range = analyticsPresetRange(filters.datePreset, today)
      filters = { ...filters, dateFrom: range.from, dateTo: range.to }
    }
    const observedAt = Date.parse(generatedAt)
    const outcomes = new Map(records.map(record => [record.id, firstResponseOutcome(record, observedAt)]))
    const current = calculatePeriod(records, filters, outcomes)
    const allCustomers = [...new Map(records.map((record) => [record.customerId, { id: record.customerId, name: record.customerName }])).values()]
      .sort((a, b) => a.name.localeCompare(b.name, "pl"))
    const namedChannels = [...new Map(records.map((record) => [channelKey(record), record])).values()]
    const channelNames = new Map<string, number>()
    for (const { sourceChannel } of namedChannels) channelNames.set(sourceChannel, (channelNames.get(sourceChannel) ?? 0) + 1)
    const allChannels = namedChannels.map((record) => ({ value: channelKey(record), platform: record.platform,
      label: (channelNames.get(record.sourceChannel) ?? 0) > 1
        ? `${record.sourceChannel} · ${channelLabels[record.platform]} · ${record.customerName}` : record.sourceChannel }))
      .sort((a, b) => a.label.localeCompare(b.label, "pl"))
    const allStatuses = [...new Map(records.map((record) => [statusDimension(record), { value: statusDimension(record), label: dimensionLabel(record) }])).values()]
      .sort((a, b) => a.label.localeCompare(b.label, "pl"))
    const statusStates = [...new Set(current.createdRecords.map(statusDimension))]
    const statusLabels = new Map(current.createdRecords.map((record) => [statusDimension(record), dimensionLabel(record)]))

    const sourceDistribution = distribution<Channel>(
      ["slack", "teams", "telegram", "email", "whatsapp", "discord", "teams_personal"],
      (platform) => ({ slack: "Slack", teams: "Microsoft Teams", telegram: "Telegram", email: "E-mail", whatsapp: "WhatsApp", discord: "Discord", teams_personal: "Teams Free" })[platform],
      (platform) => current.createdRecords.filter((record) => record.platform === platform).length,
    )
    const statusDistribution = distribution(
      statusStates,
      (status) => statusLabels.get(status) ?? status,
      (status) => current.createdRecords.filter((record) => statusDimension(record) === status).length,
    )
    const comparisonFilters = filters.comparePrevious ? previousPeriod(filters) : undefined
    const comparisonPeriod = comparisonFilters ? calculatePeriod(records, comparisonFilters, outcomes) : undefined
    const result: AnalyticsResult = {
      filters,
      lastUpdatedAt: generatedAt,
      reportingTimezone: timezone,
      reportingDate: today,
      comparison: comparisonFilters && comparisonPeriod
        ? {
            filters: comparisonFilters,
            label: `${comparisonFilters.dateFrom}-${comparisonFilters.dateTo}`,
            kpis: comparisonPeriod.kpis,
          }
        : undefined,
      kpis: current.kpis,
      timeSeries: current.timeSeries,
      slaTimeSeries: current.slaTimeSeries,
      sourceDistribution,
      statusDistribution,
      slaAttention: {
        overdueSupportResponses: current.createdRecords.filter(record =>
          (record.operationalDeadlineKind === "FRT" || record.operationalDeadlineKind === "NRT")
            && record.operationalDeadlineState === "BREACHED",
        ).length,
        dueCustomerFollowUps: current.createdRecords.filter(record =>
          record.operationalDeadlineKind === "FOLLOW_UP" && record.operationalDeadlineState === "FOLLOW_UP_DUE",
        ).length,
      },
      backlogAgeDistribution: calculateBacklogAge(current.backlogRecords, periodEndMs(filters.dateTo, timezone, observedAt)),
      clientPerformance: calculateClientPerformance(current, outcomes),
      tagPerformance: calculateTagPerformance(current.resolvedRecords, outcomes, comparisonPeriod?.resolvedRecords),
      heatmap: calculateHeatmap(current.createdRecords),
      responseTimeSeries: current.responseTimeSeries,
      userPerformance: calculateUserPerformance(current, outcomes, users, filters.userId),
      currentWork: includeCurrentWork ? current.backlogRecords.map((record) => ({
        id: record.id,
        reference: record.reference ?? record.id,
        customerId: record.customerId,
        customerName: record.customerName,
        platform: record.platform,
        sourceChannel: record.sourceChannel,
        status: statusDimension(record),
        statusLabel: dimensionLabel(record),
        userName: record.userName,
        createdAt: record.createdAt,
        operationalDeadlineKind: record.operationalDeadlineKind,
        operationalDeadlineState: record.operationalDeadlineState,
      })) : undefined,
      options: {
        users,
        customers: allCustomers,
        channels: allChannels,
        statuses: allStatuses,
        tags: [...new Set(records.flatMap((record) => record.tags))].sort((a, b) => a.localeCompare(b, "pl")),
        firstResponseOutcomes: (Object.keys(firstResponseLabels) as FirstResponseOutcome[])
          .map(value => ({ value, label: firstResponseLabels[value] })),
      },
    }
    return result
}
