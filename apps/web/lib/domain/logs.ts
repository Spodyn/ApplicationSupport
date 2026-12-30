/** Audit Logs and App Logs (DEC-LOG-VIEWS-001). */
export type LogKind = "audit" | "app"

export interface LogChange {
  field: string
  before?: string
  after?: string
  /** A password or key: only the fact of the change is known. */
  hidden: boolean
}

export interface LogEntry {
  id: string
  occurredAt: string
  actorType: "USER" | "ADMIN" | "SYSTEM" | "PROVIDER"
  actorEmail?: string
  actorName?: string
  action: string
  subject?: string
  caseId?: string
  caseReference?: string
  failed: boolean
  errorCode?: string
  httpStatus?: number
  correlationId?: string
  changes: LogChange[]
  /** Short technical facts: the route of a refused request, the address of a sign-in. */
  details: string[]
}

export interface LogFilters {
  /** Calendar days in UTC, like the times in the list. */
  from: string
  to: string
  person: string
  action: string
  errorsOnly: boolean
  search: string
}

export interface LogPage { items: LogEntry[]; nextCursor?: string }
export interface LogOptions { actions: string[]; people: string[] }

export const emptyLogFilters: LogFilters = { from: "", to: "", person: "", action: "", errorsOnly: false, search: "" }

export const logActionLabels: Record<string, string> = {
  GENERAL_SETTINGS_UPDATED: "Zmieniono ustawienia ogólne",
  ROLE_PERMISSION_DEFAULTS_UPDATED: "Zmieniono domyślne uprawnienia",
  SLA_DISPLAY_SETTINGS_UPDATED: "Zmieniono wyświetlanie SLA",
  SLA_POLICY_UPDATED: "Zmieniono zasady SLA",
  SCHEDULE_UPDATED: "Zmieniono godziny pracy",
  SCHEDULE_EXCEPTIONS_UPDATED: "Zmieniono dni wolne i wyjątki",
  OUT_OF_OFFICE_UPDATED: "Zmieniono odpowiedź poza biurem",
  AI_SETTINGS_UPDATED: "Zmieniono ustawienia AI",
  AI_LIMIT_UPDATED: "Zmieniono miesięczny limit AI",
  MAIL_SETTINGS_UPDATED: "Zmieniono pocztę systemową",
  PLATFORM_MAIL_SETTINGS_UPDATED: "Zmieniono pocztę Superadmina",
  MAIL_NOTIFICATION_RULES_UPDATED: "Zmieniono reguły powiadomień e-mail",
  TWO_FACTOR_POLICY_UPDATED: "Zmieniono zasady logowania dwuetapowego",
  TWO_FACTOR_ENABLED: "Włączono 2FA",
  TWO_FACTOR_DISABLED: "Wyłączono 2FA",
  TWO_FACTOR_RESET: "Zresetowano 2FA",
  USER_SIGNED_IN: "Zalogowano",
  USER_SIGNED_OUT: "Wylogowano",
  USER_SIGN_IN_FAILED: "Nieudane logowanie",
  USER_CREATED: "Dodano użytkownika",
  USER_UPDATED: "Zmieniono konto użytkownika",
  USER_DEACTIVATED: "Wyłączono konto",
  USER_DELETED: "Usunięto użytkownika",
  USER_INVITATION_CREATED: "Utworzono zaproszenie",
  ["USER_PASSWORD_RESET_CREATED"]: "Utworzono link do zmiany hasła",
  ["USER_PASSWORD_RESET_REQUESTED"]: "Poproszono o zmianę hasła",
  ["USER_PASSWORD_CHANGED"]: "Ustawiono nowe hasło",
  USER_PROFILE_UPDATED: "Zmieniono swój profil",
  USER_PICTURE_UPDATED: "Zmieniono zdjęcie profilowe",
  USER_PICTURE_REMOVED: "Usunięto zdjęcie profilowe",
  PERMISSIONS_UPDATED: "Zmieniono uprawnienia",
  IGNORE_WEIGHT_UPDATED: "Zmieniono wagę głosu ignorowania",
  CUSTOMER_CREATED: "Dodano klienta",
  CUSTOMER_UPDATED: "Zmieniono klienta",
  CUSTOMER_DEACTIVATED: "Wyłączono klienta",
  CUSTOMER_NOTE_UPDATED: "Zmieniono notatkę o kliencie",
  CHANNEL_CONFIGURATION_UPDATED: "Zmieniono ustawienia kanału",
  CHANNEL_DISCOVERY_CONFIGURED: "Zmieniono wykrywanie kanałów",
  CHANNEL_DISCOVERY_REQUESTED: "Uruchomiono wykrywanie kanałów",
  INTEGRATION_CREATED: "Dodano integrację",
  INTEGRATION_CONFIGURATION_UPDATED: "Zmieniono integrację",
  INTEGRATION_ENABLED: "Włączono integrację",
  INTEGRATION_DISABLED: "Wyłączono integrację",
  SENDER_MODE_CHANGED: "Zmieniono nadawcę odpowiedzi",
  SENDER_MODE_PLANNED: "Wybrano nadawcę odpowiedzi",
  SUPPORT_ACCOUNT_CONNECTED: "Połączono konto do odpowiadania",
  SUPPORT_ACCOUNT_DISCONNECTED: "Odłączono konto do odpowiadania",
  RESYNC_SETTINGS_CHANGED: "Zmieniono pobieranie brakujących wiadomości",
  RESYNC_REQUESTED: "Uruchomiono pobieranie wiadomości",
  TEAMS_CONVERSATION_MODE_UPDATED: "Zmieniono grupowanie rozmów Teams",
  TELEGRAM_MONITORING_UPDATED: "Zmieniono monitorowanie czatów",
  EMAIL_MAILBOX_CONNECTED: "Podłączono skrzynkę e-mail",
  EMAIL_MAILBOX_UPDATED: "Zmieniono skrzynkę e-mail",
  ASSIGNMENT_RULE_CREATED: "Dodano regułę przydzielania",
  ASSIGNMENT_RULE_UPDATED: "Zmieniono regułę przydzielania",
  ASSIGNMENT_RULE_DELETED: "Usunięto regułę przydzielania",
  ASSIGNMENT_RULES_REORDERED: "Zmieniono kolejność reguł",
  NOTIFICATION_DESTINATION_CREATED: "Dodano cel powiadomień",
  NOTIFICATION_DESTINATION_UPDATED: "Zmieniono cel powiadomień",
  NOTIFICATION_DESTINATION_DELETED: "Usunięto cel powiadomień",
  NOTIFICATION_RULE_CREATED: "Dodano regułę powiadomień",
  NOTIFICATION_RULE_UPDATED: "Zmieniono regułę powiadomień",
  NOTIFICATION_RULE_DELETED: "Usunięto regułę powiadomień",
  SAVED_REPLY_CREATED: "Dodano szablon odpowiedzi",
  SAVED_REPLY_UPDATED: "Zmieniono szablon odpowiedzi",
  SAVED_REPLY_ARCHIVED: "Zarchiwizowano szablon odpowiedzi",
  SAVED_REPLY_RESTORED: "Przywrócono szablon odpowiedzi",
  PLATFORM_ENVIRONMENT_CREATED: "Utworzono firmę",
  PLATFORM_ENVIRONMENT_AI_LIMIT_CHANGED: "Zmieniono limit AI firmy",
  PLATFORM_ENVIRONMENT_ARCHIVED: "Zarchiwizowano firmę",
  PLATFORM_ENVIRONMENT_RESTORED: "Przywrócono firmę",
  PLATFORM_ENVIRONMENT_DELETED: "Usunięto firmę",
  PLATFORM_ENVIRONMENT_DELETION_CODE_SENT: "Wysłano kod usunięcia firmy",
  PLATFORM_ENVIRONMENT_DELETION_REQUESTED: "Zlecono usunięcie firmy",
  PLATFORM_ENVIRONMENT_RETENTION_EXTENDED: "Przedłużono przechowywanie danych firmy",
  PLATFORM_ENVIRONMENT_START: "Uruchomiono firmę",
  PLATFORM_ENVIRONMENT_STOP: "Zatrzymano firmę",
  PLATFORM_ENVIRONMENT_UPDATE: "Zaktualizowano firmę",
  PLATFORM_ENVIRONMENT_ROLLBACK: "Przywrócono poprzednią wersję firmy",
  PLATFORM_ADMIN_INVITED: "Zaproszono administratora firmy",
  PLATFORM_ADMIN_LINK_SHOWN: "Pokazano link administratora firmy",
  TEAMS_TEAM_SELECTED: "Wybrano zespół Teams",
  TEAMS_SERVER_IDENTITY_BOUND: "Połączono tożsamość serwera Teams",
  TEAMS_PERSONAL_ACCOUNT_ADDED: "Dodano prywatne konto Teams",
  TEAMS_PERSONAL_LOGIN_STARTED: "Rozpoczęto logowanie do prywatnego Teams",
  TEAMS_ATTACHMENT_RETRY: "Ponowiono pobranie załącznika",
  TELEGRAM_BOT_CONNECTED: "Podłączono bota Telegram",
  TELEGRAM_BOT_UPDATED: "Zmieniono bota Telegram",
  NOTIFICATION_DESTINATION_TESTED: "Wysłano powiadomienie testowe",
  CASE_REOPEN_REDIRECTED: "Odpowiedź utworzyła nową sprawę",
  MESSAGE_MUTATION_UNCERTAIN: "Nie wiadomo, czy zmieniono wiadomość",
  CASE_CREATED: "Nowa sprawa",
  CASE_CLAIM: "Przejęto sprawę",
  CASE_ASSIGN: "Przydzielono sprawę",
  CASE_REASSIGN: "Przepisano sprawę",
  CASE_UNASSIGN: "Odpięto sprawę",
  CASE_IGNORE: "Zignorowano sprawę",
  CASE_RESOLVE: "Zamknięto sprawę",
  CASE_FORCE_RESOLVE: "Zamknięto sprawę administracyjnie",
  CASE_REOPEN: "Otwarto sprawę ponownie",
  CASE_REPLY_SENDER: "Odpisano",
  CASE_REPLY_WAITING: "Sprawa czeka na klienta",
  CASE_CUSTOMER_REPLY: "Klient odpowiedział",
  MESSAGE_SENT: "Wiadomość wysłana",
  MESSAGE_DELIVERY_FAILED: "Nie wysłano wiadomości",
  MESSAGE_DELIVERY_RETRY: "Wysyłka zostanie ponowiona",
  MESSAGE_REACTION_ADDED: "Dodano reakcję",
  MESSAGE_REACTION_REMOVED: "Usunięto reakcję",
  MESSAGE_MUTATION_REQUESTED: "Zlecono zmianę wiadomości",
  MESSAGE_MUTATION_FAILED: "Nie zmieniono wiadomości",
  SUPPORT_MESSAGE_EDITED: "Zmieniono wysłaną wiadomość",
  SUPPORT_MESSAGE_DELETED: "Usunięto wysłaną wiadomość",
  CUSTOMER_MESSAGE_EDITED: "Klient zmienił wiadomość",
  CUSTOMER_MESSAGE_DELETED: "Klient usunął wiadomość",
  REQUEST_FAILED: "Błąd lub odmowa",
}

export const logFieldLabels: Record<string, string> = {
  organizationName: "nazwa",
  "general.organizationName": "nazwa",
  "general.interfaceLanguage": "język",
  "general.compactMode": "tryb zwarty",
  name: "nazwa",
  fullName: "imię i nazwisko",
  displayName: "nazwa",
  email: "e-mail",
  role: "rola",
  active: "aktywne",
  enabled: "włączone",
  permissions: "uprawnienia",
  validFrom: "ważne od",
  validUntil: "ważne do",
  twoFactorPolicy: "2FA",
  host: "serwer",
  port: "port",
  security: "szyfrowanie",
  username: "login",
  ["password"]: "hasło",
  ["passwordConfigured"]: "zapisane hasło",
  fromAddress: "adres nadawcy",
  fromName: "nazwa nadawcy",
  replyTo: "adres do odpowiedzi",
  timezone: "strefa czasowa",
  intervals: "godziny",
  exceptions: "wyjątki",
  template: "treść",
  customer: "klient",
  ignored: "nie monitoruj",
  mode: "nadawca",
  workspaceName: "obszar roboczy",
  topics: "tagi",
  tagOnClose: "tagowanie zamkniętych spraw",
  monthlyLimitCents: "miesięczny limit AI (centy)",
  aiEnabled: "AI",
  translationEnabled: "tłumaczenie",
  translationMonthlyLimit: "miesięczny limit tłumaczeń",
  firstResponseMinutes: "pierwsza odpowiedź (min)",
  nextResponseMinutes: "kolejna odpowiedź (min)",
  customerWaitingMinutes: "czekanie na klienta (min)",
  pauseWaiting: "pauza przy czekaniu",
  rules: "reguły",
}

/** Codes without a label still read as words. */
export const logActionLabel = (action: string) =>
  logActionLabels[action] ?? action.charAt(0) + action.slice(1).toLowerCase().replaceAll("_", " ")

export const logTime = (value: string) => `${new Date(value).toISOString().slice(0, 19).replace("T", " ")} UTC`

export const LOG_EXPORT_LIMIT = 10_000
