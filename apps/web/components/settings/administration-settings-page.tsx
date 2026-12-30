"use client"

import { CallbackAddress, ProviderConnectionStatus } from "./provider-connection-status"
import { useProviderSetup, useTelegramAccountAvailability } from "@/lib/services/queries"
import { composeOooTemplate, insertAtCursor, oooSeparator, oooVariables, splitOooTemplate, unknownOooVariables, type OooLanguage } from "@/lib/domain/out-of-office"
import { durationUnitMinutes, splitDuration, toMinutes as durationToMinutes, type DurationUnit } from "@/lib/domain/duration-units"
import { copyMondayToWorkdays, dateRange, maxExceptionRangeDays, timeZoneOptions, withPolishHolidays } from "@/lib/domain/schedule-helpers"
import { TelegramAccountDialog } from "./telegram-account-dialog"
import { EmailMailboxDialog } from "./email-mailbox-dialog"
import { WhatsAppNumberDialog } from "./whatsapp-number-dialog"
import { TelegramBotDialog } from "./telegram-bot-dialog"
import { DiscordServerDialog } from "./discord-server-dialog"
import { TeamsPersonalDialog } from "./teams-personal-dialog"
import { ConnectChannelWizard } from "./connect-channel-wizard"
import { IntegrationGuide, ProviderSetupLinks } from "./integration-guide"
import { IntegrationResyncPanel } from "./integration-resync-panel"
import { TeamsConversationModeControl } from "./teams-conversation-mode"
import { SenderModeSetting } from "./sender-mode-control"
import { isTelegramAccount } from "@/lib/domain/administration"

import { userError } from "@/lib/i18n/errors"
import { locale } from "@/lib/i18n/catalog"
import { translate as t } from "@/lib/i18n/catalog"
import { LanguageSelector, useT } from "@/lib/i18n/provider"
import { useEffect, useMemo, useRef, useState, type ReactNode } from "react"
import {
  BellRing,
  BookOpen,
  Building2,
  CalendarClock,
  CheckCircle2,
  Circle,
  Clock3,
  Info,
  Mail,
  MessageSquareText,
  MoonStar,
  Pencil,
  PlugZap,
  Plus,
  Radio,
  RefreshCw,
  Send,
  Settings2,
  ShieldCheck,
  Smartphone,
  Timer,
  Trash2,
  TriangleAlert,
  Unplug,
  Route,
  Sparkles,
} from "lucide-react"
import { Badge } from "@/components/ui/badge"
import { Button } from "@/components/ui/button"
import { Card, CardContent, CardDescription, CardHeader, CardTitle } from "@/components/ui/card"
import {
  Dialog,
  DialogClose,
  DialogContent,
  DialogDescription,
  DialogFooter,
  DialogHeader,
  DialogTitle,
} from "@/components/ui/dialog"
import { Input } from "@/components/ui/input"
import { Label } from "@/components/ui/label"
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
import { ConfirmDialog } from "@/components/design-system/confirm-dialog"
import { ErrorState } from "@/components/design-system/data-states"
import { SettingsPageSkeleton } from "@/components/design-system/page-skeletons"
import { notify } from "@/components/design-system/notify"
import { PlatformMark } from "@/components/design-system/platform-mark"
import { SettingsLayout, useSettingsNavigation, type SettingsEntry, type SettingsGroup } from "./settings-layout"
import { SettingsSection } from "./settings-section"
import { MailNotificationRules, MailSettingsPanel } from "./mail-settings-panel"
import { EnabledState, Field, Notice, SaveButton, SettingSwitch, SettingsCard, notificationTypeLabels } from "./settings-primitives"
import {
  allAdministrationPermissions,
  administrationPermissionLabels,
} from "@/lib/domain/administration"
import type {
  AdministrationPermission,
  AdministrationSettings,
  ChannelGroupingStrategy,
  GeneralSettings,
  ManagedChannel,
  ManagedCustomer,
  ManagedIntegration,
  NotificationDestination,
  NotificationDelivery,
  NotificationType,
  OutOfOfficeSettings,
  RolePermissions,
  ScheduleException,
  SlaSettings,
  WorkScheduleSettings,
} from "@/lib/domain/administration"
import type { TwoFactorPolicy } from "@/lib/domain/two-factor"
import { channelLabels } from "@/lib/domain/labels"
import { RoutingRulesPanel } from "./routing-rules-panel"
import { AiSettingsPanel } from "./ai-settings-panel"
import { formatDate, formatDateTime } from "@/lib/format"
import {
  useAdministrationSettings,
  useAdministrationSettingsActions,
  useCustomerUsage,
} from "@/lib/services/queries"
import type { AdministrationSectionInput } from "@/lib/services/queries"

/** Sections appear only when the account may use them; the API enforces the same permissions on its own. */
export function AdministrationSettingsPage({ initialTab = "general", permissions }: { initialTab?: string; permissions: readonly string[] }) {
  const t = useT()
  const settingsQuery = useAdministrationSettings(permissions)
  const may = (permission: AdministrationPermission) => permissions.includes(permission)
  const actions = useAdministrationSettingsActions()
  const data = settingsQuery.data
  const unavailableIntegrations = data?.integrations.filter((item) => item.status !== "enabled") ?? []
  const [adding, setAdding] = useState<ManagedIntegration["platform"]>()
  const section = (render: (data: AdministrationSettings) => ReactNode) =>
    settingsQuery.isLoading ? <SettingsPageSkeleton />
      : settingsQuery.isError || !data ? <div className="usi-card"><ErrorState onRetry={() => void settingsQuery.refetch()} /></div>
      : render(data)

  const all: (Omit<SettingsGroup, "entries"> & { entries: (SettingsEntry & { needs?: AdministrationPermission })[] })[] = [
    {
      label: "Obszar roboczy",
      entries: [
        { value: "general", label: "Ogólne", icon: Settings2, content: section((data) => <><SetupChecklist data={data} may={may} /><GeneralPanel data={data.general} actions={actions} /></>) },
        { value: "schedule", needs: "manage_schedule", label: "Godziny pracy", icon: CalendarClock, content: section((data) => data.schedule && <SchedulePanel data={data.schedule} actions={actions} />) },
        { value: "out-of-office", needs: "manage_schedule", label: "Poza biurem", icon: MoonStar, content: section((data) => data.outOfOffice && <OutOfOfficePanel data={data.outOfOffice} actions={actions} />) },
        { value: "notifications", needs: "manage_notifications", label: "Powiadomienia", icon: BellRing, content: section((data) => <div className="grid gap-6"><NotificationsPanel data={data.notifications} deliveries={data.notificationDeliveries ?? []} integrations={data.integrations} channels={data.channels} actions={actions} /><MailNotificationRules /></div>) },
        { value: "routing", needs: "manage_integrations", label: "Reguły", icon: Route, content: section((data) => <RoutingRulesPanel channels={data.channels} customers={data.customers} />) },
        { value: "ai", label: "AI i tłumaczenie", icon: Sparkles, content: <AiSettingsPanel /> },
      ],
    },
    {
      label: "Poziomy usług",
      entries: [{ value: "sla", needs: "manage_sla", label: "SLA", icon: Timer, content: section((data) => data.sla && <SlaPanel data={data.sla} schedule={data.schedule} actions={actions} />) }],
    },
    {
      label: "Połączenia",
      entries: [
        { value: "integrations", needs: "manage_integrations", label: "Integracje", icon: PlugZap, attention: unavailableIntegrations.length ? t("Nie wszystkie integracje są włączone") : undefined, content: section((data) => <IntegrationsPanel data={data.integrations} customers={data.customers} actions={actions} adding={adding} added={() => setAdding(undefined)} />) },
        { value: "channels", needs: "manage_integrations", label: "Kanały", icon: Radio, content: section((data) => <ChannelsPanel data={data.channels} integrations={data.integrations} customers={data.customers} actions={actions} />) },
        { value: "customers", label: "Klienci", icon: Building2, content: section((data) => <CustomersPanel data={data.customers} actions={actions} />) },
        { value: "mail", label: "Poczta systemowa", icon: Mail, content: <MailSettingsPanel /> },
        { value: "guide", needs: "manage_integrations", label: "Instrukcja połączeń", icon: BookOpen, content: <GuidePanel add={setAdding} /> },
      ],
    },
    {
      label: "Dostęp",
      entries: [
        { value: "permissions", needs: "manage_users", label: "Uprawnienia", icon: ShieldCheck, content: section((data) => <PermissionsPanel data={data.rolePermissions} actions={actions} />) },
        { value: "sign-in", needs: "manage_users", label: "Logowanie dwuetapowe", icon: Smartphone, content: section((data) => <TwoFactorPolicyPanel policy={data.twoFactorPolicy} actions={actions} />) },
      ],
    },
  ]
  const groups: SettingsGroup[] = all
    .map((group) => ({ ...group, entries: group.entries.filter((entry) => !entry.needs || may(entry.needs)) }))
    .filter((group) => group.entries.length > 0)

  return (
    <SettingsLayout initialTab={initialTab} subtitle={t("Zasady pracy skrzynki, integracje i uprawnienia zespołu")} groups={groups}
      headerAction={
        <Button variant="ghost" size="icon-sm" className="text-muted-foreground" aria-label={t("Odśwież")} title={t("Odśwież")}
          onClick={() => void settingsQuery.refetch()} disabled={settingsQuery.isFetching}>
          <RefreshCw className={settingsQuery.isFetching ? "animate-spin" : undefined} />
        </Button>
      } />
  )
}

type SettingsActions = ReturnType<typeof useAdministrationSettingsActions>

/** "Configure HDInbox" checklist: every step is derived from saved settings, not tracked separately. */
function SetupChecklist({ data, may }: { data: AdministrationSettings; may: (permission: AdministrationPermission) => boolean }) {
  const t = useT()
  const open = useSettingsNavigation()
  const allSteps: { tab: string; needs?: AdministrationPermission; label: string; hint: string; done: boolean }[] = [
    { tab: "customers", label: t("Dodaj klienta"), hint: t("Klient grupuje kanały i sprawy jednej firmy."), done: data.customers.some((customer) => customer.active) },
    { tab: "integrations", needs: "manage_integrations", label: t("Podłącz i włącz kanał komunikacji"), hint: t("Slack, Microsoft Teams, Telegram lub e-mail."), done: data.integrations.some((integration) => integration.status === "enabled") },
    { tab: "channels", needs: "manage_integrations", label: t("Przypisz kanały do klientów"), hint: t("Tylko monitorowane kanały tworzą sprawy."), done: data.channels.some((channel) => channel.active && !channel.ignored && Boolean(channel.customerId)) },
    { tab: "schedule", needs: "manage_schedule", label: t("Ustaw godziny pracy"), hint: t("Od nich zależą terminy SLA i odpowiedzi poza biurem."), done: Boolean(data.schedule?.days.some((day) => day.enabled)) },
    { tab: "notifications", needs: "manage_notifications", label: t("Dodaj cel powiadomień"), hint: t("Alerty SLA trafią na wybrany kanał zespołu."), done: data.notifications.length > 0 },
  ]
  const steps = allSteps.filter((step) => !step.needs || may(step.needs))
  const completed = steps.filter((step) => step.done).length
  if (completed === steps.length) return null
  return (
    <SettingsCard title={t("Skonfiguruj HDInbox")} description={t("Ukończono {{done}} z {{total}} kroków.", { done: completed, total: steps.length })}>
      <div className="h-1.5 overflow-hidden rounded-full bg-muted" role="progressbar" aria-label={t("Postęp konfiguracji")} aria-valuemin={0} aria-valuemax={steps.length} aria-valuenow={completed}>
        <div className="h-full rounded-full bg-primary transition-all" style={{ width: `${(completed / steps.length) * 100}%` }} />
      </div>
      <ol className="grid gap-1.5">
        {steps.map((step) => (
          <li key={step.tab} data-setup-step={step.tab} data-done={step.done || undefined} className="flex items-center gap-3 rounded-lg border p-2.5">
            {step.done ? <CheckCircle2 aria-hidden="true" className="size-4 shrink-0 text-[var(--usi-okt)]" /> : <Circle aria-hidden="true" className="size-4 shrink-0 text-muted-foreground" />}
            <div className="min-w-0 flex-1">
              <p className={`text-sm font-medium ${step.done ? "text-muted-foreground line-through" : ""}`}>{step.label}</p>
              <p className="text-xs text-muted-foreground">{step.hint}</p>
            </div>
            {!step.done && <Button variant="outline" size="sm" onClick={() => open(step.tab)}>{t("Przejdź")}</Button>}
          </li>
        ))}
      </ol>
    </SettingsCard>
  )
}

function GeneralPanel({ data, actions }: { data: GeneralSettings; actions: SettingsActions }) {
  const t = useT()
  const [form, setForm] = useSettingsForm(data)

  return (
    <SettingsCard title={t("Ogólne")} description={t("Podstawowe zachowanie i wygląd skrzynki.")}>
      <div className="grid max-w-2xl gap-4 sm:grid-cols-2">
        <Field label={t("Nazwa organizacji")}>
          <Input value={form.organizationName} onChange={(event) => setForm({ ...form, organizationName: event.target.value })} />
        </Field>
        <div className="self-end"><LanguageSelector /></div>
        <SettingSwitch label={t("Widok kompaktowy")} description={t("Zmniejsza odstępy w tabelach i listach.")} checked={form.compactMode} onChange={(checked) => setForm({ ...form, compactMode: checked })} />
      </div>
      <SaveButton pending={actions.saveSection.isPending} onClick={() => saveSection(actions, "general", form, t("Zapisano ustawienia ogólne"))} />
    </SettingsCard>
  )
}

function SlaPanel({ data, schedule, actions }: { data: SlaSettings; schedule?: WorkScheduleSettings; actions: SettingsActions }) {
  const t = useT()
  const [form, setForm] = useSettingsForm(data)
  const example = schedule && calculateSlaExample(form, schedule)

  type SlaMinutesKey = keyof Pick<SlaSettings, "firstResponseMinutes" | "nextResponseMinutes" | "customerWaitingMinutes" | "unclaimedReminderMinutes" | "inProgressReminderMinutes" | "warningBeforeDeadlineMinutes" | "repeatedBreachMinutes">
  // DEC-SCREEN-REVIEW-P2-001 (#45): customer-facing deadlines first, internal team reminders second, in plain words.
  const fieldGroups: { title: string; description: string; fields: { key: SlaMinutesKey; label: string; hint: string }[] }[] = [
    { title: t("Terminy odpowiedzi dla klienta"), description: t("Ile czasu zespół ma na odpowiedź. Liczy się tylko czas w godzinach pracy."), fields: [
      { key: "firstResponseMinutes", label: t("Pierwsza odpowiedź"), hint: t("Od pierwszej wiadomości klienta do odpowiedzi zespołu.") },
      { key: "nextResponseMinutes", label: t("Kolejna odpowiedź"), hint: t("Od kolejnej wiadomości klienta do odpowiedzi zespołu.") },
      { key: "warningBeforeDeadlineMinutes", label: t("Ostrzeżenie przed terminem"), hint: t("Dla starszych spraw. Nowe sprawy ostrzegają przy 25% pozostałego czasu.") },
    ] },
    { title: t("Przypomnienia dla zespołu"), description: t("Wewnętrzne alerty; klient ich nie widzi."), fields: [
      { key: "unclaimedReminderMinutes", label: t("Sprawa bez właściciela"), hint: t("Po jakim czasie przypomnieć, że nikt nie przejął sprawy.") },
      { key: "inProgressReminderMinutes", label: t("Brak postępu w sprawie"), hint: t("Po jakim czasie bez aktualizacji przypomnieć właścicielowi.") },
      { key: "customerWaitingMinutes", label: t("Kontakt z klientem po odpowiedzi"), hint: t("Po jakim czasie od odpowiedzi przypomnieć o kontakcie z klientem.") },
      { key: "repeatedBreachMinutes", label: t("Ponawianie alertu po przekroczeniu"), hint: t("Jak często powtarzać alert, gdy termin minął.") },
    ] },
  ]

  return (
    <div className="grid gap-4 xl:grid-cols-[minmax(0,1fr)_360px]">
      <SettingsCard title={t("Polityka SLA")} description={t("Czasy obowiązują wszystkie kanały z tą polityką. Wybierz jednostkę przy każdym polu.")}>
        {fieldGroups.map((group) => (
          <fieldset key={group.title} data-sla-group className="grid gap-3 border-t pt-4 first:border-t-0 first:pt-0">
            <legend className="sr-only">{group.title}</legend>
            <div><h3 className="text-sm font-semibold">{group.title}</h3><p className="text-xs text-muted-foreground">{group.description}</p></div>
            <div className="grid gap-4 md:grid-cols-2">
              {group.fields.map((field) => (
                <Field key={field.key} label={field.label} hint={field.hint}>
                  <DurationInput label={field.label} minutes={form[field.key]} onChange={(minutes) => setForm({ ...form, [field.key]: minutes })} />
                </Field>
              ))}
            </div>
          </fieldset>
        ))}
        <div className="grid gap-2 border-t pt-4 sm:grid-cols-2">
          <SettingSwitch label={t("Wstrzymaj przy oczekiwaniu")} description={t("SLA nie biegnie podczas oczekiwania na klienta.")} checked={form.pauseWhileWaiting} onChange={(checked) => setForm({ ...form, pauseWhileWaiting: checked })} />
        </div>
        <SaveButton pending={actions.saveSection.isPending} onClick={() => saveSection(actions, "sla", form, t("Zapisano politykę SLA"))} />
      </SettingsCard>

      {example && <Card className="h-fit border-softbd bg-soft/40">
        <CardHeader><CardTitle className="flex items-center gap-2"><Clock3 className="size-4 text-primary" /> {t("Przykład na żywo")}</CardTitle><CardDescription>{t("Wiadomość z poniedziałku, 16:30, liczona według zapisanych godzin pracy.")}</CardDescription></CardHeader>
        <CardContent className="grid gap-4">
          <TimelineItem label={t("Otrzymano")} value={example.received} />
          <TimelineItem label={t("Ostrzeżenie")} value={example.warning ?? t("Brak godzin pracy")} accent="warning" />
          <TimelineItem label={t("Termin SLA")} value={example.deadline ?? t("Brak godzin pracy")} accent="destructive" />
          <p className="rounded-md bg-muted p-3 text-xs text-muted-foreground">
            {t("Terminy pierwszej i kolejnej odpowiedzi liczą się według godzin pracy zapisanych przy sprawie.")}
          </p>
        </CardContent>
      </Card>}
    </div>
  )
}

function DurationInput({ label, minutes, onChange }: { label: string; minutes: number; onChange: (minutes: number) => void }) {
  const t = useT()
  const [unit, setUnit] = useState<DurationUnit>(() => splitDuration(minutes).unit)
  const value = Math.round((minutes / durationUnitMinutes[unit]) * 100) / 100
  return (
    <div className="flex gap-2">
      <Input type="number" min={unit === "minutes" ? 1 : 0.1} step={unit === "minutes" ? 1 : 0.5} value={value} aria-label={label}
        onChange={(event) => onChange(durationToMinutes(Number(event.target.value), unit))} className="min-w-0 flex-1" />
      <select aria-label={t("{{label}}: jednostka", { label })} value={unit} onChange={(event) => setUnit(event.target.value as DurationUnit)}
        className="h-9 rounded-md border border-line2 bg-[var(--usi-inp)] px-2 text-sm">
        <option value="minutes">{t("min")}</option>
        <option value="hours">{t("godz.")}</option>
        <option value="days">{t("dni")}</option>
      </select>
    </div>
  )
}

function SchedulePanel({ data, actions }: { data: WorkScheduleSettings; actions: SettingsActions }) {
  const t = useT()
  const [form, setForm] = useSettingsForm(data)
  const [exceptionOpen, setExceptionOpen] = useState(false)
  const [exception, setException] = useState<Omit<ScheduleException, "id">>({ date: "", name: "", closed: true })
  const [exceptionEnd, setExceptionEnd] = useState("")
  const zones = useMemo(() => timeZoneOptions(form.timezone), [form.timezone])
  const holidayYear = new Date().getFullYear()
  const addHolidays = (year: number) => {
    const next = withPolishHolidays(data.exceptions, year, (index) => `ex-${Date.now()}-${index}`)
    const added = next.length - data.exceptions.length
    if (added === 0) { notify.info(t("Wszystkie święta z {{year}} są już na liście.", { year })); return }
    void saveExceptions(next, t("Dodano święta państwowe: {{count}}", { count: added }))
  }
  const addException = async () => {
    if (!exception.date || !exception.name.trim()) { notify.warning(t("Uzupełnij nazwę i datę")); return }
    const dates = dateRange(exception.date, exceptionEnd || undefined)
    if (!dates) { notify.warning(t("Zakres dat musi kończyć się po dniu początkowym i mieć najwyżej {{days}} dni.", { days: maxExceptionRangeDays })); return }
    const taken = new Set(data.exceptions.map((item) => item.date))
    const added = dates.filter((date) => !taken.has(date)).map((date, index) => ({ ...exception, date, id: `ex-${Date.now()}-${index}` }))
    if (await saveExceptions([...data.exceptions, ...added].sort((a, b) => a.date.localeCompare(b.date)), t("Dodano wyjątek"))) {
      setExceptionOpen(false)
      setException({ date: "", name: "", closed: true })
      setExceptionEnd("")
    }
  }

  // Exceptions are saved immediately and independently of unsaved weekly-hours edits.
  const saveExceptions = async (exceptions: ScheduleException[], message: string) => {
    try {
      await actions.saveSection.mutateAsync({ key: "schedule", value: { ...data, exceptions } })
      setForm((current) => ({ ...current, exceptions }))
      notify.success(message)
      return true
    } catch (error) {
      notify.error(t("Nie udało się zapisać wyjątku"), getErrorMessage(error))
      return false
    }
  }

  const updateDay = (index: number, patch: Partial<WorkScheduleSettings["days"][number]>) => {
    setForm((current) => ({ ...current, days: current.days.map((day, dayIndex) => dayIndex === index ? { ...day, ...patch } : day) }))
  }

  return (
    <div className="grid gap-4">
      <SettingsCard title={t("Tygodniowy harmonogram")} description={t("Godziny używane przez SLA, automatyczne odpowiedzi i przypomnienia.")}>
        <Field label={t("Strefa czasowa")}>
          <select data-schedule-timezone aria-label={t("Strefa czasowa")} value={form.timezone} onChange={(event) => setForm({ ...form, timezone: event.target.value })}
            className="h-9 w-full rounded-md border border-line2 bg-[var(--usi-inp)] px-2 text-sm sm:w-72">
            {zones.map((zone) => <option key={zone} value={zone}>{zone.replaceAll("_", " ")}</option>)}
          </select>
        </Field>
        <Button variant="outline" size="sm" onClick={() => setForm((current) => ({ ...current,
          days: current.days.map((day) => ({ ...day, enabled: true, start: "00:00", end: "24:00", breakEnabled: false })),
        }))}>{t("Ustaw wszystkie dni na Cały dzień (24/7)")}</Button>
        <Button variant="outline" size="sm" onClick={() => setForm((current) => copyMondayToWorkdays(current))}>{t("Skopiuj poniedziałek na dni robocze")}</Button>
        <div className="overflow-x-auto rounded-[var(--usi-r)] border border-border">
          <Table>
            <TableHeader><TableRow className="hover:bg-transparent"><TableHead>{t("Dzień")}</TableHead><TableHead>{t("Tryb dnia")}</TableHead><TableHead>{t("Godziny")}</TableHead><TableHead>{t("Przerwa")}</TableHead><TableHead>{t("Godziny przerwy")}</TableHead></TableRow></TableHeader>
            <TableBody>
              {form.days.map((day, index) => (
                <TableRow key={day.key}>
                  <TableCell className="font-medium">{t(day.label)}</TableCell>
                  <TableCell><Select value={!day.enabled ? "closed" : day.start === "00:00" && day.end === "24:00" ? "all_day" : "custom"}
                    onValueChange={(value) => updateDay(index, value === "closed" ? { enabled: false } : value === "all_day"
                      ? { enabled: true, start: "00:00", end: "24:00" }
                      : { enabled: true, start: "09:00", end: "17:00", breakEnabled: false })}>
                    <SelectTrigger className="w-56" aria-label={t("{{value0}}: tryb dnia", { value0: t(day.label) })}><SelectValue>{t(!day.enabled ? "Zamknięte" : day.start === "00:00" && day.end === "24:00" ? "Cały dzień" : "Własne godziny pracy")}</SelectValue></SelectTrigger>
                    <SelectContent><SelectItem value="closed">{t("Zamknięte")}</SelectItem><SelectItem value="custom">{t("Własne godziny pracy")}</SelectItem><SelectItem value="all_day">{t("Cały dzień")}</SelectItem></SelectContent>
                  </Select></TableCell>
                  <TableCell>{day.enabled && day.start === "00:00" && day.end === "24:00" ? <span className="whitespace-nowrap text-sm">00:00–24:00</span> : <div className="flex items-center gap-1.5"><Input type="time" value={day.start} disabled={!day.enabled} onChange={(event) => updateDay(index, { start: event.target.value })} className="w-28" aria-label={t("{{value0}}: początek", { value0: t(day.label) })} /><span className="text-muted-foreground">–</span><Input type={day.end === "24:00" ? "text" : "time"} value={day.end} disabled={!day.enabled} onChange={(event) => updateDay(index, { end: event.target.value })} className="w-28" aria-label={t("{{value0}}: koniec", { value0: t(day.label) })} /></div>}</TableCell>
                  <TableCell><Switch checked={day.breakEnabled} disabled={!day.enabled} onCheckedChange={(checked) => updateDay(index, { breakEnabled: checked })} aria-label={t("{{value0}}: przerwa", { value0: t(day.label) })} /></TableCell>
                  <TableCell><div className="flex items-center gap-1.5"><Input type="time" value={day.breakStart} disabled={!day.enabled || !day.breakEnabled} onChange={(event) => updateDay(index, { breakStart: event.target.value })} className="w-28" /><span className="text-muted-foreground">–</span><Input type="time" value={day.breakEnd} disabled={!day.enabled || !day.breakEnabled} onChange={(event) => updateDay(index, { breakEnd: event.target.value })} className="w-28" /></div></TableCell>
                </TableRow>
              ))}
            </TableBody>
          </Table>
        </div>
        <SaveButton pending={actions.saveSection.isPending} onClick={() => saveSection(actions, "schedule", form, t("Zapisano harmonogram pracy"))} />
      </SettingsCard>

      <SettingsCard title={t("Święta i wyjątki")} description={t("Daty, w których standardowy harmonogram nie obowiązuje.")} actions={<div className="flex flex-wrap gap-2"><Button variant="outline" size="sm" disabled={actions.saveSection.isPending} onClick={() => addHolidays(holidayYear)}>{t("Dodaj polskie święta {{year}}", { year: holidayYear })}</Button><Button variant="outline" size="sm" disabled={actions.saveSection.isPending} onClick={() => addHolidays(holidayYear + 1)}>{t("Dodaj polskie święta {{year}}", { year: holidayYear + 1 })}</Button><Button variant="outline" size="sm" onClick={() => setExceptionOpen(true)}><Plus /> {t("Dodaj")}</Button></div>}>
        <div className="grid gap-2">
          {form.exceptions.map((item) => (
            <div key={item.id} className="flex items-center gap-3 rounded-lg border p-3">
              <div className="flex size-9 items-center justify-center rounded-lg bg-muted"><CalendarClock className="size-4" /></div>
              <div className="min-w-0 flex-1"><p className="truncate text-sm font-medium">{item.nameIsDefault ? t(item.name) : item.name}</p><p className="text-xs text-muted-foreground">{formatDate(item.date)} · {item.closed ? t("zamknięte") : `${item.start}–${item.end}`}</p></div>
              <Button variant="ghost" size="icon-sm" aria-label={t("Usuń {{value0}}", { value0: item.name })} disabled={actions.saveSection.isPending} onClick={() => void saveExceptions(data.exceptions.filter((entry) => entry.id !== item.id), t("Usunięto wyjątek"))}><Trash2 /></Button>
            </div>
          ))}
        </div>
        {form.exceptions.length === 0 && <p className="text-sm text-muted-foreground">{t("Brak wyjątków. Dodaj święta i dni o innych godzinach pracy.")}</p>}
      </SettingsCard>

      <Dialog open={exceptionOpen} onOpenChange={setExceptionOpen}>
        <DialogContent>
          <DialogHeader><DialogTitle>{t("Dodaj wyjątek")}</DialogTitle><DialogDescription>{t("Ustaw dzień zamknięty lub niestandardowe godziny pracy.")}</DialogDescription></DialogHeader>
          <div className="grid gap-3">
            <Field label={t("Nazwa")}><Input value={exception.name} onChange={(event) => setException({ ...exception, name: event.target.value })} /></Field>
            <div className="grid grid-cols-2 gap-3">
              <Field label={t("Data")}><Input type="date" value={exception.date} onChange={(event) => setException({ ...exception, date: event.target.value })} /></Field>
              <Field label={t("Do dnia (opcjonalnie)")} hint={t("Dla urlopu lub przerwy kilkudniowej.")}><Input type="date" value={exceptionEnd} min={exception.date || undefined} onChange={(event) => setExceptionEnd(event.target.value)} /></Field>
            </div>
            <SettingSwitch label={t("Dzień zamknięty")} description={t("W tym dniu SLA nie będzie naliczane.")} checked={exception.closed} onChange={(checked) => setException({ ...exception, closed: checked })} />
            {!exception.closed && <div className="grid grid-cols-2 gap-3"><Field label={t("Od")}><Input type="time" value={exception.start ?? "08:00"} onChange={(event) => setException({ ...exception, start: event.target.value })} /></Field><Field label={t("Do")}><Input type="time" value={exception.end ?? "16:00"} onChange={(event) => setException({ ...exception, end: event.target.value })} /></Field></div>}
          </div>
          <DialogFooter><DialogClose render={<Button variant="outline" />}>{t("Anuluj")}</DialogClose><Button disabled={actions.saveSection.isPending} onClick={() => void addException()}>{t("Dodaj wyjątek")}</Button></DialogFooter>
        </DialogContent>
      </Dialog>
    </div>
  )
}

const oooSamples = { klient: "Joanno", data_otwarcia: { pl: "4 sierpnia 2026", en: "August 4, 2026" }, godzina_otwarcia: "08:00", strefa_czasowa: "Europe/Warsaw" }

function OutOfOfficePanel({ data, actions }: { data: OutOfOfficeSettings; actions: SettingsActions }) {
  const t = useT()
  const [form, setForm] = useSettingsForm(data)
  const parts = splitOooTemplate(form.template)
  const plEditor = useRef<HTMLTextAreaElement>(null)
  const enEditor = useRef<HTMLTextAreaElement>(null)
  const [focused, setFocused] = useState<OooLanguage>("pl")
  const pendingCaret = useRef<{ language: OooLanguage; caret: number } | null>(null)
  useEffect(() => {
    const pending = pendingCaret.current
    if (!pending) return
    pendingCaret.current = null
    const editor = (pending.language === "pl" ? plEditor : enEditor).current
    editor?.focus()
    editor?.setSelectionRange(pending.caret, pending.caret)
  })
  const updatePart = (language: OooLanguage, text: string) => setForm({ ...form, template: composeOooTemplate({ ...parts, [language]: text }) })
  // DEC-SCREEN-REVIEW-P2-001 (#42): a variable goes where the caret is, in the version edited last.
  const insertVariable = (token: string) => {
    const editor = (focused === "pl" ? plEditor : enEditor).current
    const text = parts[focused]
    const { text: next, caret } = insertAtCursor(text, editor?.selectionStart ?? text.length, editor?.selectionEnd ?? text.length, `{{${token}}}`)
    pendingCaret.current = { language: focused, caret }
    updatePart(focused, next)
  }
  const sample = (text: string, language: OooLanguage) => text
    .replaceAll("{{klient}}", oooSamples.klient)
    .replaceAll("{{data_otwarcia}}", language === "pl" ? t(oooSamples.data_otwarcia.pl) : oooSamples.data_otwarcia.en)
    .replaceAll("{{godzina_otwarcia}}", oooSamples.godzina_otwarcia)
    .replaceAll("{{strefa_czasowa}}", oooSamples.strefa_czasowa)
  const preview = form.template === data.template && data.previewMessage
    ? data.previewMessage
    : [sample(parts.pl, "pl"), parts.en.trim() ? sample(parts.en, "en") : ""].filter(Boolean).join(oooSeparator)
  const unknown = unknownOooVariables(`${parts.pl}
${parts.en}`)

  return (
    <div className="grid gap-4 xl:grid-cols-[minmax(0,1fr)_420px]">
      <SettingsCard title={t("Poza biurem")} description={t("Automatyczna odpowiedź wysyłana poza harmonogramem pracy.")}>
        <SettingSwitch label={t("Włącz automatyczną odpowiedź")} description={t("Dotyczy wszystkich włączonych kanałów.")} checked={form.enabled} onChange={(checked) => setForm({ ...form, enabled: checked })} />
        <Field label={t("Wersja polska")} hint={t("Kliknij zmienną, aby wstawić ją w miejscu kursora.")}>
          <textarea ref={plEditor} data-ooo-template="pl" aria-label={t("Wersja polska")} value={parts.pl} onFocus={() => setFocused("pl")} onChange={(event) => updatePart("pl", event.target.value)} rows={6} className="usi-textarea resize-y" />
        </Field>
        <Field label={t("Wersja angielska (opcjonalnie)")} hint={t("Jeśli ją wpiszesz, klient dostanie jedną wiadomość: najpierw po polsku, potem po angielsku.")}>
          <textarea ref={enEditor} data-ooo-template="en" aria-label={t("Wersja angielska (opcjonalnie)")} value={parts.en} onFocus={() => setFocused("en")} onChange={(event) => updatePart("en", event.target.value)} rows={5} className="usi-textarea resize-y" placeholder={t("Np. Hello, we are closed now and will reply on the next working day.")} />
        </Field>
        <div className="flex flex-wrap items-center gap-2" aria-label={t("Zmienne")}>
          {oooVariables.map((variable) => <Button key={variable.name} variant="secondary" size="xs" title={`{{${variable.name}}}`} onMouseDown={(event) => event.preventDefault()} onClick={() => insertVariable(variable.name)}>{t(variable.label)}</Button>)}
          <span className="text-xs text-muted-foreground">{focused === "pl" ? t("Wstawianie do wersji polskiej") : t("Wstawianie do wersji angielskiej")}</span>
        </div>
        {unknown.length > 0 && <p role="alert" className="text-xs text-destructive">{t("Nieznane zmienne: {{names}}. Użyj przycisków powyżej.", { names: unknown.map((name) => `{{${name}}}`).join(", ") })}</p>}
        <SettingSwitch label={t("Wyślij raz na okres zamknięcia")} description={t("Klient nie otrzyma wielu identycznych wiadomości przed kolejnym otwarciem.")} checked={form.sendOncePerClosure} onChange={(checked) => setForm({ ...form, sendOncePerClosure: checked })} />
        <SaveButton pending={actions.saveSection.isPending} disabled={unknown.length > 0 || !parts.pl.trim()} onClick={() => saveSection(actions, "outOfOffice", form, t("Zapisano ustawienia nieobecności"))} />
      </SettingsCard>
      <Card className="h-fit"><CardHeader><CardTitle className="flex items-center gap-2"><MessageSquareText className="size-4 text-primary" /> {t("Podgląd")}</CardTitle><CardDescription>{t("Przykładowa wiadomość dla klienta.")}</CardDescription></CardHeader><CardContent><div data-ooo-preview className="whitespace-pre-wrap rounded-[4px_var(--usi-r)_var(--usi-r)_var(--usi-r)] border border-border bg-[var(--usi-them)] p-3.5 text-sm leading-relaxed">{preview}</div><p className="mt-3 text-xs text-muted-foreground">{t("Zmienne zostaną uzupełnione na podstawie klienta i aktywnego harmonogramu.")}</p></CardContent></Card>
    </div>
  )
}

const integrationStatusLabels: Record<ManagedIntegration["status"], string> = {
  configuring: "Konfigurowana",
  enabled: "Włączona",
  disabled: "Wyłączona",
}

type IntegrationSummary = "working" | "attention" | "disabled"
const summary = (integration: ManagedIntegration): IntegrationSummary =>
  integration.status === "disabled" ? "disabled" : integration.status === "enabled" && integration.health === "healthy" ? "working" : "attention"
const summaryLabels: Record<IntegrationSummary, string> = { working: "Działa", attention: "Wymaga uwagi", disabled: "Wyłączona" }
const slackOAuthErrors: Record<string, string> = {
  STATE_MISMATCH: "Sesja instalacji wygasła lub pochodzi z innej karty. Rozpocznij instalację jeszcze raz.",
  ACCESS_DENIED: "Instalacja została anulowana w Slacku.",
  OAUTH_NOT_CONFIGURED: "Na serwerze brakuje Client Secret aplikacji Slack.",
  EXCHANGE_FAILED: "Slack nie wydał tokenu bota. Sprawdź Client ID, Client Secret i adres przekierowania w aplikacji.",
  INTEGRATION_REJECTED: "Nie udało się zapisać połączenia dla tego obszaru roboczego.",
}

const integrationHealthLabels: Record<ManagedIntegration["health"], string> = {
  unknown: "Nie sprawdzono",
  healthy: "Połączenie sprawne",
  degraded: "Wymaga uwagi",
  unavailable: "Brak połączenia",
}

/** The instructions lead straight to the same steps in the wizard. */
function GuidePanel({ add }: { add: (platform: ManagedIntegration["platform"]) => void }) {
  const navigate = useSettingsNavigation()
  return <IntegrationGuide onAdd={(platform) => { add(platform); navigate("integrations") }} />
}

function IntegrationsPanel({ data, customers, actions, adding, added }: { data: ManagedIntegration[]; customers: ManagedCustomer[]; actions: SettingsActions
  /** Platform chosen on the instruction page. */
  adding?: ManagedIntegration["platform"]; added: () => void }) {
  const t = useT()
  const [configured, setConfigured] = useState<ManagedIntegration | null>(null)
  const runtime = useProviderSetup()
  const telegramAvailability = useTelegramAccountAvailability()
  const [telegramId, setTelegramId] = useState<string>()
  const [emailMailbox, setEmailMailbox] = useState<{ id?: string }>()
  const [telegramBot, setTelegramBot] = useState<{ id?: string }>()
  const [whatsAppNumber, setWhatsAppNumber] = useState<{ id?: string }>()
  const [discordServer, setDiscordServer] = useState<{ id?: string }>()
  const [teamsPersonal, setTeamsPersonal] = useState<{ id?: string }>()
  const [telegramCredentialsOpen, setTelegramCredentialsOpen] = useState(false)
  const [telegramApiId, setTelegramApiId] = useState("")
  const [telegramApiHash, setTelegramApiHash] = useState("")
  const [teamInput, setTeamInput] = useState("")
  const [defaultCustomer, setDefaultCustomer] = useState("")
  const [automaticDiscovery, setAutomaticDiscovery] = useState(true)
  const [displayName, setDisplayName] = useState("Slack")
  const [workspaceName, setWorkspaceName] = useState("")
  const [workspaceId, setWorkspaceId] = useState("")
  const [secretRef, setSecretRef] = useState("")
  const [disabledIntegration, setDisabledIntegration] = useState<ManagedIntegration | null>(null)
  const [wizard, setWizard] = useState<{ provider?: ManagedIntegration["platform"] } | undefined>(adding && { provider: adding })
  const [application, setApplication] = useState({ clientId: "", tenantId: "", clientSecret: "" })
  const [senderFor, setSenderFor] = useState<{ id: string; platform: "slack" | "teams" }>()

  // Slack sends the administrator back here after "Add to Slack"; report the outcome once and clean the URL.
  useEffect(() => {
    const params = new URLSearchParams(window.location.search)
    const outcome = params.get("slack")
    if (!outcome) return
    const connected = params.get("integration")
    // The new connection still needs an answer to "who replies"; the effect runs once, right after the redirect.
    // eslint-disable-next-line react-hooks/set-state-in-effect
    if (outcome === "connected" && connected) setSenderFor({ id: connected, platform: "slack" })
    if (outcome === "connected") notify.success(t("Połączono obszar roboczy Slack"), t("Przetestuj połączenie i włącz integrację na jej karcie."))
    else notify.error(t("Nie udało się połączyć Slacka"), t(slackOAuthErrors[params.get("reason") ?? ""] ?? "Spróbuj ponownie albo użyj konfiguracji ręcznej."))
    params.delete("slack")
    params.delete("integration")
    params.delete("reason")
    const query = params.toString()
    window.history.replaceState(null, "", `${window.location.pathname}${query ? `?${query}` : ""}`)
  }, [t])

  const openConfiguration = (integration?: ManagedIntegration, platform: "slack" | "teams" = "slack") => {
    setTeamInput(integration?.teamId ?? "")
    setDefaultCustomer(integration?.defaultCustomerId ?? "")
    setAutomaticDiscovery(integration?.automaticDiscovery ?? true)
    setDisplayName(integration?.displayName ?? (platform === "teams" ? "Microsoft Teams" : "Slack"))
    setWorkspaceName(integration?.workspace ?? "")
    setWorkspaceId(integration?.workspaceId ?? "")
    setSecretRef("")
    setApplication({ clientId: "", tenantId: "", clientSecret: "" })
    if (!integration) {
      setConfigured({ id: "", platform, displayName: platform === "teams" ? "Microsoft Teams" : "Slack", status: "configuring", workspace: "", workspaceId: "", hasSecretReference: false, health: "unknown" })
      return
    }
    setConfigured(integration)
  }

  const applicationValues = [application.clientId, application.tenantId, application.clientSecret].filter((value) => value.trim())
  const ownApplication = applicationValues.length === 3
  const partialApplication = applicationValues.length > 0 && !ownApplication

  const test = async (integration: ManagedIntegration) => {
    try {
      await actions.testIntegration.mutateAsync(integration.id)
      notify.success(t("Test połączenia zakończony powodzeniem"), channelLabels[integration.platform])
    } catch (error) {
      notify.error(t("Test połączenia nie powiódł się"), getErrorMessage(error))
    }
  }

  const completeConfiguration = async (integration: ManagedIntegration) => {
    try {
      await actions.setIntegrationStatus.mutateAsync({ id: integration.id, status: "enabled" })
      notify.success(t("Integracja została włączona"), channelLabels[integration.platform])
    } catch (error) {
      notify.error(t("Nie udało się włączyć integracji"), getErrorMessage(error))
    }
  }

  const discover = async (integration: ManagedIntegration) => {
    try {
      await actions.discoverChannels.mutateAsync(integration.id)
      notify.success(t("Zlecono wykrywanie kanałów"), t("Kanały pojawią się automatycznie po zakończeniu wykrywania."))
    } catch (error) {
      notify.error(t("Nie udało się pobrać kanałów"), getErrorMessage(error))
    }
  }

  const connectTelegram = async () => {
    try {
      const connection = await actions.createTelegramAccount.mutateAsync()
      setTelegramId(connection.id)
    } catch (error) {
      notify.error(t("Integracja Telegrama jest niedostępna."), getErrorMessage(error))
    }
  }

  const openTelegramAccount = () => { if (telegramAvailability.data?.credentialsConfigured) void connectTelegram(); else setTelegramCredentialsOpen(true) }

  const saveTelegramCredentials = async () => {
    const apiId = Number(telegramApiId)
    const apiHash = telegramApiHash.trim()
    setTelegramApiHash("")
    try {
      await actions.provisionTelegramCredentials.mutateAsync({ apiId, apiHash })
      setTelegramCredentialsOpen(false)
      setTelegramApiId("")
      if (!telegramId) await connectTelegram()
    } catch (error) {
      notify.error(t("Nie udało się zapisać danych aplikacji Telegram."), getErrorMessage(error))
    } finally {
      actions.provisionTelegramCredentials.reset()
    }
  }

  return (
    <SettingsSection title={t("Integracje")} description={t("Konfiguruj połączenia i ignorowane kanały Slack, Teams, Telegram i e-mail.")} actions={
      <Button size="sm" onClick={() => setWizard({})}><Plus /> {t("Dodaj kanał komunikacji")}</Button>
    }>
      <Notice tone="warn" icon={TriangleAlert} title={t("Zakres Microsoft Teams")}>
        {t("Każde połączenie Teams obejmuje standardowe kanały jednego zespołu. Możesz dodać wiele zespołów. Kanały prywatne i udostępnione nie są obsługiwane.")}
      </Notice>
      {data.length === 0 && <p className="rounded-lg border border-dashed border-border p-6 text-center text-sm text-muted-foreground">{t("Nie połączono jeszcze żadnej platformy. Kliknij Dodaj kanał komunikacji, aby zacząć.")}</p>}

      <div className="grid items-stretch gap-3.5 xl:grid-cols-3 md:grid-cols-2">
        {data.map((integration) => (
          <Card key={integration.id} data-integration={integration.platform} className="min-w-0 gap-3 p-4">
            <div className="flex items-start gap-3">
              <PlatformMark channel={integration.platform} size="lg" />
              <div className="min-w-0 flex-1">
                <h3 className="truncate text-[15px] font-semibold">{channelLabels[integration.platform]}{integration.displayName !== channelLabels[integration.platform] && <span className="font-normal text-muted-foreground"> · {integration.displayName}</span>}</h3>
                <p className="usi-mono-p truncate text-[12.5px] text-muted-foreground">{integration.workspace || t("Nie skonfigurowano")}</p>
              </div>
              <span data-integration-status={integration.status} data-integration-summary={summary(integration)} title={t(integrationStatusLabels[integration.status])}
                className={`usi-chip ${summary(integration) === "working" ? "usi-c-ok" : summary(integration) === "attention" ? "usi-c-rk" : "usi-c-pa"}`}>
                {summary(integration) === "working" ? <CheckCircle2 aria-hidden="true" className="size-[13px]" /> : summary(integration) === "attention" ? <TriangleAlert aria-hidden="true" className="size-[13px]" /> : <Unplug aria-hidden="true" className="size-[13px]" />}
                {t(summaryLabels[summary(integration)])}
              </span>
            </div>
            <dl>
              <div className="usi-dl"><dt>{t(workspaceLabels[integration.platform])}</dt><dd className="usi-mono truncate text-xs">{integration.workspace || "—"}</dd></div>
              <div className="usi-dl"><dt>{t("Ostatnie zdarzenie")}</dt><dd className="usi-mono-p">{integration.lastEventAt ? formatDateTime(integration.lastEventAt) : t("Brak")}</dd></div>
              <div className="usi-dl">
                <dt>{t("Stan połączenia")}</dt>
                <dd className={`flex items-center gap-1.5 ${integration.health === "healthy" ? "text-[var(--usi-okt)]" : integration.health === "degraded" ? "text-[var(--usi-rkt)]" : integration.health === "unknown" ? "text-muted-foreground" : "text-[var(--usi-brt)]"}`}>
                  {integration.health === "healthy"
                    ? <CheckCircle2 aria-hidden="true" className="size-3.5" />
                    : integration.health === "degraded"
                      ? <TriangleAlert aria-hidden="true" className="size-3.5" />
                      : integration.health === "unknown"
                        ? <Info aria-hidden="true" className="size-3.5" />
                        : <Unplug aria-hidden="true" className="size-3.5" />}
                  {t(integrationHealthLabels[integration.health])}
                </dd>
              </div>
            </dl>
            {integration.status !== "enabled" && (
              <p role="note" data-integration-repair className="usi-alert usi-a-warn text-xs">
                <TriangleAlert aria-hidden="true" className="size-4 shrink-0" />
                {integration.status === "configuring"
                  ? t("Dokończ konfigurację i włącz integrację. Do tego czasu nowe wiadomości z tego źródła nie trafiają do skrzynki.")
                  : t("Integracja jest wyłączona. Nowe wiadomości z tego źródła nie trafiają do skrzynki.")}
              </p>
            )}
            {(integration.platform === "slack" || integration.platform === "teams") && <SenderModeSetting integrationId={integration.id} provider={integration.platform === "slack" ? "SLACK" : "TEAMS"} />}
            {integration.platform === "telegram" && <TelegramSenderSummary account={isTelegramAccount(integration)}
              other={data.find((item) => item.platform === "telegram" && isTelegramAccount(item) !== isTelegramAccount(integration))}
              accountAvailable={Boolean(telegramAvailability.data?.available)}
              onConnect={() => isTelegramAccount(integration) ? setTelegramBot({}) : openTelegramAccount()} />}
            {(integration.platform === "slack" || integration.platform === "teams") && (
              <details data-integration-advanced className="group text-[12.5px]">
                <summary className="cursor-pointer text-muted-foreground">{t("Zaawansowane")}</summary>
                <div className="mt-2.5 grid gap-2.5">
                  {(integration.platform === "slack" || integration.platform === "teams") && <ProviderConnectionStatus integration={integration} runtime={runtime.data?.find((r) => r.platform === integration.platform)} pending={actions.setAutomaticDiscovery.isPending} setAutomatic={(automatic) => {
                    void actions.setAutomaticDiscovery.mutateAsync({ id: integration.id, automatic }).catch((error) => notify.error(t("Nie udało się zapisać wykrywania kanałów."), getErrorMessage(error)))
                  }} />}
                  {integration.platform === "teams" && <div className="usi-sub-card"><TeamsConversationModeControl id={integration.id} integration selection={integration.conversationMode ?? "THREAD_BASED"} effective={integration.conversationMode ?? "THREAD_BASED"} pending={actions.setTeamsConversationMode.isPending} onChange={(mode) => {
                    void actions.setTeamsConversationMode.mutateAsync({ integrationId: integration.id, mode, revision: integration.conversationRevision ?? 0 }).catch((error) => notify.error(t("Nie udało się zapisać trybu konwersacji."), getErrorMessage(error)))
                  }} /></div>}
                  {(integration.platform === "slack" || integration.platform === "teams") && <IntegrationResyncPanel id={integration.id} disabled={integration.status !== "enabled"} />}
                  <div className="flex flex-wrap gap-1.5">
                    {(integration.platform === "slack" || integration.platform === "teams") && <Button variant="outline" size="sm" disabled={integration.status === "disabled" || actions.discoverChannels.isPending} onClick={() => void discover(integration)}><RefreshCw /> {t("Pobierz kanały")}</Button>}
                    {integration.platform === "teams" && <Button variant="outline" size="sm" disabled={integration.status === "disabled" || actions.retryTeamsAttachments.isPending} onClick={() => {
                      void actions.retryTeamsAttachments.mutateAsync(integration.id)
                        .then((count) => notify.success(t("Zaplanowano ponowienie transferu plików Teams."), t("Liczba zadań: {{count}}", { count })))
                        .catch((error) => notify.error(t("Nie udało się ponowić załączników Teams."), getErrorMessage(error)))
                    }}><RefreshCw /> {t("Ponów załączniki Teams")}</Button>}
                  </div>
                </div>
              </details>
            )}
            <div className="mt-auto flex flex-wrap gap-1.5 border-t border-border pt-3">
              {(integration.platform === "slack" || integration.platform === "teams") && <Button variant="outline" size="sm" onClick={() => openConfiguration(integration)}><Settings2 /> {t("Konfiguruj")}</Button>}
              {integration.platform === "email" && <Button variant="outline" size="sm" onClick={() => setEmailMailbox({ id: integration.id })}><Settings2 /> {t("Konfiguruj skrzynkę")}</Button>}
              {integration.platform === "whatsapp" && <Button variant="outline" size="sm" onClick={() => setWhatsAppNumber({ id: integration.id })}><Settings2 /> {t("Konfiguruj numer")}</Button>}
              {integration.platform === "discord" && <Button variant="outline" size="sm" onClick={() => setDiscordServer({ id: integration.id })}><Settings2 /> {t("Konfiguruj serwer")}</Button>}
              {integration.platform === "teams_personal" && <Button variant="outline" size="sm" onClick={() => setTeamsPersonal({ id: integration.id })}><Settings2 /> {t("Konto i logowanie")}</Button>}
              {integration.platform === "telegram" && !isTelegramAccount(integration) && (
                <Button variant="outline" size="sm" onClick={() => setTelegramBot({ id: integration.id })}><Settings2 /> {t("Konfiguruj bota")}</Button>
              )}
              {integration.platform === "telegram" && isTelegramAccount(integration) && telegramAvailability.data?.available && (
                <Button variant="outline" size="sm" disabled={integration.status === "disabled"} onClick={() => setTelegramId(integration.id)}>
                  <Settings2 /> {t("Konto Telegram")}
                </Button>
              )}
              <Button variant="outline" size="sm" disabled={integration.status === "disabled" || !integration.hasSecretReference || actions.testIntegration.isPending} onClick={() => void test(integration)}><PlugZap /> {t("Testuj połączenie")}</Button>
              {integration.status === "configuring" && integration.health === "healthy" && <Button size="sm" onClick={() => void completeConfiguration(integration)}><CheckCircle2 /> {t("Włącz")}</Button>}
              {integration.status === "disabled" && <Button size="sm" disabled={!integration.hasSecretReference || actions.setIntegrationStatus.isPending} onClick={() => void completeConfiguration(integration)}><CheckCircle2 /> {t("Włącz")}</Button>}
              {integration.status !== "disabled" && <Button variant="destructive" size="sm" onClick={() => setDisabledIntegration(integration)}><Unplug /> {t("Wyłącz")}</Button>}
            </div>
          </Card>
        ))}
      </div>

      <Dialog open={Boolean(configured)} onOpenChange={(open) => !open && setConfigured(null)}>
        <DialogContent>
          <DialogHeader><DialogTitle>{configured?.platform === "teams" ? configured.id ? t("Konfiguruj Teams") : t("Dodaj Teams") : configured?.id ? t("Konfiguruj Slack") : t("Dodaj Slack")}</DialogTitle><DialogDescription>{t("Połączenie korzysta z poświadczeń zapisanych wyłącznie w magazynie serwera.")}</DialogDescription></DialogHeader>
          <div className="grid gap-4">
            <CallbackAddress value={runtime.data?.find((r) => r.platform === configured?.platform)?.callbackUrl} />
            <ProviderSetupLinks provider={configured?.platform === "teams" ? "teams" : "slack"} />
            <Field label={t("Nazwa połączenia")}><Input value={displayName} onChange={(event) => setDisplayName(event.target.value)} /></Field>
            {configured?.platform === "teams" ? <>
              <Field label={t("Link do zespołu Teams lub Team ID")} hint={t("W Teams wybierz zespół → Więcej opcji → Pobierz link do zespołu. Z linku odczytamy groupId.")}><Input value={teamInput} onChange={(event) => setTeamInput(event.target.value)} /></Field>
              <Field label={t("Domyślny klient")}><Select value={defaultCustomer} onValueChange={(value) => setDefaultCustomer(String(value))}><SelectTrigger className="w-full" aria-label={t("Domyślny klient")}><SelectValue placeholder={t("Wybierz klienta")} /></SelectTrigger><SelectContent>{customers.filter((c) => c.active).map((c) => <SelectItem key={c.id} value={c.id}>{c.name}</SelectItem>)}</SelectContent></Select></Field>
              {!customers.some((c) => c.active) && <p className="text-xs text-[var(--usi-orange)]">{t("Najpierw dodaj klienta w Ustawienia → Klienci.")}</p>}
              <details data-own-application><summary className="cursor-pointer text-xs text-muted-foreground">{t("Własna aplikacja Microsoft")}</summary><div className="mt-3 grid gap-3">
                <p className="text-xs text-muted-foreground">{t("Potrzebna, gdy zespół należy do innej organizacji niż bot tego serwera. Puste pola oznaczają bota serwera.")}</p>
                <Field label="Application (client) ID"><Input autoComplete="off" value={application.clientId} onChange={(event) => setApplication({ ...application, clientId: event.target.value })} /></Field>
                <Field label="Directory (tenant) ID"><Input autoComplete="off" value={application.tenantId} onChange={(event) => setApplication({ ...application, tenantId: event.target.value })} /></Field>
                <Field label={t("Sekret klienta (Value)")} hint={t("Zapisywany zaszyfrowany na serwerze. Nie będzie można go odczytać.")}><Input type="password" autoComplete="new-password" value={application.clientSecret} onChange={({ target: box }) => setApplication({ ...application, clientSecret: box.value })} /></Field>
              </div></details>
              <p className="text-xs text-muted-foreground">{t("Nowe kanały standardowe otrzymają tego klienta. Indywidualne ustawienia istniejących kanałów zostaną zachowane.")}</p>
            </> : <>
              <ol className="grid list-decimal gap-1 rounded-lg bg-muted/60 p-3 pl-7 text-xs text-muted-foreground">
                <li>{t("Utwórz aplikację Slack i zainstaluj ją w obszarze roboczym (linki powyżej).")}</li>
                <li>{t("Otwórz Slacka w przeglądarce. Adres ma postać app.slack.com/client/T012ABCDEF/… — część zaczynająca się od T to identyfikator obszaru roboczego.")}</li>
                <li>{t("Wpisz go poniżej i zapisz połączenie.")}</li>
                <li>{t("W każdym kanale, który ma trafiać do skrzynki, wpisz /invite @nazwa-aplikacji.")}</li>
              </ol>
              <Field label={t("Identyfikator obszaru roboczego Slack (team_id)")} hint={t("Zaczyna się od litery T, np. T012ABCDEF.")}><Input value={workspaceId} onChange={(event) => setWorkspaceId(event.target.value)} placeholder="T012ABCDEF" /></Field>
              <details><summary className="cursor-pointer text-xs text-muted-foreground">{t("Zaawansowane")}</summary><div className="mt-3 grid gap-3">
                <Field label={t("Nazwa obszaru roboczego")}><Input value={workspaceName} onChange={(event) => setWorkspaceName(event.target.value)} /></Field>
                <Field label={t("Referencja sekretu")} hint={t("Opcjonalnie: inna referencja magazynu serwera. Puste pole zachowuje istniejącą lub domyślną konfigurację.")}><Input value={secretRef} onChange={(event) => setSecretRef(event.target.value)} /></Field>
              </div></details>
            </>}
            <div className="flex items-center justify-between gap-2"><Label htmlFor="new-connection-discovery">{t("Automatycznie wykrywaj kanały")}</Label><Switch id="new-connection-discovery" checked={automaticDiscovery} onCheckedChange={setAutomaticDiscovery} /></div>
            {runtime.data?.find((r) => r.platform === configured?.platform)?.botConfigured === false && !ownApplication && <p role="note" className="usi-alert usi-a-warn"><Info aria-hidden="true" className="size-4" />{t("Na serwerze brakuje danych bota (tokenu i sekretu). Możesz zapisać połączenie teraz, a test i włączenie wykonać po uzupełnieniu konfiguracji serwera.")}</p>}
          </div>
          <DialogFooter>
            <DialogClose render={<Button variant="outline" />}>{t("Anuluj")}</DialogClose>
            <Button disabled={!displayName.trim() || (configured?.platform === "teams" ? !teamInput.trim() || !defaultCustomer || partialApplication : !workspaceId.trim()) || actions.configureIntegration.isPending} onClick={async () => {
              if (!configured) return
              try {
                const saved = await actions.configureIntegration.mutateAsync({ application: configured.platform === "teams" && ownApplication
                  ? { clientId: application.clientId.trim(), tenantId: application.tenantId.trim(), clientSecret: application.clientSecret.trim() } : undefined, id: configured.id || undefined, platform: configured.platform, displayName, workspaceId, workspaceName, secretRef, team: teamInput, defaultCustomerId: defaultCustomer || undefined, automaticDiscovery })
                notify.success(t("Zapisano konfigurację"), channelLabels[configured.platform])
                if (!configured.id && (configured.platform === "teams" || configured.platform === "slack")) setSenderFor({ id: saved.id, platform: configured.platform })
                setApplication({ clientId: "", tenantId: "", clientSecret: "" })
                setConfigured(null)
              } catch (error) { notify.error(t("Nie udało się zapisać konfiguracji"), getErrorMessage(error)) }
            }}>{actions.configureIntegration.isPending ? t("Zapisywanie…") : t("Zapisz konfigurację")}</Button>
          </DialogFooter>
        </DialogContent>
      </Dialog>

      <ConfirmDialog
        open={Boolean(disabledIntegration)}
        onOpenChange={(open) => !open && setDisabledIntegration(null)}
        title={t("Wyłączyć integrację?")}
        description={disabledIntegration ? t("Nowe zdarzenia z {{value0}} nie będą tworzyły nowych spraw. Istniejące case’y pozostaną dostępne.", { value0: channelLabels[disabledIntegration.platform] }) : undefined}
        confirmLabel={t("Wyłącz")}
        destructive
        onConfirm={() => {
          if (!disabledIntegration) return
          const integration = disabledIntegration
          void actions.setIntegrationStatus.mutateAsync({ id: integration.id, status: "disabled" }).then(() => {
            notify.success(t("Integracja została wyłączona"), channelLabels[integration.platform])
            setDisabledIntegration(null)
          }).catch((error) => notify.error(t("Nie udało się wyłączyć integracji"), getErrorMessage(error)))
        }}
      />
      <Dialog open={telegramCredentialsOpen} onOpenChange={(open) => {
        setTelegramCredentialsOpen(open)
        if (!open) setTelegramApiHash("")
      }}>
        <DialogContent>
          <DialogHeader>
            <DialogTitle>{t("Dane aplikacji Telegram")}</DialogTitle>
            <DialogDescription>{t("Wpisz api_id i api_hash utworzone w API development tools na my.telegram.org.")}</DialogDescription>
          </DialogHeader>
          <ProviderSetupLinks provider="telegram" />
          <ol className="grid list-decimal gap-1 rounded-lg bg-muted/60 p-3 pl-7 text-xs text-muted-foreground">
            <li>{t("Zaloguj się na my.telegram.org numerem telefonu konta, które ma obsługiwać rozmowy.")}</li>
            <li>{t("Wybierz API development tools i wypełnij formularz (nazwa i krótka nazwa aplikacji, platforma: Web).")}</li>
            <li>{t("Skopiuj App api_id i App api_hash do pól poniżej.")}</li>
          </ol>
          <form className="space-y-3" onSubmit={(event) => {
            event.preventDefault()
            void saveTelegramCredentials()
          }}>
            <Field label="api_id" hint={t("Liczba z pola App api_id na https://my.telegram.org/apps.")}><Input inputMode="numeric" value={telegramApiId}
              autoComplete="off" onChange={(event) => setTelegramApiId(event.target.value)} /></Field>
            <Field label="api_hash" hint={t("Wartość App api_hash z https://my.telegram.org/apps. Traktuj ją jak hasło.")}><Input type="password" value={telegramApiHash} autoComplete="off"
              onChange={(event) => setTelegramApiHash(event.target.value)} /></Field>
            <Button type="submit" disabled={!/^[1-9][0-9]{0,9}$/.test(telegramApiId) || !/^[0-9a-f]{32}$/i.test(telegramApiHash.trim())
              || actions.provisionTelegramCredentials.isPending}>{t("Zapisz")}</Button>
          </form>
        </DialogContent>
      </Dialog>
      {senderFor && <Dialog open onOpenChange={(open) => !open && setSenderFor(undefined)}>
        <DialogContent data-sender-dialog>
          <DialogHeader>
            <DialogTitle>{t("Kto odpowiada w tym połączeniu?")}</DialogTitle>
            <DialogDescription>{t("Możesz zostawić bota albo od razu zalogować konto, które ma odpowiadać klientom.")}</DialogDescription>
          </DialogHeader>
          <SenderModeSetting integrationId={senderFor.id} provider={senderFor.platform === "slack" ? "SLACK" : "TEAMS"} />
          <DialogFooter><DialogClose render={<Button />}>{t("Gotowe")}</DialogClose></DialogFooter>
        </DialogContent>
      </Dialog>}
      {wizard && <ConnectChannelWizard open initialProvider={wizard.provider} onOpenChange={(open) => { if (!open) { setWizard(undefined); added() } }} integrations={data} runtime={runtime.data}
        telegramAvailable={Boolean(telegramAvailability.data?.available)}
        onSlackManual={() => openConfiguration()} onTeams={() => openConfiguration(undefined, "teams")} onEmail={() => setEmailMailbox({})}
        onWhatsApp={() => setWhatsAppNumber({})} onDiscord={() => setDiscordServer({})} onTeamsPersonal={() => setTeamsPersonal({})}
        onTelegram={openTelegramAccount} onTelegramBot={() => setTelegramBot({})} />}
      {emailMailbox && <EmailMailboxDialog integrationId={emailMailbox.id} customers={customers} close={() => setEmailMailbox(undefined)} />}
      {telegramBot && <TelegramBotDialog integrationId={telegramBot.id} customers={customers} close={() => setTelegramBot(undefined)} />}
      {whatsAppNumber && <WhatsAppNumberDialog integrationId={whatsAppNumber.id} customers={customers} close={() => setWhatsAppNumber(undefined)} />}
      {discordServer && <DiscordServerDialog integrationId={discordServer.id} customers={customers} close={() => setDiscordServer(undefined)} />}
      {teamsPersonal && <TeamsPersonalDialog integrationId={teamsPersonal.id} customers={customers} close={() => setTeamsPersonal(undefined)} />}
      {telegramId && !telegramCredentialsOpen && (
        <TelegramAccountDialog integrationId={telegramId} close={() => setTelegramId(undefined)}
          editCredentials={() => setTelegramCredentialsOpen(true)} />
      )}
    </SettingsSection>
  )
}

/** Telegram keeps both ways side by side: a reply leaves through the connection that received the chat. */
function TelegramSenderSummary({ account, other, accountAvailable, onConnect }: {
  account: boolean; other?: ManagedIntegration; accountAvailable: boolean; onConnect: () => void
}) {
  const t = useT()
  return (
    <div className="usi-sub-card grid gap-2 text-xs" data-telegram-sender={account ? "account" : "bot"}>
      <p className="font-semibold">{t("Kto odpowiada klientom?")}</p>
      <p>{account ? t("Wspólne konto supportu") : "Bot"}</p>
      <p className="text-muted-foreground">{t("Odpowiedź zawsze wychodzi tym połączeniem, przez które napisał klient. Możesz używać bota i wspólnego konta jednocześnie albo wyłączyć jedno z nich.")}</p>
      {!other && (account || accountAvailable) && (
        <Button type="button" variant="outline" size="sm" className="justify-self-start" onClick={onConnect}>
          {account ? t("Dodaj bota") : t("Dodaj wspólne konto")}
        </Button>
      )}
    </div>
  )
}

function CustomersPanel({ data, actions }: { data: ManagedCustomer[]; actions: SettingsActions }) {
  const t = useT()
  const usage = useCustomerUsage()
  const usageOf = (id: string) => usage.data?.find((row) => row.customerId === id)
  const [edited, setEdited] = useState<ManagedCustomer | null>(null)
  const [name, setName] = useState("")
  const [externalRef, setExternalRef] = useState("")
  const [deactivated, setDeactivated] = useState<ManagedCustomer | null>(null)

  const open = (customer?: ManagedCustomer) => {
    setEdited(customer ?? { id: "", name: "", active: true })
    setName(customer?.name ?? "")
    setExternalRef(customer?.externalRef ?? "")
  }

  return (
    <SettingsCard title={t("Klienci")} description={t("Klienci przypisywani do monitorowanych kanałów i spraw.")} actions={<Button size="sm" onClick={() => open()}><Plus /> {t("Dodaj klienta")}</Button>}>
      <div className="overflow-x-auto rounded-[var(--usi-r)] border border-border">
        <Table>
          <TableHeader><TableRow className="hover:bg-transparent"><TableHead>{t("Nazwa")}</TableHead><TableHead>{t("Identyfikator zewnętrzny")}</TableHead><TableHead className="text-right">{t("Kanały")}</TableHead><TableHead className="text-right">{t("Otwarte sprawy")}</TableHead><TableHead>{t("Status")}</TableHead><TableHead><span className="sr-only">{t("Akcje")}</span></TableHead></TableRow></TableHeader>
          <TableBody>{data.length === 0 && <TableRow className="hover:bg-transparent"><TableCell colSpan={6} className="py-6 text-center text-sm text-muted-foreground">{t("Brak klientów. Dodaj pierwszego klienta, aby przypisać do niego kanały.")}</TableCell></TableRow>}{data.map((customer) => <TableRow key={customer.id}><TableCell className="font-medium">{customer.name}</TableCell><TableCell className="font-mono text-xs">{customer.externalRef ?? "—"}</TableCell><TableCell data-customer-channels className="text-right tabular-nums">{usageOf(customer.id)?.channelCount ?? "—"}</TableCell><TableCell data-customer-open-cases className="text-right tabular-nums">{usageOf(customer.id) ? <a className="text-link hover:underline" href={`/cases?customerId=${encodeURIComponent(customer.id)}`}>{usageOf(customer.id)!.openCaseCount}</a> : "—"}</TableCell><TableCell><EnabledState enabled={customer.active} /></TableCell><TableCell className="text-right"><Button variant="ghost" size="icon-sm" aria-label={t("Edytuj {{name}}", { name: customer.name })} onClick={() => open(customer)}><Pencil /></Button>{customer.active && <Button variant="ghost" size="icon-sm" aria-label={t("Dezaktywuj {{name}}", { name: customer.name })} onClick={() => setDeactivated(customer)}><Unplug /></Button>}</TableCell></TableRow>)}</TableBody>
        </Table>
      </div>
      <Dialog open={Boolean(edited)} onOpenChange={(value) => !value && setEdited(null)}>
        <DialogContent><DialogHeader><DialogTitle>{edited?.id ? t("Edytuj klienta") : t("Dodaj klienta")}</DialogTitle><DialogDescription>{t("Nazwa jest widoczna w skrzynce. Identyfikator zewnętrzny jest opcjonalny.")}</DialogDescription></DialogHeader><Field label={t("Nazwa")}><Input value={name} onChange={(event) => setName(event.target.value)} /></Field><Field label={t("Identyfikator zewnętrzny")}><Input value={externalRef} onChange={(event) => setExternalRef(event.target.value)} /></Field><DialogFooter><DialogClose render={<Button variant="outline" />}>{t("Anuluj")}</DialogClose><Button disabled={!name.trim() || actions.saveCustomer.isPending} onClick={() => { if (!edited) return; void actions.saveCustomer.mutateAsync({ id: edited.id || undefined, name, externalRef: externalRef.trim() || undefined }).then(() => { notify.success(t("Zapisano klienta"), name); setEdited(null) }).catch((error) => notify.error(t("Nie udało się zapisać klienta"), getErrorMessage(error))) }}>{t("Zapisz")}</Button></DialogFooter></DialogContent>
      </Dialog>
      <ConfirmDialog open={Boolean(deactivated)} onOpenChange={(value) => !value && setDeactivated(null)} title={t("Dezaktywować klienta?")} description={deactivated ? t("Klient „{{value0}}” nie będzie dostępny do nowych przypisań.", { value0: deactivated.name }) : undefined} confirmLabel={t("Dezaktywuj")} destructive onConfirm={() => { if (!deactivated) return; void actions.deactivateCustomer.mutateAsync(deactivated.id).then(() => { notify.success(t("Klient został dezaktywowany"), deactivated.name); setDeactivated(null) }).catch((error) => notify.error(t("Nie udało się dezaktywować klienta"), getErrorMessage(error))) }} />
    </SettingsCard>
  )
}

/** Grouping rules in plain words; raw strategy codes never reach the interface. */
const groupingLabels: Record<string, string> = {
  SLACK_ROOT_THREAD: "Wiadomość z wątkiem",
  TEAMS_ROOT_REPLIES: "Post z odpowiedziami",
  TELEGRAM_TOPIC: "Temat forum",
  TELEGRAM_CHAT_ACTIVE_CASE: "Aktywny case na czat",
  EMAIL_THREAD: "Wątek wiadomości e-mail",
  WHATSAPP_CONTACT: "Aktywny case na kontakt",
  DISCORD_ROOT_THREAD: "Wiadomość z odpowiedziami i wątkiem",
  TEAMS_PERSONAL_CHAT: "Aktywny case na czat",
}

const workspaceLabels: Record<ManagedIntegration["platform"], string> = {
  slack: "Obszar roboczy Slack",
  teams: "Zespół Microsoft Teams",
  telegram: "Konto Telegram",
  email: "Adres skrzynki",
  whatsapp: "Numer WhatsApp",
  discord: "Serwer Discord",
  teams_personal: "Prywatne konto Teams",
}

const telegramChatTypes: Record<string, string> = {
  private: "Czat prywatny",
  group: "Grupa Telegrama",
  supergroup: "Supergrupa",
  forum: "Forum Telegrama",
}

function ChannelsPanel({ data, integrations, customers, actions }: { data: ManagedChannel[]; integrations: ManagedIntegration[]; customers: ManagedCustomer[]; actions: SettingsActions }) {
  const t = useT()
  /** A Telegram conversation receives only when every prerequisite holds, so name the first missing one. */
  const channelState = (channel: ManagedChannel) => {
    if (!channel.active) return { ready: false, label: t("Nieaktywny") }
    if (channel.platform === "telegram") {
      if (!channel.customerId) return { ready: false, label: t("Brak przypisanego klienta") }
      if (channel.ignored) return { ready: false, label: t("Monitoring wyłączony") }
      const connection = integrations.find((item) => item.id === channel.integrationId)
      return connection && connection.status !== "enabled"
        ? { ready: false, label: t("Połączenie nie jest włączone") }
        : { ready: true, label: t("Gotowe do odbioru") }
    }
    if (channel.ignored) return { ready: false, label: t("Ignorowany") }
    if (!channel.customerId && channel.platform !== "slack") return { ready: false, label: t("Nieprzypisany") }
    return { ready: true, label: t("Monitorowany") }
  }
  // DEC-SCREEN-REVIEW-P2-001 (#36): search, state/platform filters and bulk monitoring work for every platform.
  const [selectedIds, setSelectedIds] = useState<Set<string>>(() => new Set())
  const [chatSearch, setChatSearch] = useState("")
  const [chatFilter, setChatFilter] = useState("all")
  const [platformFilter, setPlatformFilter] = useState<"all" | ManagedChannel["platform"]>("all")
  const [bulkMonitoring, setBulkMonitoring] = useState<boolean | null>(null)
  const platforms = [...new Set(data.map((channel) => channel.platform))]
  const selectedChannels = data.filter((channel) => selectedIds.has(channel.id))
  const selectedChats = selectedChannels.flatMap((channel) =>
    channel.platform === "telegram" && channel.integrationId ? [{ ...channel, integrationId: channel.integrationId }] : [])
  const visibleChannels = data.filter((channel) => {
    const monitored = channel.active && !channel.ignored && (Boolean(channel.customerId) || channel.platform === "slack")
    return channel.channelName.toLocaleLowerCase().includes(chatSearch.trim().toLocaleLowerCase()) &&
      (platformFilter === "all" || channel.platform === platformFilter) &&
      (chatFilter === "all" || chatFilter === "ignored" && channel.ignored || chatFilter === "monitored" && monitored)
  })
  const visibleIds = new Set(visibleChannels.map(({ id }) => id))
  const allVisibleSelected = visibleChannels.length > 0 && visibleChannels.every(({ id }) => selectedIds.has(id))
  const [bulkPending, setBulkPending] = useState(false)
  const pending = bulkPending || actions.setTelegramMonitoring.isPending
  // Telegram receives only from chats with an active customer, so enabling a chat without one is refused.
  const canEnable = selectedChannels.length > 0 && selectedChats.every((channel) =>
    channel.active && customers.some((customer) => customer.id === channel.customerId && customer.active))
  const setSelection = (ids: Iterable<string>, selected: boolean) => {
    setSelectedIds((previous) => {
      const next = new Set(previous)
      for (const id of ids) {
        if (selected) next.add(id)
        else next.delete(id)
      }
      return next
    })
  }
  const applyMonitoring = async (monitored: boolean) => {
    setBulkMonitoring(null)
    setBulkPending(true)
    try {
      if (selectedChats.length) await actions.setTelegramMonitoring.mutateAsync({ channels: selectedChats, monitored })
      for (const channel of selectedChannels.filter((item) => item.platform !== "telegram" || !item.integrationId)) {
        if (channel.ignored === !monitored) continue
        await actions.configureChannel.mutateAsync({ id: channel.id, customerId: channel.customerId, ignored: !monitored, groupingStrategy: channel.groupingStrategy })
      }
      setSelectedIds(new Set())
      notify.success(t("Zapisano monitoring wybranych kanałów"))
    } catch (error) {
      notify.error(t("Nie udało się zapisać monitoringu kanałów"), getErrorMessage(error))
    } finally {
      setBulkPending(false)
    }
  }
  const configure = async (channel: ManagedChannel, customerId: string | undefined, ignored: boolean) => {
    try {
      await actions.configureChannel.mutateAsync({ id: channel.id, customerId, ignored, groupingStrategy: channel.groupingStrategy })
      notify.success(t("Zapisano kanał"), channel.channelName)
    } catch (error) {
      notify.error(t("Nie udało się zapisać kanału"), getErrorMessage(error))
    }
  }

  return (
    <SettingsCard title={t("Kanały")} description={t("Przypisz dostępne kanały do klientów i określ regułę monitorowania.")}>
      <Notice tone="info" icon={Info} title={t("Wiadomości bez case’a i SLA")}>
        {t("Kanały ignorowane nie tworzą nowych spraw. Wiadomości Slack bez przypisanego klienta trafiają do skrzynki jako „Nie przypisano”.")}
      </Notice>
      {data.length > 0 && (
        <div className="flex flex-wrap items-center gap-2">
          <Input className="w-52" aria-label={t("Szukaj kanałów")} placeholder={t("Szukaj kanałów")} value={chatSearch} onChange={(event) => setChatSearch(event.target.value)} />
          {platforms.length > 1 && <Select value={platformFilter} onValueChange={(value) => setPlatformFilter((value ?? "all") as typeof platformFilter)}>
            <SelectTrigger aria-label={t("Platforma")} className="w-40"><SelectValue>{platformFilter === "all" ? t("Wszystkie platformy") : channelLabels[platformFilter]}</SelectValue></SelectTrigger>
            <SelectContent>
              <SelectItem value="all">{t("Wszystkie platformy")}</SelectItem>
              {platforms.map((platform) => <SelectItem key={platform} value={platform}>{channelLabels[platform]}</SelectItem>)}
            </SelectContent>
          </Select>}
          <Select value={chatFilter} onValueChange={(value) => setChatFilter(value ?? "all")}>
            <SelectTrigger aria-label={t("Filtr stanu kanałów")} className="w-44"><SelectValue>{t(chatFilter === "monitored" ? "Monitorowany" : chatFilter === "ignored" ? "Ignorowany" : "Wszystkie")}</SelectValue></SelectTrigger>
            <SelectContent>
              <SelectItem value="all">{t("Wszystkie")}</SelectItem>
              <SelectItem value="monitored">{t("Monitorowany")}</SelectItem>
              <SelectItem value="ignored">{t("Ignorowany")}</SelectItem>
            </SelectContent>
          </Select>
          <Button size="sm" variant="outline" disabled={pending || !canEnable} onClick={() => setBulkMonitoring(true)}>{t("Włącz monitoring wybranych")}</Button>
          <Button size="sm" variant="outline" disabled={pending || selectedChats.length === 0} onClick={() => setBulkMonitoring(false)}>{t("Wyłącz monitoring wybranych")}</Button>
        </div>
      )}
      <div className="overflow-x-auto rounded-[var(--usi-r)] border border-border">
        <Table>
          <TableHeader><TableRow className="hover:bg-transparent">{data.length > 0 && (
            <TableHead><input type="checkbox" className="accent-primary" checked={allVisibleSelected} disabled={pending || visibleChannels.length === 0}
              aria-label={t("Zaznacz widoczne kanały")} onChange={(event) => setSelection(visibleIds, event.target.checked)} /></TableHead>
          )}<TableHead>{t("Platforma")}</TableHead><TableHead>{t("Kanał")}</TableHead><TableHead>{t("Klient")}</TableHead><TableHead>{t("Stan")}</TableHead><TableHead>{t("Grupowanie")}</TableHead><TableHead>{t("Ostatnia wiadomość")}</TableHead></TableRow></TableHeader>
          <TableBody>
            {visibleChannels.length === 0 && <TableRow className="hover:bg-transparent"><TableCell colSpan={7} className="py-6 text-center text-sm text-muted-foreground">{data.length === 0 ? t("Brak kanałów. Podłącz integrację i pobierz kanały w zakładce Integracje.") : t("Żaden kanał nie pasuje do filtrów.")}</TableCell></TableRow>}
            {visibleChannels.map((channel) => (
              <TableRow key={channel.id}>
                <TableCell>
                  <input type="checkbox" className="accent-primary" checked={selectedIds.has(channel.id)} disabled={pending}
                    aria-label={t("Zaznacz kanał {{name}}", { name: channel.channelName })}
                    onChange={(event) => setSelection([channel.id], event.target.checked)} />
                </TableCell>
                <TableCell><div className="flex items-center gap-2"><PlatformMark channel={channel.platform} /> <span className="text-xs">{channelLabels[channel.platform]}</span></div></TableCell>
                <TableCell className="max-w-56 font-medium"><span className="block truncate" title={channel.channelName}>{channel.channelName}</span>{channel.telegramChatType && telegramChatTypes[channel.telegramChatType] && <span className="block text-xs font-normal text-muted-foreground">{t(telegramChatTypes[channel.telegramChatType])}</span>}</TableCell>
                <TableCell><Select value={channel.customerId ?? "__unmapped__"} onValueChange={(value) => void configure(channel, value === "__unmapped__" ? undefined : String(value), channel.ignored)}><SelectTrigger className="w-44" aria-label={`${t("Klient")}: ${channel.channelName}`}><SelectValue>{channel.customerId ? (customers.find((customer) => customer.id === channel.customerId)?.name || channel.customer || t("Klient")) : t("Nie przypisano")}</SelectValue></SelectTrigger><SelectContent><SelectItem value="__unmapped__">{t("Nie przypisano")}</SelectItem>{customers.filter((customer) => customer.active).map((customer) => <SelectItem key={customer.id} value={customer.id}>{customer.name}</SelectItem>)}</SelectContent></Select></TableCell>
                <TableCell><div className="flex items-center gap-2"><Switch checked={!channel.ignored} onCheckedChange={(checked) => void configure(channel, channel.customerId, !checked)} aria-label={`${channel.channelName}: monitoring`} /><span data-channel-state className={`text-xs ${channelState(channel).ready ? "text-[var(--usi-okt)]" : "text-[var(--usi-rkt)]"}`}>{channelState(channel).label}</span></div></TableCell>
                <TableCell className="text-xs">{channel.platform === "teams" && channel.effectiveConversationMode !== undefined ? <TeamsConversationModeControl id={channel.id} selection={channel.conversationSelection ?? "INHERIT"} effective={channel.effectiveConversationMode ?? "THREAD_BASED"} pending={actions.setTeamsConversationMode.isPending} onChange={(mode) => {
                  void actions.setTeamsConversationMode.mutateAsync({ channelId: channel.id, mode, revision: channel.conversationRevision ?? 0 }).catch((error) => notify.error(t("Nie udało się zapisać trybu konwersacji."), getErrorMessage(error)))
                }} /> : channel.platform === "telegram" ? <Select value={channel.groupingStrategy} onValueChange={(value) => { if (channel.customerId) void actions.configureChannel.mutateAsync({ id: channel.id, customerId: channel.customerId, ignored: channel.ignored, groupingStrategy: value as ChannelGroupingStrategy }).catch((error) => notify.error(t("Nie udało się zapisać grupowania"), getErrorMessage(error))) }}><SelectTrigger aria-label={t("{{value0}}: grupowanie", { value0: channel.channelName })}><SelectValue>{t(groupingLabels[channel.groupingStrategy] ?? channel.groupingStrategy)}</SelectValue></SelectTrigger><SelectContent><SelectItem value="TELEGRAM_TOPIC">{t("Temat forum")}</SelectItem><SelectItem value="TELEGRAM_CHAT_ACTIVE_CASE">{t("Aktywny case na czat")}</SelectItem></SelectContent></Select> : t(groupingLabels[channel.groupingStrategy] ?? "Według ustawień dostawcy")}</TableCell>
                <TableCell className="whitespace-nowrap text-xs text-muted-foreground">{channel.lastMessageAt ? formatDateTime(channel.lastMessageAt) : t("Brak")}</TableCell>
              </TableRow>
            ))}
          </TableBody>
        </Table>
      </div>
      <p className="text-xs text-muted-foreground">{t("Zmiana dotyczy nowych wiadomości przychodzących po zapisaniu reguły.")}</p>
      <ConfirmDialog
        open={bulkMonitoring !== null}
        onOpenChange={(open) => { if (!open) setBulkMonitoring(null) }}
        title={bulkMonitoring ? t("Włączyć monitoring wybranych rozmów?") : t("Wyłączyć monitoring wybranych rozmów?")}
        description={t("Liczba wybranych kanałów: {{count}}", { count: selectedChannels.length })}
        onConfirm={() => { if (bulkMonitoring !== null) void applyMonitoring(bulkMonitoring) }}
      />
    </SettingsCard>
  )
}

const blankNotification: NotificationDestination = {
  id: "",
  name: "",
  provider: "slack",
  integrationId: "",
  channelName: "",
  types: ["sla_warning", "sla_breached"],
  enabled: true,
}

const notificationTestErrors: Record<string, string> = {
  PROVIDER_UNAVAILABLE: "Wysyłka alertów na tę platformę nie jest jeszcze włączona na serwerze.",
  INVALID_TARGET: "Platforma nie rozpoznała kanału docelowego. Wybierz kanał z listy.",
  AUTH_FAILED: "Integracja odrzuciła uwierzytelnienie. Sprawdź połączenie w zakładce Integracje.",
}

function NotificationsPanel({ data, deliveries, integrations, channels, actions }: { data: NotificationDestination[]; deliveries: NotificationDelivery[]; integrations: ManagedIntegration[]; channels: ManagedChannel[]; actions: SettingsActions }) {
  const t = useT()
  const [edited, setEdited] = useState<NotificationDestination | null>(null)
  const [manualTarget, setManualTarget] = useState(false)
  const [dialogOpen, setDialogOpen] = useState(false)
  const [removed, setRemoved] = useState<NotificationDestination | null>(null)

  const openCreate = () => {
    const integration = integrations[0]
    setEdited({ ...blankNotification, integrationId: integration?.id ?? "", provider: integration?.platform ?? "slack" })
    setManualTarget(false)
    setDialogOpen(true)
  }
  const selectedIntegration = integrations.find((integration) => integration.id === edited?.integrationId)
  // DEC-SCREEN-REVIEW-P2-001 (#46): pick the alert channel from the integration's discovered channels; typing a
  // target by hand stays possible for a channel HDInbox does not monitor.
  const targetChannels = channels.filter((channel) => channel.integrationId === edited?.integrationId && channel.active)
  const openEdit = (item: NotificationDestination) => {
    setEdited(structuredClone(item))
    setManualTarget(!channels.some((channel) => channel.integrationId === item.integrationId && channel.externalChannelId === item.channelName))
    setDialogOpen(true)
  }
  const targetLabel = (item: NotificationDestination) => channels.find((channel) => channel.integrationId === item.integrationId && channel.externalChannelId === item.channelName)?.channelName ?? item.channelName
  const sendTest = async (item: NotificationDestination) => {
    try {
      const result = await actions.testNotification.mutateAsync(item.id)
      if (result.sent) notify.success(t("Wysłano alert testowy"), item.name)
      else notify.error(t("Alert testowy nie został dostarczony"), result.errorCode && notificationTestErrors[result.errorCode] ? t(notificationTestErrors[result.errorCode]) : result.errorCode ?? undefined)
    } catch (error) { notify.error(t("Nie udało się wysłać alertu testowego"), getErrorMessage(error)) }
  }

  const saveDestinations = async (next: NotificationDestination[], message: string) => {
    try {
      await actions.saveSection.mutateAsync({ key: "notifications", value: next })
      notify.success(message)
      setDialogOpen(false)
      setRemoved(null)
    } catch (error) { notify.error(t("Nie udało się zapisać powiadomień"), getErrorMessage(error)) }
  }

  const toggle = async (item: NotificationDestination, enabled: boolean) => {
    try {
      await actions.toggleNotification.mutateAsync({ id: item.id, enabled })
      notify.success(enabled ? t("Powiadomienia włączone") : t("Powiadomienia wyłączone"), item.name)
    } catch (error) { notify.error(t("Nie udało się zmienić powiadomień"), getErrorMessage(error)) }
  }

  const replay = async (delivery: NotificationDelivery) => {
    try {
      await actions.replayNotificationDelivery.mutateAsync(delivery.id)
      notify.success(t("Dostawa została ponownie zakolejkowana"))
    } catch (error) { notify.error(t("Nie udało się ponowić dostawy"), getErrorMessage(error)) }
  }

  return (
    <SettingsCard title={t("Cele powiadomień")} description={t("Alerty operacyjne wysyłane do wybranych kanałów.")} actions={<Button size="sm" onClick={openCreate}><Plus /> {t("Dodaj cel")}</Button>}>
      <div className="overflow-x-auto rounded-[var(--usi-r)] border border-border">
        <Table>
          <TableHeader><TableRow className="hover:bg-transparent"><TableHead>{t("Nazwa")}</TableHead><TableHead>{t("Dostawca")}</TableHead><TableHead>{t("Integracja")}</TableHead><TableHead>{t("Kanał")}</TableHead><TableHead className="min-w-80">{t("Typy")}</TableHead><TableHead>{t("Włączone")}</TableHead><TableHead><span className="sr-only">{t("Akcje")}</span></TableHead></TableRow></TableHeader>
          <TableBody>
            {data.length === 0 && <TableRow className="hover:bg-transparent"><TableCell colSpan={7} className="py-6 text-center text-sm text-muted-foreground">{t("Brak celów powiadomień. Dodaj kanał zespołu, na który mają trafiać alerty SLA.")}</TableCell></TableRow>}
            {data.map((item) => (
              <TableRow key={item.id}>
                <TableCell className="font-medium">{item.name}</TableCell>
                <TableCell><div className="flex items-center gap-2"><PlatformMark channel={item.provider} /> {channelLabels[item.provider]}</div></TableCell>
                <TableCell className="font-mono text-xs">{integrations.find((integration) => integration.id === item.integrationId)?.workspace ?? "—"}</TableCell>
                <TableCell>{targetLabel(item)}</TableCell>
                <TableCell><div className="flex max-w-96 flex-wrap gap-1">{item.types.map((type) => <Badge key={type} variant="secondary">{t(notificationTypeLabels[type])}</Badge>)}</div></TableCell>
                <TableCell><div className="flex items-center gap-2"><Switch checked={item.enabled} onCheckedChange={(checked) => void toggle(item, checked)} aria-label={`${item.name}: ${item.enabled ? t("włączone") : t("wyłączone")}`} /><EnabledState enabled={item.enabled} /></div></TableCell>
                <TableCell>
                  <Button variant="ghost" size="icon-sm" aria-label={t("Wyślij alert testowy do {{name}}", { name: item.name })} title={t("Wyślij alert testowy")} disabled={actions.testNotification.isPending} onClick={() => void sendTest(item)}><Send /></Button>
                  <Button variant="ghost" size="icon-sm" aria-label={t("Edytuj {{name}}", { name: item.name })} onClick={() => openEdit(item)}><Pencil /></Button>
                  <Button variant="ghost" size="icon-sm" aria-label={t("Usuń {{value0}}", { value0: item.name })} onClick={() => setRemoved(item)}><Trash2 /></Button>
                </TableCell>
              </TableRow>
            ))}
          </TableBody>
        </Table>
      </div>

      <Dialog open={dialogOpen} onOpenChange={setDialogOpen}>
        <DialogContent className="max-h-[90svh] overflow-y-auto sm:max-w-lg">
          <DialogHeader><DialogTitle>{edited?.id ? t("Edytuj cel powiadomień") : t("Dodaj cel powiadomień")}</DialogTitle><DialogDescription>{t("Wybierz integrację, kanał docelowy i zdarzenia generujące alert.")}</DialogDescription></DialogHeader>
          {edited && <div className="grid gap-4">
            <Field label={t("Nazwa")}><Input value={edited.name} onChange={(event) => setEdited({ ...edited, name: event.target.value })} /></Field>
            <Field label={t("Integracja")}>
              <Select value={edited.integrationId} onValueChange={(value) => { const integration = integrations.find((item) => item.id === String(value)); if (integration) { setEdited({ ...edited, integrationId: integration.id, provider: integration.platform, channelName: "" }); setManualTarget(false) } }}>
                <SelectTrigger className="w-full"><SelectValue>{selectedIntegration ? `${channelLabels[selectedIntegration.platform]} · ${selectedIntegration.workspace || selectedIntegration.displayName}` : t("Wybierz integrację")}</SelectValue></SelectTrigger><SelectContent>{integrations.map((integration) => <SelectItem key={integration.id} value={integration.id}>{channelLabels[integration.platform]} · {integration.workspace || integration.displayName}</SelectItem>)}</SelectContent>
              </Select>
            </Field>
            <Field label={t("Kanał docelowy")}>
              {targetChannels.length > 0 && !manualTarget ? (
                <select data-notification-target aria-label={t("Kanał docelowy")} value={targetChannels.some((channel) => channel.externalChannelId === edited.channelName) ? edited.channelName : ""}
                  onChange={(event) => { if (event.target.value === "__manual") { setManualTarget(true); setEdited({ ...edited, channelName: "" }) } else setEdited({ ...edited, channelName: event.target.value }) }}
                  className="h-9 w-full rounded-md border border-line2 bg-[var(--usi-inp)] px-2 text-sm">
                  <option value="">{t("Wybierz kanał")}</option>
                  {targetChannels.map((channel) => <option key={channel.id} value={channel.externalChannelId}>{channel.channelName}</option>)}
                  <option value="__manual">{t("Inny kanał — wpisz identyfikator…")}</option>
                </select>
              ) : (
                <div className="grid gap-1">
                  <Input value={edited.channelName} onChange={(event) => setEdited({ ...edited, channelName: event.target.value })} placeholder="#support-alerts" />
                  {targetChannels.length > 0 && <button type="button" className="justify-self-start text-xs text-link hover:underline" onClick={() => { setManualTarget(false); setEdited({ ...edited, channelName: "" }) }}>{t("Wybierz z listy kanałów")}</button>}
                </div>
              )}
            </Field>
            <fieldset className="grid gap-2 rounded-lg border p-3"><legend className="px-1 text-sm font-medium">{t("Typy powiadomień")}</legend>{(Object.entries(notificationTypeLabels) as [NotificationType, string][]).map(([type, label]) => <label key={type} className="flex items-center gap-2 text-sm"><input type="checkbox" className="size-4 accent-primary" checked={edited.types.includes(type)} onChange={(event) => setEdited({ ...edited, types: event.target.checked ? [...edited.types, type] : edited.types.filter((item) => item !== type) })} />{t(label)}</label>)}</fieldset>
            <SettingSwitch label={t("Cel aktywny")} description={t("Wyłączony cel nie otrzymuje żadnych alertów.")} checked={edited.enabled} onChange={(enabled) => setEdited({ ...edited, enabled })} />
          </div>}
          <DialogFooter><DialogClose render={<Button variant="outline" />}>{t("Anuluj")}</DialogClose><Button disabled={!edited?.name.trim() || !edited.channelName.trim() || edited.types.length === 0 || !selectedIntegration || selectedIntegration.platform !== edited.provider || actions.saveSection.isPending} onClick={() => { if (!edited || !selectedIntegration || selectedIntegration.platform !== edited.provider) return; const saved = { ...edited, id: edited.id || `not-${Date.now()}` }; const next = edited.id ? data.map((item) => item.id === edited.id ? saved : item) : [...data, saved]; void saveDestinations(next, edited.id ? t("Zapisano cel powiadomień") : t("Dodano cel powiadomień")) }}>{t("Zapisz")}</Button></DialogFooter>
        </DialogContent>
      </Dialog>

      <ConfirmDialog open={Boolean(removed)} onOpenChange={(open) => !open && setRemoved(null)} title={t("Usunąć cel powiadomień?")} description={removed ? t("Alerty nie będą już wysyłane do „{{value0}}”.", { value0: removed.name }) : undefined} confirmLabel={t("Usuń")} destructive onConfirm={() => { if (removed) void saveDestinations(data.filter((item) => item.id !== removed.id), t("Usunięto cel powiadomień")) }} />

      <div className="mt-6 grid gap-2">
        <div><h3 className="text-sm font-semibold">{t("Ostatnie dostawy")}</h3><p className="text-xs text-muted-foreground">{t("Statusy, próby i bezpieczne kody błędów; treści wiadomości oraz sekrety nie są wyświetlane.")}</p></div>
        <div className="overflow-x-auto rounded-[var(--usi-r)] border border-border">
          <Table>
            <TableHeader><TableRow className="hover:bg-transparent"><TableHead>{t("Zdarzenie")}</TableHead><TableHead>{t("Cel")}</TableHead><TableHead>{t("Status")}</TableHead><TableHead>{t("Próby")}</TableHead><TableHead>{t("Utworzono")}</TableHead><TableHead>{t("Błąd")}</TableHead><TableHead><span className="sr-only">{t("Akcja")}</span></TableHead></TableRow></TableHeader>
            <TableBody>{deliveries.length === 0 && <TableRow className="hover:bg-transparent"><TableCell colSpan={7} className="py-6 text-center text-sm text-muted-foreground">{t("Nie wysłano jeszcze żadnego alertu.")}</TableCell></TableRow>}{deliveries.map((delivery) => <TableRow key={delivery.id}>
              <TableCell className="font-mono text-xs">{delivery.eventType}</TableCell>
              <TableCell>{delivery.targetRef}</TableCell>
              <TableCell><Badge variant={delivery.status === "SENT" ? "secondary" : delivery.status === "DLQ" ? "destructive" : "outline"}>{t(delivery.status)}</Badge></TableCell>
              <TableCell className="tabular-nums">{delivery.attempts}</TableCell>
              <TableCell className="text-xs text-muted-foreground">{formatDateTime(delivery.createdAt)}</TableCell>
              <TableCell className="font-mono text-xs">{delivery.lastErrorCode ?? delivery.terminalReason ?? "—"}</TableCell>
              <TableCell><Button size="sm" variant="outline" disabled={delivery.status !== "DLQ" || actions.replayNotificationDelivery.isPending} onClick={() => void replay(delivery)}><RefreshCw /> {t("Ponów")}</Button></TableCell>
            </TableRow>)}</TableBody>
          </Table>
        </div>
      </div>
    </SettingsCard>
  )
}

function PermissionsPanel({ data, actions }: { data: RolePermissions[]; actions: SettingsActions }) {
  const t = useT()
  const [form, setForm] = useSettingsForm(data)

  const toggle = (role: RolePermissions["role"], permission: AdministrationPermission, checked: boolean) => {
    setForm((current) => current.map((item) => item.role !== role ? item : {
      ...item,
      permissions: checked ? [...new Set([...item.permissions, permission])] : item.permissions.filter((entry) => entry !== permission),
    }))
  }

  return (
    <SettingsCard title={t("Uprawnienia ról")} description={t("Granularny zakres funkcji administracyjnych. Rola Użytkownik nie otrzymuje uprawnień administracyjnych.")}>
      <div className="overflow-x-auto rounded-[var(--usi-r)] border border-border">
        <Table>
          <TableHeader><TableRow className="hover:bg-transparent"><TableHead>{t("Uprawnienie")}</TableHead><TableHead className="w-32 text-center">{t("Użytkownik")}</TableHead><TableHead className="w-32 text-center">{t("Administrator")}</TableHead></TableRow></TableHeader>
          <TableBody>
            {allAdministrationPermissions.map((permission) => (
              <TableRow key={permission}>
                <TableCell><p className="font-medium">{t(administrationPermissionLabels[permission])}</p><p className="text-xs text-muted-foreground">{t(permissionDescriptions[permission])}</p></TableCell>
                {(["USER", "ADMIN"] as const).map((role) => <TableCell key={role} className="text-center"><Switch checked={form.find((entry) => entry.role === role)?.permissions.includes(permission) ?? false} disabled={role === "USER"} onCheckedChange={(checked) => toggle(role, permission, checked)} aria-label={`${t(administrationPermissionLabels[permission])}: ${role}`} /></TableCell>)}
              </TableRow>
            ))}
          </TableBody>
        </Table>
      </div>
      <Notice tone="info" icon={ShieldCheck} title={t("Zasada najmniejszych uprawnień")}>{t("Zmiany dotyczą nowych sesji. Administrator nie może odebrać sam sobie prawa do zarządzania użytkownikami w docelowym systemie.")}</Notice>
      <SaveButton pending={actions.saveSection.isPending} onClick={() => saveSection(actions, "rolePermissions", form, t("Zapisano uprawnienia ról"))} />
    </SettingsCard>
  )
}

/** DEC-MANDATORY-TWO-FACTOR-001: saved at once; people see the setup screen the next time they sign in. */
function TwoFactorPolicyPanel({ policy, actions }: { policy: TwoFactorPolicy; actions: SettingsActions }) {
  const t = useT()
  const save = (next: TwoFactorPolicy) => void saveSection(actions, "twoFactorPolicy", next, t("Zapisano zasady logowania"))
  return (
    <SettingsCard title={t("Logowanie dwuetapowe")} description={t("Poza hasłem aplikacja prosi o 6 cyfr z telefonu. Tutaj decydujesz, kto musi z tego korzystać.")}>
      <SettingSwitch label={t("Obowiązkowe dla administratorów")} description={t("Każdy administrator ustawi drugi krok przy najbliższym logowaniu.")}
        checked={policy !== "OFF"} disabled={policy === "EVERYONE" || actions.saveSection.isPending} onChange={(checked) => save(checked ? "ADMINS" : "OFF")} />
      <SettingSwitch label={t("Obowiązkowe dla wszystkich")} description={t("Każda osoba w zespole ustawi drugi krok przy najbliższym logowaniu.")}
        checked={policy === "EVERYONE"} disabled={actions.saveSection.isPending} onChange={(checked) => save(checked ? "EVERYONE" : "ADMINS")} />
      <Notice tone="info" icon={Smartphone} title={t("Jak to działa")}>{t("Nikogo to teraz nie wyloguje. Przy następnym logowaniu pojawi się ekran z kodem QR, którego nie da się pominąć. Gdy ktoś zgubi telefon, wyłącz mu drugi krok na stronie Użytkownicy — ustawi go od nowa.")}</Notice>
    </SettingsCard>
  )
}

const permissionDescriptions: Record<AdministrationPermission, string> = {
  manage_users: "Dodawanie, edycja, dezaktywacja i usuwanie kont.",
  manage_integrations: "Konfiguracja połączeń oraz ignorowanych kanałów Slack, Teams i Telegram.",
  manage_sla: "Zmiana czasów i zasad naliczania SLA.",
  manage_schedule: "Zmiana godzin pracy, wyjątków kalendarza i odpowiedzi poza biurem.",
  manage_notifications: "Konfiguracja celów i reguł powiadomień.",
  view_global_statistics: "Dostęp do statystyk całej organizacji.",
  reassign_cases: "Administracyjne przepisanie lub odpięcie właściciela sprawy.",
  force_resolve: "Rozwiązanie sprawy poza zwykłą regułą bieżącego właściciela.",
  view_audit: "Przeglądanie przefiltrowanej historii audytowej.",
}

function TimelineItem({ label, value, accent }: { label: string; value: string; accent?: "warning" | "destructive" }) {
  return <div className="flex items-center gap-3"><span className={`size-2.5 rounded-full ${accent === "warning" ? "bg-[var(--usi-rkl)]" : accent === "destructive" ? "bg-[var(--usi-brl)]" : "bg-primary"}`} /><div className="min-w-0 flex-1"><p className="text-xs text-muted-foreground">{label}</p><p className="font-medium">{value}</p></div></div>
}

async function saveSection<K extends keyof AdministrationSettings>(actions: SettingsActions, key: K, value: AdministrationSettings[K], successMessage: string) {
  try {
    await actions.saveSection.mutateAsync({ key, value } as AdministrationSectionInput)
    notify.success(successMessage)
  } catch (error) {
    notify.error(t("Nie udało się zapisać zmian"), getErrorMessage(error))
  }
}

export function calculateSlaExample(settings: SlaSettings, schedule: WorkScheduleSettings) {
  // A fixed Monday keeps the example stable; only the saved working hours change it.
  const start = new Date(2026, 7, 3, 16, 30)
  const add = (minutes: number) => addBusinessMinutes(start, minutes, schedule)
  const format = (date: Date | null) => date ? new Intl.DateTimeFormat(locale(), { weekday: "short", day: "numeric", month: "short", hour: "2-digit", minute: "2-digit" }).format(date) : null
  return {
    received: format(start) ?? "",
    warning: format(add(settings.firstResponseMinutes * 0.75)),
    deadline: format(add(settings.firstResponseMinutes)),
  }
}

const dayKeys = ["sun", "mon", "tue", "wed", "thu", "fri", "sat"] as const
const toMinutes = (value: string | undefined, fallback: number) => {
  const match = /^(\d{1,2}):(\d{2})$/.exec(value ?? "")
  return match ? Number(match[1]) * 60 + Number(match[2]) : fallback
}
const isoDate = (date: Date) => `${date.getFullYear()}-${String(date.getMonth() + 1).padStart(2, "0")}-${String(date.getDate()).padStart(2, "0")}`

/** Working intervals of one calendar day, in minutes after midnight: exceptions first, then the weekly day. */
function workingIntervals(date: Date, schedule: WorkScheduleSettings): [number, number][] {
  const exception = schedule.exceptions.find((item) => item.date === isoDate(date))
  if (exception) return exception.closed ? [] : [[toMinutes(exception.start, 0), toMinutes(exception.end, 1440)]]
  const day = schedule.days.find((item) => item.key === dayKeys[date.getDay()])
  if (!day?.enabled) return []
  const start = toMinutes(day.start, 0)
  const end = toMinutes(day.end, 1440)
  if (!day.breakEnabled) return [[start, end]]
  const breakStart = toMinutes(day.breakStart, start)
  const breakEnd = toMinutes(day.breakEnd, breakStart)
  return [[start, Math.min(end, breakStart)], [Math.max(start, breakEnd), end]].filter(([from, to]) => to > from) as [number, number][]
}

/** Adds working minutes using the saved schedule; null when no working time exists within a year. */
export function addBusinessMinutes(start: Date, amount: number, schedule: WorkScheduleSettings): Date | null {
  let remaining = amount
  const day = new Date(start.getFullYear(), start.getMonth(), start.getDate())
  let from = start.getHours() * 60 + start.getMinutes()
  for (let offset = 0; offset < 370; offset++) {
    for (const [open, close] of workingIntervals(day, schedule)) {
      const begin = Math.max(open, from)
      if (close <= begin) continue
      if (remaining <= close - begin) {
        const result = new Date(day)
        result.setMinutes(begin + remaining)
        return result
      }
      remaining -= close - begin
    }
    day.setDate(day.getDate() + 1)
    from = 0
  }
  return null
}

function getErrorMessage(error: unknown) {
  return userError(error)
}

// Refetches refresh untouched forms while preserving edits in progress.
function useSettingsForm<T>(data: T) {
  const [state, setState] = useState({ source: data, form: data })
  if (state.source !== data) {
    const untouched = JSON.stringify(state.form) === JSON.stringify(state.source)
    setState({ source: data, form: untouched ? data : state.form })
  }
  const setForm = (action: T | ((previous: T) => T)) => setState(current => ({
    ...current, form: typeof action === "function" ? (action as (previous: T) => T)(current.form) : action,
  }))
  return [state.form, setForm] as const
}
