/** DEC-PLATFORM-001: the owner's console. One environment is one company's separate HDInbox installation. */
export const PLATFORM_OPERATOR = "platform_operator"
/** The owner has not turned on two-factor sign-in yet, so the console stays closed. */
export const PLATFORM_OPERATOR_SETUP = "platform_operator_setup"

export type EnvironmentCommand = "START" | "STOP" | "UPDATE" | "ROLLBACK" | "BACKUP"

export interface EnvironmentJob {
  kind: string
  status: string
  step?: string
  errorCode?: string
}

export interface EnvironmentAdmin {
  email: string
  fullName: string
  invitedAt?: string
  linkReady: boolean
}

export interface PlatformEnvironment {
  id: string
  slug: string
  name: string
  url: string
  state: string
  healthy?: boolean
  release?: string
  previousRelease?: string
  activeUsers?: number
  connectedProviders?: number
  lastBackupAt?: string
  createdAt: string
  job?: EnvironmentJob
  admins: EnvironmentAdmin[]
  /** Removed companies stay restorable until their data is deleted (DEC-COMPANY-DELETION-001). */
  archivedAt?: string
  deleteAt?: string
  /** True for the first 30 days, when an early deletion needs the code sent by e-mail. */
  deletionNeedsEmailCode?: boolean
  /** DEC-AI-LIMIT-001: monthly limit in cents and the cost the company last reported, in millionths of a dollar. */
  aiLimitCents?: number
  aiCostMicroUsd?: number
  /** DEC-SHARED-MAIL-001: a company without its own mail server sends through the superadmin's. */
  sharedMail?: boolean
}

export interface PlatformOverview {
  agentOnline: boolean
  /** Newest first. */
  releases: string[]
  environments: PlatformEnvironment[]
  /** False while system mail is not configured, so the deletion code cannot be sent. */
  deletionCodeAvailable: boolean
}

export interface EnvironmentInput {
  name: string
  slug: string
  adminEmail: string
  adminName: string
}

/** Whole days left, counting the last one: something deleted in two hours has 1 day left. */
export const daysLeft = (deleteAt: string, now: number) => Math.max(0, Math.ceil((Date.parse(deleteAt) - now) / 86_400_000))

export const jobActive = (job?: EnvironmentJob) => job?.status === "QUEUED" || job?.status === "RUNNING"

export function updateAvailable(environment: PlatformEnvironment, releases: string[]) {
  return environment.state === "RUNNING" && releases.length > 0 && environment.release !== releases[0]
}

const letters: Record<string, string> = { ł: "l", Ł: "l", ß: "ss" }
/** Proposes an address from a company name: "Łódź Meble Sp. z o.o." → "lodz-meble-sp-z-o-o". */
export function suggestSlug(name: string) {
  return name.replace(/[łŁß]/g, (letter) => letters[letter]).normalize("NFD").replace(/[\u0300-\u036f]/g, "").toLowerCase()
    .replace(/[^a-z0-9]+/g, "-").replace(/^[^a-z]+/, "").slice(0, 31).replace(/-+$/, "")
}

export const jobLabels: Record<string, string> = {
  CREATE: "Zakładanie środowiska",
  START: "Uruchamianie",
  STOP: "Zatrzymywanie",
  UPDATE: "Aktualizacja",
  ROLLBACK: "Powrót do poprzedniej wersji",
  BACKUP: "Kopia zapasowa",
  INVITE_ADMIN: "Zapraszanie administratora",
  DELETE: "Usuwanie danych",
  ENTER: "Otwieranie firmy",
}

export const stepLabels: Record<string, string> = {
  PREPARING: "przygotowuję pliki i hasła",
  STARTING_SERVICES: "uruchamiam bazę i usługi",
  BACKING_UP: "robię kopię zapasową",
  VERIFYING_BACKUP: "sprawdzam, czy kopię da się odtworzyć",
  STARTING_VERSION: "uruchamiam nową wersję w tle",
  CHECKING_VERSION: "sprawdzam nową wersję",
  SWITCHING: "przełączam ruch",
  STOPPING_PREVIOUS: "zamykam poprzednią wersję",
  RESTORING_PREVIOUS: "wracam do poprzedniej wersji",
  STOPPING: "zatrzymuję usługi",
  INVITING: "tworzę zaproszenie",
  OPENING: "przygotowuję wejście",
  DELETING: "usuwam bazę, pliki i kopie zapasowe",
}

export const jobErrorLabels: Record<string, string> = {
  VERSION_UNHEALTHY: "Nowa wersja nie przeszła sprawdzenia. Klienci dalej pracują na poprzedniej.",
  VERSION_MISSING: "Na serwerze nie ma plików tej wersji.",
  BACKUP_FAILED: "Nie udało się zrobić sprawdzonej kopii, więc nic nie zmieniono.",
  SERVICES_FAILED: "Nie udało się uruchomić bazy albo usług środowiska.",
  INVITATION_REJECTED: "Środowisko odrzuciło zaproszenie. Sprawdź, czy ten adres nie ma już konta.",
  ENTRY_REJECTED: "Firma nie przyjęła wejścia. Zaktualizuj ją do najnowszej wersji i spróbuj ponownie.",
  DELETE_FAILED: "Nie udało się usunąć wszystkich danych. Można spróbować ponownie.",
  ENVIRONMENT_RUNNING: "Firma jeszcze działa. Najpierw musi się zatrzymać.",
  ENVIRONMENT_NOT_RUNNING: "Środowisko nie działa. Uruchom je i spróbuj ponownie.",
}
export const jobErrorText = (code?: string) => jobErrorLabels[code ?? ""] ?? "Operacja się nie powiodła. Szczegóły są w dzienniku programu na serwerze."
