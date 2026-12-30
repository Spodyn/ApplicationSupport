"use client"

import { useT } from "@/lib/i18n/provider"
import type { ManagedIntegration, ProviderRuntimeSetup } from "@/lib/domain/administration"
import { formatDateTime } from "@/lib/format"
import { Download, Copy } from "lucide-react"
import { Button, LinkButton } from "@/components/ui/button"
import { Input } from "@/components/ui/input"
import { Label } from "@/components/ui/label"
import { Switch } from "@/components/ui/switch"
import { notify } from "@/components/design-system/notify"

export function CallbackAddress({ value, label }: { value?: string; label?: string }) {
  const t = useT()
  const name = label ?? t("Adres odbioru")
  if (!value) return null
  return <div className="grid gap-1"><Label className="text-[11.5px] font-normal text-muted-foreground">{name}</Label><div className="flex gap-1.5">
    <Input readOnly aria-label={name} value={value} className="usi-mono h-7 min-w-0 !text-[11.5px]" />
    <Button variant="outline" size="sm" className="h-7" onClick={() => { void navigator.clipboard.writeText(value).then(() => notify.success(label ? t("Skopiowano adres") : t("Skopiowano adres odbioru"))).catch(() => notify.error(t("Nie udało się skopiować adresu."))) .catch(() => notify.error(t("Nie udało się skopiować adresu."))) }}><Copy /> {t("Kopiuj")}</Button>
  </div></div>
}

const states: Record<string, string> = {
  MISSING_BOT_CONFIGURATION: "Brakuje konfiguracji bota na serwerze",
  TEAM_REQUIRED: "Wybierz zespół Teams",
  DEFAULT_CUSTOMER_REQUIRED: "Wybierz domyślnego klienta",
  INSTALLATION_REQUIRED: "Potrzebna instalacja lub zgoda w zespole",
  DISCOVERING: "Trwa wykrywanie kanałów",
  READY: "Integracja jest gotowa",
  ERROR: "Wykrywanie kanałów wymaga uwagi",
  IDLE: "Oczekuje na wykrycie kanałów",
}

export function ProviderConnectionStatus({ integration, runtime, pending, setAutomatic }: {
  integration: ManagedIntegration; runtime?: ProviderRuntimeSetup; pending: boolean; setAutomatic: (automatic: boolean) => void
}) {
  const t = useT()
  const state = integration.connectionState ?? "IDLE"
  const tone = state === "READY" ? "usi-c-ok" : state === "DISCOVERING" || state === "IDLE" ? "usi-c-pa" : "usi-c-rk"
  return <section className="usi-sub-card" aria-label={t("Konfiguracja połączenia")}>
    <div className="usi-tg flex-wrap">
      <h4>{t("Konfiguracja połączenia")}</h4>
      <p role="status" className={`usi-chip ${tone} !h-auto min-h-[22px] !whitespace-normal py-1`}>{t(states[state] ?? states.ERROR)}</p>
    </div>
    <CallbackAddress value={integration.callbackUrl ?? runtime?.callbackUrl} />
    {integration.discoveryErrorCode && <p className="break-all text-xs text-[var(--usi-orange)]">{integration.discoveryErrorCode}</p>}
    <div className="usi-tg"><Label className="text-[12.5px] font-normal" htmlFor={`${integration.id}-discovery`}>{t("Automatycznie wykrywaj kanały")}</Label><Switch id={`${integration.id}-discovery`} checked={integration.automaticDiscovery ?? false} disabled={pending} onCheckedChange={setAutomatic} /></div>
    {integration.platform === "slack" ? <p className="text-xs text-muted-foreground">{t("Zaproś bota do kanału w Slacku")}</p> : <>
      <p className="text-xs text-muted-foreground">{t("Zainstaluj lub zaktualizuj aplikację w wybranym zespole i zaakceptuj odczyt wiadomości oraz listy kanałów.")}</p>
      {(runtime?.packageUrl || state !== "MISSING_BOT_CONFIGURATION") && <LinkButton variant="outline" size="sm" className="self-start" href={`/api/v1/admin/integrations/teams/package?integrationId=${encodeURIComponent(integration.id)}`} download><Download /> {t("Pobierz paczkę Teams")}</LinkButton>}
    </>}
    {integration.lastDiscoveredAt && <p className="text-xs text-muted-foreground">{t("Ostatnie wykrywanie")}: {formatDateTime(integration.lastDiscoveredAt)} · {t("Kanały")}: {integration.discoveredChannels ?? 0}</p>}
  </section>
}
