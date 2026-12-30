"use client"

import { useState } from "react"
import { KeyRound, MailCheck, Pencil, Plus, Send, ShieldCheck, Trash2, TriangleAlert } from "lucide-react"
import { Badge } from "@/components/ui/badge"
import { Button } from "@/components/ui/button"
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
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from "@/components/ui/select"
import { Switch } from "@/components/ui/switch"
import { Table, TableBody, TableCell, TableHead, TableHeader, TableRow } from "@/components/ui/table"
import { CodeDialog } from "@/components/design-system/code-dialog"
import { ConfirmDialog } from "@/components/design-system/confirm-dialog"
import { ErrorState } from "@/components/design-system/data-states"
import { SettingsPageSkeleton } from "@/components/design-system/page-skeletons"
import { notify } from "@/components/design-system/notify"
import { mailPresets, weeklyReportReachesNobody, type MailDelivery, type MailEventType, type MailNotificationRule, type MailPreset, type MailSecurity, type MailSettings, type MailSettingsInput, type MailTestResult } from "@/lib/domain/mail"
import { formatDateTime } from "@/lib/format"
import { userError } from "@/lib/i18n/errors"
import { useT } from "@/lib/i18n/provider"
import { useMailActions, useMailDeliveries, useMailNotificationRules, useMailSettings, usePlatformMailActions, usePlatformMailSettings } from "@/lib/services/queries"
import { EnabledState, Field, Notice, SaveButton, SettingSwitch, SettingsCard, notificationTypeLabels } from "./settings-primitives"

const securityLabels: Record<MailSecurity, string> = {
  starttls: "STARTTLS (port 587)",
  ssl_tls: "SSL/TLS (port 465)",
  none: "Bez szyfrowania",
}

/** Stable backend codes mapped to actionable text; raw provider errors are never shown. */
const mailErrorLabels: Record<string, string> = {
  SMTP_AUTH_FAILED: "Serwer odrzucił login lub hasło.",
  SMTP_HOST_UNKNOWN: "Nie znaleziono serwera SMTP o tej nazwie.",
  SMTP_TIMEOUT: "Serwer SMTP nie odpowiedział na czas.",
  SMTP_TLS_FAILED: "Nie udało się zestawić bezpiecznego połączenia TLS.",
  SMTP_UNAVAILABLE: "Nie udało się połączyć z serwerem SMTP.",
  SMTP_TEMPORARY_FAILURE: "Serwer SMTP chwilowo odrzucił wiadomość.",
  SMTP_REJECTED: "Serwer SMTP odrzucił wiadomość.",
  RECIPIENT_REJECTED: "Serwer odrzucił adres odbiorcy.",
  ["SMTP_PASSWORD_UNREADABLE"]: "Zapisane hasło nie daje się odczytać. Wpisz je ponownie.",
  MESSAGE_INVALID: "Wiadomość ma nieprawidłowy adres nadawcy lub odbiorcy.",
  ATTEMPTS_EXHAUSTED: "Wyczerpano próby wysyłki.",
  EXPIRED: "Link wygasł przed wysłaniem.",
  SUPERSEDED: "Zastąpiony nowszym linkiem.",
  PAYLOAD_INVALID: "Nie udało się przygotować wiadomości.",
}

const deliveryStatusLabels: Record<MailDelivery["status"], string> = {
  pending: "Oczekuje",
  sending: "Wysyłanie",
  sent: "Wysłano",
  failed: "Niepowodzenie",
  expired: "Wygasło",
}

const templateLabels: Record<MailDelivery["template"], string> = {
  password_reset: "Reset hasła",
  invitation: "Zaproszenie",
  notification: "Powiadomienie",
  weekly_report: "Raport tygodniowy",
}

const mailEventLabels: Record<MailEventType, string> = {
  ...notificationTypeLabels,
  weekly_report: "Raport tygodniowy (poniedziałek 8:00)",
}

interface SettingsForm extends MailSettings {
  password: string
  clearPassword: boolean
}

export function MailSettingsPanel() {
  const t = useT()
  const settings = useMailSettings()
  const actions = useMailActions()
  if (settings.isLoading) return <SettingsPageSkeleton />
  if (settings.isError || !settings.data) return <div className="usi-card"><ErrorState onRetry={() => void settings.refetch()} /></div>
  return (
    <div className="grid gap-6">
      {settings.data.provided && (
        <Notice tone="info" icon={MailCheck} title={t("Poczta dostarczana przez HDInbox")}>
          {t("Zaproszenia, reset hasła i powiadomienia już działają, do 50 powiadomień na dobę. Jeśli wolisz wysyłać z własnego adresu, ustaw poniżej własny serwer.")}
        </Notice>
      )}
      <SmtpCard key={settings.data.version} data={settings.data} title={t("Poczta systemowa (SMTP)")}
        description={t("Jeden serwer wysyłkowy dla resetu hasła, zaproszeń i powiadomień o SLA.")}
        offHint={t("Po wyłączeniu nic nie jest wysyłane, a samodzielny reset hasła jest niedostępny.")}
        saving={actions.saveSettings.isPending} save={(input) => actions.saveSettings.mutateAsync(input)}
        testing={actions.sendTest.isPending} test={(recipient) => actions.sendTest.mutateAsync(recipient)} />
      <DeliveriesCard />
      <p className="text-xs text-muted-foreground">{t("Konfigurację poczty widzi i zmienia wyłącznie Administrator.")}</p>
    </div>
  )
}

/** DEC-PLATFORM-MAIL-001: mail of the owner's console. Companies set up their own under "Poczta systemowa". */
export function PlatformMailPanel() {
  const t = useT()
  const settings = usePlatformMailSettings()
  const actions = usePlatformMailActions()
  if (settings.isLoading) return <SettingsPageSkeleton />
  if (settings.isError || !settings.data) return <div className="usi-card"><ErrorState onRetry={() => void settings.refetch()} /></div>
  return (
    <SmtpCard key={settings.data.version} data={settings.data} confirmWithCode title={t("Poczta Superadmina (SMTP)")}
      description={t("Wysyła kody do usuwania firm oraz pocztę firm, które nie mają własnego serwera. Dla każdej firmy możesz to wyłączyć w zakładce Środowiska.")}
      offHint={t("Po wyłączeniu nie da się usunąć firmy przed upływem 30 dni, a firmy bez własnego serwera przestaną wysyłać pocztę.")}
      saving={actions.saveSettings.isPending} save={(input, code) => actions.saveSettings.mutateAsync({ input, code })}
      testing={actions.sendTest.isPending} test={(recipient) => actions.sendTest.mutateAsync(recipient)} />
  )
}

function SmtpCard({ data, title, description, offHint, confirmWithCode = false, saving, save: store, testing, test }: {
  data: MailSettings
  title: string
  description: string
  offHint: string
  /** Asks for a fresh authenticator code before saving. */
  confirmWithCode?: boolean
  saving: boolean
  save: (input: MailSettingsInput, code: string) => Promise<unknown>
  testing: boolean
  test: (recipient?: string) => Promise<MailTestResult>
}) {
  const t = useT()
  const [confirming, setConfirming] = useState(false)
  const [form, setForm] = useState<SettingsForm>({ ...data, password: "", clearPassword: false })
  const [preset, setPreset] = useState<MailPreset["id"]>(() => mailPresets.find((item) => item.host && item.host === data.host)?.id ?? "custom")
  const [testRecipient, setTestRecipient] = useState("")
  const activePreset = mailPresets.find((item) => item.id === preset) ?? mailPresets[mailPresets.length - 1]
  const plaintextWithLogin = form.security === "none" && form.username.trim() !== ""

  const choosePreset = (item: MailPreset) => {
    setPreset(item.id)
    if (item.id !== "custom") setForm((current) => ({ ...current, host: item.host, port: item.port, security: item.security, username: item.username ?? current.username }))
  }

  const updatePassword = (value: string) =>
    setForm((current) => ({ ...current, password: value, clearPassword: false }))
  const toggleClearPassword = () =>
    setForm((current) => {
      const clearing = !current.clearPassword
      return { ...current, password: "", clearPassword: clearing }
    })

  const save = async (code = "") => {
    const { enabled, host, port, security, username, password, clearPassword, fromAddress, fromName, replyTo, version } = form
    try {
      await store({ enabled, host, port, security, username, password, clearPassword, fromAddress, fromName, replyTo, version }, code)
      setConfirming(false)
      notify.success(t("Zapisano ustawienia poczty"))
    } catch (error) {
      notify.error(t("Nie udało się zapisać ustawień poczty"), userError(error))
    }
  }

  const sendTest = async () => {
    try {
      const result = await test(testRecipient || undefined)
      if (result.outcome === "sent") notify.success(t("Wiadomość testowa wysłana"), t("Sprawdź skrzynkę odbiorcy."))
      else notify.error(t("Test nie powiódł się"), t(mailErrorLabels[result.errorCode ?? ""] ?? "Nie udało się połączyć z serwerem SMTP."))
    } catch (error) {
      notify.error(t("Test nie powiódł się"), userError(error))
    }
  }

  const dirty = form.host !== data.host || form.port !== data.port || form.security !== data.security || form.username !== data.username
    || form.fromAddress !== data.fromAddress || form.fromName !== data.fromName || form.replyTo !== data.replyTo
    || form.enabled !== data.enabled || form.password !== "" || form.clearPassword

  return (
    <SettingsCard title={title} description={description}
      actions={<EnabledState enabled={data.enabled} />}>
      <fieldset className="grid gap-2">
        <legend className="mb-1 text-[13px] font-medium">{t("Dostawca")}</legend>
        <div role="radiogroup" aria-label={t("Dostawca")} className="flex flex-wrap gap-2">
          {mailPresets.map((item) => (
            <Button key={item.id} type="button" size="sm" role="radio" aria-checked={preset === item.id}
              variant={preset === item.id ? "default" : "outline"} onClick={() => choosePreset(item)}>
              {t(item.label)}
            </Button>
          ))}
        </div>
        <p className="text-xs text-muted-foreground">{t(activePreset.hint)}</p>
      </fieldset>

      <div className="grid max-w-3xl gap-4 sm:grid-cols-[1fr_120px_200px]">
        <Field label={t("Serwer SMTP")}>
          <Input value={form.host} placeholder="smtp.example.com" autoComplete="off" spellCheck={false}
            onChange={(event) => setForm({ ...form, host: event.target.value })} />
        </Field>
        <Field label={t("Port")}>
          <Input type="number" min={1} max={65535} value={form.port}
            onChange={(event) => setForm({ ...form, port: Number(event.target.value) || 0 })} />
        </Field>
        <Field label={t("Szyfrowanie")}>
          <Select value={form.security} onValueChange={(value) => setForm({ ...form, security: value as MailSecurity })}>
            <SelectTrigger className="w-full"><SelectValue>{t(securityLabels[form.security])}</SelectValue></SelectTrigger>
            <SelectContent>
              {(Object.keys(securityLabels) as MailSecurity[]).map((value) => <SelectItem key={value} value={value}>{t(securityLabels[value])}</SelectItem>)}
            </SelectContent>
          </Select>
        </Field>
      </div>

      <div className="grid max-w-3xl gap-4 sm:grid-cols-2">
        <Field label={t("Login")} hint={t("Zwykle pełny adres skrzynki. Zostaw puste dla przekaźnika bez logowania.")}>
          <Input value={form.username} autoComplete="off" spellCheck={false}
            onChange={(event) => setForm({ ...form, username: event.target.value })} />
        </Field>
        <Field label={t("Hasło")} hint={data.passwordConfigured && !form.clearPassword
          ? t("Hasło jest zapisane i zaszyfrowane. Wpisz nowe, aby je zmienić.")
          : t("Hasło jest szyfrowane na serwerze i nigdy nie wraca do przeglądarki.")}>
          <div className="flex gap-2">
            <Input type="password" autoComplete="new-password" value={form.password}
              placeholder={data.passwordConfigured && !form.clearPassword ? "••••••••••" : ""}
              disabled={!form.username.trim()}
              onChange={(event) => updatePassword(event.target.value)} />
            {data.passwordConfigured ? (
              <Button type="button" variant="outline" size="icon" aria-label={t("Usuń zapisane hasło")} title={t("Usuń zapisane hasło")}
                aria-pressed={form.clearPassword} onClick={toggleClearPassword}>
                <KeyRound />
              </Button>
            ) : null}
          </div>
        </Field>
        <Field label={t("Adres nadawcy")}>
          <Input type="email" value={form.fromAddress} placeholder="support@firma.pl" autoComplete="off"
            onChange={(event) => setForm({ ...form, fromAddress: event.target.value })} />
        </Field>
        <Field label={t("Nazwa nadawcy")}>
          <Input value={form.fromName} placeholder="HDInbox" maxLength={120}
            onChange={(event) => setForm({ ...form, fromName: event.target.value })} />
        </Field>
        <Field label={t("Adres do odpowiedzi")} hint={t("Opcjonalnie. Gdzie trafią odpowiedzi na e-maile systemowe.")}>
          <Input type="email" value={form.replyTo} autoComplete="off"
            onChange={(event) => setForm({ ...form, replyTo: event.target.value })} />
        </Field>
      </div>

      {plaintextWithLogin ? (
        <Notice tone="warn" icon={TriangleAlert} title={t("Login wymaga szyfrowania")}>
          {t("Hasło SMTP nie może być wysyłane bez szyfrowania. Wybierz STARTTLS albo SSL/TLS.")}
        </Notice>
      ) : null}

      <SettingSwitch label={t("Wysyłaj e-maile")} description={offHint}
        checked={form.enabled} onChange={(enabled) => setForm({ ...form, enabled })} />

      <Notice tone="info" icon={ShieldCheck} title={t("Dostarczalność")}>
        {t("Skonfiguruj SPF, DKIM i DMARC dla domeny nadawcy, inaczej wiadomości mogą trafiać do spamu.")}
      </Notice>

      <SaveButton pending={saving} disabled={!dirty || plaintextWithLogin} onClick={() => confirmWithCode ? setConfirming(true) : void save()} />
      {confirming ? (
        <CodeDialog title={t("Zapisać pocztę Superadmina?")} description={t("Z tej poczty wychodzą kody usuwania firm, dlatego zmianę potwierdza kod z aplikacji.")}
          codeLabel={t("Twój kod z aplikacji")} confirmLabel={t("Zapisz")} confirmVariant="default" pending={saving}
          onClose={() => setConfirming(false)} onConfirm={(code) => void save(code)} />
      ) : null}

      <div className="grid gap-2 border-t pt-4">
        <div className="flex flex-wrap items-center gap-2">
          <h3 className="text-sm font-semibold">{t("Wiadomość testowa")}</h3>
          {data.lastTestAt ? (
            <Badge variant={data.lastTestOutcome === "sent" ? "secondary" : "destructive"}>
              {data.lastTestOutcome === "sent" ? t("Ostatni test: wysłano") : t("Ostatni test: błąd")} · {formatDateTime(data.lastTestAt)}
            </Badge>
          ) : null}
        </div>
        {data.lastTestOutcome === "failed" && data.lastTestErrorCode ? (
          <p className="text-xs text-destructive">{t(mailErrorLabels[data.lastTestErrorCode] ?? "Nie udało się połączyć z serwerem SMTP.")}</p>
        ) : null}
        <div className="flex max-w-xl flex-wrap gap-2">
          <Input className="min-w-56 flex-1" type="email" value={testRecipient} placeholder={t("Domyślnie Twój adres e-mail")}
            aria-label={t("Odbiorca wiadomości testowej")} onChange={(event) => setTestRecipient(event.target.value)} />
          <Button type="button" variant="outline" disabled={testing || dirty || (!data.provided && (!data.host || !data.fromAddress))}
            title={dirty ? t("Najpierw zapisz zmiany") : undefined} onClick={() => void sendTest()}>
            <Send /> {testing ? t("Wysyłanie…") : t("Wyślij test")}
          </Button>
        </div>
        <p className="text-xs text-muted-foreground">{t("Test używa zapisanych ustawień, także gdy wysyłka jest jeszcze wyłączona.")}</p>
      </div>
    </SettingsCard>
  )
}

const blankRule: MailNotificationRule = { name: "", enabled: true, types: ["sla_breached"], recipients: [{ type: "case_owner" }] }

/**
 * DEC-SCREEN-REVIEW-P2-001 (#30): e-mail notification rules live in Settings → Notifications next to the channel
 * targets, so every alert recipient is configured in one place. The SMTP server stays under "Poczta systemowa".
 */
export function MailNotificationRules() {
  const t = useT()
  const rules = useMailNotificationRules()
  const actions = useMailActions()
  const [edited, setEdited] = useState<MailNotificationRule | null>(null)
  const [addresses, setAddresses] = useState("")
  const [removed, setRemoved] = useState<MailNotificationRule | null>(null)
  const data = rules.data ?? []

  const open = (rule: MailNotificationRule) => {
    setEdited(structuredClone(rule))
    setAddresses(rule.recipients.flatMap((item) => item.type === "address" ? [item.value] : []).join("\n"))
  }

  const persist = async (next: MailNotificationRule[], message: string) => {
    try {
      await actions.saveRules.mutateAsync(next)
      notify.success(message)
      setEdited(null)
      setRemoved(null)
    } catch (error) {
      notify.error(t("Nie udało się zapisać reguł e-mail"), userError(error))
    }
  }

  const has = (type: "admins" | "case_owner") => edited?.recipients.some((item) => item.type === type) ?? false
  const toggleRole = (type: "admins" | "case_owner", checked: boolean) => {
    if (!edited) return
    const others = edited.recipients.filter((item) => item.type !== type)
    setEdited({ ...edited, recipients: checked ? [...others, { type }] : others })
  }
  const draftRecipients = (): MailNotificationRule["recipients"] => {
    if (!edited) return []
    const roles = edited.recipients.filter((item) => item.type !== "address")
    const typed = addresses.split(/[\s,;]+/).map((value) => value.trim()).filter(Boolean)
    return [...roles, ...[...new Set(typed)].map((value) => ({ type: "address" as const, value }))]
  }

  const recipientLabel = (rule: MailNotificationRule) => rule.recipients.map((item) =>
    item.type === "admins" ? t("Administratorzy") : item.type === "case_owner" ? t("Właściciel sprawy") : item.value)

  return (
    <SettingsCard title={t("Powiadomienia e-mail")} description={t("Kto dostaje e-mail przy przekroczeniu SLA i innych alertach. E-mail zawiera tylko numer sprawy, klienta i link, nigdy treść rozmowy.")}
      actions={<Button size="sm" onClick={() => open(blankRule)}><Plus /> {t("Dodaj regułę")}</Button>}>
      {rules.isError ? <ErrorState onRetry={() => void rules.refetch()} /> : (
        <div className="overflow-x-auto rounded-[var(--usi-r)] border border-border">
          <Table>
            <TableHeader><TableRow className="hover:bg-transparent"><TableHead>{t("Nazwa")}</TableHead><TableHead className="min-w-64">{t("Zdarzenia")}</TableHead><TableHead className="min-w-64">{t("Odbiorcy")}</TableHead><TableHead>{t("Włączone")}</TableHead><TableHead><span className="sr-only">{t("Akcje")}</span></TableHead></TableRow></TableHeader>
            <TableBody>
              {data.length === 0 ? (
                <TableRow><TableCell colSpan={5} className="py-6 text-center text-[13px] text-muted-foreground">{t("Brak reguł. Dodaj pierwszą, aby wysyłać alerty e-mailem.")}</TableCell></TableRow>
              ) : data.map((rule) => (
                <TableRow key={rule.id}>
                  <TableCell className="font-medium">{rule.name}</TableCell>
                  <TableCell><div className="flex flex-wrap gap-1">{rule.types.map((type) => <Badge key={type} variant="secondary">{t(mailEventLabels[type])}</Badge>)}</div></TableCell>
                  <TableCell><div className="flex flex-wrap gap-1">{recipientLabel(rule).map((label) => <Badge key={label} variant="outline">{label}</Badge>)}</div></TableCell>
                  <TableCell>
                    <div className="flex items-center gap-2">
                      <Switch checked={rule.enabled} disabled={actions.saveRules.isPending}
                        aria-label={`${rule.name}: ${rule.enabled ? t("włączone") : t("wyłączone")}`}
                        onCheckedChange={(enabled) => void persist(data.map((item) => item.id === rule.id ? { ...item, enabled } : item), t("Zapisano regułę e-mail"))} />
                      <EnabledState enabled={rule.enabled} />
                    </div>
                  </TableCell>
                  <TableCell>
                    <Button variant="ghost" size="icon-sm" aria-label={t("Edytuj {{name}}", { name: rule.name })} onClick={() => open(rule)}><Pencil /></Button>
                    <Button variant="ghost" size="icon-sm" aria-label={t("Usuń {{value0}}", { value0: rule.name })} onClick={() => setRemoved(rule)}><Trash2 /></Button>
                  </TableCell>
                </TableRow>
              ))}
            </TableBody>
          </Table>
        </div>
      )}

      <Dialog open={edited !== null} onOpenChange={(value) => { if (!value) setEdited(null) }}>
        <DialogContent className="max-h-[90svh] overflow-y-auto sm:max-w-lg">
          <DialogHeader>
            <DialogTitle>{edited?.id ? t("Edytuj regułę e-mail") : t("Dodaj regułę e-mail")}</DialogTitle>
            <DialogDescription>{t("Wybierz zdarzenia i odbiorców. Jedna osoba dostaje jeden e-mail na zdarzenie, nawet jeśli pasuje do kilku reguł.")}</DialogDescription>
          </DialogHeader>
          {edited ? (
            <div className="grid gap-4">
              <Field label={t("Nazwa")}><Input value={edited.name} maxLength={160} onChange={(event) => setEdited({ ...edited, name: event.target.value })} /></Field>
              <fieldset className="grid gap-2 rounded-lg border p-3">
                <legend className="px-1 text-sm font-medium">{t("Zdarzenia")}</legend>
                {(Object.entries(mailEventLabels) as [MailEventType, string][]).map(([type, label]) => (
                  <label key={type} className="flex items-center gap-2 text-sm">
                    <input type="checkbox" className="size-4 accent-primary" checked={edited.types.includes(type)}
                      onChange={(event) => setEdited({ ...edited, types: event.target.checked ? [...edited.types, type] : edited.types.filter((item) => item !== type) })} />
                    {t(label)}
                  </label>
                ))}
              </fieldset>
              <fieldset className="grid gap-2 rounded-lg border p-3">
                <legend className="px-1 text-sm font-medium">{t("Odbiorcy")}</legend>
                <label className="flex items-center gap-2 text-sm"><input type="checkbox" className="size-4 accent-primary" checked={has("case_owner")} onChange={(event) => toggleRole("case_owner", event.target.checked)} />{t("Właściciel sprawy")}</label>
                <label className="flex items-center gap-2 text-sm"><input type="checkbox" className="size-4 accent-primary" checked={has("admins")} onChange={(event) => toggleRole("admins", event.target.checked)} />{t("Wszyscy aktywni administratorzy")}</label>
                <Field label={t("Dodatkowe adresy")} hint={t("Jeden adres w wierszu, np. skrzynka zespołu dyżurnego.")}>
                  <textarea className="min-h-20 rounded-md border border-input bg-transparent px-3 py-2 text-sm outline-none focus-visible:ring-2 focus-visible:ring-ring"
                    value={addresses} spellCheck={false} onChange={(event) => setAddresses(event.target.value)} />
                </Field>
              </fieldset>
              {weeklyReportReachesNobody({ types: edited.types, recipients: draftRecipients() }) && (
                <p role="status" className="text-[12.5px] text-muted-foreground">{t("Raport tygodniowy nie dotyczy jednej sprawy, więc nie trafi do właściciela sprawy. Dodaj administratorów albo adres.")}</p>
              )}
              <SettingSwitch label={t("Reguła aktywna")} description={t("Wyłączona reguła nie wysyła e-maili.")} checked={edited.enabled}
                onChange={(enabled) => setEdited({ ...edited, enabled })} />
            </div>
          ) : null}
          <DialogFooter>
            <DialogClose render={<Button variant="outline" />}>{t("Anuluj")}</DialogClose>
            <Button disabled={!edited?.name.trim() || edited.types.length === 0 || draftRecipients().length === 0 || actions.saveRules.isPending}
              onClick={() => {
                if (!edited) return
                const saved = { ...edited, recipients: draftRecipients() }
                const next = edited.id ? data.map((item) => item.id === edited.id ? saved : item) : [...data, saved]
                void persist(next, edited.id ? t("Zapisano regułę e-mail") : t("Dodano regułę e-mail"))
              }}>
              {t("Zapisz")}
            </Button>
          </DialogFooter>
        </DialogContent>
      </Dialog>

      <ConfirmDialog open={removed !== null} onOpenChange={(value) => { if (!value) setRemoved(null) }} title={t("Usunąć regułę e-mail?")}
        description={removed ? t("E-maile z reguły „{{value0}}” nie będą już wysyłane.", { value0: removed.name }) : undefined}
        confirmLabel={t("Usuń")} destructive
        onConfirm={() => { if (removed) void persist(data.filter((item) => item.id !== removed.id), t("Usunięto regułę e-mail")) }} />
    </SettingsCard>
  )
}

function DeliveriesCard() {
  const t = useT()
  const deliveries = useMailDeliveries()
  return (
    <SettingsCard title={t("Ostatnie e-maile")} description={t("Status wysyłki z automatycznymi ponowieniami. Linki jednorazowe są szyfrowane i usuwane po wysłaniu.")}>
      {deliveries.isError ? <ErrorState onRetry={() => void deliveries.refetch()} /> : (
        <div className="overflow-x-auto rounded-[var(--usi-r)] border border-border">
          <Table>
            <TableHeader><TableRow className="hover:bg-transparent"><TableHead>{t("Rodzaj")}</TableHead><TableHead>{t("Odbiorca")}</TableHead><TableHead>{t("Status")}</TableHead><TableHead>{t("Próby")}</TableHead><TableHead>{t("Utworzono")}</TableHead><TableHead>{t("Błąd")}</TableHead></TableRow></TableHeader>
            <TableBody>
              {(deliveries.data ?? []).length === 0 ? (
                <TableRow><TableCell colSpan={6} className="py-6 text-center text-[13px] text-muted-foreground"><MailCheck className="mx-auto mb-1 size-4" />{t("Nic jeszcze nie wysłano.")}</TableCell></TableRow>
              ) : (deliveries.data ?? []).map((delivery) => (
                <TableRow key={delivery.id}>
                  <TableCell>{t(templateLabels[delivery.template])}</TableCell>
                  <TableCell className="font-mono text-xs">{delivery.recipient}</TableCell>
                  <TableCell><Badge variant={delivery.status === "sent" ? "secondary" : delivery.status === "failed" ? "destructive" : "outline"}>{t(deliveryStatusLabels[delivery.status])}</Badge></TableCell>
                  <TableCell className="tabular-nums">{delivery.attempts}</TableCell>
                  <TableCell className="text-xs text-muted-foreground">{formatDateTime(delivery.createdAt)}</TableCell>
                  <TableCell className="text-xs">{delivery.lastErrorCode ? t(mailErrorLabels[delivery.lastErrorCode] ?? "Nie udało się połączyć z serwerem SMTP.") : "-"}</TableCell>
                </TableRow>
              ))}
            </TableBody>
          </Table>
        </div>
      )}
    </SettingsCard>
  )
}
