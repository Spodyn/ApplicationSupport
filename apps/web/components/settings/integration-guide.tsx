"use client"

import { Card, CardContent, CardHeader, CardTitle } from "@/components/ui/card"
import { useT } from "@/lib/i18n/provider"

const guides = {
  slack: {
    name: "Slack",
    links: [
      { href: "https://api.slack.com/apps", label: "Aplikacje Slack" },
      { href: "https://docs.slack.dev/reference/methods/auth.test/", label: "Jak odczytać Workspace ID" },
      { href: "https://docs.slack.dev/apis/events-api/", label: "Konfiguracja zdarzeń Slack" },
    ],
    steps: [
      "Utwórz klienta w Ustawienia → Klienci. External ID zostaw puste, jeśli nie używasz identyfikatora z innego systemu.",
      "Utwórz aplikację Slack w odpowiednim workspace. W OAuth & Permissions dodaj zakresy bota channels:read, channels:history, groups:read, groups:history, chat:write, files:read i files:write. Zainstaluj aplikację.",
      "Przekaż administratorowi serwera wartość Bot User OAuth Token z OAuth & Permissions oraz Signing Secret z Basic Information do zapisania w magazynie sekretów.",
      "W USI wybierz Dodaj Slack. Podaj nazwę połączenia i Workspace ID. Pole team_id jest dostępne w odpowiedzi auth.test.",
      "Skopiuj adres callback z USI do Event Subscriptions w Slacku. Włącz zdarzenia message.channels i message.groups. Zaproś bota do wybranych kanałów.",
      "W USI wykonaj Testuj, wybierz Włącz i pobierz kanały. W zakładce Kanały przypisz klienta oraz włącz monitoring wybranych rozmów. Sprawdź odbiór nową wiadomością od innego uczestnika.",
    ],
  },
  teams: {
    name: "Microsoft Teams",
    links: [
      { href: "https://dev.teams.microsoft.com/", label: "Portal deweloperski Teams" },
      { href: "https://learn.microsoft.com/en-us/microsoftteams/platform/concepts/build-and-test/teams-developer-portal", label: "Dokumentacja portalu Teams" },
    ],
    steps: [
      "Utwórz klienta w Ustawienia → Klienci. External ID zostaw puste, jeśli nie używasz identyfikatora z innego systemu.",
      "W portalu deweloperskim Teams otwórz Tools → Bot management i utwórz bota. W konfiguracji bota ustaw adres HTTPS callback z USI. Administrator serwera ustawia identyfikatory aplikacji i dzierżawy oraz zapisuje wartość sekretu klienta w magazynie sekretów.",
      "W USI wybierz Dodaj Teams. Wklej link do zespołu z menu Więcej opcji → Pobierz link do zespołu lub podaj Team ID. Wybierz domyślnego klienta dla nowych kanałów standardowych.",
      "Zapisz połączenie i pobierz paczkę Teams z karty integracji. W Teams wybierz Aplikacje → Zarządzaj aplikacjami → Przekaż aplikację niestandardową, wgraj ZIP i dodaj aplikację do wskazanego zespołu.",
      "W USI wykonaj Testuj, wybierz Włącz i pobierz kanały. W zakładce Kanały sprawdź przypisania klientów i monitoring. Wyślij nową wiadomość testową w kanale standardowym.",
    ],
  },
  telegram: {
    name: "Telegram",
    links: [
      { href: "https://my.telegram.org/apps", label: "Telegram API development tools" },
      { href: "https://core.telegram.org/api/obtaining_api_id", label: "Jak uzyskać api_id i api_hash" },
    ],
    steps: [
      "Utwórz klienta w Ustawienia → Klienci. External ID zostaw puste, jeśli nie używasz identyfikatora z innego systemu.",
      "Zaloguj się na my.telegram.org i otwórz API development tools. Utwórz aplikację lub otwórz istniejącą, aby odczytać api_id i api_hash.",
      "W USI wybierz Dodaj Telegram i wprowadź dane aplikacji. Zeskanuj QR przez Telegram → Ustawienia → Urządzenia → Połącz urządzenie albo autoryzuj konto numerem telefonu.",
      "Po zalogowaniu wykonaj Testuj i wybierz Włącz. Otwórz Konto Telegram i pobierz rozmowy. Obsługiwane są czaty prywatne, grupy, supergrupy i tematy forum.",
      "W zakładce Kanały przypisz aktywnego klienta do wybranej rozmowy i ręcznie włącz jej monitoring. Sprawdź Cases po nowej wiadomości od innego uczestnika. Wykryte rozmowy zaczynają jako Ignorowane.",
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

export function IntegrationGuide() {
  const t = useT()
  return (
    <section aria-label={t("Instrukcja połączeń")} className="space-y-4">
      {(["slack", "teams", "telegram"] as const).map((provider) => (
        <Card key={provider}>
          <CardHeader><CardTitle><h2>{guides[provider].name}</h2></CardTitle></CardHeader>
          <CardContent className="space-y-3">
            <ol className="list-decimal space-y-2 pl-5 text-sm">
              {guides[provider].steps.map((step) => <li key={step}>{t(step)}</li>)}
            </ol>
            <ProviderSetupLinks provider={provider} />
          </CardContent>
        </Card>
      ))}
    </section>
  )
}
