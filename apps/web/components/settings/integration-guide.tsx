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
    steps: [
      "Utwórz klienta w Ustawienia → Klienci. External ID zostaw puste, jeśli nie używasz identyfikatora z innego systemu.",
      "Utwórz aplikację Slack w odpowiednim workspace. W OAuth & Permissions dodaj zakresy bota channels:read, channels:history, groups:read, groups:history, chat:write, files:read, files:write i users:read. Zainstaluj aplikację.",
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
      { href: "https://entra.microsoft.com/", label: "Identyfikatory i sekret w Microsoft Entra" },
    ],
    permissions: [
      "Uprawnienia RSC z paczki USI: ChannelMessage.Read.Group dla kanałów standardowych i ChatMessage.Read.Chat dla czatów grupowych. Zgodę wyraża osoba instalująca aplikację.",
      "Dzierżawa musi zezwalać na przesyłanie aplikacji niestandardowych. Kanały prywatne i udostępnione nie są obsługiwane.",
      "Połączenie dodaje, testuje i włącza administrator z uprawnieniem do zarządzania integracjami. Odpowiada właściciel sprawy.",
    ],
    problems: [
      "Brak wiadomości: po zmianie uprawnień zainstaluj aplikację ponownie, a następnie sprawdź adres callback i monitoring kanału.",
      "Błąd autoryzacji: sprawdź identyfikatory aplikacji i dzierżawy oraz termin ważności sekretu klienta.",
      "Odpowiedź niedostępna lub brak trasy: wyślij w tej rozmowie nową wiadomość, aby USI zapisało trasę zwrotną.",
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
    permissions: [
      "USI działa jako połączone konto Telegram i widzi tylko rozmowy tego konta. Wysyłanie, edycja i usuwanie zależą od uprawnień konta w danej rozmowie.",
      "Kanały nadawcze nie są obsługiwane. Historia sprzed autoryzacji nie jest importowana.",
      "Połączenie dodaje, testuje i włącza administrator z uprawnieniem do zarządzania integracjami. Odpowiada właściciel sprawy.",
    ],
    problems: [
      "Brak kodu: sprawdź aplikację Telegram na innych urządzeniach, poczekaj na licznik ponownego wysłania albo rozpocznij logowanie od nowa.",
      "Brak wiadomości: stan rozmowy w zakładce Kanały musi brzmieć Gotowe do odbioru.",
      "Brak edycji lub usuwania: Telegram może odmówić operacji, a wiadomości podzielonych na kilka części nie można zmieniać.",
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
            {([["Wymagane uprawnienia", guides[provider].permissions], ["Najczęstsze problemy", guides[provider].problems]] as const)
              .map(([title, items]) => (
                <div key={title} className="space-y-1">
                  <h3 className="text-sm font-semibold">{t(title)}</h3>
                  <ul className="list-disc space-y-1 pl-5 text-sm text-muted-foreground">
                    {items.map((item) => <li key={item}>{t(item)}</li>)}
                  </ul>
                </div>
              ))}
            <ProviderSetupLinks provider={provider} />
          </CardContent>
        </Card>
      ))}
    </section>
  )
}
