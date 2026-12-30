"use client"

import { useState } from "react"
import { CheckCircle2, ExternalLink, Info, LogOut, RefreshCw, TriangleAlert } from "lucide-react"
import { Button } from "@/components/ui/button"
import { Dialog, DialogContent, DialogDescription, DialogFooter, DialogHeader, DialogTitle } from "@/components/ui/dialog"
import { Input } from "@/components/ui/input"
import { ErrorState } from "@/components/design-system/data-states"
import { notify } from "@/components/design-system/notify"
import type { ManagedCustomer } from "@/lib/domain/administration"
import type { TeamsPersonalAccount } from "@/lib/domain/messaging-channels"
import { userError } from "@/lib/i18n/errors"
import { useT } from "@/lib/i18n/provider"
import { useTeamsPersonalAccount, useTeamsPersonalActions } from "@/lib/services/queries"
import { CustomerSelect, describeProviderError, providerErrorLabels } from "./messaging-channel-fields"
import { Field, Notice } from "./settings-primitives"

/** DEC-TEAMS-PERSONAL-001: adds a personal Teams account and signs it in on Microsoft's page with a one-time code. */
export function TeamsPersonalDialog({ integrationId, customers, close }: {
  integrationId?: string
  customers: ManagedCustomer[]
  close: () => void
}) {
  const t = useT()
  const [createdId, setCreatedId] = useState<string>()
  const id = integrationId ?? createdId
  const account = useTeamsPersonalAccount(id)
  return (
    <Dialog open onOpenChange={(open) => !open && close()}>
      <DialogContent className="max-h-[90vh] overflow-y-auto sm:max-w-2xl" data-teams-personal-dialog>
        <DialogHeader>
          <DialogTitle>{t("Prywatne konto Teams")}</DialogTitle>
          <DialogDescription>{t("Odpowiedzi wychodzą z zalogowanego konta. Do skrzynki trafiają tylko czaty włączone w zakładce Kanały.")}</DialogDescription>
        </DialogHeader>
        {!id && <NewAccount customers={customers} created={setCreatedId} close={close} />}
        {id && account.isError && <ErrorState title={t("Nie udało się wczytać konta Teams")} description={userError(account.error)} />}
        {id && account.data && <AccountForm key={account.data.integrationId} account={account.data} customers={customers} close={close} />}
      </DialogContent>
    </Dialog>
  )
}

function NewAccount({ customers, created, close }: { customers: ManagedCustomer[]; created: (id: string) => void; close: () => void }) {
  const t = useT()
  const actions = useTeamsPersonalActions()
  const [customerId, setCustomerId] = useState(customers.find((customer) => customer.active)?.id ?? "")
  const [name, setName] = useState("")
  const [acknowledged, setAcknowledged] = useState(false)
  const save = async () => {
    try {
      created((await actions.create.mutateAsync({ displayName: name, defaultCustomerId: customerId, unofficialAcknowledged: acknowledged })).integrationId)
    } catch (error) {
      notify.error(t("Nie udało się dodać konta Teams"), describeProviderError(error, t))
    }
  }
  return (
    <form className="grid gap-4" onSubmit={(event) => { event.preventDefault(); void save() }}>
      <Notice tone="warn" icon={TriangleAlert} title={t("Nieoficjalne połączenie")}>
        {" "}{t("Microsoft nie udostępnia oficjalnego API dla prywatnych kont. Połączenie może przestać działać, a konto może zostać zablokowane. Użyj osobnego konta testowego.")}
      </Notice>
      <Field label={t("Nazwa")} hint={t("Widoczna na liście integracji.")}>
        <Input value={name} placeholder={t("Prywatne konto Teams")} onChange={(event) => setName(event.target.value)} />
      </Field>
      <CustomerSelect label={t("Klient dla czatów konta")} customers={customers} value={customerId} onChange={setCustomerId} />
      <label className="flex items-start gap-2 text-[13px]">
        <input type="checkbox" className="mt-0.5" checked={acknowledged} onChange={(event) => setAcknowledged(event.target.checked)} />
        {t("Rozumiem ryzyko i używam konta testowego bez prywatnych rozmów.")}
      </label>
      <DialogFooter>
        <Button type="button" variant="outline" onClick={close}>{t("Anuluj")}</Button>
        <Button type="submit" disabled={!acknowledged || !customerId || actions.create.isPending}>{t("Dalej: logowanie")}</Button>
      </DialogFooter>
    </form>
  )
}

function AccountForm({ account, customers, close }: { account: TeamsPersonalAccount; customers: ManagedCustomer[]; close: () => void }) {
  const t = useT()
  const actions = useTeamsPersonalActions()
  const [customerId, setCustomerId] = useState(account.defaultCustomerId)
  const [name, setName] = useState(account.displayName)
  const run = async (work: () => Promise<unknown>, failure: string) => {
    try {
      await work()
      return true
    } catch (error) {
      notify.error(failure, describeProviderError(error, t))
      return false
    }
  }
  const save = async () => {
    if (await run(() => actions.update.mutateAsync({ integrationId: account.integrationId, input: { displayName: name, defaultCustomerId: customerId } }),
      t("Nie udało się zapisać konta Teams"))) close()
  }
  const refresh = () => run(async () => {
    const count = await actions.refreshChats.mutateAsync(account.integrationId)
    notify.success(t("Odświeżono czaty Teams"), t("Znalezione czaty: {{count}}.", { count }))
  }, t("Nie udało się odświeżyć czatów"))
  const login = () => run(() => actions.login.mutateAsync(account.integrationId), t("Nie udało się rozpocząć logowania"))
  const logout = () => run(() => actions.logout.mutateAsync(account.integrationId), t("Nie udało się wylogować konta Teams"))
  const busy = account.state === "STARTING_LOGIN" || account.state === "CONNECTING" || account.state === "RECONNECTING"
  return (
    <form className="grid gap-4" onSubmit={(event) => { event.preventDefault(); void save() }}>
      {account.lastErrorCode && (
        <Notice tone="warn" icon={TriangleAlert} title={t("Konto nie jest połączone")}>
          {" "}{t(providerErrorLabels[account.lastErrorCode] ?? "Połączenie z Teams nie działa. Zaloguj konto ponownie.")}
        </Notice>
      )}
      {!account.available && (
        <Notice tone="warn" icon={TriangleAlert} title={t("Brak programu łączącego")}>
          {" "}{t("Na tym serwerze nie zainstalowano programu do prywatnych kont Teams.")}
        </Notice>
      )}
      <div role="status" className="grid gap-3 text-[13px]">
        {account.state === "READY" && (
          <p className="flex items-center gap-1.5"><CheckCircle2 aria-hidden="true" className="size-4 text-[var(--usi-okt)]" />
            {t("Zalogowano jako {{name}}", { name: account.accountName ?? "Teams" })}</p>
        )}
        {busy && <p className="flex items-center gap-1.5"><Info aria-hidden="true" className="size-4" />{t("Łączenie z Teams…")}</p>}
        {account.state === "WAIT_CODE" && account.loginCode && account.loginUrl && (
          <div className="grid gap-2" data-teams-personal-code>
            <span>{t("Otwórz stronę Microsoft, wpisz ten kod i zaloguj osobne konto testowe. Hasło podajesz tylko na stronie Microsoft.")}</span>
            <code className="usi-mono-p w-fit rounded-md border border-border bg-muted/40 px-3 py-2 text-lg font-semibold tracking-widest">{account.loginCode}</code>
            <Button type="button" size="sm" variant="outline" className="justify-self-start"
              render={<a href={account.loginUrl} target="_blank" rel="noopener noreferrer" />}>
              <ExternalLink /> {t("Otwórz stronę Microsoft")}
            </Button>
          </div>
        )}
      </div>
      <div className="flex flex-wrap gap-2">
        {account.state !== "READY" && !busy && account.available && (
          <Button type="button" size="sm" disabled={actions.login.isPending} onClick={() => void login()}>
            {account.state === "WAIT_CODE" ? t("Pobierz nowy kod") : t("Zaloguj konto")}
          </Button>
        )}
        {account.state === "READY" && <Button type="button" size="sm" variant="outline" disabled={actions.refreshChats.isPending} onClick={() => void refresh()}><RefreshCw /> {t("Odśwież czaty")}</Button>}
        {account.accountName && <Button type="button" size="sm" variant="ghost" disabled={actions.logout.isPending} onClick={() => void logout()}><LogOut /> {t("Wyloguj konto")}</Button>}
      </div>
      <Notice tone="info" icon={Info} title={t("Czaty są domyślnie wyłączone")}>
        {" "}{t("Włącz wybrany czat w zakładce Kanały. Treść pozostałych czatów nie jest zapisywana. Prywatny czat dostaje nazwę po pierwszej wiadomości drugiej osoby. Załączniki nie są przesyłane.")}
      </Notice>
      <div className="grid gap-4 sm:grid-cols-2">
        <Field label={t("Nazwa")} hint={t("Widoczna na liście integracji.")}><Input value={name} onChange={(event) => setName(event.target.value)} /></Field>
        <CustomerSelect label={t("Klient dla czatów konta")} customers={customers} value={customerId} onChange={setCustomerId} />
      </div>
      <DialogFooter>
        <Button type="button" variant="outline" onClick={close}>{t("Zamknij")}</Button>
        <Button type="submit" disabled={!customerId || actions.update.isPending}>{t("Zapisz")}</Button>
      </DialogFooter>
    </form>
  )
}
