"use client"

import { locale } from "@/lib/i18n/catalog"
import { translate as t } from "@/lib/i18n/catalog"
import { useT } from "@/lib/i18n/provider"
import { useEffect, useMemo, useState, type ReactNode } from "react"
import {
  Activity,
  AlertTriangle,
  ArrowDown,
  ArrowUp,
  ArrowUpDown,
  BarChart3,
  CheckCircle2,
  ChevronDown,
  Clock3,
  Download,
  Funnel,
  Gauge,
  Inbox,
  Info,
  RefreshCw,
  TimerReset,
} from "lucide-react"
import {
  Bar,
  BarChart,
  CartesianGrid,
  Line,
  LineChart,
  ResponsiveContainer,
  Tooltip as RechartsTooltip,
  XAxis,
  YAxis,
} from "recharts"
import { PageHeader } from "@/components/layout/page-header"
import { Button } from "@/components/ui/button"
import {
  DropdownMenu,
  DropdownMenuContent,
  DropdownMenuItem,
  DropdownMenuTrigger,
} from "@/components/ui/dropdown-menu"
import { Input } from "@/components/ui/input"
import { Popover, PopoverContent, PopoverTrigger } from "@/components/ui/popover"
import {
  Select,
  SelectContent,
  SelectItem,
  SelectTrigger,
  SelectValue,
} from "@/components/ui/select"
import { Switch } from "@/components/ui/switch"
import {
  Table,
  TableBody,
  TableCell,
  TableHead,
  TableHeader,
  TableRow,
} from "@/components/ui/table"
import {
  Tooltip,
  TooltipContent,
  TooltipProvider,
  TooltipTrigger,
} from "@/components/ui/tooltip"
import { EmptyState, ErrorState } from "@/components/design-system/data-states"
import { ALL_VALUE } from "@/components/design-system/filter-bar"
import { notify } from "@/components/design-system/notify"
import { DashboardPageSkeleton } from "@/components/design-system/page-skeletons"
import { PlatformMark } from "@/components/design-system/platform-mark"
import { InitialsAvatar } from "@/components/design-system/initials-avatar"
import { analyticsExportSheets } from "@/components/statistics/export-sheets"
import type {
  AnalyticsDatePreset,
  AnalyticsFilters,
  AnalyticsKpis,
  AnalyticsResult,
  BacklogAgePoint,
  ClientPerformance,
  DistributionPoint,
  HeatmapPoint,
  TagPerformance,
  UserPerformance,
} from "@/lib/domain/analytics"
import { channelLabels } from "@/lib/domain/labels"
import type { Channel } from "@/lib/domain/shared"
import { formatDuration, formatNumber, formatPercent } from "@/lib/format"
import { analyticsPresetRange, reportingDate } from "@/lib/services/analytics"
import { buildCsv, buildXlsx, downloadFile } from "@/lib/services/analytics-export"
import { useAiStatus, useAnalytics, useCurrentUser } from "@/lib/services/queries"
import { cn } from "@/lib/utils"

type DatePreset = AnalyticsDatePreset | "custom"
type AnalyticsSelection = "platform" | "status" | "customer" | "tag"
const chartTooltipStyle = {
  backgroundColor: "var(--popover)",
  border: "1px solid var(--usi-bd2)",
  borderRadius: "var(--usi-rs)",
  color: "var(--popover-foreground)",
  boxShadow: "var(--usi-shadow)",
  fontSize: 12,
}
const platformColors: Record<Channel, string> = {
  slack: "var(--usi-ac)",
  teams: "var(--usi-teams)",
  telegram: "var(--usi-telegram)",
  email: "var(--usi-orange)",
  whatsapp: "var(--usi-ok)",
  discord: "var(--usi-vio)",
  teams_personal: "var(--usi-viot)",
}
const statusColors: Record<string, string> = {
  new: "var(--usi-okl)", open: "var(--usi-ac)", verification: "var(--usi-ac)",
  waiting_on_customer: "var(--usi-infot)", waiting_for_customer: "var(--usi-infot)", partially_ignored: "var(--usi-rkl)",
  ignored: "var(--usi-brl)", resolved: "var(--usi-pal)",
}

function customerLabel(id: string | undefined, name: string) {
  return id === "unassigned" || id === "00000000-0000-0000-0000-000000000000" ? t("Nie przypisano") : name
}

const metricDefinitions = {
  created: "Case’y utworzone w wybranym okresie i zgodne ze wszystkimi aktywnymi filtrami.",
  resolved: "Case’y rozwiązane w wybranym okresie, niezależnie od daty ich utworzenia.",
  ignored: "Case’y zignorowane w wybranym okresie; nie są liczone jako rozwiązane.",
  claimed: "Case’y przejęte przez użytkownika w wybranym okresie.",
  backlog: "Liczba nierozwiązanych case’ów aktywnych na koniec analizowanego okresu.",
  sla: "Odsetek spraw z pierwszą odpowiedzią w terminie wśród spraw z rozstrzygniętym wynikiem SLA pierwszej odpowiedzi.",
  userSla: "Odsetek terminowych pierwszych odpowiedzi wysłanych przez tego użytkownika w sprawach z wybranego okresu.",
  breached: "Sprawy utworzone w wybranym okresie, w których przekroczono pierwotny termin pierwszej odpowiedzi.",
  claim: "Średni czas w godzinach pracy od utworzenia case’a do przejęcia go przez agenta.",
  response: "Średni czas w godzinach pracy od utworzenia case’a do pierwszej wiadomości wysłanej przez wsparcie.",
  median: "Połowa pierwszych odpowiedzi została wysłana w czasie równym lub krótszym od tej wartości.",
  p90: "90% pierwszych odpowiedzi zostało wysłanych w czasie równym lub krótszym od tej wartości.",
  resolution: "Średni czas od utworzenia case’a do jego finalnego zamknięcia.",
} as const

const presets: [DatePreset, string][] = [
  ["today", "Dziś"],
  ["yesterday", "Wczoraj"],
  ["7days", "7 dni"],
  ["30days", "30 dni"],
  ["90days", "90 dni"],
  ["this_month", "Ten miesiąc"],
  ["previous_month", "Poprzedni miesiąc"],
  ["custom", "Własny zakres"],
]

export default function StatisticsRoute() {
  const user = useCurrentUser().data
  if (!user) return null
  return user.effectivePermissions.includes("view_global_statistics") ? <TeamStatistics /> : <OwnStatistics userId={user.id} />
}

const ownPresets = presets.filter(([value]) => ["7days", "30days", "90days", "this_month"].includes(value))

/** DEC-ROLES-001: a person sees only a few basic numbers about their own work; the API returns nothing else. */
function OwnStatistics({ userId }: { userId: string }) {
  const t = useT()
  const [preset, setPreset] = useState<AnalyticsDatePreset>("7days")
  const query = useAnalytics(useMemo<AnalyticsFilters>(() => ({ dateFrom: "", dateTo: "", datePreset: preset, userId, comparePrevious: true }), [preset, userId]))
  const data = query.data
  const label = getComparisonLabel(preset, data?.comparison?.label)
  const cards = data && ([
    ["backlog", t("Twoje otwarte sprawy"), formatNumber(data.kpis.backlog), Inbox, "info", t("Sprawy przypisane do Ciebie, które nie są jeszcze zamknięte."), "lower"],
    ["resolved", t("Rozwiązane"), formatNumber(data.kpis.resolved), CheckCircle2, "success", t("Twoje sprawy zamknięte w wybranym okresie."), "higher"],
    ["averageFirstResponseMinutes", t("Śr. pierwsza odpowiedź"), formatMaybeDuration(data.kpis.averageFirstResponseMinutes), TimerReset, "violet", t("Średni czas w godzinach pracy, po którym wysyłasz pierwszą odpowiedź."), "lower"],
    ["averageResolutionMinutes", t("Śr. całkowity czas rozwiązania"), formatMaybeDuration(data.kpis.averageResolutionMinutes), Clock3, "neutral", t(metricDefinitions.resolution), "lower"],
  ] as const)
  return (
    <TooltipProvider>
      <PageHeader title={t("Moje statystyki")} description={t("Podstawowe liczby o Twojej pracy. Widzisz je Ty i administratorzy.")}
        actions={<Button variant="outline" onClick={() => void query.refetch()} disabled={query.isFetching}><RefreshCw className={cn("size-[15px]", query.isFetching && "animate-spin")} /> {t("Odśwież")}</Button>} />
      <main className="usi-scroll min-h-0 flex-1 overflow-y-auto bg-panel">
        <div className="mx-auto flex w-full max-w-[1760px] flex-col gap-4 p-3 md:px-7 md:pb-8 md:pt-5">
          <div role="group" aria-label={t("Zakres czasu")} className="flex flex-wrap items-center gap-1.5">
            {ownPresets.map(([value, text]) => (
              <button key={value} type="button" className="usi-pre" aria-pressed={preset === value} onClick={() => setPreset(value as AnalyticsDatePreset)}>{t(text)}</button>
            ))}
          </div>
          {query.isLoading ? <DashboardPageSkeleton />
            : query.isError || !data || !cards ? <div className="usi-card"><ErrorState onRetry={() => void query.refetch()} /></div>
              : <section data-own-statistics className="grid gap-3 sm:grid-cols-2 xl:grid-cols-4" aria-label={t("Moje statystyki")}>
                {cards.map(([key, name, value, icon, tone, definition, direction]) => (
                  <MetricCard key={key} metricKey={key} label={name} value={value} icon={icon} tone={tone} definition={definition} direction={direction}
                    current={data.kpis[key]} previous={data.comparison?.kpis[key]} comparisonLabel={label} />
                ))}
              </section>}
        </div>
      </main>
    </TooltipProvider>
  )
}

function TeamStatistics() {
  const t = useT()
  const [preset, setPreset] = useState<DatePreset>("7days")
  const [customFrom, setCustomFrom] = useState("")
  const [customTo, setCustomTo] = useState("")
  const [comparePrevious, setComparePrevious] = useState(true)
  const [user, setUser] = useState(ALL_VALUE)
  const [customer, setCustomer] = useState(ALL_VALUE)
  const [platform, setPlatform] = useState(ALL_VALUE)
  const [sourceChannel, setSourceChannel] = useState(ALL_VALUE)
  const [status, setStatus] = useState(ALL_VALUE)
  const [dashboardView, setDashboardView] = useState<"overview" | "details">("overview")
  const [slaOutcome, setSlaOutcome] = useState(ALL_VALUE)
  const [resolutionReason, setResolutionReason] = useState(ALL_VALUE)
  const [deadlineState, setDeadlineState] = useState(ALL_VALUE)
  const [tag, setTag] = useState(ALL_VALUE)
  const [clock, setClock] = useState(() => Date.now())

  useEffect(() => {
    const timer = window.setInterval(() => setClock(Date.now()), 1_000)
    return () => window.clearInterval(timer)
  }, [])

  const filters = useMemo<AnalyticsFilters>(
    () => ({
      dateFrom: preset === "custom" ? customFrom : "",
      dateTo: preset === "custom" ? customTo : "",
      datePreset: preset === "custom" ? undefined : preset,
      userId: user === ALL_VALUE ? undefined : user,
      customerId: customer === ALL_VALUE ? undefined : customer,
      platform: platform === ALL_VALUE ? undefined : (platform as Channel),
      sourceChannel: sourceChannel === ALL_VALUE ? undefined : sourceChannel,
      status: status === ALL_VALUE ? undefined : status,
      firstResponseOutcome: slaOutcome === ALL_VALUE ? undefined : slaOutcome as AnalyticsFilters["firstResponseOutcome"],
      resolutionReason: resolutionReason === ALL_VALUE ? undefined : resolutionReason as AnalyticsFilters["resolutionReason"],
      deadlineState: deadlineState === ALL_VALUE ? undefined : deadlineState as AnalyticsFilters["deadlineState"],
      tag: tag === ALL_VALUE ? undefined : tag,
      comparePrevious,
    }),
    [comparePrevious, customer, customFrom, customTo, deadlineState, platform, preset, resolutionReason, slaOutcome, sourceChannel, status, tag, user],
  )
  const analyticsQuery = useAnalytics(filters)
  const analytics = analyticsQuery.data
  const today = analytics?.reportingDate ?? reportingDate(clock, "UTC")
  const dateRange = preset === "custom" ? { from: customFrom, to: customTo } : analyticsPresetRange(preset, today)
  const updatedSecondsAgo = analyticsQuery.dataUpdatedAt
    ? Math.max(0, Math.floor((clock - analyticsQuery.dataUpdatedAt) / 1_000))
    : 0

  const resetFilters = () => {
    setPreset("7days")
    setComparePrevious(true)
    setUser(ALL_VALUE)
    setCustomer(ALL_VALUE)
    setPlatform(ALL_VALUE)
    setSourceChannel(ALL_VALUE)
    setStatus(ALL_VALUE)
    setSlaOutcome(ALL_VALUE)
    setResolutionReason(ALL_VALUE)
    setDeadlineState(ALL_VALUE)
    setTag(ALL_VALUE)
  }

  const extraFilters = [resolutionReason, deadlineState, tag].filter((value) => value !== ALL_VALUE).length
  const filtersChanged = preset !== "7days" || !comparePrevious || extraFilters > 0 || [user, customer, platform, sourceChannel, status, slaOutcome].some((value) => value !== ALL_VALUE)

  const exportData = (format: "csv" | "xlsx") => {
    if (!analytics) return
    try {
      const sheets = analyticsExportSheets(analytics, t, customerLabel)
      const name = `usi-${t("statystyki")}-${analytics.filters.dateFrom}-${analytics.filters.dateTo}.${format}`
      if (format === "csv") downloadFile(name, buildCsv(sheets), "text/csv;charset=utf-8")
      else downloadFile(name, buildXlsx(sheets), "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet")
    } catch {
      notify.error(t("Nie udało się przygotować eksportu"))
    }
  }

  const applyDimension = (dimension: AnalyticsSelection, value: string) => {
    if (dimension === "platform") { setPlatform(value); setSourceChannel(ALL_VALUE) }
    else if (dimension === "status") setStatus(value)
    else if (dimension === "tag") setTag(value)
    else setCustomer(value)
  }

  return (
    <TooltipProvider>
      <PageHeader
        title={t("Statystyki")}
        description={t("Wyniki operacyjne, SLA i efektywność zespołu wsparcia")}
        actions={(
          <>
            <p className="hidden items-center gap-[7px] text-[12.5px] text-muted-foreground md:flex">
              <span aria-hidden="true" className={cn("size-2 rounded-full bg-[var(--usi-okl)]", analyticsQuery.isFetching && "animate-pulse")} />
              <span>{t("Dane na żywo ·")} {analyticsQuery.isFetching ? t("aktualizacja…") : t("aktualizacja {{value0}} s temu", { value0: updatedSecondsAgo })}</span>
            </p>
            <Button variant="outline" onClick={() => void analyticsQuery.refetch()} disabled={analyticsQuery.isFetching}>
              <RefreshCw className={cn("size-[15px]", analyticsQuery.isFetching && "animate-spin")} /> {t("Odśwież")} </Button>
            <DropdownMenu>
              <DropdownMenuTrigger disabled={!analytics} render={<Button variant="outline"><Download className="size-[15px]" /> {t("Eksportuj")} <ChevronDown className="size-3.5" /></Button>} />
              <DropdownMenuContent align="end" className="min-w-40 p-1.5">
                <DropdownMenuItem onClick={() => exportData("csv")}>CSV</DropdownMenuItem>
                <DropdownMenuItem onClick={() => exportData("xlsx")}>XLSX</DropdownMenuItem>
              </DropdownMenuContent>
            </DropdownMenu>
          </>
        )}
      />

      <main className="usi-scroll min-h-0 flex-1 overflow-y-auto bg-panel">
        <div className="mx-auto flex w-full max-w-[1760px] flex-col gap-4 p-3 md:px-7 md:pb-8 md:pt-5">
          <section aria-label={t("Filtry statystyk")} className="usi-card flex flex-col gap-3 px-4 py-3.5">
            <div className="flex flex-wrap items-center gap-1.5">
              <span className="mr-1 text-xs font-medium text-muted-foreground">{t("Zakres czasu")}</span>
              {presets.map(([value, label]) => (
                <button key={value} type="button" className="usi-pre" aria-pressed={preset === value} onClick={() => {
                  if (value === "custom" && !customFrom) {
                    setCustomFrom(dateRange.from)
                    setCustomTo(dateRange.to)
                  }
                  setPreset(value)
                }}>{t(label)}</button>
              ))}
              <label className="ml-auto flex items-center gap-[9px] rounded-md border border-border bg-surface2 px-2.5 py-1.5 text-[12.5px] font-medium">
                <Switch checked={comparePrevious} onCheckedChange={setComparePrevious} aria-label={t("Porównaj z poprzednim okresem")} />
                {t("Porównaj z poprzednim okresem")} </label>
            </div>

            {preset === "custom" && (
              <div className="flex flex-wrap items-end gap-3 rounded-md border border-border bg-surface2 p-3">
                <label className="grid gap-1.5 text-xs font-medium text-muted-foreground">
                  {t("Data od")} <Input
                    type="date"
                    value={customFrom}
                    max={today}
                    onChange={(event) => {
                      const value = event.target.value
                      if (!value) return
                      setCustomFrom(value)
                      if (value > customTo) setCustomTo(value)
                    }}
                    className="w-44"
                  />
                </label>
                <label className="grid gap-1.5 text-xs font-medium text-muted-foreground">
                  {t("Data do")} <Input
                    type="date"
                    value={customTo}
                    min={customFrom}
                    max={today}
                    onChange={(event) => {
                      const value = event.target.value
                      if (!value) return
                      setCustomTo(value)
                      if (value < customFrom) setCustomFrom(value)
                    }}
                    className="w-44"
                  />
                </label>
                <span className="pb-2 text-xs text-muted-foreground">{t("Zakres nie może obejmować przyszłych dat.")}</span>
              </div>
            )}

            <div className="grid items-end gap-2.5 border-t border-border pt-3 sm:grid-cols-2 lg:grid-cols-3 xl:grid-cols-[repeat(5,minmax(0,1fr))_minmax(0,1.3fr)_auto]">
              <DashboardFilterSelect value={user} onChange={setUser} label={t("Właściciel sprawy")} allLabel={t("Wszyscy właściciele")} options={(analytics?.options.users ?? []).map((item) => ({ value: item.id, label: item.fullName }))} />
              <DashboardFilterSelect value={customer} onChange={setCustomer} label={t("Klient")} allLabel={t("Wszyscy klienci")} options={(analytics?.options.customers ?? []).map((item) => ({ value: item.id, label: customerLabel(item.id, item.name) }))} />
              <DashboardFilterSelect value={platform} onChange={(value) => { setPlatform(value); setSourceChannel(ALL_VALUE) }} label={t("Platforma")} allLabel={t("Wszystkie platformy")} options={(Object.entries(channelLabels) as [Channel, string][]).map(([value, label]) => ({ value, label }))} />
              <DashboardFilterSelect value={sourceChannel} onChange={setSourceChannel} label={t("Kanał")} allLabel={t("Wszystkie kanały")} options={(analytics?.options.channels ?? []).filter((item) => platform === ALL_VALUE || item.platform === platform).map((item) => ({ value: item.value, label: item.label }))} />
              <DashboardFilterSelect value={status} onChange={setStatus} label={t("Status")} allLabel={t("Wszystkie statusy")} options={(analytics?.options.statuses ?? []).map((item) => ({ ...item, label: t(item.label) }))} />
              <DashboardFilterSelect value={slaOutcome} onChange={setSlaOutcome} label={t("Wynik SLA pierwszej odpowiedzi")} allLabel={t("Wszystkie wyniki SLA pierwszej odpowiedzi")} options={(analytics?.options.firstResponseOutcomes ?? []).map((item) => ({ value: item.value, label: t(item.label) }))} />
              <Popover>
                <PopoverTrigger render={<Button variant="outline" className={cn(extraFilters > 0 && "border-softbd bg-soft text-softink")} />}>
                  <Funnel className="size-3.5" /> {t("Więcej filtrów")}{extraFilters > 0 && ` (${extraFilters})`}
                </PopoverTrigger>
                <PopoverContent align="end" className="flex w-72 flex-col gap-3 p-3">
                  <DashboardFilterSelect value={resolutionReason} onChange={setResolutionReason} label={t("Sposób zamknięcia")} allLabel={t("Wszystkie sposoby zamknięcia")}
                    options={[{ value: "resolved", label: t("Rozwiązane") }, { value: "not_applicable", label: t("Nie dotyczy") }, { value: "spam", label: "Spam" }]} />
                  <DashboardFilterSelect value={deadlineState} onChange={setDeadlineState} label={t("Bieżący stan terminu")} allLabel={t("Wszystkie stany terminu")}
                    options={[{ value: "ON_TRACK", label: t("W normie") }, { value: "WARNING", label: t("Zagrożone") }, { value: "BREACHED", label: t("Po terminie") }, { value: "FOLLOW_UP_DUE", label: t("Kontakt z klientem wymagany") }]} />
                  <DashboardFilterSelect value={tag} onChange={setTag} label={t("Tag")} allLabel={t("Wszystkie tagi")}
                    options={(analytics?.options.tags ?? []).map((item) => ({ value: item, label: item }))} />
                </PopoverContent>
              </Popover>
            </div>

            <div className="flex flex-wrap items-center justify-end gap-2">
              {filtersChanged && <Button variant="ghost" size="sm" onClick={resetFilters}>{t("Wyczyść filtry")}</Button>}
              <span className="usi-chip usi-c-pa usi-mono-p">{formatRange(dateRange.from, dateRange.to)}{analytics && ` · ${analytics.reportingTimezone}`}</span>
            </div>
          </section>

          {analyticsQuery.isLoading ? (
            <DashboardPageSkeleton />
          ) : analyticsQuery.isError || !analytics ? (
            <div className="usi-card"><ErrorState onRetry={() => void analyticsQuery.refetch()} /></div>
          ) : analytics.kpis.created + analytics.kpis.resolved + analytics.kpis.ignored + analytics.kpis.claimed + analytics.kpis.backlog === 0 ? (
            <div className="usi-card"><EmptyState icon={BarChart3} title={t("Brak danych dla wybranego zakresu")} description={t("Zmień daty lub filtry, aby zobaczyć statystyki.")} action={<Button variant="outline" onClick={resetFilters}>{t("Pokaż ostatnie 7 dni")}</Button>} /></div>
          ) : (
            <AnalyticsDashboard data={analytics} preset={preset} onSelect={applyDimension} view={dashboardView} onViewChange={setDashboardView} />
          )}
        </div>
      </main>
    </TooltipProvider>
  )
}

function AnalyticsDashboard({ data, preset, onSelect, view, onViewChange: setView }: { data: AnalyticsResult; preset: DatePreset; onSelect: (dimension: AnalyticsSelection, value: string) => void; view: "overview" | "details"; onViewChange: (view: "overview" | "details") => void }) {
  const t = useT()
  // DEC-SCREEN-REVIEW-P2-001 (#27): an overview with the four numbers a team lead checks first; every chart and
  // table stays one click away under "Szczegóły".
  const comparisonLabel = getComparisonLabel(preset, data.comparison?.label)
  const metricCards: Array<{
    metricKey: keyof AnalyticsKpis
    label: string
    value: string
    icon: typeof Inbox
    tone: MetricTone
    definition: string
    direction: MetricDirection
    percentagePoints?: boolean
  }> = [
    { metricKey: "created", label: t("Utworzone"), value: formatNumber(data.kpis.created), icon: Inbox, tone: "primary", definition: t(metricDefinitions.created), direction: "neutral" },
    { metricKey: "resolved", label: t("Rozwiązane"), value: formatNumber(data.kpis.resolved), icon: CheckCircle2, tone: "success", definition: t(metricDefinitions.resolved), direction: "higher" },
    { metricKey: "ignored", label: t("Zignorowane"), value: formatNumber(data.kpis.ignored), icon: Activity, tone: "neutral", definition: t(metricDefinitions.ignored), direction: "neutral" },
    { metricKey: "claimed", label: t("Przejęte"), value: formatNumber(data.kpis.claimed), icon: Inbox, tone: "info", definition: t(metricDefinitions.claimed), direction: "higher" },
    { metricKey: "backlog", label: t("Aktualny backlog"), value: formatNumber(data.kpis.backlog), icon: Activity, tone: "info", definition: t(metricDefinitions.backlog), direction: "lower" },
    { metricKey: "slaFirstResponsePercentage", label: t("SLA – pierwsza odpowiedź"), value: formatMaybePercent(data.kpis.slaFirstResponsePercentage), icon: Gauge, tone: "success", definition: t(metricDefinitions.sla), direction: "higher", percentagePoints: true },
    { metricKey: "breachedSla", label: t("Przekroczony SLA pierwszej odpowiedzi"), value: formatNumber(data.kpis.breachedSla), icon: AlertTriangle, tone: "danger", definition: t(metricDefinitions.breached), direction: "lower" },
    { metricKey: "averageClaimMinutes", label: t("Śr. czas przejęcia"), value: formatMaybeDuration(data.kpis.averageClaimMinutes), icon: Clock3, tone: "warning", definition: t(metricDefinitions.claim), direction: "lower" },
    { metricKey: "averageFirstResponseMinutes", label: t("Śr. pierwsza odpowiedź"), value: formatMaybeDuration(data.kpis.averageFirstResponseMinutes), icon: TimerReset, tone: "violet", definition: t(metricDefinitions.response), direction: "lower" },
    { metricKey: "averageResolutionMinutes", label: t("Śr. całkowity czas rozwiązania"), value: formatMaybeDuration(data.kpis.averageResolutionMinutes), icon: CheckCircle2, tone: "neutral", definition: t(metricDefinitions.resolution), direction: "lower" },
    { metricKey: "averageWorkingResolutionMinutes", label: t("Śr. czas pracy do rozwiązania"), value: formatMaybeDuration(data.kpis.averageWorkingResolutionMinutes), icon: Clock3, tone: "neutral", definition: t("Czas w godzinach pracy, z wyłączeniem odnotowanych okresów oczekiwania."), direction: "lower" },
  ]

  const overviewKeys: Array<keyof AnalyticsKpis> = ["backlog", "resolved", "slaFirstResponsePercentage", "averageFirstResponseMinutes"]
  const tabs = (
    <div role="tablist" aria-label={t("Widok statystyk")} className="flex gap-1 border-b border-border">
      {([["overview", t("Przegląd")], ["details", t("Szczegóły")]] as const).map(([value, label]) => (
        <button key={value} type="button" role="tab" aria-selected={view === value} data-statistics-view={value} onClick={() => setView(value)}
          className={cn("-mb-px border-b-2 px-3 py-2 text-[13px] font-medium", view === value ? "border-primary text-foreground" : "border-transparent text-muted-foreground hover:text-foreground")}>{label}</button>
      ))}
    </div>
  )
  if (view === "overview") return (
    <div className="flex flex-col gap-4">
      {tabs}
      <section role="tabpanel" data-statistics-overview className="grid gap-3 sm:grid-cols-2 xl:grid-cols-4" aria-label={t("Przegląd")}>
        {overviewKeys.map((key) => {
          const item = metricCards.find((card) => card.metricKey === key)!
          const { metricKey, ...rest } = item
          return <MetricCard key={metricKey} metricKey={metricKey} {...rest} label={key === "backlog" ? t("Otwarte sprawy teraz") : rest.label}
            current={data.kpis[metricKey]} previous={data.comparison?.kpis[metricKey]} comparisonLabel={comparisonLabel} />
        })}
      </section>
      <TagPerformanceCard data={data.tagPerformance} onSelect={(value) => onSelect("tag", value)} />
      <p className="text-[12.5px] text-muted-foreground">{t("Wykresy, rozkłady i wyniki zespołu są w zakładce Szczegóły.")}</p>
    </div>
  )

  return (
    <div className="flex flex-col gap-4">
      {tabs}
      <section className="grid gap-3 sm:grid-cols-2 xl:grid-cols-4" aria-label={t("Najważniejsze wskaźniki")}>
        {metricCards.map(({ metricKey, ...item }) => (
          <MetricCard
            key={metricKey}
            metricKey={metricKey}
            {...item}
            current={data.kpis[metricKey]}
            previous={data.comparison?.kpis[metricKey]}
            comparisonLabel={comparisonLabel}
          />
        ))}
      </section>

      <ResponseSlaSummary data={data} />

      <div className="grid gap-4 xl:grid-cols-[minmax(0,.72fr)_minmax(0,1.45fr)]">
        <BacklogAgeCard data={data.backlogAgeDistribution} />
        <ClientPerformanceTable data={data.clientPerformance} onSelect={(customerId) => onSelect("customer", customerId)} />
      </div>

      <div className="grid gap-4 xl:grid-cols-2">
        <ChartCard title={t("Utworzone, rozwiązane i backlog w czasie")} description={t("Wolumen spraw oraz liczba aktywnych na koniec każdego dnia.")}
          legend={[[t("Utworzone"), "var(--usi-ac)"], [t("Rozwiązane"), "var(--usi-okl)"], ["Backlog", "var(--usi-rkl)"]]}>
          <ResponsiveContainer key={locale()} width="100%" height="100%" minWidth={0}>
            <LineChart data={data.timeSeries} margin={{ top: 8, right: 18, bottom: 0, left: 0 }} accessibilityLayer>
              <CartesianGrid stroke="var(--usi-bd)" vertical={false} />
              <XAxis dataKey="date" tickFormatter={formatShortDate} tick={axisTick} tickLine={false} axisLine={false} minTickGap={20} />
              <YAxis allowDecimals={false} tick={axisTick} tickLine={false} axisLine={false} width={32} />
              <RechartsTooltip contentStyle={chartTooltipStyle} labelFormatter={formatLongDate} />
              <Line type="linear" dataKey="created" name={t("Utworzone")} stroke="var(--usi-ac)" strokeWidth={2} dot={false} activeDot={{ r: 4 }} isAnimationActive={false} />
              <Line type="linear" dataKey="resolved" name={t("Rozwiązane")} stroke="var(--usi-okl)" strokeWidth={2} dot={false} activeDot={{ r: 4 }} isAnimationActive={false} />
              <Line type="linear" dataKey="backlog" name="Backlog" stroke="var(--usi-rkl)" strokeWidth={2} strokeDasharray="4 4" dot={false} activeDot={{ r: 4 }} isAnimationActive={false} />
            </LineChart>
          </ResponsiveContainer>
        </ChartCard>

        <ChartCard title={t("SLA – pierwsza odpowiedź w czasie")} description={t("Rozstrzygnięte wyniki SLA pierwszej odpowiedzi według daty utworzenia sprawy.")}
          legend={[[t("W terminie"), "var(--usi-okl)"], [t("Przekroczony termin"), "var(--usi-brl)"]]}>
          <ResponsiveContainer key={locale()} width="100%" height="100%" minWidth={0}>
            <BarChart data={data.slaTimeSeries} stackOffset="expand" margin={{ top: 8, right: 8, bottom: 0, left: 0 }} accessibilityLayer>
              <CartesianGrid stroke="var(--usi-bd)" vertical={false} />
              <XAxis dataKey="date" tickFormatter={formatShortDate} tick={axisTick} tickLine={false} axisLine={false} minTickGap={22} />
              <YAxis ticks={[0, 0.5, 1]} tickFormatter={(value: number) => `${Math.round(value * 100)}%`} tick={axisTick} tickLine={false} axisLine={false} width={42} />
              <RechartsTooltip contentStyle={chartTooltipStyle} labelFormatter={formatLongDate} cursor={{ fill: "var(--usi-faint)" }} />
              <Bar dataKey="met" name={t("W terminie")} stackId="sla" fill="var(--usi-okl)" maxBarSize={40} isAnimationActive={false} />
              <Bar dataKey="breached" name={t("Przekroczony termin")} stackId="sla" fill="var(--usi-brl)" maxBarSize={40} isAnimationActive={false} />
            </BarChart>
          </ResponsiveContainer>
        </ChartCard>
      </div>

      <div className="grid gap-4 xl:grid-cols-2">
        <DistributionCard title={t("Źródła case’ów")} description={t("Udział platform w utworzonych sprawach.")} data={data.sourceDistribution} colors={data.sourceDistribution.map((item) => platformColors[item.state])} onSelect={(value) => onSelect("platform", value)} />
        <DistributionCard title={t("Statusy case’ów")} description={t("Dynamiczny rozkład statusów biznesowych.")} data={data.statusDistribution} colors={data.statusDistribution.map((item) => statusColors[item.state.toLowerCase()] ?? "var(--usi-pal)")} onSelect={(value) => onSelect("status", value)} />
      </div>

      <div className="grid gap-4 xl:grid-cols-2">
        <ChartCard title={t("Średnia pierwsza odpowiedź w czasie")} description={t("Trend średniej, mediany i P90 czasu pierwszej odpowiedzi.")}
          legend={[[t("Średnia"), "var(--usi-ac)"], [t("Mediana / P50"), "var(--usi-okl)"], ["P90", "var(--usi-rkl)"]]}>
          <ResponsiveContainer key={locale()} width="100%" height="100%" minWidth={0}>
            <LineChart data={data.responseTimeSeries} margin={{ top: 8, right: 18, bottom: 0, left: 0 }} accessibilityLayer>
              <CartesianGrid stroke="var(--usi-bd)" vertical={false} />
              <XAxis dataKey="date" tickFormatter={formatShortDate} tick={axisTick} tickLine={false} axisLine={false} minTickGap={20} />
              <YAxis unit=" min" tick={axisTick} tickLine={false} axisLine={false} width={52} />
              <RechartsTooltip contentStyle={chartTooltipStyle} labelFormatter={formatLongDate} formatter={(value) => [`${Math.round(Number(value ?? 0))} min`, t("Czas")]} />
              <Line type="linear" dataKey="averageMinutes" name={t("Średnia")} stroke="var(--usi-ac)" strokeWidth={2} dot={false} isAnimationActive={false} />
              <Line type="linear" dataKey="medianMinutes" name={t("Mediana / P50")} stroke="var(--usi-okl)" strokeWidth={2} strokeDasharray="4 4" dot={false} isAnimationActive={false} />
              <Line type="linear" dataKey="p90Minutes" name="P90" stroke="var(--usi-rkl)" strokeWidth={2} dot={false} isAnimationActive={false} />
            </LineChart>
          </ResponsiveContainer>
        </ChartCard>
        <HeatmapCard data={data.heatmap} />
      </div>

      <TagPerformanceCard data={data.tagPerformance} onSelect={(value) => onSelect("tag", value)} />
      <PerformanceTable data={data.userPerformance} />
      {data.currentWork && <CurrentWorkTable data={data.currentWork} />}
    </div>
  )
}

function Section({ title, description, aside, children, className }: { title: string; description: string; aside?: ReactNode; children: ReactNode; className?: string }) {
  return (
    <section data-slot="card" className={cn("usi-card usi-section", className)}>
      <header className="flex flex-wrap items-start gap-3">
        <div className="min-w-0 flex-1">
          <h2>{title}</h2>
          <p>{description}</p>
        </div>
        {aside}
      </header>
      {children}
    </section>
  )
}

/** Tables run to the card edges, as in the reference. */
function EdgeTable({ children, className }: { children: ReactNode; className?: string }) {
  return <div className="-mx-[18px] -mb-4 mt-2.5 overflow-x-auto"><Table className={cn("[&_tbody_tr:last-child_td]:border-0", className)}>{children}</Table></div>
}

function ResponseSlaSummary({ data }: { data: AnalyticsResult }) {
  const t = useT()
  const metrics = [
    { label: "Sprawy z historycznym naruszeniem SLA odpowiedzi", value: data.kpis.historicalSupportBreachedCases, previous: data.comparison?.kpis.historicalSupportBreachedCases, definition: "Każda sprawa z co najmniej jednym zapisanym naruszeniem SLA pierwszej lub kolejnej odpowiedzi jest liczona raz." },
    { label: "Sprawy z naruszeniem SLA kolejnej odpowiedzi", value: data.kpis.nextResponseBreachedCases, previous: data.comparison?.kpis.nextResponseBreachedCases, definition: "Sprawy z zapisanym naruszeniem SLA kolejnej odpowiedzi. Wielokrotne naruszenia w tej samej sprawie są liczone raz." },
    { label: "Bieżące odpowiedzi wsparcia po terminie", value: data.slaAttention.overdueSupportResponses, definition: "Aktywne terminy pierwszej lub kolejnej odpowiedzi, które minęły do chwili odświeżenia danych.", tone: "text-destructive" },
    { label: "Sprawy wymagające kontaktu z klientem", value: data.slaAttention.dueCustomerFollowUps, definition: "Aktywne terminy kontaktu z klientem, które minęły do chwili odświeżenia danych i nie są naruszeniami SLA odpowiedzi wsparcia.", tone: "text-[var(--usi-rkt)]" },
  ]
  return (
    <Section title={t("SLA odpowiedzi i kontakt z klientem")} description={t("Sprawy utworzone w wybranym okresie, z uwzględnieniem aktywnych filtrów.")}>
      <dl className="mt-3 grid gap-2.5 sm:grid-cols-2 xl:grid-cols-4">
        {metrics.map(({ label, value, previous, definition, tone }) => (
          <div className="rounded-[var(--usi-r)] border border-border bg-surface2 px-3.5 py-3" key={label}>
            <dt className="text-ink2"><MetricLabel label={t(label)} definition={definition} /></dt>
            <dd className={cn("usi-kv usi-mono-p mt-1.5 !text-[22px]", tone)}>{formatNumber(value)}</dd>
            <p className="mt-0.5 text-xs text-muted-foreground">
              {previous !== undefined ? t("Poprzedni okres: {{value0}}", { value0: formatNumber(previous) }) : tone ? t("Stan z ostatniego odświeżenia") : "\u00a0"}
            </p>
          </div>
        ))}
      </dl>
    </Section>
  )
}

const workStatusChip: Record<string, string> = {
  new: "usi-c-ok", open: "usi-c-vi", verification: "usi-c-vi", waiting_on_customer: "usi-c-in",
  waiting_for_customer: "usi-c-in", partially_ignored: "usi-c-rk", ignored: "usi-c-pa", resolved: "usi-c-pa",
}

function CurrentWorkTable({ data }: { data: NonNullable<AnalyticsResult["currentWork"]> }) {
  const t = useT()
  return (
    <Section title={t("Aktualna praca")} description={t("Widok administracyjny aktywnych spraw, właścicieli i bieżącego stanu SLA.")} className="min-w-0">
      <EdgeTable>
        <TableHeader><TableRow><TableHead>Case</TableHead><TableHead>{t("Klient")}</TableHead><TableHead>{t("Źródło")}</TableHead><TableHead>{t("Status")}</TableHead><TableHead>{t("Właściciel")}</TableHead><TableHead>SLA</TableHead><TableHead className="text-right">{t("Utworzono")}</TableHead></TableRow></TableHeader>
        <TableBody>{data.map((item) => <TableRow key={item.id}>
          <TableCell><a className="usi-ref usi-mono text-xs text-link hover:underline" href={"/cases?caseId=" + encodeURIComponent(item.id)}>{item.reference}</a></TableCell>
          <TableCell>{customerLabel(item.customerId, item.customerName)}</TableCell>
          <TableCell><span className="inline-flex items-center gap-1.5"><PlatformMark channel={item.platform} size="xs" />{item.sourceChannel}</span></TableCell>
          <TableCell><span className={cn("usi-chip", workStatusChip[item.status.toLowerCase()] ?? "usi-c-pa")}>{t(item.statusLabel)}</span></TableCell>
          <TableCell>{item.userName ?? t("Nieprzypisany")}</TableCell>
          <TableCell>{item.operationalDeadlineState ? (
            <span className={cn("usi-chip usi-mono-p", item.operationalDeadlineState === "BREACHED" ? "usi-c-br"
              : item.operationalDeadlineState === "WARNING" || item.operationalDeadlineState === "FOLLOW_UP_DUE" ? "usi-c-rk"
              : item.operationalDeadlineKind === "FOLLOW_UP" ? "usi-c-pa" : "usi-c-ok")}>
              {item.operationalDeadlineKind === "FOLLOW_UP"
                ? t(item.operationalDeadlineState === "FOLLOW_UP_DUE" ? "Kontakt z klientem wymagany" : "Oczekuje na klienta")
                : `${item.operationalDeadlineKind} · ${t(item.operationalDeadlineState === "BREACHED" ? "Po terminie" : item.operationalDeadlineState === "WARNING" ? "Zagrożone" : "W normie")}`}
            </span>
          ) : "—"}</TableCell>
          <TableCell className="usi-mono-p text-right text-muted-foreground">{new Intl.DateTimeFormat(locale(), { dateStyle: "short", timeStyle: "short" }).format(new Date(item.createdAt))}</TableCell>
        </TableRow>)}</TableBody>
      </EdgeTable>
    </Section>
  )
}

type MetricTone = "primary" | "success" | "info" | "warning" | "violet" | "danger" | "neutral"
type MetricDirection = "higher" | "lower" | "neutral"

const metricTones: Record<MetricTone, string> = {
  primary: "bg-soft text-softink",
  success: "bg-[var(--usi-ok)] text-[var(--usi-okt)]",
  info: "bg-[var(--usi-info)] text-[var(--usi-infot)]",
  warning: "bg-[var(--usi-rk)] text-[var(--usi-rkt)]",
  violet: "bg-[var(--usi-vio)] text-[var(--usi-viot)]",
  danger: "bg-[var(--usi-br)] text-[var(--usi-brt)]",
  neutral: "bg-[var(--usi-pa)] text-[var(--usi-pat)]",
}

function MetricCard({
  metricKey,
  label,
  value,
  icon: Icon,
  definition,
  tone,
  current,
  previous,
  direction,
  percentagePoints = false,
  comparisonLabel,
}: {
  metricKey: string
  label: string
  value: string
  icon: typeof Inbox
  definition: string
  tone: MetricTone
  current: number | null
  previous?: number | null
  direction: MetricDirection
  percentagePoints?: boolean
  comparisonLabel: string
}) {
  return (
    <div data-metric={metricKey} className="usi-card usi-kpi">
      <div className="usi-kl">
        <MetricLabel label={label} definition={definition} />
        <span aria-hidden="true" className={cn("usi-kic", metricTones[tone])}><Icon className="size-[15px]" strokeWidth={1.9} /></span>
      </div>
      <p className="usi-kv truncate">{value}</p>
      {previous !== undefined && <KpiDelta current={current} previous={previous} direction={direction} percentagePoints={percentagePoints} label={comparisonLabel} />}
    </div>
  )
}

function KpiDelta({ current, previous, direction, percentagePoints, label }: { current: number | null; previous: number | null; direction: MetricDirection; percentagePoints: boolean; label: string }) {
  const t = useT()
  if (current === null || previous === null) return <p className="usi-kd">{t("Brak danych do porównania")}</p>
  const rawDelta = current - previous
  const delta = percentagePoints ? rawDelta * 100 : previous ? rawDelta / previous * 100 : undefined
  if (delta === undefined) return <p className="usi-kd">{t("Brak wartości w poprzednim okresie")}</p>
  const unchanged = Math.abs(delta) < 0.05
  const improved = direction === "lower" ? delta < 0 : delta > 0
  const tone = unchanged || direction === "neutral" ? "usi-flat" : improved ? "usi-good" : "usi-bad"
  const Icon = delta >= 0 ? ArrowUp : ArrowDown
  return (
    <p className="usi-kd">
      <span className={cn("inline-flex items-center gap-0.5 tabular-nums", tone)}><Icon aria-hidden="true" className="size-3" />{Math.abs(delta).toLocaleString(locale(), { maximumFractionDigits: 1 })}{percentagePoints ? t(" p.p.") : "%"}</span>
      {" "}{label}
    </p>
  )
}

function MetricLabel({ label, definition }: { label: string; definition: string }) {
  return (
    <span className="inline-flex min-w-0 items-center gap-1.5 text-[12.5px] font-medium">
      <span>{label}</span>
      <MetricHint label={label} definition={definition} />
    </span>
  )
}

function MetricHint({ label, definition }: { label: string; definition: string }) {
  const t = useT()
  return (
    <Tooltip>
      <TooltipTrigger render={<span role="button" tabIndex={0} className="rounded-sm text-muted-foreground hover:text-foreground focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-ring" aria-label={t("Definicja: {{value0}}", { value0: label })} />}><Info className="size-[13px]" /></TooltipTrigger>
      <TooltipContent className="max-w-72 normal-case tracking-normal">{t(definition)}</TooltipContent>
    </Tooltip>
  )
}

function ChartCard({ title, description, legend, children }: { title: string; description: string; legend: [string, string][]; children: ReactNode }) {
  return (
    <Section title={title} description={description} className="min-w-0" aside={
      <ul data-chart-legend className="flex flex-wrap gap-3">
        {legend.map(([label, color]) => <li key={label} className="usi-lg"><i aria-hidden="true" style={{ background: color }} />{label}</li>)}
      </ul>
    }>
      <div className="mt-2 h-[244px] w-full min-w-0">{children}</div>
    </Section>
  )
}

function DistributionCard({ title, description, data, colors, onSelect }: { title: string; description: string; data: DistributionPoint[]; colors: string[]; onSelect: (state: string) => void }) {
  const t = useT()
  return (
    <Section title={title} description={description} className="min-w-0">
      <div aria-hidden="true" className="mb-2.5 mt-3.5 flex h-2.5 gap-0.5 overflow-hidden rounded-[5px] bg-border">
        {data.map((item, index) => item.value > 0 && <span key={item.state} style={{ flex: item.value, background: colors[index] }} />)}
      </div>
      <ul>
        {data.map((item, index) => (
          <li key={item.state}>
            <button type="button" onClick={() => onSelect(item.state)} title={t("Filtruj statystyki: {{value0}}", { value0: t(item.label) })} className="flex w-full items-center gap-2 rounded py-1 text-left text-[13px] hover:bg-muted">
              <span aria-hidden="true" className="size-2.5 shrink-0 rounded-[3px]" style={{ backgroundColor: colors[index] }} />
              <span className="min-w-0 flex-1 truncate">{t(item.label)}</span>
              <span className="usi-mono-p font-semibold tabular-nums">{formatNumber(item.value)}</span>
              <span className="usi-mono-p w-[42px] text-right text-muted-foreground tabular-nums">{formatPercent(item.percentage)}</span>
            </button>
          </li>
        ))}
      </ul>
    </Section>
  )
}

function BacklogAgeCard({ data }: { data: BacklogAgePoint[] }) {
  const t = useT()
  const max = Math.max(...data.map((item) => item.value), 1)
  return (
    <Section title={t("Wiek aktywnych zgłoszeń")} description={t("Wiek backlogu na koniec analizowanego okresu.")} className="min-w-0">
      <ul className="mt-2.5">
        {data.map((item) => (
          <li key={item.bucket} className="grid grid-cols-[88px_minmax(0,1fr)_28px] items-center gap-2.5 py-[5px] text-[12.5px]">
            <span className="text-ink2">{t(item.label)}</span>
            <span aria-hidden="true" className="h-2.5 overflow-hidden rounded-[5px] bg-border"><span className={cn("block h-full rounded-[5px]", item.bucket === "over_3d" ? "bg-[var(--usi-brl)]" : "bg-primary")} style={{ width: `${Math.max(item.value ? 4 : 0, item.value / max * 100)}%` }} /></span>
            <span className="usi-mono-p text-right font-semibold tabular-nums">{formatNumber(item.value)}</span>
          </li>
        ))}
      </ul>
    </Section>
  )
}

function ClientPerformanceTable({ data, onSelect }: { data: ClientPerformance[]; onSelect: (customerId: string) => void }) {
  const t = useT()
  const [showAll, setShowAll] = useState(false)
  return (
    <Section title={t("Case’y według klienta")} description={t("Najaktywniejsi klienci i jakość ich obsługi.")} className="min-w-0">
      <EdgeTable className="[&_td]:px-2.5 [&_th]:px-2.5">
        <TableHeader><TableRow><TableHead>{t("Klient")}</TableHead><TableHead className="text-right">{t("Utworzone")}</TableHead><TableHead className="text-right">{t("Rozwiązane")}</TableHead><TableHead className="text-right">{t("Nie dotyczy")}</TableHead><TableHead className="text-right">Spam</TableHead><TableHead className="text-right"><span className="inline-flex items-center gap-1">SLA<MetricHint label={t("SLA – pierwsza odpowiedź")} definition={metricDefinitions.sla} /></span></TableHead><TableHead className="text-right">{t("Śr. odpowiedź")}</TableHead><TableHead className="text-right">{t("Śr. rozwiązanie")}</TableHead></TableRow></TableHeader>
        <TableBody>
          {(showAll ? data : data.slice(0, 6)).map((item) => (
            <TableRow key={item.customerId}>
              <TableCell><button type="button" className="rounded text-left hover:underline" onClick={() => onSelect(item.customerId)} title={t("Filtruj statystyki: {{value0}}", { value0: customerLabel(item.customerId, item.customerName) })}>{customerLabel(item.customerId, item.customerName)}</button></TableCell>
              <TableCell className="usi-mono-p text-right tabular-nums">{item.created}</TableCell>
              <TableCell className="usi-mono-p text-right tabular-nums">{item.resolved}</TableCell>
              <TableCell className="usi-mono-p text-right tabular-nums">{item.notApplicable}</TableCell>
              <TableCell className="usi-mono-p text-right tabular-nums">{item.spam}</TableCell>
              <TableCell className="text-right"><SlaBadge value={item.slaPercentage} /></TableCell>
              <TableCell className="usi-mono-p text-right tabular-nums">{formatMaybeDuration(item.averageResponseMinutes)}</TableCell>
              <TableCell className="usi-mono-p text-right tabular-nums">{formatMaybeDuration(item.averageResolutionMinutes)}</TableCell>
            </TableRow>
          ))}
        </TableBody>
      </EdgeTable>
      {data.length > 6 && <button type="button" aria-expanded={showAll} onClick={() => setShowAll(!showAll)} className="usi-btn usi-btn-g usi-btn-sm mt-2 !text-link">
        {showAll ? t("Pokaż mniej") : t("Pokaż wszystkich ({{value0}})", { value0: data.length })}
      </button>}
    </Section>
  )
}

/** DEC-AI-CASE-TAGS-001: what the resolved Cases were about. */
function TagPerformanceCard({ data, onSelect }: { data: TagPerformance[]; onSelect: (tag: string) => void }) {
  const t = useT()
  const enabled = useAiStatus().data?.caseTagsAvailable
  const tagged = data.some((item) => item.tag)
  const compared = data.some((item) => item.previousResolved !== undefined)
  return (
    <Section title={t("Tagi zamkniętych spraw")} description={t("Czego dotyczyły sprawy rozwiązane w wybranym okresie. Tag nadaje AI po zamknięciu.")} className="min-w-0">
      {!tagged ? <p data-tags-empty className="mt-3 text-[13px] text-muted-foreground">
        {enabled ? t("W tym okresie nie ma jeszcze otagowanych spraw. Tag pojawia się zwykle do minuty po zamknięciu.")
          : t("Tagowanie jest wyłączone. Administrator włącza je w Ustawienia → AI i tłumaczenie.")}
      </p> : <EdgeTable className="[&_td]:px-2.5 [&_th]:px-2.5">
        <TableHeader><TableRow><TableHead>{t("Tag")}</TableHead><TableHead className="w-[28%]">{t("Udział")}</TableHead><TableHead className="text-right">{t("Rozwiązane")}</TableHead>{compared && <TableHead className="text-right">{t("Poprzedni okres")}</TableHead>}<TableHead className="text-right"><span className="inline-flex items-center gap-1">SLA<MetricHint label={t("SLA – pierwsza odpowiedź")} definition={metricDefinitions.sla} /></span></TableHead><TableHead className="text-right">{t("Śr. rozwiązanie")}</TableHead></TableRow></TableHeader>
        <TableBody>{data.map((item) => <TableRow key={item.tag ?? ""} data-tag-row={item.tag ?? ""}>
          <TableCell>{item.tag
            ? <button type="button" className="rounded text-left hover:underline" onClick={() => onSelect(item.tag!)} title={t("Filtruj statystyki: {{value0}}", { value0: item.tag })}>{item.tag}</button>
            : <span className="text-muted-foreground">{t("Bez tagu")}</span>}</TableCell>
          <TableCell><span className="flex items-center gap-2">
            <span aria-hidden="true" className="h-2 min-w-0 flex-1 overflow-hidden rounded bg-border"><span className={cn("block h-full rounded", item.tag ? "bg-primary" : "bg-[var(--usi-pal)]")} style={{ width: `${item.share * 100}%` }} /></span>
            <span className="usi-mono-p w-[42px] text-right tabular-nums">{formatPercent(item.share)}</span>
          </span></TableCell>
          <TableCell className="usi-mono-p text-right tabular-nums">{formatNumber(item.resolved)}</TableCell>
          {compared && <TableCell className="usi-mono-p text-right text-muted-foreground tabular-nums">{formatNumber(item.previousResolved ?? 0)}</TableCell>}
          <TableCell className="text-right"><SlaBadge value={item.slaPercentage} /></TableCell>
          <TableCell className="usi-mono-p text-right tabular-nums">{formatMaybeDuration(item.averageResolutionMinutes)}</TableCell>
        </TableRow>)}</TableBody>
      </EdgeTable>}
    </Section>
  )
}

function HeatmapCard({ data }: { data: HeatmapPoint[] }) {
  const t = useT()
  const hours = [0, 3, 6, 9, 12, 15, 18, 21]
  const days = [t("Pon"), t("Wt"), t("Śr"), t("Czw"), t("Pt"), t("Sob"), t("Nd")]
  const max = Math.max(...data.map((item) => item.value), 1)
  const getPoint = (dayIndex: number, hour: number) => data.find((item) => item.dayIndex === dayIndex && item.hour === hour)
  return (
    <Section title={t("Heatmapa zgłoszeń")} description={t("Natężenie nowych spraw według dnia tygodnia i godziny.")} className="min-w-0">
      <div className="mt-3 grid grid-cols-[34px_repeat(8,minmax(0,1fr))] gap-1">
        {days.map((day, dayIndex) => (
          <HeatmapRow key={day} day={day} dayIndex={dayIndex} hours={hours} max={max} getPoint={getPoint} />
        ))}
        <span />
        {hours.map((hour) => <span key={hour} className="usi-mono-p text-center text-[10.5px] text-muted-foreground">{String(hour).padStart(2, "0")}</span>)}
      </div>
      <div className="mt-2.5 flex items-center justify-end gap-2 text-[11.5px] text-muted-foreground">
        {t("Mało")}<span aria-hidden="true" className="h-2 w-20 rounded bg-[linear-gradient(90deg,var(--usi-soft),var(--usi-ac))]" />{t("Dużo")}
      </div>
    </Section>
  )
}

function HeatmapRow({ day, dayIndex, hours, max, getPoint }: { day: string; dayIndex: number; hours: number[]; max: number; getPoint: (dayIndex: number, hour: number) => HeatmapPoint | undefined }) {
  const t = useT()
  return (
    <>
      <span className="text-[11.5px] leading-[26px] text-muted-foreground">{day}</span>
      {hours.map((hour) => {
        const value = getPoint(dayIndex, hour)?.value ?? 0
        const label = t("{{value0}}, {{value1}}:00–{{value2}}:00 · {{value3}} case’ów", { value0: day, value1: hour, value2: hour + 3, value3: value })
        return <span key={`${day}-${hour}`} role="img" aria-label={label} title={label} data-heat={value} className="h-[26px] rounded bg-primary" style={{ opacity: 0.08 + value / max * 0.92 }} />
      })}
    </>
  )
}

type SortKey = keyof UserPerformance

function PerformanceTable({ data }: { data: UserPerformance[] }) {
  const t = useT()
  const [sort, setSort] = useState<{ key: SortKey; direction: "asc" | "desc" }>({ key: "resolved", direction: "desc" })
  const sortedData = useMemo(() => [...data].sort((a, b) => {
    const left = a[sort.key]
    const right = b[sort.key]
    const result = typeof left === "string" && typeof right === "string" ? left.localeCompare(right, "pl") : Number(left) - Number(right)
    return sort.direction === "asc" ? result : -result
  }), [data, sort])

  const setSorting = (key: SortKey) => setSort((current) => ({ key, direction: current.key === key && current.direction === "desc" ? "asc" : "desc" }))

  return (
    <Section title={t("Wyniki użytkowników")} description={t("Szczegółowa aktywność, czasy odpowiedzi i jakość SLA w wybranym okresie.")} className="min-w-0">
      <EdgeTable className="min-w-[1080px] [&_td]:px-2.5 [&_th]:px-2.5">
        <TableHeader>
          <TableRow>
            <SortableHead label={t("Użytkownik")} sortKey="userName" sort={sort} onSort={setSorting} />
            <SortableHead label={t("Aktualnie przypisane")} sortKey="currentlyAssigned" sort={sort} onSort={setSorting} align="right" definition={metricDefinitions.backlog} />
            <SortableHead label={t("Przejęte")} sortKey="claimed" sort={sort} onSort={setSorting} align="right" />
            <SortableHead label={t("Rozwiązane")} sortKey="resolved" sort={sort} onSort={setSorting} align="right" />
            <SortableHead label={t("Nie dotyczy")} sortKey="notApplicable" sort={sort} onSort={setSorting} align="right" />
            <SortableHead label="Spam" sortKey="spam" sort={sort} onSort={setSorting} align="right" />
            <SortableHead label={t("Śr. przejęcie")} sortKey="averageClaimMinutes" sort={sort} onSort={setSorting} align="right" definition={metricDefinitions.claim} />
            <SortableHead label={t("Mediana odpowiedzi")} sortKey="medianResponseMinutes" sort={sort} onSort={setSorting} align="right" definition={metricDefinitions.median} />
            <SortableHead label={t("P90 odpowiedzi")} sortKey="p90ResponseMinutes" sort={sort} onSort={setSorting} align="right" definition={metricDefinitions.p90} />
            <SortableHead label={t("Śr. rozwiązanie")} sortKey="averageResolutionMinutes" sort={sort} onSort={setSorting} align="right" definition={metricDefinitions.resolution} />
            <SortableHead label="SLA" hint={t("SLA – pierwsza odpowiedź")} sortKey="slaPercentage" sort={sort} onSort={setSorting} align="right" definition={metricDefinitions.userSla} />
          </TableRow>
        </TableHeader>
        <TableBody>
          {sortedData.length === 0 && <TableRow data-user-performance-empty>
            <TableCell colSpan={11} className="py-6 text-center text-[13px] text-muted-foreground">{t("Brak użytkowników z pracą w wybranym okresie.")}</TableCell>
          </TableRow>}
          {sortedData.map((item) => (
            <TableRow key={item.userId}>
              <TableCell><span className="inline-flex items-center gap-2"><InitialsAvatar name={item.userName} size={26} />{item.userName}</span></TableCell>
              <TableCell className="usi-mono-p text-right tabular-nums">{item.currentlyAssigned}</TableCell>
              <TableCell className="usi-mono-p text-right tabular-nums">{item.claimed}</TableCell>
              <TableCell className="usi-mono-p text-right tabular-nums">{item.resolved}</TableCell>
              <TableCell className="usi-mono-p text-right tabular-nums">{item.notApplicable}</TableCell>
              <TableCell className="usi-mono-p text-right tabular-nums">{item.spam}</TableCell>
              <TableCell className="usi-mono-p text-right tabular-nums">{formatMaybeDuration(item.averageClaimMinutes)}</TableCell>
              <TableCell className="usi-mono-p text-right tabular-nums">{formatMaybeDuration(item.medianResponseMinutes)}</TableCell>
              <TableCell className="usi-mono-p text-right tabular-nums">{formatMaybeDuration(item.p90ResponseMinutes)}</TableCell>
              <TableCell className="usi-mono-p text-right tabular-nums">{formatMaybeDuration(item.averageResolutionMinutes)}</TableCell>
              <TableCell className="text-right"><SlaBadge value={item.slaPercentage} /></TableCell>
            </TableRow>
          ))}
        </TableBody>
      </EdgeTable>
    </Section>
  )
}

function SortableHead({ label, hint, sortKey, sort, onSort, align = "left", definition }: { label: string; hint?: string; sortKey: SortKey; sort: { key: SortKey; direction: "asc" | "desc" }; onSort: (key: SortKey) => void; align?: "left" | "right"; definition?: string }) {
  const t = useT()
  const Icon = sort.key !== sortKey ? ArrowUpDown : sort.direction === "asc" ? ArrowUp : ArrowDown
  return (
    <TableHead aria-sort={sort.key !== sortKey ? undefined : sort.direction === "asc" ? "ascending" : "descending"} className={cn(align === "right" && "text-right")}>
      <button type="button" onClick={() => onSort(sortKey)} className={cn("inline-flex items-center gap-1 whitespace-nowrap uppercase tracking-[inherit] hover:text-foreground", align === "right" && "justify-end")}>
        {label}{definition && <Tooltip><TooltipTrigger render={<span role="button" tabIndex={0} aria-label={t("Definicja: {{value0}}", { value0: hint ?? label })} />}><Info className="size-3" /></TooltipTrigger><TooltipContent className="max-w-72 normal-case tracking-normal">{t(definition)}</TooltipContent></Tooltip>}<Icon aria-hidden="true" className="size-3 opacity-60" />
      </button>
    </TableHead>
  )
}

function SlaBadge({ value }: { value: number | null }) {
  if (value === null) return <span className="usi-chip usi-c-pa">—</span>
  return <span className={cn("usi-chip usi-mono-p tabular-nums", value >= 0.85 ? "usi-c-ok" : value >= 0.7 ? "usi-c-rk" : "usi-c-br")}>{formatPercent(value)}</span>
}

function DashboardFilterSelect({ value, onChange, options, label, allLabel }: { value: string; onChange: (value: string) => void; options: { value: string; label: string }[]; label: string; allLabel: string }) {
  const selectedLabel = value === ALL_VALUE ? allLabel : options.find((option) => option.value === value)?.label ?? allLabel
  return (
    <div className="usi-fs">
      <span aria-hidden="true" className="truncate">{label}</span>
      <Select value={value} onValueChange={(next) => onChange(String(next))}>
        <SelectTrigger className="w-full min-w-0" aria-label={label}>
          <SelectValue className="truncate">{selectedLabel}</SelectValue>
        </SelectTrigger>
        <SelectContent>
          <SelectItem value={ALL_VALUE}>{allLabel}</SelectItem>
          {options.map((option) => <SelectItem key={option.value} value={option.value}>{option.label}</SelectItem>)}
        </SelectContent>
      </Select>
    </div>
  )
}

const axisTick = { fill: "var(--usi-mu)", fontSize: 11 }

function formatMaybeDuration(value: number | null) {
  return value === null ? "—" : formatDuration(value)
}

function formatMaybePercent(value: number | null) {
  return value === null ? "—" : formatPercent(value)
}

function getComparisonLabel(preset: DatePreset, range?: string) {
  if (preset === "7days") return t("vs poprzednie 7 dni")
  if (preset === "30days") return t("vs poprzednie 30 dni")
  if (preset === "90days") return t("vs poprzednie 90 dni")
  return range ? `vs ${range}` : t("vs poprzedni okres")
}

function formatShortDate(value: string) {
  return new Intl.DateTimeFormat(locale(), { day: "2-digit", month: "2-digit" }).format(new Date(`${value}T12:00:00.000Z`))
}

function formatLongDate(value: ReactNode) {
  if (typeof value !== "string") return String(value ?? "")
  return new Intl.DateTimeFormat(locale(), { day: "numeric", month: "long", year: "numeric" }).format(new Date(`${value}T12:00:00.000Z`))
}

function formatRange(from: string, to: string) {
  const format = (value: string) => value
    ? new Intl.DateTimeFormat(locale(), { day: "2-digit", month: "2-digit", year: "numeric" }).format(new Date(`${value}T12:00:00.000Z`))
    : "—"
  return `${format(from)} – ${format(to)}`
}
