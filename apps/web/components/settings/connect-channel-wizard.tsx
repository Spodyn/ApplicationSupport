"use client"

import { useState } from "react"
import { ArrowLeft, CheckCircle2, Copy, Download, ExternalLink, Info, ShieldCheck, TriangleAlert } from "lucide-react"
import { Button, LinkButton } from "@/components/ui/button"
import { Dialog, DialogContent, DialogDescription, DialogFooter, DialogHeader, DialogTitle } from "@/components/ui/dialog"
import { notify } from "@/components/design-system/notify"
import { PlatformMark } from "@/components/design-system/platform-mark"
import type { ManagedIntegration, ProviderRuntimeSetup } from "@/lib/domain/administration"
import { channelLabels } from "@/lib/domain/labels"
import type { SenderModeValue } from "@/lib/domain/sender-mode"
import { SenderChoice, SenderOptions } from "./sender-mode-control"
import { userError } from "@/lib/i18n/errors"
import { useT } from "@/lib/i18n/provider"
import { useSlackInstallation, useStartSlackOAuth } from "@/lib/services/queries"
import { CallbackAddress } from "./provider-connection-status"
import { SetupSteps } from "./setup-steps"

export type WizardProvider = ManagedIntegration["platform"]
type Step = "choose" | WizardProvider

const descriptions: Record<WizardProvider, string> = {
  slack: "Kanały publiczne, prywatne i Slack Connect. Instalacja z gotowego manifestu.",
  teams: "Kanały standardowe zespołu. Możesz podłączyć wiele zespołów.",
  telegram: "Czaty prywatne, grupy i tematy forum przez bota albo osobne konto.",
  email: "Skrzynka wsparcia przez IMAP i SMTP, np. Gmail lub poczta firmowa.",
  whatsapp: "Numer WhatsApp Business przez Cloud API Meta. Odpowiedzi w ciągu 24 godzin od wiadomości klienta.",
  teams_personal: "Czaty prywatne i grupowe osobnego konta Microsoft. Połączenie nieoficjalne, do testów.",
  discord: "Kanały tekstowe serwera z botem. Odpowiedzi w wątku albo pod pierwszą wiadomością.",
}

/**
 * "Dodaj kanał komunikacji" (DEC-ONBOARDING-WIZARD-001): one entry point, a provider choice and a short,
 * provider-specific path. The last step hands over to the existing configuration dialogs, so validation and
 * server-side checks stay in one place.
 */
export function ConnectChannelWizard({ open, initialProvider, onOpenChange, integrations, runtime, telegramAvailable, onSlackManual, onTeams, onTelegram, onTelegramBot, onEmail, onWhatsApp, onDiscord, onTeamsPersonal }: {
  open: boolean
  /** Opens directly at the steps of one platform. */
  initialProvider?: WizardProvider
  onOpenChange: (open: boolean) => void
  integrations: ManagedIntegration[]
  runtime?: ProviderRuntimeSetup[]
  telegramAvailable: boolean
  onSlackManual: () => void
  onTeams: () => void
  onTelegram: () => void
  onTelegramBot: () => void
  onEmail: () => void
  onWhatsApp: () => void
  onDiscord: () => void
  onTeamsPersonal: () => void
}) {
  const t = useT()
  const [step, setStep] = useState<Step>(initialProvider ?? "choose")
  const [telegramSender, setTelegramSender] = useState<SenderModeValue>("BOT")
  const close = (next: boolean) => {
    onOpenChange(next)
    if (!next) { setStep("choose"); setTelegramSender("BOT") }
  }
  const handOver = (action: () => void) => {
    close(false)
    action()
  }
  const connected = (provider: WizardProvider) => integrations.filter((item) => item.platform === provider).length
  const telegramAccountUnavailable = telegramAvailable ? undefined : t("Na tym serwerze nie uruchomiono obsługi wspólnego konta Telegram.")

  return (
    <Dialog open={open} onOpenChange={close}>
      <DialogContent className="max-h-[90vh] overflow-y-auto sm:max-w-3xl" data-connect-wizard={step}>
        <DialogHeader>
          <DialogTitle>{step === "choose" ? t("Dodaj kanał komunikacji") : t("Połącz: {{value0}}", { value0: channelLabels[step] })}</DialogTitle>
          <DialogDescription>{step === "choose"
            ? t("Wybierz, skąd mają trafiać wiadomości klientów. Każda platforma ma krótką instrukcję krok po kroku.")
            : t("Wykonaj kroki po kolei. Na końcu przetestuj połączenie i włącz integrację na jej karcie.")}</DialogDescription>
        </DialogHeader>
        {step === "choose" && (
          <ul className="grid gap-2.5 sm:grid-cols-2" aria-label={t("Platformy")}>
            {(["slack", "teams", "telegram", "email", "whatsapp", "discord", "teams_personal"] as const).map((provider) => (
              <li key={provider} className="grid"><button type="button" data-wizard-provider={provider}
                onClick={() => setStep(provider)}
                className="flex items-start gap-3 rounded-lg border border-border p-3 text-left transition-colors hover:bg-muted/60">
                <PlatformMark channel={provider} size="lg" />
                <span className="grid gap-0.5">
                  <span className="text-[14px] font-semibold">{channelLabels[provider]}</span>
                  <span className="text-xs text-muted-foreground">{t(descriptions[provider])}</span>
                  {connected(provider) > 0 && <span className="text-xs font-medium">{t("Połączeń: {{count}}", { count: connected(provider) })}</span>}
                </span>
              </button></li>
            ))}
          </ul>
        )}
        {step === "slack" && <SlackSteps onManual={() => handOver(onSlackManual)} />}
        {step === "teams" && <TeamsSteps runtime={runtime?.find((item) => item.platform === "teams")} />}
        {step === "telegram" && <TelegramSteps sender={telegramSender} onSender={setTelegramSender} accountUnavailable={telegramAccountUnavailable} />}
        {step === "whatsapp" && <WhatsAppSteps />}
        {step === "discord" && <DiscordSteps />}
        {step === "email" && <div data-wizard-steps="email"><SetupSteps guide="email" /></div>}
        {step === "teams_personal" && <div data-wizard-steps="teams_personal"><SetupSteps guide="teamsPersonal" /></div>}
        {step !== "choose" && (
          <DialogFooter className="sm:justify-between">
            <Button variant="outline" onClick={() => setStep("choose")}><ArrowLeft /> {t("Wróć")}</Button>
            {step === "teams" && <Button onClick={() => handOver(onTeams)}>{t("Dalej: wybierz zespół i klienta")}</Button>}
            {step === "telegram" && (telegramSender === "BOT"
              ? <Button onClick={() => handOver(onTelegramBot)}>{t("Dalej: token bota Telegram")}</Button>
              : <Button onClick={() => handOver(onTelegram)}>{t("Dalej: dane aplikacji Telegram")}</Button>)}
            {step === "whatsapp" && <Button onClick={() => handOver(onWhatsApp)}>{t("Dalej: dane numeru WhatsApp")}</Button>}
            {step === "email" && <Button onClick={() => handOver(onEmail)}>{t("Dalej: dane skrzynki")}</Button>}
            {step === "teams_personal" && <Button onClick={() => handOver(onTeamsPersonal)}>{t("Dalej: dodaj konto")}</Button>}
            {step === "discord" && <Button onClick={() => handOver(onDiscord)}>{t("Dalej: dane bota Discord")}</Button>}
          </DialogFooter>
        )}
      </DialogContent>
    </Dialog>
  )
}

function copy(value: string, message: string, failure: string) {
  void navigator.clipboard.writeText(value).then(() => notify.success(message)).catch(() => notify.error(failure))
}

function SlackSteps({ onManual }: { onManual: () => void }) {
  const t = useT()
  const installation = useSlackInstallation(true)
  const start = useStartSlackOAuth()
  const data = installation.data
  const install = async () => {
    try {
      window.location.assign(await start.mutateAsync())
    } catch (error) {
      notify.error(t("Nie udało się rozpocząć instalacji Slack."), userError(error))
    }
  }
  return (
    <div className="grid gap-4" data-wizard-steps="slack">
      <SenderChoice provider="SLACK" />
      <SetupSteps guide="slack" extras={{
        create: <div className="flex flex-wrap gap-1.5">
          {data?.createAppUrl
            ? <LinkButton size="sm" variant="outline" href={data.createAppUrl} target="_blank" rel="noopener noreferrer"><ExternalLink /> {t("Utwórz aplikację Slack")}</LinkButton>
            : <Button size="sm" variant="outline" disabled><ExternalLink /> {t("Utwórz aplikację Slack")}</Button>}
          <Button size="sm" variant="ghost" disabled={!data?.manifest} onClick={() => data && copy(data.manifest, t("Skopiowano manifest"), t("Nie udało się skopiować manifestu."))}>
            <Copy /> {t("Kopiuj manifest")}
          </Button>
        </div>,
        keys: data && (data.oauthReady
          ? <p role="status" className="flex items-center gap-1.5 text-xs text-[var(--usi-okt)]"><CheckCircle2 aria-hidden="true" className="size-3.5" />{t("Serwer ma dane aplikacji — możesz instalować.")}</p>
          : <p role="status" className="usi-alert usi-a-warn text-xs"><TriangleAlert aria-hidden="true" className="size-4 shrink-0" />{t("Serwer nie ma jeszcze Client ID lub Client Secret. Po ich zapisaniu odśwież to okno.")}</p>),
        install: <Button size="sm" className="justify-self-start" disabled={!data?.oauthReady || start.isPending} onClick={() => void install()}>
          <ShieldCheck /> {start.isPending ? t("Przekierowanie…") : t("Dodaj do Slacka")}
        </Button>,
      }} />
      {installation.isError && <p className="usi-alert usi-a-warn text-xs"><TriangleAlert aria-hidden="true" className="size-4 shrink-0" />{userError(installation.error)}</p>}
      <details className="text-xs text-muted-foreground">
        <summary className="cursor-pointer">{t("Konfiguracja ręczna")}</summary>
        <div className="mt-2 grid gap-2">
          <p>{t("Gdy token bota jest już zapisany w magazynie sekretów serwera, połącz obszar roboczy po jego identyfikatorze.")}</p>
          <Button size="sm" variant="outline" className="self-start" onClick={onManual}>{t("Połącz ręcznie")}</Button>
        </div>
      </details>
    </div>
  )
}

/** PowerShell for Azure Cloud Shell or a local Azure CLI; every value is a placeholder or a public URL. */
export function teamsScript(callbackUrl: string) {
  return [
    "az login",
    "$RG = \"application-support\"",
    "$TENANT = az account show --query tenantId -o tsv",
    "$APP = az ad app create --display-name \"HDInbox\" --sign-in-audience AzureADMyOrg --query appId -o tsv",
    "az ad sp create --id $APP",
    "az ad app credential reset --id $APP --display-name usi --years 1 --query password -o tsv",
    "az group create --name $RG --location westeurope",
    `az bot create --resource-group $RG --name application-support-bot --app-type SingleTenant --appid $APP --tenant-id $TENANT --endpoint "${callbackUrl}" --sku F0`,
    "az bot msteams create --resource-group $RG --name application-support-bot",
    "Write-Output \"App ID: $APP  Tenant ID: $TENANT\"",
  ].join("\n")
}

function TeamsSteps({ runtime }: { runtime?: ProviderRuntimeSetup }) {
  const t = useT()
  const callback = runtime?.callbackUrl ?? ""
  const accountReturn = callback && `${new URL(callback).origin}/api/v1/admin/integrations/sender-mode/TEAMS/support-account/oauth/callback`
  const script = teamsScript(callback || "https://<adres-instancji>/api/v1/provider-callbacks/teams")
  const consent = runtime?.clientId ? `https://login.microsoftonline.com/organizations/adminconsent?client_id=${encodeURIComponent(runtime.clientId)}` : undefined
  return (
    <div className="grid gap-4" data-wizard-steps="teams">
      <SenderChoice provider="TEAMS" />
      <SetupSteps guide="teams" extras={{
        bot: <>
          <CallbackAddress value={callback} />
          <LinkButton size="sm" variant="outline" className="justify-self-start" href="https://portal.azure.com/#create/Microsoft.AzureBot" target="_blank" rel="noopener noreferrer"><ExternalLink /> {t("Otwórz Azure Bot")}</LinkButton>
          <details>
            <summary className="cursor-pointer text-xs text-muted-foreground">{t("Pokaż skrypt az")}</summary>
            <p className="mt-2 text-xs text-muted-foreground">{t("Albo wykonaj to jednym skryptem w Azure Cloud Shell (PowerShell). Skrypt wypisze App ID, Tenant ID i sekret klienta.")}</p>
            <pre className="usi-mono mt-2 max-h-56 overflow-auto rounded-lg bg-muted/60 p-3 text-[11.5px] whitespace-pre-wrap" data-teams-script>{script}</pre>
            <Button size="sm" variant="ghost" onClick={() => copy(script, t("Skopiowano skrypt"), t("Nie udało się skopiować skryptu."))}><Copy /> {t("Kopiuj skrypt")}</Button>
          </details>
        </>,
        package: runtime?.packageUrl
          ? <LinkButton size="sm" variant="outline" className="justify-self-start" href={runtime.packageUrl} download><Download /> {t("Pobierz pakiet Teams (.zip)")}</LinkButton>
          : <p className="usi-alert usi-a-warn text-xs"><Info aria-hidden="true" className="size-4 shrink-0" />{t("Pakiet będzie dostępny, gdy serwer ma dane bota z poprzedniego kroku.")}</p>,
        consent: consent
          ? <LinkButton size="sm" variant="outline" className="justify-self-start" href={consent} target="_blank" rel="noopener noreferrer"><ShieldCheck /> {t("Otwórz zgodę administratora")}</LinkButton>
          : <p className="text-xs text-muted-foreground">{t("Link zgody pojawi się po zapisaniu App ID na serwerze.")}</p>,
        account: accountReturn && <>
          <CallbackAddress value={accountReturn} label={t("Adres powrotu po logowaniu konta")} />
          <p className="text-xs text-muted-foreground">{t("Przy własnej aplikacji Microsoft dodaj ten adres w Entra → Authentication → Web → Redirect URI.")}</p>
        </>,
      }} />
    </div>
  )
}

function TelegramSteps({ sender, onSender, accountUnavailable }: {
  sender: SenderModeValue; onSender: (sender: SenderModeValue) => void; accountUnavailable?: string
}) {
  const t = useT()
  const choice = <SenderOptions name="wizard-sender-TELEGRAM" value={sender} onChange={onSender} accountUnavailable={accountUnavailable}
    bot={t("Klienci piszą do bota. Nie potrzebujesz osobnego numeru telefonu.")}
    account={t("Klienci piszą do zwykłego konta Twojej firmy. Potrzebny osobny numer telefonu.")} />
  if (sender === "BOT") return (
    <div className="grid gap-4" data-wizard-steps="telegram-bot">
      {choice}
      <SetupSteps guide="telegramBot" extras={{
        create: <LinkButton size="sm" variant="outline" className="justify-self-start" href="https://t.me/BotFather" target="_blank" rel="noopener noreferrer"><ExternalLink /> {t("Otwórz BotFather")}</LinkButton>,
      }} />
    </div>
  )
  return (
    <div className="grid gap-4" data-wizard-steps="telegram">
      {choice}
      <p role="note" className="usi-alert usi-a-warn text-xs">
        <ShieldCheck aria-hidden="true" className="size-4 shrink-0" />
        {t("Prywatność: aplikacja łączy się jako zwykłe konto Telegram i widzi czaty tego konta. Użyj osobnego numeru tylko do wsparcia. Do skrzynki trafiają wyłącznie czaty, którym włączysz monitorowanie w zakładce Kanały.")}
      </p>
      <SetupSteps guide="telegramAccount" extras={{
        keys: <LinkButton size="sm" variant="outline" className="justify-self-start" href="https://my.telegram.org/apps" target="_blank" rel="noopener noreferrer"><ExternalLink /> my.telegram.org</LinkButton>,
      }} />
    </div>
  )
}

/** DEC-WHATSAPP-CHANNEL-001: what to prepare in Meta before the number form. */
function WhatsAppSteps() {
  const t = useT()
  return (
    <div className="grid gap-4" data-wizard-steps="whatsapp">
      <p role="note" className="usi-alert usi-a-warn text-xs">
        <Info aria-hidden="true" className="size-4 shrink-0" />
        {t("WhatsApp przyjmuje odpowiedź tylko w ciągu 24 godzin od ostatniej wiadomości klienta. Szablony wiadomości nie są używane, więc po tym czasie odpiszesz, gdy klient napisze ponownie. Załączniki nie są przesyłane.")}
      </p>
      <SetupSteps guide="whatsapp" extras={{
        create: <LinkButton size="sm" variant="outline" className="justify-self-start" href="https://developers.facebook.com/apps" target="_blank" rel="noopener noreferrer"><ExternalLink /> {t("Otwórz Meta for Developers")}</LinkButton>,
      }} />
    </div>
  )
}

/** DEC-DISCORD-CHANNEL-001: what to prepare in the Discord Developer Portal before the server form. */
function DiscordSteps() {
  const t = useT()
  return (
    <div className="grid gap-4" data-wizard-steps="discord">
      <SetupSteps guide="discord" extras={{
        create: <LinkButton size="sm" variant="outline" className="justify-self-start" href="https://discord.com/developers/applications" target="_blank" rel="noopener noreferrer"><ExternalLink /> {t("Otwórz Developer Portal")}</LinkButton>,
      }} />
    </div>
  )
}
