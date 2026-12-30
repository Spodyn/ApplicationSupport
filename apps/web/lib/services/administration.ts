import { translate as t } from "@/lib/i18n/catalog"
import type {
  AdministrationPermission,
  AdministrationRole,
  AdministrationSettings,
  AdministrationUser,
  AdministrationUserInput,
  IntegrationConfigurationInput,
  ManagedChannel,
  ManagedCustomer,
  ManagedIntegration,
  ChannelGroupingStrategy,
} from "@/lib/domain/administration"
import {
  administrationPermissionLabels,
  hasAdministrationPermission,
} from "@/lib/domain/administration"
import { mockCurrentUser } from "@/mocks/users"
import {
  mockAdministrationSettings,
  mockAdministrationUsers,
} from "@/mocks/administration"

export interface AdministrationUserQuery {
  search?: string
  role?: AdministrationRole
  active?: boolean
}

export interface AdministrationUserRepository {
  /** False until the real create/edit/deactivate/delete commands are implemented. */
  supportsMutations?: boolean
  list(query?: AdministrationUserQuery): Promise<AdministrationUser[]>
  getCurrent(): Promise<AdministrationUser | undefined>
  save(input: AdministrationUserInput, id?: string): Promise<AdministrationUser>
  deactivate(id: string): Promise<AdministrationUser>
  delete(id: string): Promise<void>
  issueInvitation(id: string): Promise<CredentialActionToken>
  issuePasswordReset(id: string): Promise<CredentialActionToken>
}

export interface CredentialActionToken {
  token: string
  expiresAt: string
  /** True when the one-time link was also queued for e-mail delivery to the user. */
  emailQueued?: boolean
}

export interface AdministrationSettingsRepository {
  telegramAccountAvailable(): Promise<{ available: boolean; credentialsConfigured: boolean }>
  provisionTelegramCredentials(apiId: number, apiHash: string): Promise<void>
  createTelegramAccount(): Promise<ManagedIntegration>
  telegramAccountState(id: string): Promise<import("@/lib/domain/administration").TelegramAccountState>
  authorizeTelegramAccount(id: string, action: import("@/lib/domain/administration").TelegramAuthorizationAction, value?: string): Promise<void>
  discoverTelegramAccount(id: string): Promise<void>
  configureTelegramAutomaticDiscovery(id: string, enabled: boolean): Promise<void>
  disconnectTelegramAccount(id: string): Promise<void>
  setTeamsConversationMode(input: { integrationId?: string; channelId?: string; mode: import("@/lib/domain/administration").TeamsConversationSelection; revision: number }): Promise<void>
  getProviderSetup(): Promise<import("@/lib/domain/administration").ProviderRuntimeSetup[]>
  getSlackInstallation(): Promise<import("@/lib/domain/administration").SlackInstallation>
  /** Returns the Slack authorize URL; the browser navigates there and Slack redirects back to Settings. */
  startSlackOAuth(): Promise<string>
  setAutomaticDiscovery(id: string, automatic: boolean): Promise<void>
  getResync(id: string): Promise<import("@/lib/domain/administration").IntegrationResyncView>
  saveResync(id: string, settings: import("@/lib/domain/administration").IntegrationResyncSettings): Promise<import("@/lib/domain/administration").IntegrationResyncSettings>
  startResync(id: string, mode: "from_date" | "all_history", from?: string): Promise<{ id: string }>
  /** Reads only the sections the given permissions open. */
  get(permissions: readonly string[]): Promise<AdministrationSettings>
  saveSection<K extends keyof AdministrationSettings>(
    key: K,
    value: AdministrationSettings[K],
  ): Promise<AdministrationSettings[K]>
  configureIntegration(input: IntegrationConfigurationInput): Promise<ManagedIntegration>
  setIntegrationStatus(
    id: string,
    status: ManagedIntegration["status"],
  ): Promise<ManagedIntegration>
  testIntegration(id: string): Promise<ManagedIntegration>
  discoverChannels(id: string): Promise<ManagedChannel[]>
  retryTeamsAttachments(id: string): Promise<number>
  listCustomers(): Promise<import("@/lib/domain/administration").ManagedCustomerOption[]>
  setTelegramMonitoring(integrationId: string, channelIds: string[], monitored: boolean): Promise<number>
  configureChannel(id: string, customerId: string | undefined, ignored: boolean, groupingStrategy?: import("@/lib/domain/administration").ChannelGroupingStrategy): Promise<void>
  saveCustomer(input: Pick<ManagedCustomer, "name" | "externalRef">, id?: string): Promise<ManagedCustomer>
  deactivateCustomer(id: string): Promise<ManagedCustomer>
  toggleNotification(id: string, enabled: boolean): Promise<void>
  replayNotificationDelivery(id: string): Promise<void>
  /** Sends one synthetic test alert to a saved destination (DEC-SCREEN-REVIEW-P2-001 #46). */
  testNotification(id: string): Promise<{ sent: boolean; errorCode?: string }>
  /** Active channels and open Cases per customer for Settings → Customers (DEC-SCREEN-REVIEW-P2-001 #38). */
  customerUsage(): Promise<Array<{ customerId: string; channelCount: number; openCaseCount: number }>>
}

let usersState = structuredClone(mockAdministrationUsers)
const settingsState = structuredClone(mockAdministrationSettings)

function delay<T>(value: T, ms = 260): Promise<T> {
  return new Promise((resolve) => setTimeout(() => resolve(structuredClone(value)), ms))
}

function normalize(value: string) {
  return value.trim().toLocaleLowerCase("pl")
}

export class PermissionDeniedError extends Error {
  readonly status = 403
  readonly code = "PERMISSION_DENIED"

  constructor(permission: AdministrationPermission) {
    super(t("Brak wymaganego uprawnienia: {{value0}}.", { value0: administrationPermissionLabels[permission] }))
    this.name = "PermissionDeniedError"
  }
}

export class AdministratorRoleRequiredError extends Error {
  readonly status = 403
  readonly code = "ADMINISTRATOR_ROLE_REQUIRED"

  constructor() {
    super(t("Ta funkcja wymaga roli administratora."))
    this.name = "AdministratorRoleRequiredError"
  }
}

export function getAdministrationUserSnapshot(email: string) {
  return usersState.find((user) => normalize(user.email) === normalize(email))
}

export function getCurrentAdministrationSettingsSnapshot() {
  return settingsState
}

export function requireCurrentAdministrationPermission(
  permission: AdministrationPermission,
) {
  const current = requireCurrentAdministrator()
  if (!hasAdministrationPermission(current, permission)) {
    throw new PermissionDeniedError(permission)
  }
  return current
}

export function requireCurrentAdministrator() {
  const current = getAdministrationUserSnapshot(mockCurrentUser.email)
  const today = new Date().toISOString().slice(0, 10)
  const valid = Boolean(
    current?.active &&
      current.validFrom <= today &&
      (!current.validUntil || current.validUntil >= today),
  )
  if (!valid || !current || current.role === "USER") {
    throw new AdministratorRoleRequiredError()
  }
  return current
}

export const mockAdministrationUserRepository: AdministrationUserRepository = {
  supportsMutations: true,
  async list(query = {}) {
    requireCurrentAdministrationPermission("manage_users")
    let result = [...usersState]
    if (query.search) {
      const search = normalize(query.search)
      result = result.filter(
        (user) =>
          normalize(user.fullName).includes(search) ||
          normalize(user.email).includes(search),
      )
    }
    if (query.role) result = result.filter((user) => user.role === query.role)
    if (typeof query.active === "boolean") {
      result = result.filter((user) => user.active === query.active)
    }
    return delay(result)
  },

  async getCurrent() {
    return delay(getAdministrationUserSnapshot(mockCurrentUser.email))
  },

  async save(input, id) {
    requireCurrentAdministrationPermission("manage_users")
    if (input.role === "USER" && input.permissions.length > 0) {
      throw new Error(t("Rola USER nie może otrzymywać uprawnień administracyjnych."))
    }
    const duplicate = usersState.find(
      (user) => normalize(user.email) === normalize(input.email) && user.id !== id,
    )
    if (duplicate) throw new Error(t("Użytkownik z tym adresem e-mail już istnieje."))

    if (id) {
      const index = usersState.findIndex((user) => user.id === id)
      if (index < 0) throw new Error(t("Nie znaleziono użytkownika."))
      usersState[index] = { ...usersState[index], ...structuredClone(input) }
      return delay(usersState[index])
    }

    const created: AdministrationUser = {
      ...structuredClone(input),
      id: `adm-u-${Date.now()}`,
      presence: "offline",
      activeAssignedCases: 0,
    }
    usersState = [created, ...usersState]
    return delay(created)
  },

  async deactivate(id) {
    requireCurrentAdministrationPermission("manage_users")
    const user = usersState.find((item) => item.id === id)
    if (!user) throw new Error(t("Nie znaleziono użytkownika."))
    user.active = false
    user.presence = "offline"
    user.validUntil = new Date().toISOString().slice(0, 10)
    return delay(user)
  },

  async delete(id) {
    requireCurrentAdministrationPermission("manage_users")
    const user = usersState.find((item) => item.id === id)
    if (!user) throw new Error(t("Nie znaleziono użytkownika."))
    if (normalize(user.email) === normalize(mockCurrentUser.email)) {
      throw new Error(t("Nie możesz usunąć własnego konta."))
    }
    usersState = usersState.filter((item) => item.id !== id)
    return delay(undefined)
  },

  async issueInvitation() {
    throw new Error(t("Zaproszenia są dostępne wyłącznie przez API."))
  },

  async issuePasswordReset() {
    throw new Error(t("Reset hasła jest dostępny wyłącznie przez API."))
  },
}

const mockResync = new Map<string, import("@/lib/domain/administration").IntegrationResyncSettings>()
export const mockAdministrationSettingsRepository: AdministrationSettingsRepository = {
  async setTeamsConversationMode(input) {
    requireCurrentAdministrationPermission("manage_integrations")
    const integration = settingsState.integrations.find((i) => i.id === input.integrationId || input.channelId && settingsState.channels.find((c) => c.id === input.channelId)?.platform === i.platform)
    if (!integration || integration.platform !== "teams") throw new Error("Teams integration was not found.")
    if ((integration.conversationRevision ?? 0) !== input.revision) throw new Error(t("Ustawienia konwersacji uległy zmianie. Odśwież i spróbuj ponownie."))
    if (input.channelId) {
      const channel = settingsState.channels.find((c) => c.id === input.channelId)
      if (!channel) throw new Error("Teams channel was not found.")
      channel.conversationSelection = input.mode
    } else if (input.mode !== "INHERIT") integration.conversationMode = input.mode
    integration.conversationRevision = input.revision + 1
    for (const channel of settingsState.channels.filter((c) => c.platform === "teams")) {
      channel.effectiveConversationMode = channel.conversationSelection && channel.conversationSelection !== "INHERIT" ? channel.conversationSelection : integration.conversationMode ?? "THREAD_BASED"
      channel.conversationRevision = integration.conversationRevision
    }
  },
  async getProviderSetup() { return ["slack", "teams"].map((platform) => ({ platform: platform as "slack" | "teams", callbackUrl: `https://example.invalid/api/v1/${platform === "slack" ? "providers/slack/events" : "provider-callbacks/teams"}`, botConfigured: false })) },
  async getSlackInstallation() {
    requireCurrentAdministrationPermission("manage_integrations")
    const manifest = JSON.stringify({ display_information: { name: "HDInbox" } }, null, 2)
    return { manifest, createAppUrl: `https://api.slack.com/apps?new_app=1&manifest_json=${encodeURIComponent(manifest)}`,
      redirectUrl: "https://example.invalid/api/v1/admin/integrations/slack/oauth/callback", eventsUrl: "https://example.invalid/api/v1/providers/slack/events", oauthReady: false }
  },
  async startSlackOAuth() { throw new Error(t("Instalacja przez Slack OAuth jest dostępna wyłącznie przez API.")) },
  async setAutomaticDiscovery(id, automatic) { requireCurrentAdministrationPermission("manage_integrations"); const integration = settingsState.integrations.find((i) => i.id === id); if (integration) integration.automaticDiscovery = automatic },
  async getResync(id) { return { settings: mockResync.get(id) ?? { enabled: false, automatic: false, intervalMinutes: 30, lookbackMinutes: 2880 }, runs: [] } },
  async saveResync(id, settings) { requireCurrentAdministrationPermission("manage_integrations"); mockResync.set(id, settings); return settings },
  async startResync() { throw new Error(t("Resync jest dostępny wyłącznie przez API.")) },
  async get() {
    requireCurrentAdministrator()
    return delay(settingsState)
  },

  async saveSection(key, value) {
    const permissionBySection: Partial<
      Record<keyof AdministrationSettings, AdministrationPermission>
    > = {
      sla: "manage_sla",
      schedule: "manage_schedule",
      outOfOffice: "manage_schedule",
      integrations: "manage_integrations",
      channels: "manage_integrations",
      notifications: "manage_notifications",
      rolePermissions: "manage_users",
      twoFactorPolicy: "manage_users",
    }
    const requiredPermission = permissionBySection[key]
    if (requiredPermission) {
      requireCurrentAdministrationPermission(requiredPermission)
    } else {
      requireCurrentAdministrator()
    }
    settingsState[key] = structuredClone(value) as never
    return delay(settingsState[key])
  },

  async telegramAccountAvailable() { return { available: false, credentialsConfigured: false } },
  async provisionTelegramCredentials() { throw new Error(t("Integracja Telegrama jest niedostępna.")) },
  async createTelegramAccount() { throw new Error(t("Integracja Telegrama jest niedostępna.")) },
  async telegramAccountState() { throw new Error(t("Integracja Telegrama jest niedostępna.")) },
  async authorizeTelegramAccount() { throw new Error(t("Integracja Telegrama jest niedostępna.")) },
  async discoverTelegramAccount() { throw new Error(t("Integracja Telegrama jest niedostępna.")) },
  async configureTelegramAutomaticDiscovery() { throw new Error(t("Integracja Telegrama jest niedostępna.")) },
  async disconnectTelegramAccount() { throw new Error(t("Integracja Telegrama jest niedostępna.")) },

  async configureIntegration(input) {
    requireCurrentAdministrationPermission("manage_integrations")
    const integration = input.id
      ? settingsState.integrations.find((item) => item.id === input.id)
      : undefined
    const configured: ManagedIntegration = integration ?? {
      id: `int-${Date.now()}`,
      platform: input.platform,
      displayName: input.displayName,
      status: "configuring",
      workspace: input.workspaceName,
      workspaceId: input.workspaceId,
      hasSecretReference: true,
      health: "unknown",
    }
    configured.teamId = input.team
    configured.defaultCustomerId = input.defaultCustomerId
    configured.automaticDiscovery = input.automaticDiscovery ?? true
    configured.displayName = input.displayName
    configured.workspace = input.workspaceName
    configured.workspaceId = input.workspaceId
    configured.hasSecretReference = true
    configured.status = "configuring"
    configured.health = "unknown"
    if (!integration) settingsState.integrations.push(configured)
    return delay(configured)
  },

  async setIntegrationStatus(id, status) {
    requireCurrentAdministrationPermission("manage_integrations")
    const integration = settingsState.integrations.find((item) => item.id === id)
    if (!integration) throw new Error(t("Nie znaleziono integracji."))
    integration.status = status
    return delay(integration)
  },

  async testIntegration(id) {
    requireCurrentAdministrationPermission("manage_integrations")
    const integration = settingsState.integrations.find((item) => item.id === id)
    if (!integration) throw new Error(t("Nie znaleziono integracji."))
    if (integration.status === "disabled") {
      throw new Error(t("Najpierw włącz integrację."))
    }
    if (integration.status === "configuring") {
      throw new Error(t("Najpierw dokończ konfigurację integracji."))
    }
    integration.health = "healthy"
    integration.lastEventAt = new Date().toISOString()
    return delay(integration, 600)
  },

  async retryTeamsAttachments() { return 0 },
  async discoverChannels() {
    requireCurrentAdministrationPermission("manage_integrations")
    return delay(settingsState.channels)
  },

  async listCustomers() {
    requireCurrentAdministrationPermission("manage_integrations")
    return delay(settingsState.customers.filter((customer) => customer.active).map(({ id, name }) => ({ id, name })))
  },

  async setTelegramMonitoring(integrationId, channelIds, monitored) {
    requireCurrentAdministrationPermission("manage_integrations")
    const selected = settingsState.channels.filter((channel) =>
      channel.platform === "telegram" && channel.integrationId === integrationId && channelIds.includes(channel.id))
    if (selected.length !== channelIds.length) throw new Error(t("Nie znaleziono kanału."))
    const changed = selected.filter((channel) => channel.ignored === monitored)
    for (const channel of changed) channel.ignored = !monitored
    return delay(changed.length)
  },

  async configureChannel(id, customerId, ignored, groupingStrategy) {
    requireCurrentAdministrationPermission("manage_integrations")
    const channel = settingsState.channels.find((item) => item.id === id)
    if (!channel) throw new Error(t("Nie znaleziono kanału."))
    const customer = settingsState.customers.find((item) => item.id === customerId)
    channel.customerId = customer?.id
    channel.customer = customer?.name ?? t("Nie przypisano")
    channel.ignored = ignored
    if (groupingStrategy) channel.groupingStrategy = groupingStrategy
    return delay(undefined)
  },

  async saveCustomer(input, id) {
    requireCurrentAdministrationPermission("manage_integrations")
    const existing = id ? settingsState.customers.find((item) => item.id === id) : undefined
    const customer = existing ?? { id: `customer-${Date.now()}`, name: "", active: true }
    customer.name = input.name
    customer.externalRef = input.externalRef
    if (!existing) settingsState.customers.push(customer)
    return delay(customer)
  },

  async deactivateCustomer(id) {
    requireCurrentAdministrationPermission("manage_integrations")
    const customer = settingsState.customers.find((item) => item.id === id)
    if (!customer) throw new Error(t("Nie znaleziono klienta."))
    customer.active = false
    return delay(customer)
  },

  async toggleNotification(id, enabled) {
    requireCurrentAdministrationPermission("manage_notifications")
    const destination = settingsState.notifications.find((item) => item.id === id)
    if (!destination) throw new Error(t("Nie znaleziono celu powiadomień."))
    destination.enabled = enabled
    return delay(undefined)
  },

  async replayNotificationDelivery() {
    throw new Error(t("Ponowienie dostawy jest dostępne wyłącznie przez API."))
  },

  async testNotification() {
    return delay({ sent: true })
  },

  async customerUsage() {
    return delay(settingsState.customers.map((customer) => ({
      customerId: customer.id,
      channelCount: settingsState.channels.filter((channel) => channel.customerId === customer.id && channel.active).length,
      openCaseCount: 0,
    })))
  },
}
