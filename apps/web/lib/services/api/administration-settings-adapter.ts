import type { IntegrationResyncView as ApiResyncView, IntegrationResyncSettings as ApiResyncSettings,
  ApiTeamsConversationConfigurationServiceSetting as ApiTeamsConversationSetting,
  ApiConnectionOnboardingControllerView as ApiOnboarding,
  ApiConnectionOnboardingControllerRuntimeView as ApiRuntimeSetup } from "@usi/api-client/generated"
import { createApiClient } from "@usi/api-client/generated"
import { translate as t } from "@/lib/i18n/catalog"
import type {
  AdministrationSettings,
  ChannelGroupingStrategy,
  ManagedChannel,
  ManagedCustomer,
  ManagedIntegration,
  NotificationDestination,
  NotificationDelivery,
  NotificationType,
  ScheduleException,
  WorkScheduleSettings,
} from "@/lib/domain/administration"
import type { Channel } from "@/lib/domain/shared"
import type { AdministrationSettingsRepository } from "@/lib/services/administration"
import { mapApiChannel } from "./channel-adapter"
import { browserApiTransport } from "./http-transport"

type ApiProvider = "SLACK" | "TEAMS" | "TELEGRAM" | "EMAIL" | "WHATSAPP" | "DISCORD" | "TEAMS_PERSONAL"

type ApiIntegration = {
  id: string
  provider: ApiProvider
  displayName: string
  status: "CONFIGURING" | "ENABLED" | "DISABLED"
  health: "UNKNOWN" | "HEALTHY" | "DEGRADED" | "UNAVAILABLE"
  workspaceExternalId?: string | null
  workspaceName?: string | null
  secretConfigured: boolean
  lastEventAt?: string | null
  lastErrorCode?: string | null
}

type ApiIntegrationTest = {
  integration: ApiIntegration
  outcome: "SUCCESS" | "TIMEOUT" | "UNAUTHORIZED" | "UNAVAILABLE"
  errorCode?: string | null
}

type ApiCustomer = {
  id: string
  name: string
  externalRef?: string | null
  active: boolean
}

type ApiChannelRecord = {
  id: string
  integrationId: string
  provider: ApiProvider
  externalChannelId: string
  name: string
  customerId?: string | null
  customerName?: string | null
  ignored: boolean
  groupingStrategy: ChannelGroupingStrategy
  active: boolean
  lastMessageAt?: string | null
  telegramChatType?: string | null
}

export type ApiBusinessHoursInterval = {
  dayOfWeek: number
  start: string
  end: string
}

export type ApiBusinessHoursSchedule = {
  id: string
  timezone: string
  active: boolean
  intervals: ApiBusinessHoursInterval[]
  exceptions?: {
    date: string
    type: "CLOSED" | "OPEN" | "OVERRIDE"
    start?: string | null
    end?: string | null
    note?: string | null
  }[]
  updatedBy: string
  updatedAt: string
}

type ApiNotificationDestination = {
  id: string
  name: string
  provider: ApiProvider
  integrationId: string
  targetRef: string
  enabled: boolean
  secretConfigured: boolean
  configConfigured: boolean
  version: number
  createdAt: string
  updatedAt: string
}

type ApiNotificationRule = {
  id: string
  destinationId: string
  name: string
  enabled: boolean
  eventTypes: string[]
  severityFilters: string[]
  version: number
  createdAt: string
  updatedAt: string
}

type ApiNotificationDelivery = NotificationDelivery & {
  lastErrorCode?: string | null
  terminalReason?: string | null
  sentAt?: string | null
}

type ApiOutOfOfficePolicy = {
  enabled: boolean
  template: string
  sendOncePerClosure: boolean
  version: number
  updatedAt: string
  updatedBy: string
}

type ApiOutOfOfficePreview = {
  message: string
  nextOpening?: string | null
  timezone: string
}

type ApiSlaPolicy = {
  id: string
  name: string
  firstResponseMinutes: number
  nextResponseMinutes?: number
  customerWaitingMinutes?: number
  unclaimedWarningMinutes: number
  unclaimedBreachMinutes: number
  inProgressWarningMinutes: number
  inProgressBreachMinutes: number
  pauseWaiting: boolean
  version: number
  updatedAt: string
}

type ApiOrganizationSettings = {
  general: AdministrationSettings["general"]
  rolePermissions: AdministrationSettings["rolePermissions"]
  warningBeforeDeadlineMinutes: number
  businessHoursOnly: boolean
  twoFactorPolicy: AdministrationSettings["twoFactorPolicy"]
  administratorTwoFactorRequired?: boolean
}

const scheduleDays = [
  { dayOfWeek: 1, key: "mon", label: "Poniedziałek" },
  { dayOfWeek: 2, key: "tue", label: "Wtorek" },
  { dayOfWeek: 3, key: "wed", label: "Środa" },
  { dayOfWeek: 4, key: "thu", label: "Czwartek" },
  { dayOfWeek: 5, key: "fri", label: "Piątek" },
  { dayOfWeek: 6, key: "sat", label: "Sobota" },
  { dayOfWeek: 7, key: "sun", label: "Niedziela" },
] as const

const supportedNotificationTypes = new Set<NotificationType>([
  "unclaimed_too_long",
  "in_progress_too_long",
  "sla_warning",
  "sla_breached",
  "integration_disconnected",
])

const notificationDestinationVersions = new Map<string, number>()
let outOfOfficeVersion: number | undefined
let slaPolicyVersion: number | undefined

function mapChannel(channel: ApiChannelRecord): ManagedChannel {
  return {
    id: channel.id,
    integrationId: channel.integrationId,
    platform: mapApiChannel(channel.provider),
    externalChannelId: channel.externalChannelId,
    channelName: channel.name,
    customerId: channel.customerId ?? undefined,
    customer: channel.customerName ?? "Nie przypisano",
    ignored: channel.ignored,
    groupingStrategy: channel.groupingStrategy,
    active: channel.active,
    lastMessageAt: channel.lastMessageAt ?? undefined,
    telegramChatType: channel.telegramChatType ?? undefined,
  }
}

function mapIntegration(integration: ApiIntegration): ManagedIntegration {
  return {
    id: integration.id,
    platform: mapApiChannel(integration.provider),
    displayName: integration.displayName,
    status: integration.status.toLowerCase() as ManagedIntegration["status"],
    workspace: integration.workspaceName ?? integration.workspaceExternalId ?? "",
    workspaceId: integration.workspaceExternalId ?? "",
    hasSecretReference: integration["secretConfigured"],
    lastEventAt: integration.lastEventAt ?? undefined,
    lastErrorCode: integration.lastErrorCode ?? undefined,
    health: integration.health.toLowerCase() as ManagedIntegration["health"],
  }
}

function mapCustomer(customer: ApiCustomer): ManagedCustomer {
  return {
    id: customer.id,
    name: customer.name,
    externalRef: customer.externalRef ?? undefined,
    active: customer.active,
  }
}

function apiProvider(channel: Channel): ApiProvider {
  if (channel === "slack") return "SLACK"
  if (channel === "teams") return "TEAMS"
  if (channel === "email") return "EMAIL"
  if (channel === "whatsapp") return "WHATSAPP"
  if (channel === "discord") return "DISCORD"
  if (channel === "teams_personal") return "TEAMS_PERSONAL"
  return "TELEGRAM"
}

function wallClock(value: string): string {
  return value.slice(0, 5)
}

function coalesceAdjacentIntervals(intervals: ApiBusinessHoursInterval[]) {
  const result: ApiBusinessHoursInterval[] = []
  for (const interval of [...intervals].sort((left, right) => left.start.localeCompare(right.start))) {
    const normalized = { ...interval, start: wallClock(interval.start), end: wallClock(interval.end) }
    const previous = result.at(-1)
    if (previous?.end === normalized.start) {
      previous.end = normalized.end
    } else {
      result.push(normalized)
    }
  }
  return result
}

export function mapApiBusinessHours(
  schedule: ApiBusinessHoursSchedule,
  exceptions: ScheduleException[] = (schedule.exceptions ?? []).map((item) => ({
    id: item.date,
    date: item.date,
    nameIsDefault: item.note == null,
    name: item.note ?? (item.type === "CLOSED" ? "Dzień wolny" : "Wyjątek godzin pracy"),
    closed: item.type === "CLOSED",
    start: item.start?.slice(0, 5) ?? undefined,
    end: item.end?.slice(0, 5) ?? undefined,
  })),
): WorkScheduleSettings {
  const days = scheduleDays.map(({ dayOfWeek, key, label }) => {
    const intervals = coalesceAdjacentIntervals(
      schedule.intervals.filter((interval) => interval.dayOfWeek === dayOfWeek),
    )
    if (intervals.length > 2) {
      throw new Error(
        t("{{value0}}: bieżący edytor obsługuje maksymalnie dwa rozłączne przedziały czasu.", { value0: t(label) }),
      )
    }
    if (intervals.length === 0) {
      return {
        key,
        label,
        enabled: false,
        start: "09:00",
        end: "17:00",
        breakEnabled: false,
        breakStart: "12:00",
        breakEnd: "13:00",
      }
    }

    const first = intervals[0]
    const second = intervals[1]
    return {
      key,
      label,
      enabled: true,
      start: first.start,
      end: second?.end ?? first.end,
      breakEnabled: Boolean(second),
      breakStart: second ? first.end : "12:00",
      breakEnd: second ? second.start : "13:00",
    }
  })

  return {
    timezone: schedule.timezone,
    days,
    exceptions: structuredClone(exceptions),
  }
}

export function mapWorkScheduleToApiIntervals(
  schedule: WorkScheduleSettings,
): ApiBusinessHoursInterval[] {
  return schedule.days.flatMap((day, index) => {
    if (!day.enabled) return []
    const dayOfWeek = index + 1
    if (!day.breakEnabled) {
      return [{ dayOfWeek, start: day.start, end: day.end }]
    }
    return [
      { dayOfWeek, start: day.start, end: day.breakStart },
      { dayOfWeek, start: day.breakEnd, end: day.end },
    ]
  })
}

async function listChannels(): Promise<ManagedChannel[]> {
  const channels = await browserApiTransport.request<ApiChannelRecord[]>({
    method: "GET",
    path: "/api/v1/admin/channels",
  })
  return channels.map(mapChannel)
}

async function listIntegrations(): Promise<ManagedIntegration[]> {
  const integrations = await browserApiTransport.request<ApiIntegration[]>({
    method: "GET",
    path: "/api/v1/admin/integrations",
  })
  return Promise.all(integrations.map(async (integration) => {
    const mapped = mapIntegration(integration)
    // Only Slack and Teams have bot onboarding; mailboxes, WhatsApp numbers and Discord servers have their own endpoints.
    if (integration.provider !== "SLACK" && integration.provider !== "TEAMS") return mapped
    const setup = await browserApiTransport.request<ApiOnboarding>({ method: "GET", path: `/api/v1/admin/integrations/${encodeURIComponent(integration.id)}/onboarding` })
    return { ...mapped, automaticDiscovery: setup.automaticDiscovery, callbackUrl: setup.callbackUrl, connectionState: setup.state,
      botConfigured: setup.botConfigured, teamId: setup.teamId ?? undefined, defaultCustomerId: setup.defaultCustomerId ?? undefined,
      lastDiscoveredAt: setup.lastDiscoveredAt ?? undefined, discoveryErrorCode: setup.errorCode ?? undefined, discoveredChannels: setup.discoveredChannels }
  }))
}

async function listCustomers(): Promise<ManagedCustomer[]> {
  const customers = await browserApiTransport.request<ApiCustomer[]>({
    method: "GET",
    path: "/api/v1/admin/customers",
  })
  return customers.map(mapCustomer)
}

async function getBusinessHours(): Promise<ApiBusinessHoursSchedule> {
  return browserApiTransport.request<ApiBusinessHoursSchedule>({
    method: "GET",
    path: "/api/v1/admin/business-hours",
  })
}

async function saveBusinessHours(
  schedule: WorkScheduleSettings,
): Promise<ApiBusinessHoursSchedule> {
  return browserApiTransport.request<ApiBusinessHoursSchedule>({
    method: "PUT",
    path: "/api/v1/admin/business-hours",
    body: {
      timezone: schedule.timezone,
      intervals: mapWorkScheduleToApiIntervals(schedule),
    },
  })
}

async function saveBusinessHoursExceptions(schedule: WorkScheduleSettings) {
  return browserApiTransport.request<ApiBusinessHoursSchedule>({
    method: "PUT",
    path: "/api/v1/admin/business-hours/exceptions",
    body: schedule.exceptions.map((item) => ({
      date: item.date,
      type: item.closed ? "CLOSED" : "OVERRIDE",
      start: item.closed ? null : item.start,
      end: item.closed ? null : item.end,
      note: item.nameIsDefault ? null : item.name,
    })),
  })
}

async function getOrganizationSettings() {
  return browserApiTransport.request<ApiOrganizationSettings>({ method: "GET", path: "/api/v1/admin/settings" })
}

async function getOutOfOffice(): Promise<ApiOutOfOfficePolicy> {
  return browserApiTransport.request<ApiOutOfOfficePolicy>({
    method: "GET",
    path: "/api/v1/admin/out-of-office",
  })
}

async function getOutOfOfficePreview(): Promise<ApiOutOfOfficePreview> {
  return browserApiTransport.request<ApiOutOfOfficePreview>({
    method: "GET",
    path: "/api/v1/admin/out-of-office/preview?customerName=Joanna",
  })
}

async function saveOutOfOffice(
  policy: NonNullable<AdministrationSettings["outOfOffice"]>,
): Promise<ApiOutOfOfficePolicy> {
  if (outOfOfficeVersion === undefined) {
    outOfOfficeVersion = (await getOutOfOffice()).version
  }
  const saved = await browserApiTransport.request<ApiOutOfOfficePolicy>({
    method: "PUT",
    path: "/api/v1/admin/out-of-office",
    body: {
      enabled: policy.enabled,
      template: policy.template,
      sendOncePerClosure: policy.sendOncePerClosure,
      version: outOfOfficeVersion,
    },
  })
  outOfOfficeVersion = saved.version
  return saved
}

async function getSlaPolicy(): Promise<ApiSlaPolicy> {
  return browserApiTransport.request<ApiSlaPolicy>({ method: "GET", path: "/api/v1/admin/sla-policy" })
}

async function saveSlaPolicy(settings: NonNullable<AdministrationSettings["sla"]>): Promise<ApiSlaPolicy> {
  if (slaPolicyVersion === undefined) slaPolicyVersion = (await getSlaPolicy()).version
  const current = await getSlaPolicy()
  const saved = await browserApiTransport.request<ApiSlaPolicy>({
    method: "PUT", path: "/api/v1/admin/sla-policy", body: {
      name: current.name,
      firstResponseMinutes: settings.firstResponseMinutes,
      nextResponseMinutes: settings.nextResponseMinutes,
      customerWaitingMinutes: settings.customerWaitingMinutes,
      unclaimedWarningMinutes: settings.unclaimedReminderMinutes,
      unclaimedBreachMinutes: Math.max(settings.unclaimedReminderMinutes, current.unclaimedBreachMinutes),
      inProgressWarningMinutes: settings.inProgressReminderMinutes,
      inProgressBreachMinutes: Math.max(settings.inProgressReminderMinutes, settings.repeatedBreachMinutes),
      pauseWaiting: settings.pauseWhileWaiting,
      version: slaPolicyVersion,
    },
  })
  slaPolicyVersion = saved.version
  return saved
}

async function readNotificationConfiguration() {
  const [destinations, rules] = await Promise.all([
    browserApiTransport.request<ApiNotificationDestination[]>({
      method: "GET",
      path: "/api/v1/admin/notifications/destinations",
    }),
    browserApiTransport.request<ApiNotificationRule[]>({
      method: "GET",
      path: "/api/v1/admin/notifications/rules",
    }),
  ])
  notificationDestinationVersions.clear()
  for (const destination of destinations) {
    notificationDestinationVersions.set(destination.id, destination.version)
  }
  return { destinations, rules }
}

function mapNotifications(
  destinations: ApiNotificationDestination[],
  rules: ApiNotificationRule[],
): NotificationDestination[] {
  return destinations.map((destination) => {
    const types = [...new Set(
      rules
        .filter((rule) => rule.destinationId === destination.id && rule.enabled)
        .flatMap((rule) => rule.eventTypes)
        .filter((type): type is NotificationType =>
          supportedNotificationTypes.has(type as NotificationType),
        ),
    )]
    return {
      id: destination.id,
      name: destination.name,
      provider: mapApiChannel(destination.provider),
      integrationId: destination.integrationId,
      channelName: destination.targetRef,
      types,
      enabled: destination.enabled,
    }
  })
}

async function listNotifications(): Promise<NotificationDestination[]> {
  const configuration = await readNotificationConfiguration()
  return mapNotifications(configuration.destinations, configuration.rules)
}

async function listNotificationDeliveries(): Promise<NotificationDelivery[]> {
  const deliveries = await browserApiTransport.request<ApiNotificationDelivery[]>({
    method: "GET", path: "/api/v1/admin/notifications/deliveries",
  })
  return deliveries.map((item) => ({
    ...item,
    lastErrorCode: item.lastErrorCode ?? undefined,
    terminalReason: item.terminalReason ?? undefined,
    sentAt: item.sentAt ?? undefined,
  }))
}

function destinationBody(item: NotificationDestination) {
  return {
    name: item.name,
    provider: apiProvider(item.provider),
    integrationId: item.integrationId,
    targetRef: item.channelName,
    enabled: item.enabled,
  }
}

async function saveNotifications(
  desired: NotificationDestination[],
): Promise<NotificationDestination[]> {
  const current = await readNotificationConfiguration()
  const currentById = new Map(current.destinations.map((item) => [item.id, item]))
  const desiredExistingIds = new Set(
    desired.filter((item) => currentById.has(item.id)).map((item) => item.id),
  )

  for (const destination of current.destinations) {
    if (!desiredExistingIds.has(destination.id)) {
      await browserApiTransport.request<void>({
        method: "DELETE",
        path: `/api/v1/admin/notifications/destinations/${encodeURIComponent(destination.id)}?version=${destination.version}`,
      })
    }
  }

  for (const item of desired) {
    const existing = currentById.get(item.id)
    let savedDestination: ApiNotificationDestination
    if (existing) {
      savedDestination = await browserApiTransport.request<ApiNotificationDestination>({
        method: "PUT",
        path: `/api/v1/admin/notifications/destinations/${encodeURIComponent(existing.id)}`,
        body: { version: existing.version, destination: destinationBody(item) },
      })
    } else {
      savedDestination = await browserApiTransport.request<ApiNotificationDestination>({
        method: "POST",
        path: "/api/v1/admin/notifications/destinations",
        body: destinationBody(item),
      })
    }

    const existingRules = current.rules.filter(
      (rule) => rule.destinationId === existing?.id,
    )
    if (existingRules.length > 1) {
      throw new Error(
        t("Ten cel ma wiele zaawansowanych reguł i nie może być edytowany w uproszczonym widoku Settings."),
      )
    }
    const existingRule = existingRules[0]
    const ruleBody = {
      destinationId: savedDestination.id,
      name: existingRule?.name ?? "Settings routing",
      enabled: existingRule?.enabled ?? true,
      eventTypes: item.types,
      severityFilters: existingRule?.severityFilters ?? [],
    }
    if (existingRule) {
      await browserApiTransport.request<ApiNotificationRule>({
        method: "PUT",
        path: `/api/v1/admin/notifications/rules/${encodeURIComponent(existingRule.id)}`,
        body: { version: existingRule.version, rule: ruleBody },
      })
    } else {
      await browserApiTransport.request<ApiNotificationRule>({
        method: "POST",
        path: "/api/v1/admin/notifications/rules",
        body: ruleBody,
      })
    }
  }

  return listNotifications()
}


function mapResyncSettings(value: ApiResyncSettings): import("@/lib/domain/administration").IntegrationResyncSettings {
  return { enabled: value.enabled, automatic: value.automatic, intervalMinutes: value.intervalMinutes,
    lookbackMinutes: value.lookbackMinutes, lastRunAt: value.lastRunAt, nextRunAt: value.nextRunAt }
}
function mapResyncView(value: ApiResyncView): import("@/lib/domain/administration").IntegrationResyncView {
  return { settings: mapResyncSettings(value.settings), runs: value.runs.map((run) => ({ id: run.id, source: run.source,
    from: run.from, until: run.until, createdAt: run.createdAt, channels: run.channels.map((channel) => ({
      channelId: channel.channelId, channelName: channel.channelName, status: channel.status, scanned: channel.scanned,
      added: channel.added, pending: channel.pending, errorCode: channel.errorCode,
    })) })) }
}

export const apiAdministrationSettingsRepository: AdministrationSettingsRepository = {
  async setTeamsConversationMode(input) {
    const path = input.channelId ? `/api/v1/admin/channels/${encodeURIComponent(input.channelId)}/teams-conversation-mode`
      : `/api/v1/admin/integrations/${encodeURIComponent(input.integrationId ?? "")}/teams-conversation-mode`
    await browserApiTransport.request({ method: "PUT", path, body: input.channelId ? {selection: input.mode, revision: input.revision} : {mode: input.mode, revision: input.revision} })
  },
  async getProviderSetup() {
    const values = await browserApiTransport.request<ApiRuntimeSetup[]>({ method: "GET", path: "/api/v1/admin/integrations/setup" })
    return values.filter((v) => v.provider === "SLACK" || v.provider === "TEAMS").map((v) => ({ platform: v.provider!.toLowerCase() as "slack" | "teams", callbackUrl: v.callbackUrl ?? "", botConfigured: v.botConfigured, clientId: v.clientId,
      packageUrl: v.provider === "TEAMS" && v.botConfigured ? "/api/v1/admin/integrations/teams/package" : undefined }))
  },
  async getSlackInstallation() {
    const view = await createApiClient(browserApiTransport).apiSlackInstallationControllerManifest()
    return { manifest: view.manifest ?? "", createAppUrl: view.createAppUrl ?? "", redirectUrl: view.redirectUrl ?? "", eventsUrl: view.eventsUrl ?? "", oauthReady: view.oauthReady }
  },
  async startSlackOAuth() {
    const view = await createApiClient(browserApiTransport).apiSlackInstallationControllerStart()
    if (!view.authorizeUrl?.startsWith("https://slack.com/")) throw new Error("Unexpected Slack authorize URL.")
    return view.authorizeUrl
  },
  async setAutomaticDiscovery(id, automatic) { await browserApiTransport.request({ method: "PUT", path: `/api/v1/admin/integrations/${encodeURIComponent(id)}/onboarding`, body: { automaticDiscovery: automatic } }) },
  async getResync(id) { return mapResyncView(await browserApiTransport.request<ApiResyncView>({ method: "GET", path: `/api/v1/admin/integrations/${encodeURIComponent(id)}/resync` })) },
  async saveResync(id, settings) { return mapResyncSettings(await browserApiTransport.request<ApiResyncSettings>({ method: "PUT", path: `/api/v1/admin/integrations/${encodeURIComponent(id)}/resync`, body: settings })) },
  async startResync(id, mode, from) { return browserApiTransport.request({ method: "POST", path: `/api/v1/admin/integrations/${encodeURIComponent(id)}/resync`, body: { mode, from } }) },
  async get(permissions) {
    const may = <T, F>(permission: string, load: () => Promise<T>, otherwise: F): Promise<T | F> =>
      permissions.includes(permission) ? load() : Promise.resolve(otherwise)
    const [organization, integrations, customers, channels, businessHours, notifications, notificationDeliveries, outOfOffice, outOfOfficePreview, sla] = await Promise.all([
      getOrganizationSettings(),
      may("manage_integrations", listIntegrations, []),
      may("manage_integrations", listCustomers, []),
      may("manage_integrations", listChannels, []),
      may("manage_schedule", getBusinessHours, undefined),
      may("manage_notifications", listNotifications, []),
      may("manage_notifications", listNotificationDeliveries, []),
      may("manage_schedule", getOutOfOffice, undefined),
      may("manage_schedule", getOutOfOfficePreview, undefined),
      may("manage_sla", getSlaPolicy, undefined),
    ])
    if (integrations.some((integration) => integration.platform === "teams")) {
      const modes = await browserApiTransport.request<ApiTeamsConversationSetting[]>({ method: "GET", path: "/api/v1/admin/teams-conversation-settings" })
      for (const mode of modes) {
        const integration = integrations.find((entry) => entry.id === mode.integrationId)
        if (integration) { integration.conversationMode = mode.defaultMode; integration.conversationRevision = mode.revision }
        for (const setting of mode.channels) {
          const channel = channels.find((entry) => entry.id === setting.channelId)
          if (channel) { channel.conversationSelection = setting.selection; channel.effectiveConversationMode = setting.effectiveMode; channel.conversationRevision = mode.revision }
        }
      }
    }
    return {
      general: organization.general,
      rolePermissions: organization.rolePermissions,
      integrations,
      customers,
      twoFactorPolicy: organization.twoFactorPolicy,
      administratorTwoFactorRequired: organization.administratorTwoFactorRequired ?? false,
      schedule: businessHours && mapApiBusinessHours(businessHours),
      channels,
      notifications,
      notificationDeliveries,
      outOfOffice: outOfOffice && {
        enabled: outOfOffice.enabled,
        template: outOfOffice.template,
        sendOncePerClosure: outOfOffice.sendOncePerClosure,
        previewMessage: outOfOfficePreview?.message,
      },
      sla: sla && {
        firstResponseMinutes: sla.firstResponseMinutes,
        nextResponseMinutes: sla.nextResponseMinutes ?? 30,
        customerWaitingMinutes: sla.customerWaitingMinutes ?? 1440,
        unclaimedReminderMinutes: sla.unclaimedWarningMinutes,
        inProgressReminderMinutes: sla.inProgressWarningMinutes,
        warningBeforeDeadlineMinutes: organization.warningBeforeDeadlineMinutes,
        repeatedBreachMinutes: sla.inProgressBreachMinutes,
        businessHoursOnly: organization.businessHoursOnly,
        pauseWhileWaiting: sla.pauseWaiting,
      },
    }
  },

  async saveSection<K extends keyof AdministrationSettings>(
    key: K,
    value: AdministrationSettings[K],
  ) {
    if (key === "schedule") {
      const schedule = value as WorkScheduleSettings
      await saveBusinessHours(schedule)
      return mapApiBusinessHours(await saveBusinessHoursExceptions(schedule)) as AdministrationSettings[K]
    }
    if (key === "notifications") {
      return (await saveNotifications(value as NotificationDestination[])) as AdministrationSettings[K]
    }
    if (key === "outOfOffice") {
      const saved = await saveOutOfOffice(value as NonNullable<AdministrationSettings["outOfOffice"]>)
      return {
        enabled: saved.enabled,
        template: saved.template,
        sendOncePerClosure: saved.sendOncePerClosure,
      } as AdministrationSettings[K]
    }
    if (key === "sla") {
      const saved = await saveSlaPolicy(value as NonNullable<AdministrationSettings["sla"]>)
      const existing = value as NonNullable<AdministrationSettings["sla"]>
      await browserApiTransport.request<ApiOrganizationSettings>({
        method: "PUT", path: "/api/v1/admin/settings/sla-display", body: {
          warningBeforeDeadlineMinutes: existing.warningBeforeDeadlineMinutes,
          businessHoursOnly: existing.businessHoursOnly,
        },
      })
      return { ...existing, firstResponseMinutes: saved.firstResponseMinutes,
        nextResponseMinutes: saved.nextResponseMinutes ?? existing.nextResponseMinutes,
        customerWaitingMinutes: saved.customerWaitingMinutes ?? existing.customerWaitingMinutes,
        unclaimedReminderMinutes: saved.unclaimedWarningMinutes,
        inProgressReminderMinutes: saved.inProgressWarningMinutes,
        repeatedBreachMinutes: saved.inProgressBreachMinutes,
        pauseWhileWaiting: saved.pauseWaiting } as AdministrationSettings[K]
    }
    if (key === "general") {
      const saved = await browserApiTransport.request<ApiOrganizationSettings>({
        method: "PUT", path: "/api/v1/admin/settings/general", body: value,
      })
      return saved.general as AdministrationSettings[K]
    }
    if (key === "twoFactorPolicy") {
      const saved = await browserApiTransport.request<ApiOrganizationSettings>({
        method: "PUT", path: "/api/v1/admin/settings/two-factor-policy", body: { policy: value },
      })
      return saved.twoFactorPolicy as AdministrationSettings[K]
    }
    if (key === "rolePermissions") {
      const roles = value as AdministrationSettings["rolePermissions"]
      const saved = await browserApiTransport.request<ApiOrganizationSettings>({
        method: "PUT", path: "/api/v1/admin/settings/role-permissions", body: {
          adminPermissions: roles.find((item) => item.role === "ADMIN")?.permissions ?? [],
        },
      })
      return saved.rolePermissions as AdministrationSettings[K]
    }
    throw new Error(t("Sekcja {{value0}} nie obsługuje bezpośredniego zapisu.", { value0: String(key) }))
  },

  async telegramAccountAvailable() {
    return createApiClient(browserApiTransport).getTelegramAccountAvailability()
  },

  async provisionTelegramCredentials(apiId, apiHash) {
    await createApiClient(browserApiTransport).provisionTelegramApplicationCredentials({ body: { apiId, apiHash } })
  },

  async createTelegramAccount() {
    const account = await createApiClient(browserApiTransport).createTelegramAccount()
    if (!account.id || !account.provider || !account.status || !account.health || !account.displayName) {
      throw new Error(t("Integracja Telegrama jest niedostępna."))
    }
    return mapIntegration({
      ...account,
      id: account.id,
      provider: account.provider,
      status: account.status,
      health: account.health,
      displayName: account.displayName,
    })
  },

  async telegramAccountState(id) {
    return createApiClient(browserApiTransport).getTelegramAccountState({ integrationId: id })
  },

  async authorizeTelegramAccount(id, action, value) {
    await createApiClient(browserApiTransport).advanceTelegramAuthorization({ integrationId: id, body: { action, value } })
  },

  async discoverTelegramAccount(id) {
    await createApiClient(browserApiTransport).discoverTelegramAccountChats({ integrationId: id })
  },

  async configureTelegramAutomaticDiscovery(id, enabled) {
    await createApiClient(browserApiTransport).configureTelegramAutomaticDiscovery({ integrationId: id, body: { enabled } })
  },

  async disconnectTelegramAccount(id) {
    await createApiClient(browserApiTransport).disconnectTelegramAccount({ integrationId: id })
  },

  async configureIntegration(input) {
    const provider = input.platform === "teams" ? "teams" : "slack"
    const body = provider === "teams"
      ? { displayName: input.displayName, team: input.team ?? input.workspaceId, defaultCustomerId: input.defaultCustomerId, automaticDiscovery: input.automaticDiscovery ?? true, application: input.application }
      : { displayName: input.displayName, workspaceExternalId: input.workspaceId, workspaceName: input.workspaceName || input.displayName, secretRef: input.secretRef || undefined, automaticDiscovery: input.automaticDiscovery ?? true }
    const integration = await browserApiTransport.request<ApiIntegration>({ method: input.id ? "PUT" : "POST",
      path: input.id ? `/api/v1/admin/integrations/${encodeURIComponent(input.id)}/${provider}` : `/api/v1/admin/integrations/${provider}`, body })
    return mapIntegration(integration)
  },

  async setIntegrationStatus(id, status) {
    const integration = await browserApiTransport.request<ApiIntegration>({
      method: "PATCH",
      path: `/api/v1/admin/integrations/${encodeURIComponent(id)}/status`,
      body: { status: status.toUpperCase() },
    })
    return mapIntegration(integration)
  },

  async testIntegration(id) {
    const result = await browserApiTransport.request<ApiIntegrationTest>({
      method: "POST",
      path: `/api/v1/admin/integrations/${encodeURIComponent(id)}/test`,
    })
    if (result.outcome !== "SUCCESS") {
      throw new Error(result.errorCode ?? t("Test połączenia nie powiódł się."))
    }
    return mapIntegration(result.integration)
  },

  async discoverChannels(id) {
    await browserApiTransport.request({ method: "POST", path: `/api/v1/admin/integrations/${encodeURIComponent(id)}/onboarding/discover` })
    return (await browserApiTransport.request<ApiChannelRecord[]>({ method: "GET", path: "/api/v1/admin/channels" })).filter((channel) => channel.integrationId === id).map(mapChannel)
  },

  async retryTeamsAttachments(id) {
    const result = await browserApiTransport.request<{ scheduled: number }>({
      method: "POST", path: `/api/v1/admin/integrations/${encodeURIComponent(id)}/teams/attachments/retry`,
    })
    return result.scheduled
  },

  async listCustomers() {
    return (await listCustomers()).filter((customer) => customer.active).map(({ id, name }) => ({ id, name }))
  },

  async setTelegramMonitoring(integrationId, channelIds, monitored) {
    const { updatedCount } = await createApiClient(browserApiTransport).updateTelegramMonitoring({
      body: { integrationId, channelIds, monitored },
    })
    return updatedCount
  },

  async configureChannel(id, customerId, ignored, groupingStrategy) {
    const strategy = customerId && !groupingStrategy
      ? (await browserApiTransport.request<ApiChannelRecord[]>({ method: "GET", path: "/api/v1/admin/channels" })).find((channel) => channel.id === id)?.groupingStrategy
      : groupingStrategy
    await browserApiTransport.request<ApiChannelRecord>({
      method: "PATCH",
      path: `/api/v1/admin/channels/${encodeURIComponent(id)}`,
      body: customerId
        ? { ignored, customerId, groupingStrategy: strategy }
        : { ignored, clearCustomer: true },
    })
  },

  async saveCustomer(input, id) {
    const customer = await browserApiTransport.request<ApiCustomer>({
      method: id ? "PUT" : "POST",
      path: id
        ? `/api/v1/admin/customers/${encodeURIComponent(id)}`
        : "/api/v1/admin/customers",
      body: { name: input.name, externalRef: input.externalRef ?? null },
    })
    return mapCustomer(customer)
  },

  async deactivateCustomer(id) {
    const customer = await browserApiTransport.request<ApiCustomer>({
      method: "POST",
      path: `/api/v1/admin/customers/${encodeURIComponent(id)}/deactivate`,
    })
    return mapCustomer(customer)
  },

  async toggleNotification(id, enabled) {
    let version = notificationDestinationVersions.get(id)
    if (version === undefined) {
      await readNotificationConfiguration()
      version = notificationDestinationVersions.get(id)
    }
    if (version === undefined) throw new Error(t("Nie znaleziono celu powiadomień."))
    const saved = await browserApiTransport.request<ApiNotificationDestination>({
      method: "PATCH",
      path: `/api/v1/admin/notifications/destinations/${encodeURIComponent(id)}/enabled`,
      body: { version, enabled },
    })
    notificationDestinationVersions.set(id, saved.version)
  },

  async replayNotificationDelivery(id) {
    await browserApiTransport.request<void>({
      method: "POST", path: `/api/v1/admin/notifications/deliveries/${encodeURIComponent(id)}/replay`,
    })
  },

  async testNotification(id) {
    const result = await browserApiTransport.request<{ sent?: boolean; errorCode?: string | null }>({
      method: "POST", path: `/api/v1/admin/notifications/destinations/${encodeURIComponent(id)}/test`,
    })
    return { sent: result?.sent === true, errorCode: result?.errorCode ?? undefined }
  },

  async customerUsage() {
    const rows = await browserApiTransport.request<Array<{ customerId?: string; channelCount?: number; openCaseCount?: number }>>({
      method: "GET", path: "/api/v1/admin/customers/usage",
    })
    return (rows ?? []).flatMap((row) => row.customerId
      ? [{ customerId: row.customerId, channelCount: Number(row.channelCount ?? 0), openCaseCount: Number(row.openCaseCount ?? 0) }] : [])
  },
}
