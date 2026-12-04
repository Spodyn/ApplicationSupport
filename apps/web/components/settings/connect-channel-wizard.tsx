"use client"

import { useState } from "react"
import { ArrowLeft, CheckCircle2, Copy, Download, ExternalLink, Info, ShieldCheck, TriangleAlert } from "lucide-react"
import { Button } from "@/components/ui/button"
import { Dialog, DialogContent, DialogDescription, DialogFooter, DialogHeader, DialogTitle } from "@/components/ui/dialog"
import { notify } from "@/components/design-system/notify"
import { PlatformMark } from "@/components/design-system/platform-mark"
import type { ManagedIntegration, ProviderRuntimeSetup } from "@/lib/domain/administration"
import { channelLabels } from "@/lib/domain/labels"
import { userError } from "@/lib/i18n/errors"
import { useT } from "@/lib/i18n/provider"
import { useSlackInstallation, useStartSlackOAuth } from "@/lib/services/queries"
import { CallbackAddress } from "./provider-connection-status"

export type WizardProvider = ManagedIntegration["platform"]
type Step = "choose" | WizardProvider

const descriptions: Record<WizardProvider, string> = {
  slack: "Kanały publiczne, prywatne i Slack Connect. Instalacja z gotowego manifestu.",
  teams: "Kanały standardowe i czaty grupowe jednego zespołu.",
  telegram: "Czaty prywatne, grupy i tematy forum z osobnego konta.",
  email: "Skrzynka wsparcia przez IMAP i SMTP, np. Gmail lub poczta firmowa.",
  whatsapp: "Numer WhatsApp Business przez Cloud API Meta. Odpowiedzi w ciągu 24 godzin od wiadomości klienta.",
  discord: "Kanały tekstowe serwera z botem. Odpowiedzi w wątku albo pod pierwszą wiadomością.",
}

/**
 * "Dodaj kanał komunikacji" (DEC-ONBOARDING-WIZARD-001): one entry point, a provider choice and a short,
 * provider-specific path. The last step hands over to the existing configuration dialogs, so validation and
 * server-side checks stay in one place.
 */
export function ConnectChannelWizard({ open, onOpenChange, integrations, runtime, telegramAvailable, onSlackManual, onTeams, onTelegram, onEmail, onWhatsApp, onDiscord }: {
  open: boolean
  onOpenChange: (open: boolean) => void
  integrations: ManagedIntegration[]
  runtime?: ProviderRuntimeSetup[]
  telegramAvailable: boolean
  onSlackManual: () => void
  onTeams: () => void
  onTelegram: () => void
  onEmail: () => void
  onWhatsApp: () => void
  onDiscord: () => void
}) {
  const t = useT()
  const [step, setStep] = useState<Step>("choose")
  const close = (next: boolean) => {
    onOpenChange(next)
    if (!next) setStep("choose")
  }
  const handOver = (action: () => void) => {
    close(false)
    action()
  }
  const unavailable: Partial<Record<WizardProvider, string>> = {
    ...(integrations.some((item) => item.platform === "teams") ? { teams: "Ta instancja ma już połączony zespół Teams." } : {}),
    ...(!telegramAvailable ? { telegram: "Na tym serwerze nie uruchomiono obsługi Telegrama." }
      : integrations.some((item) => item.platform === "telegram" && item.workspaceId === "tdlib-account") ? { telegram: "Konto Telegram jest już połączone." } : {}),
  }

  return (
    <Dialog open={open} onOpenChange={close}>
      <DialogContent className="max-h-[90vh] overflow-y-auto sm:max-w-2xl" data-connect-wizard={step}>
        <DialogHeader>
          <DialogTitle>{step === "choose" ? t("Dodaj kanał komunikacji") : t("Połącz: {{value0}}", { value0: channelLabels[step] })}</DialogTitle>
          <DialogDescription>{step === "choose"
            ? t("Wybierz, skąd mają trafiać wiadomości klientów. Każda platforma ma krótką instrukcję krok po kroku.")
            : t("Wykonaj kroki po kolei. Na końcu przetestuj połączenie i włącz integrację na jej karcie.")}</DialogDescription>
        </DialogHeader>
        {step === "choose" && (
          <ul className="grid gap-2.5 sm:grid-cols-2" aria-label={t("Platformy")}>
            {(["slack", "teams", "telegram", "email", "whatsapp", "discord"] as const).map((provider) => (
              <li key={provider} className="grid"><button type="button" data-wizard-provider={provider} disabled={Boolean(unavailable[provider])}
                onClick={() => provider === "email" ? handOver(onEmail) : setStep(provider)}
                className="flex items-start gap-3 rounded-lg border border-border p-3 text-left transition-colors hover:bg-muted/60 disabled:cursor-not-allowed disabled:opacity-60">
                <PlatformMark channel={provider} size="lg" />
                <span className="grid gap-0.5">
                  <span className="text-[14px] font-semibold">{channelLabels[provider]}</span>
                  <span className="text-xs text-muted-foreground">{t(unavailable[provider] ?? descriptions[provider])}</span>
                </span>
              </button></li>
            ))}
          </ul>
        )}
        {step === "slack" && <SlackSteps onManual={() => handOver(onSlackManual)} />}
        {step === "teams" && <TeamsSteps runtime={runtime?.find((item) => item.platform === "teams")} />}
        {step === "telegram" && <TelegramSteps />}
        {step === "whatsapp" && <WhatsAppSteps />}
        {step === "discord" && <DiscordSteps />}
        {step !== "choose" && (
          <DialogFooter className="sm:justify-between">
            <Button variant="outline" onClick={() => setStep("choose")}><ArrowLeft /> {t("Wróć")}</Button>
            {step === "teams" && <Button onClick={() => handOver(onTeams)}>{t("Dalej: wybierz zespół i klienta")}</Button>}
            {step === "telegram" && <Button onClick={() => handOver(onTelegram)}>{t("Dalej: dane aplikacji Telegram")}</Button>}
            {step === "whatsapp" && <Button onClick={() => handOver(onWhatsApp)}>{t("Dalej: dane numeru WhatsApp")}</Button>}
            {step === "discord" && <Button onClick={() => handOver(onDiscord)}>{t("Dalej: dane bota Discord")}</Button>}
          </DialogFooter>
        )}
      </DialogContent>
    </Dialog>
  )
}

function StepList({ children }: { children: React.ReactNode }) {
  return <ol className="grid list-decimal gap-3 pl-5 text-[13px] marker:font-semibold">{children}</ol>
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
      <StepList>
        <li className="grid gap-1.5">
          <span>{t("Utwórz aplikację Slack z gotowego manifestu. Slack otworzy formularz z uzupełnionymi uprawnieniami i adresami tej instancji — wybierz obszar roboczy i zatwierdź.")}</span>
          <div className="flex flex-wrap gap-1.5">
            <Button size="sm" variant="outline" disabled={!data?.createAppUrl} render={<a href={data?.createAppUrl} target="_blank" rel="noopener noreferrer" />}>
              <ExternalLink /> {t("Utwórz aplikację Slack")}
            </Button>
            <Button size="sm" variant="ghost" disabled={!data?.manifest} onClick={() => data && copy(data.manifest, t("Skopiowano manifest"), t("Nie udało się skopiować manifestu."))}>
              <Copy /> {t("Kopiuj manifest")}
            </Button>
          </div>
        </li>
        <li className="grid gap-1.5">
          <span>{t("W Basic Information aplikacji skopiuj Client ID, Client Secret i Signing Secret i przekaż je administratorowi serwera. Client ID trafia do zmiennej USI_SLACK_CLIENT_ID, a sekrety do plików slack-client-secret i slack-signing-secret w domyślnej referencji Slack.")}</span>
          {data && (data.oauthReady
            ? <p role="status" className="flex items-center gap-1.5 text-xs text-[var(--usi-okt)]"><CheckCircle2 aria-hidden="true" className="size-3.5" />{t("Serwer ma dane aplikacji — możesz instalować.")}</p>
            : <p role="status" className="usi-alert usi-a-warn text-xs"><TriangleAlert aria-hidden="true" className="size-4 shrink-0" />{t("Serwer nie ma jeszcze Client ID lub Client Secret. Po ich zapisaniu odśwież to okno.")}</p>)}
        </li>
        <li className="grid gap-1.5">
          <span>{t("Kliknij Dodaj do Slacka i zatwierdź uprawnienia. Token bota zapisze się zaszyfrowany na serwerze — nie musisz go nigdzie kopiować.")}</span>
          <Button size="sm" className="self-start" disabled={!data?.oauthReady || start.isPending} onClick={() => void install()}>
            <ShieldCheck /> {start.isPending ? t("Przekierowanie…") : t("Dodaj do Slacka")}
          </Button>
        </li>
        <li>{t("W każdym kanale, który ma trafiać do skrzynki, wpisz /invite @Application Support. Kanały pojawią się w zakładce Kanały.")}</li>
      </StepList>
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
    "$APP = az ad app create --display-name \"Application Support\" --sign-in-audience AzureADMyOrg --query appId -o tsv",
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
  const script = teamsScript(callback || "https://<adres-instancji>/api/v1/provider-callbacks/teams")
  const consent = runtime?.clientId ? `https://login.microsoftonline.com/organizations/adminconsent?client_id=${encodeURIComponent(runtime.clientId)}` : undefined
  return (
    <div className="grid gap-4" data-wizard-steps="teams">
      <StepList>
        <li className="grid gap-1.5">
          <span>{t("W portalu Azure utwórz zasób Azure Bot (typ: jedna dzierżawa). W Konfiguracji ustaw punkt końcowy wiadomości na adres poniżej, a w Kanałach włącz Microsoft Teams.")}</span>
          <CallbackAddress value={callback} />
          <Button size="sm" variant="outline" className="self-start" render={<a href="https://portal.azure.com/#create/Microsoft.AzureBot" target="_blank" rel="noopener noreferrer" />}>
            <ExternalLink /> {t("Otwórz Azure Bot")}
          </Button>
        </li>
        <li className="grid gap-1.5">
          <span>{t("Albo wykonaj to jednym skryptem w Azure Cloud Shell (PowerShell). Skrypt wypisze App ID, Tenant ID i sekret klienta.")}</span>
          <details>
            <summary className="cursor-pointer text-xs text-muted-foreground">{t("Pokaż skrypt az")}</summary>
            <pre className="usi-mono mt-2 max-h-56 overflow-auto rounded-lg bg-muted/60 p-3 text-[11.5px] whitespace-pre-wrap" data-teams-script>{script}</pre>
            <Button size="sm" variant="ghost" onClick={() => copy(script, t("Skopiowano skrypt"), t("Nie udało się skopiować skryptu."))}><Copy /> {t("Kopiuj skrypt")}</Button>
          </details>
        </li>
        <li>{t("Przekaż administratorowi serwera App ID, Tenant ID i sekret klienta. Sekret zapisuje się wyłącznie w magazynie sekretów serwera, nigdy w przeglądarce.")}</li>
        <li className="grid gap-1.5">
          <span>{t("Pobierz gotowy pakiet aplikacji i wgraj go w Teams: Aplikacje → Zarządzaj aplikacjami → Przekaż aplikację niestandardową. Dodaj aplikację do zespołu wsparcia.")}</span>
          {runtime?.packageUrl
            ? <Button size="sm" variant="outline" className="self-start" render={<a href={runtime.packageUrl} download />}><Download /> {t("Pobierz pakiet Teams (.zip)")}</Button>
            : <p className="usi-alert usi-a-warn text-xs"><Info aria-hidden="true" className="size-4 shrink-0" />{t("Pakiet będzie dostępny, gdy serwer ma dane bota z poprzedniego kroku.")}</p>}
        </li>
        <li className="grid gap-1.5">
          <span>{t("Administrator Microsoft 365 zatwierdza dostęp aplikacji dla całej organizacji.")}</span>
          {consent
            ? <Button size="sm" variant="outline" className="self-start" render={<a href={consent} target="_blank" rel="noopener noreferrer" />}><ShieldCheck /> {t("Otwórz zgodę administratora")}</Button>
            : <p className="text-xs text-muted-foreground">{t("Link zgody pojawi się po zapisaniu App ID na serwerze.")}</p>}
        </li>
      </StepList>
    </div>
  )
}

function TelegramSteps() {
  const t = useT()
  return (
    <div className="grid gap-4" data-wizard-steps="telegram">
      <p role="note" className="usi-alert usi-a-warn text-xs">
        <ShieldCheck aria-hidden="true" className="size-4 shrink-0" />
        {t("Prywatność: aplikacja łączy się jako zwykłe konto Telegram i widzi czaty tego konta. Użyj osobnego numeru tylko do wsparcia. Do skrzynki trafiają wyłącznie czaty, którym włączysz monitorowanie w zakładce Kanały.")}
      </p>
      <StepList>
        <li>{t("Załóż konto Telegram na służbowy numer telefonu i dodaj je do grup klientów.")}</li>
        <li>{t("Na my.telegram.org utwórz aplikację (API development tools) i skopiuj api_id oraz api_hash.")}</li>
        <li>{t("W następnym kroku wpisz te dane, a potem zaloguj konto kodem z Telegrama.")}</li>
      </StepList>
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
      <StepList>
        <li className="grid gap-1.5">
          <span>{t("W Meta for Developers utwórz aplikację typu Business i dodaj produkt WhatsApp. Numer musi być zweryfikowany w Meta Business. Sprawdź u Meta, czy ten sam numer może jednocześnie działać w aplikacji WhatsApp Business na telefonie.")}</span>
          <Button size="sm" variant="outline" className="self-start" render={<a href="https://developers.facebook.com/apps" target="_blank" rel="noopener noreferrer" />}>
            <ExternalLink /> {t("Otwórz Meta for Developers")}
          </Button>
        </li>
        <li>{t("W WhatsApp → API Setup skopiuj Phone number ID. W ustawieniach firmy utwórz użytkownika systemowego z uprawnieniem whatsapp_business_messaging i wygeneruj stały token dostępu.")}</li>
        <li>{t("W ustawieniach aplikacji (Podstawowe) skopiuj App secret — serwer sprawdza nim podpis każdego webhooka.")}</li>
        <li>{t("W następnym kroku wpisz te dane. Po zapisaniu dostaniesz adres webhooka i token weryfikacyjny do wklejenia w WhatsApp → Configuration.")}</li>
      </StepList>
    </div>
  )
}

/** DEC-DISCORD-CHANNEL-001: what to prepare in the Discord Developer Portal before the server form. */
function DiscordSteps() {
  const t = useT()
  return (
    <div className="grid gap-4" data-wizard-steps="discord">
      <StepList>
        <li className="grid gap-1.5">
          <span>{t("W Discord Developer Portal utwórz aplikację (New Application) i skopiuj jej Application ID.")}</span>
          <Button size="sm" variant="outline" className="self-start" render={<a href="https://discord.com/developers/applications" target="_blank" rel="noopener noreferrer" />}>
            <ExternalLink /> {t("Otwórz Developer Portal")}
          </Button>
        </li>
        <li>{t("W sekcji Bot kliknij Reset Token i skopiuj token. W Privileged Gateway Intents włącz Message Content Intent — bez tego bot nie widzi treści wiadomości.")}</li>
        <li>{t("W Discordzie włącz tryb dewelopera (Ustawienia → Zaawansowane), kliknij serwer prawym przyciskiem i skopiuj ID serwera.")}</li>
        <li>{t("W następnym kroku wpisz te dane i dodaj bota do serwera linkiem zaproszenia. Kanały tekstowe pojawią się w zakładce Kanały jako wyłączone — włącz te, które mają trafiać do skrzynki.")}</li>
      </StepList>
    </div>
  )
}
