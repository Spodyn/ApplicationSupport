"use client"

import { useState } from "react"
import { CheckCircle2, ExternalLink, Info, RefreshCw, TriangleAlert } from "lucide-react"
import { Button } from "@/components/ui/button"
import { Dialog, DialogContent, DialogDescription, DialogFooter, DialogHeader, DialogTitle } from "@/components/ui/dialog"
import { Input } from "@/components/ui/input"
import { ErrorState } from "@/components/design-system/data-states"
import { notify } from "@/components/design-system/notify"
import type { ManagedCustomer } from "@/lib/domain/administration"
import { discordInstallUrl, isDiscordId, type DiscordServer, type DiscordServerInput } from "@/lib/domain/messaging-channels"
import { formatDateTime } from "@/lib/format"
import { userError } from "@/lib/i18n/errors"
import { useT } from "@/lib/i18n/provider"
import { useDiscordServer, useDiscordServerActions } from "@/lib/services/queries"
import { CustomerSelect, describeProviderError, providerErrorLabels, ReadOnlyValue } from "./messaging-channel-fields"
import { Field, Notice } from "./settings-primitives"

/** DEC-DISCORD-CHANNEL-001: connects or edits a Discord server with the organization's bot. */
export function DiscordServerDialog({ integrationId, customers, close }: {
  integrationId?: string
  customers: ManagedCustomer[]
  close: () => void
}) {
  const t = useT()
  const server = useDiscordServer(integrationId)
  if (integrationId && server.isError) {
    return (
      <Dialog open onOpenChange={(open) => !open && close()}>
        <DialogContent className="sm:max-w-2xl">
          <DialogHeader><DialogTitle>{t("Serwer Discord")}</DialogTitle></DialogHeader>
          <ErrorState title={t("Nie udało się wczytać serwera")} description={userError(server.error)} />
        </DialogContent>
      </Dialog>
    )
  }
  if (integrationId && !server.data) return null
  return <ServerForm key={server.data?.integrationId ?? "new"} server={server.data} customers={customers} close={close} />
}

function ServerForm({ server, customers, close }: { server?: DiscordServer; customers: ManagedCustomer[]; close: () => void }) {
  const t = useT()
  const actions = useDiscordServerActions()
  const [form, setForm] = useState<DiscordServerInput>(() => ({
    displayName: server?.displayName ?? "",
    applicationId: server?.applicationId ?? "",
    guildId: server?.guildId ?? "",
    defaultCustomerId: server?.defaultCustomerId ?? customers.find((customer) => customer.active)?.id ?? "",
    botToken: "",
  }))
  const pending = actions.create.isPending || actions.update.isPending
  const updateBotToken = (value: string) => setForm((current) => ({ ...current, botToken: value }))
  const installUrl = server?.installUrl ?? discordInstallUrl(form.applicationId, form.guildId)
  const valid = isDiscordId(form.applicationId) && isDiscordId(form.guildId) && form.defaultCustomerId !== ""
    && (server ? true : form.botToken.trim() !== "")

  const save = async () => {
    try {
      if (server) await actions.update.mutateAsync({ integrationId: server.integrationId, input: form })
      else await actions.create.mutateAsync(form)
      notify.success(server ? t("Zapisano ustawienia serwera Discord") : t("Serwer Discord podłączony"),
        server ? undefined : t("Kanały tekstowe są w zakładce Kanały — włącz te, które mają trafiać do skrzynki."))
      close()
    } catch (error) {
      notify.error(t("Nie udało się zapisać serwera Discord"), describeProviderError(error, t))
    } finally {
      setForm((current) => ({ ...current, botToken: "" }))
    }
  }

  const refresh = async () => {
    if (!server) return
    try {
      const found = await actions.refreshChannels.mutateAsync(server.integrationId)
      notify.success(t("Odświeżono kanały Discord"), t("Znalezione kanały tekstowe: {{count}}.", { count: found }))
    } catch (error) {
      notify.error(t("Nie udało się odświeżyć kanałów"), describeProviderError(error, t))
    }
  }

  return (
    <Dialog open onOpenChange={(open) => !open && !pending && close()}>
      <DialogContent className="max-h-[90vh] overflow-y-auto sm:max-w-2xl" data-discord-dialog>
        <DialogHeader>
          <DialogTitle>{server ? t("Konfiguruj serwer Discord") : t("Dodaj serwer Discord")}</DialogTitle>
          <DialogDescription>{t("Bot czyta wiadomości z włączonych kanałów tekstowych i odpowiada w wątku albo jako odpowiedź na pierwszą wiadomość.")}</DialogDescription>
        </DialogHeader>
        <form className="grid gap-4" onSubmit={(event) => { event.preventDefault(); void save() }}>
          {server?.lastErrorCode && (
            <Notice tone="warn" icon={TriangleAlert} title={t("Bot nie jest połączony")}>
              {" "}{t(providerErrorLabels[server.lastErrorCode] ?? "Discord odrzucił połączenie bota. Sprawdź token i ustawienia aplikacji.")}
            </Notice>
          )}
          {server && !server.lastErrorCode && (
            <p role="status" className="flex items-center gap-1.5 text-[13px] text-ink2">
              {server.gatewayConnectedAt
                ? <><CheckCircle2 aria-hidden="true" className="size-4 text-[var(--usi-okt)]" />{t("Bot połączony od {{time}}", { time: formatDateTime(server.gatewayConnectedAt) })}</>
                : <><Info aria-hidden="true" className="size-4" />{t("Bot łączy się z Discordem…")}</>}
            </p>
          )}
          <Notice tone="info" icon={Info} title={t("Jak powstają sprawy")}>
            {" "}{t("Wiadomość wysłana bezpośrednio w kanale tworzy sprawę. Odpowiedź na nią i wiadomości w jej wątku trafiają do tej samej sprawy. Nowe kanały są wyłączone, dopóki nie włączysz ich w zakładce Kanały. Załączniki nie są przesyłane.")}
          </Notice>
          <div className="grid gap-4 sm:grid-cols-2">
            <Field label={t("Application ID")} hint={t("Developer Portal → General Information.")}>
              <Input inputMode="numeric" autoComplete="off" value={form.applicationId}
                aria-invalid={form.applicationId !== "" && !isDiscordId(form.applicationId)}
                onChange={(event) => setForm({ ...form, applicationId: event.target.value })} />
            </Field>
            <Field label={t("Server ID")} hint={t("W Discordzie włącz tryb dewelopera, kliknij serwer prawym przyciskiem i wybierz Kopiuj ID serwera.")}>
              {server ? <ReadOnlyValue value={server.guildId} />
                : <Input inputMode="numeric" autoComplete="off" value={form.guildId}
                  aria-invalid={form.guildId !== "" && !isDiscordId(form.guildId)}
                  onChange={(event) => setForm({ ...form, guildId: event.target.value })} />}
            </Field>
          </div>
          <div className="grid gap-1.5">
            <span className="text-[13px]">{t("Dodaj bota do serwera z wymaganymi uprawnieniami (czytanie kanałów, wysyłanie wiadomości i odpowiedzi w wątkach).")}</span>
            <Button type="button" size="sm" variant="outline" className="self-start" disabled={!installUrl}
              render={installUrl ? <a href={installUrl} target="_blank" rel="noopener noreferrer" /> : undefined}>
              <ExternalLink /> {t("Dodaj bota do serwera")}
            </Button>
          </div>
          <div className="grid gap-4 sm:grid-cols-2">
            <Field label={t("Token bota")} hint={server?.botTokenConfigured
              ? t("Token jest zapisany i zaszyfrowany. Wpisz nowy, aby go zmienić.")
              : t("Developer Portal → Bot → Reset Token. Token jest szyfrowany na serwerze i nigdy nie wraca do przeglądarki.")}>
              <Input type="password" autoComplete="new-password" value={form.botToken} placeholder={server?.botTokenConfigured ? "••••••••••" : ""}
                onChange={(event) => updateBotToken(event.target.value)} />
            </Field>
            <Field label={t("Nazwa")} hint={t("Widoczna na liście integracji.")}>
              <Input value={form.displayName} placeholder={server?.guildName ?? t("Społeczność Discord")} onChange={(event) => setForm({ ...form, displayName: event.target.value })} />
            </Field>
          </div>
          <CustomerSelect label={t("Klient dla kanałów serwera")} customers={customers} value={form.defaultCustomerId}
            onChange={(value) => setForm({ ...form, defaultCustomerId: value })} />
          <DialogFooter className="sm:justify-between">
            {server ? <Button type="button" variant="ghost" disabled={actions.refreshChannels.isPending} onClick={() => void refresh()}>
              <RefreshCw /> {actions.refreshChannels.isPending ? t("Odświeżanie…") : t("Odśwież kanały")}
            </Button> : <span />}
            <div className="flex flex-wrap justify-end gap-2">
              <Button type="button" variant="outline" disabled={pending} onClick={close}>{t("Anuluj")}</Button>
              <Button type="submit" disabled={!valid || pending}>{pending ? t("Sprawdzanie połączenia…") : server ? t("Zapisz") : t("Połącz serwer")}</Button>
            </div>
          </DialogFooter>
        </form>
      </DialogContent>
    </Dialog>
  )
}
