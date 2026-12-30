"use client"

import { useState } from "react"
import { Plus } from "lucide-react"
import { Button } from "@/components/ui/button"
import { PlatformMark } from "@/components/design-system/platform-mark"
import type { Channel } from "@/lib/domain/shared"
import { channelLabels } from "@/lib/domain/labels"
import { guidesOf } from "@/lib/domain/setup-guides"
import { cn } from "@/lib/utils"
import { SetupSteps } from "./setup-steps"
import { useT } from "@/lib/i18n/provider"

const guides = {
  slack: {
    name: "Slack",
    links: [
      { href: "https://api.slack.com/apps", label: "Aplikacje Slack" },
      { href: "https://docs.slack.dev/reference/methods/auth.test/", label: "Jak odczytać Workspace ID" },
      { href: "https://docs.slack.dev/apis/events-api/", label: "Konfiguracja zdarzeń Slack" },
    ],
    permissions: [
      "Zakresy bota: channels:read, channels:history, groups:read, groups:history, chat:write, files:read, files:write i users:read.",
      "Po zmianie zakresów zainstaluj aplikację ponownie. Bot musi być członkiem każdego monitorowanego kanału.",
      "Połączenie dodaje, testuje i włącza administrator z uprawnieniem do zarządzania integracjami. Odpowiada właściciel sprawy.",
    ],
    problems: [
      "Brak wiadomości: sprawdź zdarzenia message.channels i message.groups, zaproszenie bota, status połączenia i monitoring kanału.",
      "Callback odrzucony: Signing Secret musi pochodzić z tej samej aplikacji, a zegar serwera musi być poprawny.",
      "Błąd załącznika lub missing_scope: dodaj files:read i files:write, a następnie zainstaluj aplikację ponownie.",
    ],
  },
  teams: {
    name: "Microsoft Teams",
    links: [
      { href: "https://dev.teams.microsoft.com/", label: "Portal deweloperski Teams" },
      { href: "https://learn.microsoft.com/en-us/microsoftteams/platform/concepts/build-and-test/teams-developer-portal", label: "Dokumentacja portalu Teams" },
      { href: "https://entra.microsoft.com/", label: "Identyfikatory i sekret w Microsoft Entra" },
    ],
    permissions: [
      "Uprawnienia pakietu: ChannelMessage.Read.Group i ChannelSettings.Read.Group. Zgodę wyraża osoba instalująca aplikację. Wspólne konto potrzebuje ChannelMessage.Send, a do usuwania i plików także ChannelMessage.ReadWrite i Files.ReadWrite.All.",
      "Dzierżawa musi zezwalać na przesyłanie aplikacji niestandardowych. Kanały prywatne i udostępnione nie są obsługiwane.",
      "Połączenie dodaje, testuje i włącza administrator z uprawnieniem do zarządzania integracjami. Odpowiada właściciel sprawy.",
    ],
    problems: [
      "Brak wiadomości: po zmianie uprawnień zainstaluj aplikację ponownie, a następnie sprawdź adres callback i monitoring kanału.",
      "Błąd autoryzacji: sprawdź identyfikatory aplikacji i dzierżawy oraz termin ważności sekretu klienta.",
      "Odpowiedź niedostępna lub brak trasy: wyślij w tej rozmowie nową wiadomość, aby HDInbox zapisał trasę zwrotną.",
    ],
  },
  telegram: {
    name: "Telegram",
    links: [
      { href: "https://my.telegram.org/apps", label: "Telegram API development tools" },
      { href: "https://core.telegram.org/api/obtaining_api_id", label: "Jak uzyskać api_id i api_hash" },
    ],
    permissions: [
      "HDInbox działa jako połączone konto Telegram i widzi tylko rozmowy tego konta. Wysyłanie, edycja i usuwanie zależą od uprawnień konta w danej rozmowie.",
      "Kanały nadawcze nie są obsługiwane. Historia sprzed autoryzacji nie jest importowana.",
      "Połączenie dodaje, testuje i włącza administrator z uprawnieniem do zarządzania integracjami. Odpowiada właściciel sprawy.",
    ],
    problems: [
      "Brak kodu: sprawdź aplikację Telegram na innych urządzeniach, poczekaj na licznik ponownego wysłania albo rozpocznij logowanie od nowa.",
      "Brak wiadomości: stan rozmowy w zakładce Kanały musi brzmieć Gotowe do odbioru.",
      "Brak edycji lub usuwania: Telegram może odmówić operacji, a wiadomości podzielonych na kilka części nie można zmieniać.",
    ],
  },
} as const

export function ProviderSetupLinks({ provider }: { provider: keyof typeof guides }) {
  const t = useT()
  return (
    <ul className="flex flex-wrap gap-x-4 gap-y-1 text-sm">
      {guides[provider].links.map(({ href, label }) => (
        <li key={href}><a className="text-link underline" href={href} target="_blank" rel="noopener noreferrer">{t(label)}</a></li>
      ))}
    </ul>
  )
}

const channels: Channel[] = ["slack", "teams", "telegram", "whatsapp", "email", "discord", "teams_personal"]
const hasHelp = (channel: Channel): channel is keyof typeof guides => channel in guides

/** Illustrated instructions for every channel; the wizard shows the same steps. */
export function IntegrationGuide({ onAdd }: { onAdd?: (channel: Channel) => void }) {
  const t = useT()
  const [channel, setChannel] = useState<Channel>("slack")
  const help = hasHelp(channel) ? guides[channel] : undefined
  return (
    <section aria-label={t("Instrukcja połączeń")} className="grid gap-4">
      <div role="group" aria-label={t("Wybierz platformę")} className="flex flex-wrap gap-2">
        {channels.map((item) => (
          <button key={item} type="button" aria-pressed={item === channel} data-guide-channel={item} onClick={() => setChannel(item)}
            className={cn("flex items-center gap-2 rounded-lg border px-2.5 py-1.5 text-[13px] font-medium transition-colors", item === channel ? "border-primary bg-soft" : "border-border hover:bg-muted/60")}>
            <span aria-hidden="true"><PlatformMark channel={item} /></span>{channelLabels[item]}
          </button>
        ))}
      </div>
      <div className="usi-card grid gap-4 p-4">
        <div className="flex flex-wrap items-center justify-between gap-2">
          <h2 className="text-lg font-semibold">{channelLabels[channel]}</h2>
          {onAdd && <Button size="sm" onClick={() => onAdd(channel)}><Plus /> {t("Dodaj ten kanał")}</Button>}
        </div>
        {guidesOf[channel].map((guide) => (
          <div key={guide} className="grid gap-2">
            {channel === "telegram" && <h3 className="text-sm font-semibold">{guide === "telegramBot" ? t("Bot Telegram") : t("Wspólne konto supportu")}</h3>}
            <SetupSteps guide={guide} />
          </div>
        ))}
        {help && (
          <details className="text-sm">
            <summary className="cursor-pointer font-semibold">{t("Wymagania i pomoc")}</summary>
            <div className="mt-3 grid gap-3">
              {([["Wymagane uprawnienia", help.permissions], ["Najczęstsze problemy", help.problems]] as const).map(([title, items]) => (
                <div key={title} className="grid gap-1">
                  <h3 className="font-semibold">{t(title)}</h3>
                  <ul className="list-disc space-y-1 pl-5 text-muted-foreground">
                    {items.map((item) => <li key={item}>{t(item)}</li>)}
                  </ul>
                </div>
              ))}
              {hasHelp(channel) && <ProviderSetupLinks provider={channel} />}
            </div>
          </details>
        )}
      </div>
    </section>
  )
}
