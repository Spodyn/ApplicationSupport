import type { Channel } from "@/lib/domain/shared"

/** Labels of external screens stay in the language the provider shows; labels of this application are translated. */
export type ScreenRow = { kind: "menu" | "button" | "field" | "toggle" | "radio" | "message" | "code" | "qr"; label: string; value?: string; focus?: boolean }
export interface SetupStep { id: string; title: string; text: string; screen: { title: string; rows: ScreenRow[] } }

export type SetupGuideKey = "slack" | "teams" | "telegramBot" | "telegramAccount" | "whatsapp" | "email" | "discord" | "teamsPersonal"

export const guidesOf: Record<Channel, SetupGuideKey[]> = {
  slack: ["slack"], teams: ["teams"], telegram: ["telegramBot", "telegramAccount"], email: ["email"],
  whatsapp: ["whatsapp"], discord: ["discord"], teams_personal: ["teamsPersonal"],
}

/** The single source of the connection instructions: the wizard and the instruction page both show it. */
export const setupGuides: Record<SetupGuideKey, SetupStep[]> = {
  slack: [
    { id: "create", title: "Utwórz aplikację Slack",
      text: "Utwórz aplikację Slack z gotowego manifestu. Slack otworzy formularz z uzupełnionymi uprawnieniami i adresami tej instancji — wybierz obszar roboczy i zatwierdź.",
      screen: { title: "api.slack.com/apps", rows: [
        { kind: "field", label: "Pick a workspace", value: "Acme" },
        { kind: "menu", label: "From a manifest" },
        { kind: "button", label: "Create", focus: true },
      ] } },
    { id: "keys", title: "Przekaż klucze aplikacji",
      text: "W Basic Information aplikacji skopiuj Client ID, Client Secret i Signing Secret i przekaż je administratorowi serwera. Client ID trafia do zmiennej USI_SLACK_CLIENT_ID, a sekrety do plików slack-client-secret i slack-signing-secret w domyślnej referencji Slack.",
      screen: { title: "Basic Information", rows: [
        { kind: "field", label: "Client ID", value: "1234.5678", focus: true },
        { kind: "field", label: "Client Secret", value: "••••••••", focus: true },
        { kind: "field", label: "Signing Secret", value: "••••••••", focus: true },
      ] } },
    { id: "install", title: "Zainstaluj w obszarze roboczym",
      text: "Kliknij Dodaj do Slacka i zatwierdź uprawnienia. Token bota zapisze się zaszyfrowany na serwerze — nie musisz go nigdzie kopiować.",
      screen: { title: "slack.com/oauth", rows: [
        { kind: "menu", label: "HDInbox → Acme" },
        { kind: "button", label: "Allow", focus: true },
      ] } },
    { id: "invite", title: "Zaproś aplikację do kanałów",
      text: "W każdym kanale, który ma trafiać do skrzynki, wpisz /invite @HDInbox. Kanały pojawią się w zakładce Kanały.",
      screen: { title: "# acme-support", rows: [
        { kind: "message", label: "/invite @HDInbox", focus: true },
      ] } },
    { id: "account", title: "Wybierz, kto odpowiada",
      text: "Na karcie połączenia wybierz bota albo wspólne konto. Dla konta kliknij Połącz i zaloguj w Slacku to konto, które ma odpowiadać. Każde połączenie może mieć inne konto.",
      screen: { title: "HDInbox", rows: [
        { kind: "radio", label: "Bot" },
        { kind: "radio", label: "Wspólne konto supportu", value: "on" },
        { kind: "button", label: "Połącz", focus: true },
      ] } },
    { id: "more", title: "Kolejny obszar roboczy",
      text: "Jedna aplikacja obsłuży wiele obszarów. W Manage Distribution włącz Public Distribution. Potem kliknij Dodaj do Slacka jeszcze raz i w prawym górnym rogu wybierz następny obszar.",
      screen: { title: "Manage Distribution", rows: [
        { kind: "menu", label: "Share Your App with Other Workspaces" },
        { kind: "button", label: "Activate Public Distribution", focus: true },
      ] } },
  ],
  teams: [
    { id: "bot", title: "Utwórz bota w Azure",
      text: "W portalu Azure utwórz zasób Azure Bot (typ: jedna dzierżawa). W Konfiguracji ustaw punkt końcowy wiadomości na adres poniżej, a w Kanałach włącz Microsoft Teams.",
      screen: { title: "portal.azure.com", rows: [
        { kind: "field", label: "Type of App", value: "Single Tenant" },
        { kind: "field", label: "Messaging endpoint", value: "https://…/teams", focus: true },
        { kind: "menu", label: "Channels → Microsoft Teams" },
      ] } },
    { id: "keys", title: "Skopiuj dane bota",
      text: "Skopiuj App ID, Tenant ID i sekret klienta (kolumna Value). Jeśli serwer ma już dane tego bota, nic nie wpisuj. Inną aplikację Microsoft podasz w następnym oknie, w części Własna aplikacja Microsoft.",
      screen: { title: "Certificates & secrets", rows: [
        { kind: "field", label: "Application (client) ID", value: "00000000-…", focus: true },
        { kind: "field", label: "Directory (tenant) ID", value: "00000000-…", focus: true },
        { kind: "field", label: "Value", value: "••••••••", focus: true },
      ] } },
    { id: "package", title: "Dodaj aplikację do zespołu",
      text: "Pobierz gotowy pakiet aplikacji i wgraj go w Teams: Aplikacje → Zarządzaj aplikacjami → Przekaż aplikację niestandardową. Dodaj aplikację do zespołu wsparcia. Dla własnej aplikacji Microsoft pobierz pakiet z karty połączenia po jego zapisaniu.",
      screen: { title: "Teams → Apps", rows: [
        { kind: "menu", label: "Manage your apps" },
        { kind: "button", label: "Upload a custom app", focus: true },
        { kind: "button", label: "Add to a team" },
      ] } },
    { id: "consent", title: "Zatwierdź dostęp",
      text: "Administrator Microsoft 365 zatwierdza dostęp aplikacji dla całej organizacji.",
      screen: { title: "login.microsoftonline.com", rows: [
        { kind: "menu", label: "Permissions requested" },
        { kind: "button", label: "Accept", focus: true },
      ] } },
    { id: "team", title: "Wskaż zespół",
      text: "W Teams wybierz zespół → Więcej opcji → Pobierz link do zespołu. Wklej link w następnym oknie i wybierz klienta. Potem przetestuj i włącz połączenie na jego karcie.",
      screen: { title: "Teams → Acme Support", rows: [
        { kind: "menu", label: "Manage team" },
        { kind: "menu", label: "Get link to team", focus: true },
      ] } },
    { id: "account", title: "Wybierz, kto odpowiada",
      text: "Na karcie połączenia wybierz bota albo wspólne konto. Dla konta kliknij Połącz i zaloguj konto Microsoft należące do tego zespołu. Microsoft zapyta o zgodę na wysyłanie, usuwanie własnych odpowiedzi i pliki w kanałach. Część zgód zatwierdza administrator organizacji.",
      screen: { title: "HDInbox", rows: [
        { kind: "radio", label: "Bot" },
        { kind: "radio", label: "Wspólne konto supportu", value: "on" },
        { kind: "button", label: "Połącz", focus: true },
      ] } },
    { id: "more", title: "Kolejny zespół lub organizacja",
      text: "Dodaj następne połączenie i wklej link do innego zespołu. Zespoły jednej organizacji korzystają z tego samego bota. Dla innej organizacji podaj jej własną aplikację Microsoft.",
      screen: { title: "HDInbox", rows: [
        { kind: "menu", label: "Acme · Support" },
        { kind: "menu", label: "Acme · Projekty" },
        { kind: "button", label: "Dodaj kanał komunikacji", focus: true },
      ] } },
  ],
  telegramBot: [
    { id: "create", title: "Utwórz bota",
      text: "W Telegramie otwórz oficjalnego @BotFather, wyślij /newbot i podaj nazwę oraz adres bota kończący się na bot.",
      screen: { title: "@BotFather", rows: [
        { kind: "message", label: "/newbot", focus: true },
        { kind: "message", label: "Acme Support" },
        { kind: "message", label: "acme_support_bot" },
      ] } },
    { id: "privacy", title: "Pozwól czytać grupy",
      text: "Jeśli bot ma czytać grupy: wyślij /setprivacy, wybierz bota i Disable. Dopiero potem dodaj go do grup.",
      screen: { title: "@BotFather", rows: [
        { kind: "message", label: "/setprivacy" },
        { kind: "button", label: "Disable", focus: true },
      ] } },
    { id: "token", title: "Skopiuj token",
      text: "Skopiuj token od BotFather i wpisz go w następnym kroku. Resztę połączenia aplikacja ustawi sama.",
      screen: { title: "@BotFather", rows: [
        { kind: "menu", label: "Use this token to access the HTTP API:" },
        { kind: "code", label: "0000000000:••••••••", focus: true },
      ] } },
    { id: "more", title: "Jeden bot dla wielu klientów",
      text: "Nie potrzebujesz nowego bota dla każdego klienta. Każdy czat i każda grupa to osobna rozmowa, którą przypiszesz do klienta w zakładce Kanały. Kolejnego bota dodaj tylko wtedy, gdy ma mieć inną nazwę.",
      screen: { title: "Kanały", rows: [
        { kind: "toggle", label: "Acme", value: "on" },
        { kind: "toggle", label: "Nordwind", value: "on" },
      ] } },
  ],
  telegramAccount: [
    { id: "phone", title: "Przygotuj konto",
      text: "Załóż konto Telegram na służbowy numer telefonu i dodaj je do grup klientów.",
      screen: { title: "Telegram", rows: [
        { kind: "field", label: "Phone number", value: "+48 000 000 000", focus: true },
      ] } },
    { id: "keys", title: "Utwórz dane aplikacji",
      text: "Na my.telegram.org utwórz aplikację (API development tools) i skopiuj api_id oraz api_hash.",
      screen: { title: "my.telegram.org/apps", rows: [
        { kind: "menu", label: "API development tools" },
        { kind: "field", label: "App api_id", value: "0000000", focus: true },
        { kind: "field", label: "App api_hash", value: "••••••••", focus: true },
      ] } },
    { id: "login", title: "Zaloguj numer",
      text: "W następnym oknie wpisz api_id i api_hash. Potem zeskanuj kod QR w Telegramie (Ustawienia → Urządzenia → Połącz urządzenie) albo podaj numer telefonu i kod z Telegrama.",
      screen: { title: "HDInbox", rows: [
        { kind: "qr", label: "" },
      ] } },
    { id: "chats", title: "Włącz wybrane rozmowy",
      text: "W zakładce Kanały przypisz klienta do rozmowy i włącz monitorowanie. Pozostałe czaty konta nie trafiają do skrzynki.",
      screen: { title: "Kanały", rows: [
        { kind: "toggle", label: "Acme", value: "on" },
        { kind: "toggle", label: "Rodzina" },
      ] } },
    { id: "more", title: "Kolejne konto",
      text: "Dodaj następne połączenie Telegram i zaloguj inny numer. api_id i api_hash podajesz tylko raz.",
      screen: { title: "HDInbox", rows: [
        { kind: "menu", label: "Telegram" },
        { kind: "menu", label: "Telegram 2", focus: true },
      ] } },
  ],
  whatsapp: [
    { id: "create", title: "Utwórz aplikację w Meta",
      text: "W Meta for Developers kliknij Create App i wybierz Connect with customers through WhatsApp. Meta od razu da numer testowy. Własny numer nie może być w tym czasie używany w zwykłym WhatsAppie.",
      screen: { title: "developers.facebook.com", rows: [
        { kind: "menu", label: "Connect with customers through WhatsApp" },
        { kind: "button", label: "Create App", focus: true },
      ] } },
    { id: "ids", title: "Skopiuj numery i token",
      text: "W API Setup skopiuj Phone number ID i WhatsApp Business Account ID (Messaging account ID). W ustawieniach firmy utwórz użytkownika systemowego, przypisz mu aplikację i konto WhatsApp, a potem wygeneruj token z uprawnieniami whatsapp_business_messaging i whatsapp_business_management.",
      screen: { title: "API Setup", rows: [
        { kind: "field", label: "Phone number ID", value: "000000000000000", focus: true },
        { kind: "field", label: "WhatsApp Business Account ID", value: "000000000000000", focus: true },
        { kind: "button", label: "Generate access token" },
      ] } },
    { id: "secret", title: "Skopiuj App secret",
      text: "W ustawieniach aplikacji (Podstawowe) skopiuj App secret — serwer sprawdza nim podpis każdego webhooka.",
      screen: { title: "App settings → Basic", rows: [
        { kind: "field", label: "App secret", value: "••••••••", focus: true },
      ] } },
    { id: "enter", title: "Wpisz dane numeru",
      text: "W następnym kroku wpisz te dane. Odbieranie wiadomości aplikacja ustawi w Meta sama. Gdyby Meta odmówiła, zobaczysz adres i token do ręcznego wklejenia.",
      screen: { title: "HDInbox", rows: [
        { kind: "field", label: "Phone number ID", value: "000000000000000" },
        { kind: "button", label: "Zapisz", focus: true },
      ] } },
    { id: "more", title: "Kolejny numer",
      text: "Każdy numer to osobne połączenie z własnym Phone number ID. Odpowiedź zawsze wychodzi z numeru, na który napisał klient.",
      screen: { title: "HDInbox", rows: [
        { kind: "menu", label: "+48 000 000 001" },
        { kind: "menu", label: "+48 000 000 002", focus: true },
      ] } },
  ],
  email: [
    { id: "mailbox", title: "Przygotuj skrzynkę",
      text: "Użyj osobnej skrzynki, np. pomoc@twojafirma.pl. Włącz w niej dostęp przez IMAP i SMTP.",
      screen: { title: "IMAP / SMTP", rows: [
        { kind: "toggle", label: "IMAP", value: "on" },
        { kind: "toggle", label: "SMTP", value: "on" },
      ] } },
    { id: "password", title: "Utwórz hasło aplikacji",
      text: "W ustawieniach bezpieczeństwa poczty utwórz hasło aplikacji. W Gmailu wymaga to włączonej weryfikacji dwuetapowej. Nie podawaj zwykłego hasła do poczty.",
      screen: { title: "App passwords", rows: [
        { kind: "field", label: "App name", value: "HDInbox" },
        { kind: "code", label: "•••• •••• •••• ••••", focus: true },
      ] } },
    { id: "enter", title: "Połącz skrzynkę",
      text: "W następnym kroku wpisz adres. Serwery większości dostawców uzupełnią się same. Wklej hasło aplikacji, przetestuj i włącz połączenie.",
      screen: { title: "HDInbox", rows: [
        { kind: "field", label: "E-mail", value: "pomoc@twojafirma.pl", focus: true },
        { kind: "button", label: "Zapisz" },
      ] } },
  ],
  discord: [
    { id: "create", title: "Utwórz aplikację Discord",
      text: "W Discord Developer Portal utwórz aplikację (New Application) i skopiuj jej Application ID.",
      screen: { title: "discord.com/developers", rows: [
        { kind: "button", label: "New Application", focus: true },
        { kind: "field", label: "Application ID", value: "000000000000000000" },
      ] } },
    { id: "bot", title: "Włącz bota",
      text: "W sekcji Bot kliknij Reset Token i skopiuj token. W Privileged Gateway Intents włącz Message Content Intent — bez tego bot nie widzi treści wiadomości.",
      screen: { title: "Bot", rows: [
        { kind: "button", label: "Reset Token" },
        { kind: "toggle", label: "Message Content Intent", value: "on", focus: true },
      ] } },
    { id: "server", title: "Skopiuj ID serwera",
      text: "W Discordzie włącz tryb dewelopera (Ustawienia → Zaawansowane), kliknij serwer prawym przyciskiem i skopiuj ID serwera.",
      screen: { title: "Discord", rows: [
        { kind: "toggle", label: "Developer Mode", value: "on" },
        { kind: "menu", label: "Copy Server ID", focus: true },
      ] } },
    { id: "enter", title: "Zaproś bota",
      text: "W następnym kroku wpisz te dane i dodaj bota do serwera linkiem zaproszenia. Kanały tekstowe pojawią się w zakładce Kanały jako wyłączone — włącz te, które mają trafiać do skrzynki.",
      screen: { title: "discord.com/oauth2", rows: [
        { kind: "field", label: "Add to server", value: "Acme" },
        { kind: "button", label: "Authorize", focus: true },
      ] } },
  ],
  teamsPersonal: [
    { id: "account", title: "Przygotuj osobne konto",
      text: "Załóż osobne konto Microsoft tylko do wsparcia i raz otwórz na nim Teams. Nie używaj konta z prywatnymi rozmowami.",
      screen: { title: "teams.live.com", rows: [
        { kind: "field", label: "E-mail", value: "support@outlook.com", focus: true },
        { kind: "button", label: "Next" },
      ] } },
    { id: "code", title: "Zaloguj kodem",
      text: "W następnym oknie dodaj konto i kliknij Zaloguj konto. Pokaże się kod. Wpisz go na stronie Microsoft i zaloguj się tam. Hasło podajesz tylko na stronie Microsoft.",
      screen: { title: "microsoft.com/link", rows: [
        { kind: "code", label: "ABCD1234", focus: true },
        { kind: "button", label: "Next" },
      ] } },
    { id: "chats", title: "Włącz wybrane czaty",
      text: "W zakładce Kanały przypisz klienta do czatu i włącz go. Treść pozostałych czatów nie jest zapisywana.",
      screen: { title: "Kanały", rows: [
        { kind: "toggle", label: "Anna · Acme", value: "on" },
        { kind: "toggle", label: "Marek" },
      ] } },
    { id: "more", title: "Kolejne konto",
      text: "Każde konto to osobne połączenie. Odpowiedź wychodzi z tego konta, do którego napisał klient.",
      screen: { title: "HDInbox", rows: [
        { kind: "menu", label: "Support" },
        { kind: "menu", label: "Support 2", focus: true },
      ] } },
  ],
}
