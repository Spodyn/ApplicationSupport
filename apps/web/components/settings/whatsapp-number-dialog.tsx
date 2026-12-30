"use client"

import { useState } from "react"
import { CheckCircle2, Copy, Info, ShieldCheck } from "lucide-react"
import { Button } from "@/components/ui/button"
import { Dialog, DialogContent, DialogDescription, DialogFooter, DialogHeader, DialogTitle } from "@/components/ui/dialog"
import { Input } from "@/components/ui/input"
import { ErrorState } from "@/components/design-system/data-states"
import { notify } from "@/components/design-system/notify"
import type { ManagedCustomer } from "@/lib/domain/administration"
import { isPhoneNumberId, isRegistrationPin, type WhatsAppNumber, type WhatsAppNumberInput } from "@/lib/domain/messaging-channels"
import { userError } from "@/lib/i18n/errors"
import { useT } from "@/lib/i18n/provider"
import { useWhatsAppNumber, useWhatsAppNumberActions } from "@/lib/services/queries"
import { CustomerSelect, describeProviderError, ReadOnlyValue } from "./messaging-channel-fields"
import { Field, Notice } from "./settings-primitives"

/** DEC-WHATSAPP-CHANNEL-001: connects or edits a WhatsApp Business number (Cloud API). */
export function WhatsAppNumberDialog({ integrationId, customers, close }: {
  integrationId?: string
  customers: ManagedCustomer[]
  close: () => void
}) {
  const t = useT()
  const [createdId, setCreatedId] = useState<string>()
  const id = integrationId ?? createdId
  const number = useWhatsAppNumber(id)
  if (id && number.isError) {
    return (
      <Dialog open onOpenChange={(open) => !open && close()}>
        <DialogContent className="sm:max-w-2xl">
          <DialogHeader><DialogTitle>{t("Numer WhatsApp")}</DialogTitle></DialogHeader>
          <ErrorState title={t("Nie udało się wczytać numeru")} description={userError(number.error)} />
        </DialogContent>
      </Dialog>
    )
  }
  if (id && !number.data) return null
  return <NumberForm key={number.data?.integrationId ?? "new"} number={number.data} justCreated={Boolean(createdId)}
    customers={customers} close={close} onCreated={setCreatedId} />
}

function NumberForm({ number, justCreated, customers, close, onCreated }: {
  number?: WhatsAppNumber
  justCreated: boolean
  customers: ManagedCustomer[]
  close: () => void
  onCreated: (integrationId: string) => void
}) {
  const t = useT()
  const actions = useWhatsAppNumberActions()
  const [form, setForm] = useState<WhatsAppNumberInput>(() => ({
    displayName: number?.displayName ?? "",
    phoneNumberId: number?.phoneNumberId ?? "",
    defaultCustomerId: number?.defaultCustomerId ?? customers.find((customer) => customer.active)?.id ?? "",
    accessToken: "",
    appSecret: "",
    businessAccountId: number?.businessAccountId ?? "",
    registrationPin: "",
  }))
  const pending = actions.create.isPending || actions.update.isPending
  const updateCredential = (field: "accessToken" | "appSecret", value: string) => setForm((current) => ({ ...current, [field]: value }))
  const wrongAccount = form.businessAccountId !== "" && !isPhoneNumberId(form.businessAccountId)
  const wrongPin = form.registrationPin !== "" && !isRegistrationPin(form.registrationPin)
  const valid = !wrongAccount && !wrongPin && isPhoneNumberId(form.phoneNumberId) && form.defaultCustomerId !== ""
    && (number ? true : form.accessToken.trim() !== "" && form.appSecret.trim() !== "")

  const save = async () => {
    try {
      if (number) {
        await actions.update.mutateAsync({ integrationId: number.integrationId, input: form })
        notify.success(t("Zapisano ustawienia numeru WhatsApp"))
        close()
      } else {
        const created = await actions.create.mutateAsync(form)
        notify.success(t("Numer WhatsApp podłączony"), created.webhookRegistered
          ? t("Odbieranie wiadomości ustawiło się samo. Napisz na ten numer, aby sprawdzić połączenie.")
          : t("Teraz skonfiguruj webhook w aplikacji Meta."))
        onCreated(created.integrationId)
      }
    } catch (error) {
      notify.error(t("Nie udało się zapisać numeru WhatsApp"), describeProviderError(error, t))
    } finally {
      setForm((current) => ({ ...current, accessToken: "", appSecret: "", registrationPin: "" }))
    }
  }

  return (
    <Dialog open onOpenChange={(open) => !open && !pending && close()}>
      <DialogContent className="max-h-[90vh] overflow-y-auto sm:max-w-2xl" data-whatsapp-dialog>
        <DialogHeader>
          <DialogTitle>{number ? t("Konfiguruj numer WhatsApp") : t("Dodaj numer WhatsApp")}</DialogTitle>
          <DialogDescription>{t("Wiadomości klientów przychodzą przez webhook WhatsApp Business (Cloud API), a odpowiedzi wysyłane są z tego numeru.")}</DialogDescription>
        </DialogHeader>
        <form className="grid gap-4" onSubmit={(event) => { event.preventDefault(); void save() }}>
          {number && <WebhookSetup number={number} highlight={justCreated} />}
          <Notice tone="info" icon={Info} title={t("Okno 24 godzin")}>
            {t("WhatsApp przyjmuje odpowiedź tylko w ciągu 24 godzin od ostatniej wiadomości klienta. Po tym czasie odpiszesz, gdy klient napisze ponownie. Załączniki nie są przesyłane.")}
          </Notice>
          <div className="grid gap-4 sm:grid-cols-2">
            <Field label={t("Phone number ID")} hint={t("WhatsApp → API Setup w aplikacji Meta. To identyfikator, nie numer telefonu.")}>
              {number ? <ReadOnlyValue value={number.phoneNumberId} />
                : <Input inputMode="numeric" autoComplete="off" value={form.phoneNumberId}
                  aria-invalid={form.phoneNumberId !== "" && !isPhoneNumberId(form.phoneNumberId)}
                  onChange={(event) => setForm({ ...form, phoneNumberId: event.target.value })} />}
            </Field>
            <Field label={t("Nazwa")} hint={t("Widoczna na liście integracji.")}>
              <Input value={form.displayName} placeholder={t("Infolinia WhatsApp")} onChange={(event) => setForm({ ...form, displayName: event.target.value })} />
            </Field>
          </div>
          <div className="grid gap-4 sm:grid-cols-2">
            <Field label={t("Token dostępu")} hint={number?.accessTokenConfigured
              ? t("Token jest zapisany i zaszyfrowany. Wpisz nowy, aby go zmienić.")
              : t("Stały token użytkownika systemowego z uprawnieniem whatsapp_business_messaging.")}>
              <Input type="password" autoComplete="new-password" value={form.accessToken} placeholder={number?.accessTokenConfigured ? "••••••••••" : ""}
                onChange={(event) => updateCredential("accessToken", event.target.value)} />
            </Field>
            <Field label={t("App secret")} hint={number?.appSecretConfigured
              ? t("Sekret jest zapisany i zaszyfrowany. Wpisz nowy, aby go zmienić.")
              : t("Ustawienia aplikacji → Podstawowe. Służy do sprawdzania podpisu każdego webhooka.")}>
              <Input type="password" autoComplete="new-password" value={form.appSecret} placeholder={number?.appSecretConfigured ? "••••••••••" : ""}
                onChange={(event) => updateCredential("appSecret", event.target.value)} />
            </Field>
          </div>
          <div className="grid gap-4 sm:grid-cols-2">
            <Field label="WhatsApp Business Account ID" hint={t("Obok Phone number ID w API Setup, w nowym panelu jako Messaging account ID. Dzięki niemu aplikacja sama ustawi odbieranie wiadomości w Meta.")}>
              <Input inputMode="numeric" autoComplete="off" value={form.businessAccountId} aria-invalid={wrongAccount}
                onChange={(event) => setForm({ ...form, businessAccountId: event.target.value })} />
            </Field>
            <Field label={t("PIN numeru (tylko własny numer)")} hint={t("Sześć cyfr, które wymyślasz przy rejestracji własnego numeru w Meta. Zapisz go u siebie. Dla numeru testowego zostaw puste.")}>
              <Input type="password" inputMode="numeric" maxLength={6} autoComplete="new-password" value={form.registrationPin} aria-invalid={wrongPin}
                onChange={(event) => setForm({ ...form, registrationPin: event.target.value })} />
            </Field>
          </div>
          <CustomerSelect label={t("Klient domyślny dla nowych kontaktów")} customers={customers} value={form.defaultCustomerId}
            onChange={(value) => setForm({ ...form, defaultCustomerId: value })} />
          <p className="text-xs text-muted-foreground">{t("Każdy numer klienta jest osobnym kanałem. W zakładce Kanały możesz przypisać go do właściwego klienta.")}</p>
          <DialogFooter>
            <Button type="button" variant="outline" disabled={pending} onClick={close}>{number ? t("Zamknij") : t("Anuluj")}</Button>
            <Button type="submit" disabled={!valid || pending}>{pending ? t("Sprawdzanie połączenia…") : number ? t("Zapisz") : t("Połącz numer")}</Button>
          </DialogFooter>
        </form>
      </DialogContent>
    </Dialog>
  )
}

function WebhookSetup({ number, highlight }: { number: WhatsAppNumber; highlight: boolean }) {
  const t = useT()
  if (number.webhookRegistered) return (
    <section data-whatsapp-webhook="automatic" className="grid gap-1 rounded-lg border border-border p-3 text-[13px]">
      <p className="flex items-center gap-1.5 font-medium"><CheckCircle2 aria-hidden="true" className="size-4" /> {t("Odbieranie wiadomości jest ustawione")}</p>
      <p className="text-xs">{t("Aplikacja sama podała Mecie adres i włączyła wiadomości. Nic nie trzeba wklejać.")}</p>
    </section>
  )
  return (
    <section data-whatsapp-webhook className={highlight ? "grid gap-2 rounded-lg border border-primary bg-soft p-3 text-[13px]" : "grid gap-2 rounded-lg border border-border p-3 text-[13px]"}>
      <p className="flex items-center gap-1.5 font-medium">
        {highlight ? <CheckCircle2 aria-hidden="true" className="size-4" /> : <ShieldCheck aria-hidden="true" className="size-4" />}
        {t("Webhook w aplikacji Meta")}
      </p>
      <p className="text-xs">{t("WhatsApp → Configuration → Webhook: wklej adres i token weryfikacyjny, zapisz, a potem zasubskrybuj pole messages.")}</p>
      <CopyRow label={t("Adres webhooka")} value={number.webhookUrl} />
      {number.verifyToken && <CopyRow label={t("Token weryfikacyjny")} value={number.verifyToken} />}
    </section>
  )
}

function CopyRow({ label, value }: { label: string; value: string }) {
  const t = useT()
  const copy = () => void navigator.clipboard.writeText(value).then(() => notify.success(t("Skopiowano"))).catch(() => notify.error(t("Nie udało się skopiować.")))
  return (
    <div className="grid gap-1">
      <span className="text-xs text-muted-foreground">{label}</span>
      <div className="flex min-w-0 items-center gap-1.5">
        <code className="usi-mono min-w-0 flex-1 truncate rounded-md bg-muted/60 px-2 py-1 text-[12px]">{value}</code>
        <Button type="button" size="sm" variant="ghost" aria-label={t("Kopiuj: {{label}}", { label })} onClick={copy}><Copy /></Button>
      </div>
    </div>
  )
}
