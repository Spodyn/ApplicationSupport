"use client"

import { useState } from "react"
import { ExternalLink, Info, TriangleAlert } from "lucide-react"
import { Button } from "@/components/ui/button"
import { Dialog, DialogContent, DialogDescription, DialogFooter, DialogHeader, DialogTitle } from "@/components/ui/dialog"
import { Input } from "@/components/ui/input"
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from "@/components/ui/select"
import { ErrorState } from "@/components/design-system/data-states"
import { notify } from "@/components/design-system/notify"
import type { ManagedCustomer } from "@/lib/domain/administration"
import { emailMailboxPresets, type EmailMailbox, type EmailMailboxInput, type EmailMailboxPreset, type EmailSecurity } from "@/lib/domain/email-mailbox"
import { formatDateTime } from "@/lib/format"
import { userError } from "@/lib/i18n/errors"
import { useT } from "@/lib/i18n/provider"
import { useEmailMailbox, useEmailMailboxActions, useEmailProviderDetection } from "@/lib/services/queries"
import { Field, Notice } from "./settings-primitives"

const securityLabels: Record<EmailSecurity, string> = { ssl_tls: "SSL/TLS", starttls: "STARTTLS" }

const errorLabels: Record<string, string> = {
  IMAP_AUTH_FAILED: "Serwer IMAP odrzucił login lub hasło.",
  SMTP_AUTH_FAILED: "Serwer SMTP odrzucił login lub hasło.",
  IMAP_HOST_UNKNOWN: "Nie znaleziono serwera IMAP o tej nazwie.",
  SMTP_HOST_UNKNOWN: "Nie znaleziono serwera SMTP o tej nazwie.",
  IMAP_TIMEOUT: "Serwer IMAP nie odpowiedział na czas.",
  SMTP_TIMEOUT: "Serwer SMTP nie odpowiedział na czas.",
  IMAP_TLS_FAILED: "Nie udało się zestawić bezpiecznego połączenia z serwerem IMAP.",
  SMTP_TLS_FAILED: "Nie udało się zestawić bezpiecznego połączenia z serwerem SMTP.",
  IMAP_FOLDER_NOT_FOUND: "Nie znaleziono folderu w skrzynce.",
  IMAP_UNAVAILABLE: "Nie udało się połączyć z serwerem IMAP.",
  SMTP_UNAVAILABLE: "Nie udało się połączyć z serwerem SMTP.",
  ["MAILBOX_PASSWORD_UNREADABLE"]: "Zapisane hasło nie daje się odczytać. Wpisz je ponownie.",
}

const empty = (customers: ManagedCustomer[]): EmailMailboxInput => {
  const preset = emailMailboxPresets[0]
  return {
    displayName: "", address: "", username: "", password: "", folder: "INBOX",
    imapHost: preset.imapHost, imapPort: preset.imapPort, imapSecurity: preset.imapSecurity,
    smtpHost: preset.smtpHost, smtpPort: preset.smtpPort, smtpSecurity: preset.smtpSecurity,
    defaultCustomerId: customers.find((customer) => customer.active)?.id ?? "",
  }
}

const fromMailbox = (mailbox: EmailMailbox): EmailMailboxInput => ({
  displayName: mailbox.displayName, address: mailbox.address, username: mailbox.username, password: "", folder: mailbox.folder,
  imapHost: mailbox.imapHost, imapPort: mailbox.imapPort, imapSecurity: mailbox.imapSecurity,
  smtpHost: mailbox.smtpHost, smtpPort: mailbox.smtpPort, smtpSecurity: mailbox.smtpSecurity,
  defaultCustomerId: mailbox.defaultCustomerId, version: mailbox.version,
})

/** Connects or edits a support mailbox (IMAP for incoming mail, SMTP for replies). */
export function EmailMailboxDialog({ integrationId, customers, close }: {
  integrationId?: string
  customers: ManagedCustomer[]
  close: () => void
}) {
  const t = useT()
  const mailbox = useEmailMailbox(integrationId)
  if (integrationId && mailbox.isError) {
    return <Shell close={close} title={t("Skrzynka e-mail")}><ErrorState title={t("Nie udało się wczytać skrzynki")} description={userError(mailbox.error)} /></Shell>
  }
  if (integrationId && !mailbox.data) return null
  return <MailboxForm key={mailbox.data?.version ?? "new"} mailbox={mailbox.data} customers={customers} close={close} />
}

function Shell({ close, title, children }: { close: () => void; title: string; children: React.ReactNode }) {
  return (
    <Dialog open onOpenChange={(open) => !open && close()}>
      <DialogContent className="sm:max-w-2xl">
        <DialogHeader><DialogTitle>{title}</DialogTitle></DialogHeader>
        {children}
      </DialogContent>
    </Dialog>
  )
}

function MailboxForm({ mailbox, customers, close }: { mailbox?: EmailMailbox; customers: ManagedCustomer[]; close: () => void }) {
  const t = useT()
  const actions = useEmailMailboxActions()
  const [form, setForm] = useState<EmailMailboxInput>(() => mailbox ? fromMailbox(mailbox) : empty(customers))
  const [preset, setPreset] = useState<EmailMailboxPreset["id"]>(mailbox ? "custom" : "gmail")
  const [presetChosen, setPresetChosen] = useState(Boolean(mailbox))
  const [microsoft, setMicrosoft] = useState(false)
  const detection = useEmailProviderDetection()
  const chosenPreset = emailMailboxPresets.find((item) => item.id === preset)
  const pending = actions.create.isPending || actions.update.isPending
  const activeCustomers = customers.filter((customer) => customer.active || customer.id === form.defaultCustomerId)
  const updatePassword = (value: string) => setForm((current) => ({ ...current, password: value }))
  const valid = form.address.includes("@") && form.imapHost.trim() !== "" && form.smtpHost.trim() !== ""
    && form.defaultCustomerId !== "" && (mailbox ? true : form.password !== "")

  // The server suggests the provider from the address domain (MX records for company domains); a manual choice wins.
  const detect = async (address: string) => {
    if (presetChosen || !address.includes("@")) return
    try {
      const found = await detection.mutateAsync(address)
      setMicrosoft(found === "microsoft")
      if (found !== "microsoft") applyPreset(found)
    } catch {
      // Detection is a convenience; the administrator can still pick the provider.
    }
  }

  const choosePreset = (id: EmailMailboxPreset["id"]) => {
    setPresetChosen(true)
    setMicrosoft(false)
    applyPreset(id)
  }

  const applyPreset = (id: EmailMailboxPreset["id"]) => {
    setPreset(id)
    const chosen = emailMailboxPresets.find((item) => item.id === id)
    if (chosen && id !== "custom") {
      setForm((current) => ({ ...current, imapHost: chosen.imapHost, imapPort: chosen.imapPort, imapSecurity: chosen.imapSecurity,
        smtpHost: chosen.smtpHost, smtpPort: chosen.smtpPort, smtpSecurity: chosen.smtpSecurity }))
    }
  }

  const save = async () => {
    try {
      if (mailbox) await actions.update.mutateAsync({ integrationId: mailbox.integrationId, input: form })
      else await actions.create.mutateAsync(form)
      notify.success(mailbox ? t("Zapisano ustawienia skrzynki") : t("Skrzynka podłączona"),
        mailbox ? undefined : t("Nowe e-maile pojawią się jako sprawy w ciągu minuty."))
      close()
    } catch (error) {
      notify.error(t("Nie udało się zapisać skrzynki"), describe(error, t))
    } finally {
      updatePassword("")
    }
  }

  return (
    <Dialog open onOpenChange={(open) => !open && !pending && close()}>
      <DialogContent className="max-h-[90vh] overflow-y-auto sm:max-w-2xl">
        <DialogHeader>
          <DialogTitle>{mailbox ? t("Konfiguruj skrzynkę e-mail") : t("Dodaj skrzynkę e-mail")}</DialogTitle>
          <DialogDescription>{t("Aplikacja czyta nowe wiadomości przez IMAP (bez oznaczania ich jako przeczytane) i wysyła odpowiedzi przez SMTP z tego samego adresu.")}</DialogDescription>
        </DialogHeader>
        <form className="grid gap-4" onSubmit={(event) => { event.preventDefault(); void save() }}>
          {mailbox?.lastErrorCode && (
            <Notice tone="warn" icon={TriangleAlert} title={t("Ostatnie sprawdzenie skrzynki nie powiodło się")}>
              {t(errorLabels[mailbox.lastErrorCode] ?? "Nie udało się połączyć ze skrzynką.")}
            </Notice>
          )}
          <Notice tone="info" icon={Info} title={t("Jak powstają sprawy")}>
            {t("Nowy e-mail tworzy nową sprawę, a odpowiedź w tym samym wątku trafia do istniejącej. Każdy nadawca jest osobnym kanałem — nowi nadawcy trafiają do klienta domyślnego, a w zakładce Kanały możesz przypisać ich do właściwego klienta.")}
          </Notice>
          <div className="grid gap-4 sm:grid-cols-2">
            <Field label={t("Adres skrzynki")}>
              <Input type="email" autoComplete="off" value={form.address} placeholder="support@firma.pl"
                onChange={(event) => setForm({ ...form, address: event.target.value })} onBlur={(event) => void detect(event.target.value)} />
            </Field>
            <Field label={t("Nazwa nadawcy")} hint={t("Widoczna u klienta w polu Od.")}>
              <Input value={form.displayName} placeholder={t("Wsparcie")} onChange={(event) => setForm({ ...form, displayName: event.target.value })} />
            </Field>
          </div>
          <Field label={t("Dostawca")} hint={detection.isPending ? t("Rozpoznawanie dostawcy…") : t("Rozpoznajemy dostawcę po adresie skrzynki. Możesz go zmienić ręcznie.")}>
            <Select value={preset} onValueChange={(value) => choosePreset(value as EmailMailboxPreset["id"])}>
              <SelectTrigger className="w-full"><SelectValue>{t(emailMailboxPresets.find((item) => item.id === preset)?.label ?? "")}</SelectValue></SelectTrigger>
              <SelectContent>
                {emailMailboxPresets.map((item) => <SelectItem key={item.id} value={item.id}>{t(item.label)}</SelectItem>)}
              </SelectContent>
            </Select>
          </Field>
          {microsoft && (
            <Notice tone="warn" icon={TriangleAlert} title={t("Microsoft 365 i Outlook.com")}>
              {t("Ta skrzynka działa u Microsoftu, który wymaga logowania OAuth. Ta metoda zostanie dodana później — na razie użyj innej skrzynki albo przekierowania poczty.")}
            </Notice>
          )}
          {chosenPreset?.signInGuide && (
            <p data-password-help className="usi-alert usi-a-info text-xs">
              <Info aria-hidden="true" className="size-4 shrink-0" />
              <span>{t(chosenPreset.signInGuide)}{chosenPreset.signInGuideUrl && <> <a className="text-link inline-flex items-center gap-1 underline" href={chosenPreset.signInGuideUrl} target="_blank" rel="noopener noreferrer">{t("Otwórz ustawienia konta")}<ExternalLink aria-hidden="true" className="size-3" /></a></>}</span>
            </p>
          )}
          <details open={preset === "custom"}>
            <summary className="cursor-pointer text-xs text-muted-foreground">{t("Serwery IMAP i SMTP")}</summary>
            <div className="mt-3 grid gap-4">
          <ServerFields label="IMAP" host={form.imapHost} port={form.imapPort} security={form.imapSecurity}
            onChange={(host, port, security) => { setPreset("custom"); setForm({ ...form, imapHost: host, imapPort: port, imapSecurity: security }) }} />
          <ServerFields label="SMTP" host={form.smtpHost} port={form.smtpPort} security={form.smtpSecurity}
            onChange={(host, port, security) => { setPreset("custom"); setForm({ ...form, smtpHost: host, smtpPort: port, smtpSecurity: security }) }} />
            </div>
          </details>
          <div className="grid gap-4 sm:grid-cols-2">
            <Field label={t("Login")} hint={t("Zwykle pełny adres e-mail. Puste pole oznacza adres skrzynki.")}>
              <Input autoComplete="off" value={form.username} onChange={(event) => setForm({ ...form, username: event.target.value })} />
            </Field>
            <Field label={t("Hasło")} hint={mailbox?.passwordConfigured
              ? t("Hasło jest zapisane i zaszyfrowane. Wpisz nowe, aby je zmienić.")
              : t("Hasło jest szyfrowane na serwerze i nigdy nie wraca do przeglądarki.")}>
              <Input type="password" autoComplete="new-password" value={form.password}
                placeholder={mailbox?.passwordConfigured ? "••••••••••" : ""} onChange={(event) => updatePassword(event.target.value)} />
            </Field>
          </div>
          <div className="grid gap-4 sm:grid-cols-2">
            <Field label={t("Klient domyślny dla nowych nadawców")}>
              <Select value={form.defaultCustomerId} onValueChange={(value) => setForm({ ...form, defaultCustomerId: String(value) })}>
                <SelectTrigger className="w-full" aria-label={t("Klient domyślny dla nowych nadawców")}>
                  <SelectValue>{activeCustomers.find((customer) => customer.id === form.defaultCustomerId)?.name ?? t("Wybierz klienta")}</SelectValue>
                </SelectTrigger>
                <SelectContent>
                  {activeCustomers.map((customer) => <SelectItem key={customer.id} value={customer.id}>{customer.name}</SelectItem>)}
                </SelectContent>
              </Select>
            </Field>
            <Field label={t("Folder")} hint={t("Folder, z którego czytane są nowe wiadomości.")}>
              <Input value={form.folder} onChange={(event) => setForm({ ...form, folder: event.target.value })} />
            </Field>
          </div>
          {mailbox && (
            <p className="text-[12.5px] text-muted-foreground">
              {t("Monitorowanie od")}: <span className="usi-mono-p">{formatDateTime(mailbox.monitoringSince)}</span>
              {" · "}{t("Ostatnie sprawdzenie")}: <span className="usi-mono-p">{mailbox.lastPollAt ? formatDateTime(mailbox.lastPollAt) : t("Brak")}</span>
            </p>
          )}
          <DialogFooter>
            <Button type="button" variant="outline" disabled={pending} onClick={close}>{t("Anuluj")}</Button>
            <Button type="submit" disabled={!valid || pending}>{pending ? t("Sprawdzanie połączenia…") : mailbox ? t("Zapisz") : t("Połącz skrzynkę")}</Button>
          </DialogFooter>
        </form>
      </DialogContent>
    </Dialog>
  )
}

function ServerFields({ label, host, port, security, onChange }: {
  label: string
  host: string
  port: number
  security: EmailSecurity
  onChange: (host: string, port: number, security: EmailSecurity) => void
}) {
  const t = useT()
  return (
    <div className="grid gap-4 sm:grid-cols-[1fr_7rem_9rem]">
      <Field label={t("Serwer {{protocol}}", { protocol: label })}>
        <Input autoComplete="off" value={host} onChange={(event) => onChange(event.target.value, port, security)} />
      </Field>
      <Field label={t("Port {{protocol}}", { protocol: label })}>
        <Input inputMode="numeric" value={String(port)} onChange={(event) => onChange(host, Number(event.target.value.replace(/\D/g, "")) || 0, security)} />
      </Field>
      <Field label={t("Szyfrowanie {{protocol}}", { protocol: label })}>
        <Select value={security} onValueChange={(value) => onChange(host, port, value as EmailSecurity)}>
          <SelectTrigger className="w-full" aria-label={t("Szyfrowanie {{protocol}}", { protocol: label })}><SelectValue>{securityLabels[security]}</SelectValue></SelectTrigger>
          <SelectContent>
            {(Object.keys(securityLabels) as EmailSecurity[]).map((value) => <SelectItem key={value} value={value}>{securityLabels[value]}</SelectItem>)}
          </SelectContent>
        </Select>
      </Field>
    </div>
  )
}

/** The API names the failing server step (e.g. IMAP_AUTH_FAILED) in the problem detail; other errors use the shared wording. */
function describe(error: unknown, t: ReturnType<typeof useT>) {
  const message = error instanceof Error ? error.message : ""
  const code = Object.keys(errorLabels).find((candidate) => message.includes(candidate))
  return code ? t(errorLabels[code]) : userError(error)
}
