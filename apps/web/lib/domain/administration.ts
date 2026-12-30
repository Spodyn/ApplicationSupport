import type { TwoFactorPolicy } from "./two-factor"
import type { Channel, UserPresence } from "./shared"

/** DEC-ROLES-001. */
export const administrationRoles = ["USER", "CUSTOM", "ADMIN", "SUPERADMIN"] as const

export type AdministrationRole = (typeof administrationRoles)[number]

export const administrationPermissions = [
  "manage_users",
  "manage_integrations",
  "manage_sla",
  "manage_schedule",
  "manage_notifications",
  "view_global_statistics",
  "reassign_cases",
  "force_resolve",
  "view_audit",
] as const

export type AdministrationPermission = (typeof administrationPermissions)[number]

export interface AdministrationUser {
  id: string
  fullName: string
  email: string
  role: AdministrationRole
  active: boolean
  presence: UserPresence
  validFrom: string
  validUntil?: string
  activeAssignedCases: number
  lastLoginAt?: string
  jobTitle?: string
  pictureUrl?: string
  permissions: AdministrationPermission[]
}

export type AdministrationUserInput = Omit<
  AdministrationUser,
  "id" | "presence" | "activeAssignedCases" | "lastLoginAt"
> & {
  /** The signed-in superadmin's own code; needed only when the superadmin role is given or taken away. */
  twoFactorCode?: string
}

export interface GeneralSettings {
  organizationName: string
  interfaceLanguage: "pl"
  compactMode: boolean
}

export interface SlaSettings {
  firstResponseMinutes: number
  nextResponseMinutes: number
  customerWaitingMinutes: number
  unclaimedReminderMinutes: number
  inProgressReminderMinutes: number
  warningBeforeDeadlineMinutes: number
  repeatedBreachMinutes: number
  businessHoursOnly: boolean
  pauseWhileWaiting: boolean
}

export interface WorkDay {
  key: "mon" | "tue" | "wed" | "thu" | "fri" | "sat" | "sun"
  label: string
  enabled: boolean
  start: string
  end: string
  breakEnabled: boolean
  breakStart: string
  breakEnd: string
}

export interface ScheduleException {
  nameIsDefault?: boolean
  id: string
  date: string
  name: string
  closed: boolean
  start?: string
  end?: string
}

export interface WorkScheduleSettings {
  timezone: string
  days: WorkDay[]
  exceptions: ScheduleException[]
}

export interface OutOfOfficeSettings {
  enabled: boolean
  template: string
  sendOncePerClosure: boolean
  previewMessage?: string
}

export type IntegrationStatus = "configuring" | "enabled" | "disabled"
export type IntegrationHealth = "unknown" | "healthy" | "degraded" | "unavailable"
export type TeamsConversationMode = "THREAD_BASED" | "CHANNEL_BASED"
export type TeamsConversationSelection = TeamsConversationMode | "INHERIT"

export type TelegramAuthorizationAction = "qr" | "phone" | "code" | "password" | "email" | "email-code" | "resend" | "restart"

export interface TelegramAccountState {
  state: string
  connected: boolean
  qrUrl: string | null
  automaticDiscovery: boolean
  discovering: boolean
  discoveredAt: string | null
  authorizing?: boolean
  authorizationIssue?: string | null
  accountName?: string | null
  codeDelivery?: string | null
  resendInSeconds?: number | null
}

export interface ManagedIntegration {
  conversationMode?: TeamsConversationMode
  conversationRevision?: number
  automaticDiscovery?: boolean
  callbackUrl?: string
  connectionState?: string
  botConfigured?: boolean
  teamId?: string
  defaultCustomerId?: string
  lastDiscoveredAt?: string
  discoveryErrorCode?: string
  discoveredChannels?: number
  id: string
  platform: Channel
  displayName: string
  status: IntegrationStatus
  workspace: string
  workspaceId: string
  hasSecretReference: boolean
  canEnable?: boolean
  lastEventAt?: string
  lastErrorCode?: string
  health: IntegrationHealth
}

/** One Telegram account per connection; the first one keeps the original identifier. */
export const isTelegramAccount = (integration: Pick<ManagedIntegration, "workspaceId">) => /^tdlib-account(:|$)/.test(integration.workspaceId)

export type ChannelGroupingStrategy =
  | "SLACK_ROOT_THREAD"
  | "TEAMS_ROOT_REPLIES"
  | "TELEGRAM_TOPIC"
  | "TELEGRAM_CHAT_ACTIVE_CASE"

export interface ManagedCustomerOption {
  id: string
  name: string
}

export interface ManagedChannel {
  integrationId?: string
  telegramChatType?: string
  conversationSelection?: TeamsConversationSelection
  effectiveConversationMode?: TeamsConversationMode
  conversationRevision?: number
  id: string
  platform: Channel
  externalChannelId: string
  channelName: string
  customerId?: string
  customer: string
  ignored: boolean
  groupingStrategy: ChannelGroupingStrategy
  active: boolean
  lastMessageAt?: string
}

export interface ManagedCustomer {
  id: string
  name: string
  externalRef?: string
  active: boolean
}

export interface IntegrationConfigurationInput {
  /** Own Microsoft application of this Teams connection; the secret never returns. */
  application?: { clientId: string; tenantId: string; clientSecret: string }
  team?: string
  defaultCustomerId?: string
  automaticDiscovery?: boolean
  id?: string
  platform: Channel
  displayName: string
  workspaceId: string
  workspaceName: string
  secretRef: string
}

export type NotificationType =
  | "unclaimed_too_long"
  | "in_progress_too_long"
  | "sla_warning"
  | "sla_breached"
  | "integration_disconnected"

export interface NotificationDestination {
  id: string
  name: string
  provider: Channel
  integrationId: string
  channelName: string
  types: NotificationType[]
  enabled: boolean
}

export interface NotificationDelivery {
  id: string
  eventType: string
  targetRef: string
  status: "PENDING" | "PROCESSING" | "RETRY_SCHEDULED" | "SENT" | "DLQ" | "CANCELLED"
  attempts: number
  replayCount: number
  lastErrorCode?: string
  terminalReason?: string
  createdAt: string
  sentAt?: string
}

export interface RolePermissions {
  role: AdministrationRole
  permissions: AdministrationPermission[]
}

export interface AdministrationSettings {
  general: GeneralSettings
  /** Absent when the account may not manage this section. */
  sla?: SlaSettings
  schedule?: WorkScheduleSettings
  outOfOffice?: OutOfOfficeSettings
  integrations: ManagedIntegration[]
  customers: ManagedCustomer[]
  channels: ManagedChannel[]
  notifications: NotificationDestination[]
  notificationDeliveries?: NotificationDelivery[]
  rolePermissions: RolePermissions[]
  twoFactorPolicy: TwoFactorPolicy
  /** Administrators always need the second step, so this part of the policy cannot be switched off. */
  administratorTwoFactorRequired?: boolean
}

export const administrationPermissionLabels: Record<AdministrationPermission, string> = {
  manage_users: "Zarządzanie użytkownikami",
  manage_integrations: "Zarządzanie integracjami i kanałami",
  manage_sla: "Konfiguracja SLA",
  manage_schedule: "Konfiguracja godzin pracy i poza biurem",
  manage_notifications: "Zarządzanie powiadomieniami",
  view_global_statistics: "Statystyki globalne",
  reassign_cases: "Przepisywanie i odpinanie spraw",
  force_resolve: "Administracyjne rozwiązanie sprawy",
  view_audit: "Podgląd logów",
}

export const allAdministrationPermissions: readonly AdministrationPermission[] =
  administrationPermissions

/** A custom account gets single permissions, never the one that manages people. */
export const customRolePermissions: readonly AdministrationPermission[] =
  administrationPermissions.filter((permission) => permission !== "manage_users")

export const administrationRoleLabels: Record<AdministrationRole, string> = {
  USER: "Użytkownik",
  CUSTOM: "Niestandardowy",
  ADMIN: "Administrator",
  SUPERADMIN: "Superadmin",
}

export const administrationRoleDescriptions: Record<AdministrationRole, string> = {
  USER: "Pracuje na sprawach, widzi tylko własne statystyki i zarządza tylko swoim kontem.",
  CUSTOM: "Robi to samo co Użytkownik oraz to, co zaznaczysz poniżej.",
  ADMIN: "Zarządza wszystkim w tej firmie, także kontami innych osób. Musi mieć logowanie dwuetapowe.",
  SUPERADMIN: "Ma dostęp do wszystkiego i zarządza wszystkimi firmami. Musi mieć logowanie dwuetapowe.",
}

export const isAdministratorRole = (role: AdministrationRole) => role === "ADMIN" || role === "SUPERADMIN"

export function hasAdministrationPermission(
  principal: Pick<AdministrationUser, "role" | "permissions"> | undefined,
  permission: AdministrationPermission,
) {
  return Boolean(principal && principal.role !== "USER" && principal.permissions.includes(permission))
}

export interface IntegrationResyncSettings {
  enabled: boolean
  automatic: boolean
  intervalMinutes: number
  lookbackMinutes: number
  lastRunAt?: string | null
  nextRunAt?: string | null
}
export interface IntegrationResyncView {
  settings: IntegrationResyncSettings
  runs: Array<{
    id: string
    source: "manual" | "automatic"
    from?: string | null
    until: string
    createdAt: string
    channels: Array<{ channelId: string; channelName: string; status: string; scanned: number; added: number; pending: number; errorCode?: string | null }>
  }>
}

/** Generated Slack app manifest and OAuth readiness; contains only public URLs and scopes. */
export interface SlackInstallation {
  manifest: string
  createAppUrl: string
  redirectUrl: string
  eventsUrl: string
  /** True when the server holds the client ID and client secret needed for "Add to Slack". */
  oauthReady: boolean
}
export interface ProviderRuntimeSetup {
  platform: "slack" | "teams"
  callbackUrl: string
  botConfigured: boolean
  clientId?: string
  packageUrl?: string
}
export interface ConnectionOnboarding {
  integrationId: string
  automaticDiscovery: boolean
  state: string
  callbackUrl: string
  botConfigured: boolean
  teamId?: string | null
  defaultCustomerId?: string | null
  lastDiscoveredAt?: string | null
  nextDiscoveryAt?: string | null
  errorCode?: string | null
  discoveredChannels: number
}
