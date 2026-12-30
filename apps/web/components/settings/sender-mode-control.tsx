"use client"

import type { SenderModeProvider, SenderModeState, SenderModeValue } from "@/lib/domain/sender-mode"
import { useNextSender, useSenderMode, useSenderModeActions } from "@/lib/services/queries"
import { userError, problemCode } from "@/lib/i18n/errors"
import { useT } from "@/lib/i18n/provider"
import { Bot } from "lucide-react"
import { Button } from "@/components/ui/button"

export function SenderModeControl({ provider, name = provider, mode, supportAccountReady, accountName, waiting = false, canManage, pending, error, onModeChange, onConnect, onDisconnect }: {
  provider: SenderModeProvider; name?: string; mode: SenderModeValue; supportAccountReady: boolean; accountName?: string; waiting?: boolean;
  canManage: boolean; pending: boolean; error?: string;
  onModeChange: (mode: SenderModeValue) => void; onConnect: () => void; onDisconnect: () => void
}) {
  const t = useT()
  const locked = !canManage || pending
  const label = provider === "SLACK" ? t("Tryb nadawcy Slack") : t("Tryb nadawcy Teams")
  const option = (value: SenderModeValue, text: string, disabled: boolean) => <label className="flex items-center gap-2">
    <input type="radio" name={`sender-mode-${name}`} checked={mode === value} disabled={disabled} onChange={() => { if (!disabled) onModeChange(value) }} />
    {text}
  </label>
  return <div className="usi-sub-card grid gap-2 text-xs">
    <div role="radiogroup" aria-label={label} className="grid gap-1.5">
      <p className="font-semibold">{label}</p>
      {option("BOT", "Bot", locked)}
      {option("SUPPORT_ACCOUNT", t("Wspólne konto supportu"), locked)}
    </div>
    <p className="text-muted-foreground">{supportAccountReady ? t("Autoryzowano") : t("Brak autoryzacji")}</p>
    {supportAccountReady && accountName && <p data-sender-account>{t("Odpowiada konto: {{name}}", { name: accountName })}</p>}
    {waiting && <p role="status" className="usi-alert usi-a-warn">{t("Wybrano wspólne konto. Kliknij Połącz i zaloguj je. Do tego czasu odpowiada bot.")}</p>}
    <div className="flex flex-wrap gap-1.5">
      {supportAccountReady ? <>
        <Button type="button" variant="outline" size="sm" disabled={locked} onClick={onConnect}>{t("Ponów")}</Button>
        <Button type="button" variant="outline" size="sm" disabled={locked} onClick={onDisconnect}>{t("Odłącz")}</Button>
      </> : <Button type="button" variant={waiting ? "default" : "outline"} size="sm" disabled={locked} onClick={onConnect}>{t("Połącz")}</Button>}
    </div>
    {error && <p role="alert" className="usi-alert usi-a-warn">{error}</p>}
  </div>
}

/** A usable shared account switches now; before that the choice is only remembered. */
function choose(state: SenderModeState, mode: SenderModeValue, { change, plan }: Pick<ReturnType<typeof useSenderModeActions>, "change" | "plan">) {
  if (mode === state.mode || (mode === "SUPPORT_ACCOUNT" && !state.supportAccountReady)) plan.mutate(mode)
  else change.mutate({ mode, version: state.version })
}

/** The same choice inside the connection wizard, before the connection exists. */
export function SenderChoice({ provider }: { provider: SenderModeProvider }) {
  const t = useT()
  const { state, choose } = useNextSender(provider)
  if (!state.data) return null
  return <SenderOptions name={`wizard-sender-${provider}`} value={state.data} disabled={choose.isPending}
    onChange={(mode) => choose.mutate(mode)}
    bot={t("Klienci widzą nazwę aplikacji. Najprostsza opcja.")}
    account={t("Klienci widzą jedno konto Twojej firmy, np. support@. Aplikacja i tak jest potrzebna do odbierania wiadomości.")}
    note={state.data === "SUPPORT_ACCOUNT"
      ? t("Najpierw wykonaj kroki poniżej. Potem na karcie integracji kliknij Połącz i zaloguj wspólne konto.") : undefined}
    error={choose.error ? userError(choose.error) : undefined} />
}

/** Bot or shared account, described in plain words. */
export function SenderOptions({ name, value, disabled, onChange, bot, account, accountUnavailable, note, error }: {
  name: string; value: SenderModeValue; disabled?: boolean; onChange: (mode: SenderModeValue) => void
  bot: string; account: string; accountUnavailable?: string; note?: string; error?: string
}) {
  const t = useT()
  const option = (mode: SenderModeValue, title: string, description: string, unavailable?: string) => (
    <label className={`flex items-start gap-2.5 rounded-lg border p-3 ${value === mode ? "border-primary bg-soft" : "border-border"} ${unavailable ? "opacity-60" : "cursor-pointer"}`}>
      <input type="radio" className="mt-0.5" name={name} checked={value === mode} disabled={disabled || Boolean(unavailable)} onChange={() => onChange(mode)} />
      <span className="grid gap-0.5"><span className="text-[13px] font-semibold">{title}</span>
        <span className="text-xs text-muted-foreground">{unavailable ?? description}</span>
        <SenderPreview account={mode === "SUPPORT_ACCOUNT"} /></span>
    </label>
  )
  return <div className="grid gap-2">
    <div role="radiogroup" aria-label={t("Kto odpowiada klientom?")} className="grid gap-2">
      <p className="text-[13px] font-semibold">{t("Kto odpowiada klientom?")}</p>
      <div className="grid gap-2 sm:grid-cols-2">
        {option("BOT", "Bot", bot)}
        {option("SUPPORT_ACCOUNT", t("Wspólne konto supportu"), account, accountUnavailable)}
      </div>
    </div>
    <p className="text-xs text-muted-foreground">{t("Możesz to później zmienić w Ustawienia → Integracje.")}</p>
    {note && <p role="status" className="usi-alert usi-a-warn text-xs">{note}</p>}
    {error && <p role="alert" className="usi-alert usi-a-warn text-xs">{error}</p>}
  </div>
}

/** What the customer sees: an application with a badge, or a person. */
function SenderPreview({ account }: { account: boolean }) {
  const t = useT()
  return <span aria-hidden="true" className="mt-1.5 flex items-start gap-2 rounded-md border border-border bg-surface p-2" data-sender-preview={account ? "account" : "bot"}>
    <span className={`flex size-6 shrink-0 items-center justify-center rounded-md text-[10px] font-bold ${account ? "bg-primary text-primary-foreground" : "bg-muted text-foreground"}`}>
      {account ? "SF" : <Bot className="size-3.5" />}
    </span>
    <span className="grid min-w-0 gap-0.5 text-[11px]">
      <span className="flex items-center gap-1 font-semibold">{account ? t("Support Twojej firmy") : "HDInbox"}
        {!account && <span className="rounded bg-muted px-1 text-[9px] font-semibold text-muted-foreground">APP</span>}</span>
      <span className="text-muted-foreground">{t("Dzień dobry, już sprawdzam.")}</span>
    </span>
  </span>
}

/** Loads and saves the control. The server enforces the permission; without it nothing is shown. */
export function SenderModeSetting({ provider, integrationId }: { provider: SenderModeProvider; integrationId: string }) {
  const t = useT()
  const state = useSenderMode(integrationId)
  const { change, plan, connect, disconnect } = useSenderModeActions(integrationId)
  if (!state.data) return null
  // The OAuth callback returns here with its result in the address; the control renders only in the browser.
  const result = new URLSearchParams(window.location.search)
  const connectFailed = result.get("integration") === integrationId && result.get("supportAccount") === "error" && !state.data.supportAccountReady
  const failure = change.error ?? plan.error ?? connect.error ?? disconnect.error
  const reset = () => { change.reset(); plan.reset(); connect.reset(); disconnect.reset() }
  return <SenderModeControl provider={provider} name={integrationId} accountName={state.data.accountName} mode={state.data.plannedMode} waiting={state.data.plannedMode !== state.data.mode} supportAccountReady={state.data.supportAccountReady}
    canManage pending={change.isPending || plan.isPending || connect.isPending || disconnect.isPending}
    error={!failure ? (connectFailed ? t("Nie udało się połączyć konta supportu. Spróbuj ponownie za kilka minut.") : undefined) : problemCode(failure) === "CONFLICT"
      ? t("Tryb nadawcy zmienił się w międzyczasie. Odśwież i spróbuj ponownie.") : userError(failure)}
    onModeChange={(mode) => { reset(); choose(state.data, mode, { change, plan }) }}
    onConnect={() => { reset(); connect.mutate(undefined, { onSuccess: (url) => window.location.assign(url) }) }}
    onDisconnect={() => { reset(); disconnect.mutate() }} />
}
