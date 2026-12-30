"use client"

import { translate as t } from "@/lib/i18n/catalog"
import { useId } from "react"
import { queryOptions, useInfiniteQuery, useIsMutating, useMutation, useQueries, useQuery, useQueryClient } from "@tanstack/react-query"
import type { InboxMode } from "./inbox-preferences"
import { LOG_EXPORT_LIMIT, type LogEntry, type LogFilters, type LogKind } from "@/lib/domain/logs"
import type { AccountAppearance, Appearance } from "@/lib/domain/appearance"
import type { Profile, ProfileInput } from "@/lib/domain/profile"
import { useRealtimeCase } from "@/lib/realtime/realtime-context"
import { currentUserQueryKey } from "@/lib/services/current-user"
import { serviceRegistry } from "./registry"
import { collectMatchingCaseIds } from "./bulk-selection"
import { deviceEndpoint, disableDevicePush, enableDevicePush } from "./push-device"
import type { PushPreferences, PushStatus } from "@/lib/domain/push"
import type {
  InboxIgnoreInput,
  InboxListQuery,
  InboxResolveInput,
  InboxSendInput,
  InboxInternalNoteInput,
  InboxMessageMutationInput,
  InboxSnoozeInput,
} from "./inbox"
import type {
  AdministrationSettings,
  AdministrationUserInput,
  ManagedIntegration,
  IntegrationConfigurationInput,
} from "@/lib/domain/administration"
import type { AdministrationUserQuery } from "./administration"
import type { DirectSendInput } from "./direct-messages"
import type { AnalyticsFilters } from "@/lib/domain/analytics"
import type { MailNotificationRule, MailSettingsInput } from "@/lib/domain/mail"
import type { EmailMailboxInput } from "@/lib/domain/email-mailbox"
import type { DiscordServerInput, TeamsPersonalAccount, TeamsPersonalInput, TelegramBot, TelegramBotInput, WhatsAppNumberInput } from "@/lib/domain/messaging-channels"
import type { EnvironmentCommand, EnvironmentInput } from "@/lib/domain/platform"
import { jobActive } from "@/lib/domain/platform"
import type { SenderModeProvider, SenderModeValue } from "@/lib/domain/sender-mode"
import type { SavedReplyInput } from "@/lib/domain/saved-replies"
import type { RoutingCatalog, RoutingRuleInput } from "@/lib/domain/routing"
import type { AiAdminSettings, AiSettingsInput, CaseTranslations } from "@/lib/domain/ai"

export type AdministrationSectionInput = {
  [K in Exclude<keyof AdministrationSettings, "notificationDeliveries">]: {
    key: K
    value: AdministrationSettings[K]
  }
}[Exclude<keyof AdministrationSettings, "notificationDeliveries">]

/**
 * Klucze zapytań TanStack Query. Ustrukturyzowane tak, aby łatwo było je
 * unieważniać po podłączeniu prawdziwych mutacji z backendu.
 */
export const queryKeys = {
  mailSettings: ["mail", "settings"] as const,
  platformMailSettings: ["mail", "platform-settings"] as const,
  mailRules: ["mail", "rules"] as const,
  mailDeliveries: ["mail", "deliveries"] as const,
  emailMailbox: (integrationId: string) => ["email-mailbox", integrationId] as const,
  telegramBot: (integrationId: string) => ["telegram-bot", integrationId] as const,
  whatsAppNumber: (integrationId: string) => ["whatsapp-number", integrationId] as const,
  discordServer: (integrationId: string) => ["discord-server", integrationId] as const,
  teamsPersonal: (integrationId: string) => ["teams-personal", integrationId] as const,
  senderMode: (integrationId: string) => ["sender-mode", integrationId] as const,
  nextSender: (provider: SenderModeProvider) => ["next-sender", provider] as const,
  customerNote: (customerId: string) => ["customer-note", customerId] as const,
  customerHistory: (customerId: string) => ["support-inbox", "customer-history", customerId] as const,
  savedReplies: (includeArchived = false) => ["saved-replies", includeArchived ? "all" : "active"] as const,
  routingRules: () => ["routing-rules"] as const,
  awayStatus: (accountId: string) => ["away-status", accountId] as const,
  pushStatus: (accountId: string) => ["push-status", accountId] as const,
  pushDevice: (accountId: string) => ["push-device", accountId] as const,
  twoFactor: () => ["two-factor"] as const,
  platform: () => ["platform", "environments"] as const,
  aiStatus: () => ["ai", "status"] as const,
  aiSettings: () => ["ai", "settings"] as const,
  aiInsights: (caseIds: string[]) => ["ai", "insights", ...caseIds] as const,
  caseTranslations: (caseId: string) => ["ai", "translations", caseId] as const,
  directMessages: () => ["direct-messages"] as const,
  directConversations: (accountId: string) => ["direct-messages", accountId, "list"] as const,
  directConversation: (accountId: string, id: string) => ["direct-messages", accountId, "conversation", id] as const,
  directHistory: (accountId: string, id: string) => ["direct-messages", accountId, "history", id] as const,
  directRecipients: (accountId: string, search: string) => ["direct-recipients", accountId, search] as const,
  currentUser: () => ["current-user"] as const,
  inboxPreferences: (accountId: string) => ["inbox-preferences", accountId] as const,
  profile: ["user-profile"] as const,
  appearance: (accountId: string) => ["appearance-preferences", accountId] as const,
  inboxCases: (query?: InboxListQuery) => query
    ? ["support-inbox", "cases", query] as const
    : ["support-inbox", "cases"] as const,
  inboxCase: (caseId: string) => ["support-inbox", "case", caseId] as const,
  inboxMessages: (caseId: string) => ["support-inbox", "messages", caseId] as const,
  inboxActivity: (caseId: string) => ["support-inbox", "activity", caseId] as const,
  inboxAssignees: (caseId: string) => ["support-inbox", "assignees", caseId] as const,
  inboxFilterOptions: () => ["support-inbox", "filter-options"] as const,
  slaReminders: (accountId?: string) => accountId
    ? ["support-inbox", "sla-reminders", accountId] as const
    : ["support-inbox", "sla-reminders"] as const,
  administrationUsers: (query?: AdministrationUserQuery) =>
    ["administration", "users", query ?? {}] as const,
  currentAdministrationUser: () => ["administration", "current-user"] as const,
  administrationSettings: () => ["administration", "settings"] as const,
  analytics: (filters: AnalyticsFilters) => ["analytics", filters] as const,
}

export function useCurrentUser() {
  return useQuery({
    queryKey: queryKeys.currentUser(),
    queryFn: () => serviceRegistry.currentUser.get(),
  })
}

export function useInboxPreferences(accountId?: string) {
  return useQuery({
    queryKey: queryKeys.inboxPreferences(accountId ?? ""),
    queryFn: () => serviceRegistry.inboxPreferences.get(),
    enabled: Boolean(accountId),
    refetchInterval: 30_000,
  })
}

export function useSaveInboxPreferences(accountId: string) {
  const client = useQueryClient()
  return useMutation({
    mutationFn: (mode: InboxMode) => serviceRegistry.inboxPreferences.save(mode),
    onMutate: (mode) => {
      const key = queryKeys.inboxPreferences(accountId)
      void client.cancelQueries({ queryKey: key })
      const previous = client.getQueryData<InboxMode>(key)
      client.setQueryData(key, mode)
      return { previous }
    },
    onError: (_error, _mode, context) => {
      client.setQueryData(queryKeys.inboxPreferences(accountId), context?.previous)
    },
    onSuccess: (mode) => client.setQueryData(queryKeys.inboxPreferences(accountId), mode),
    onSettled: () => client.invalidateQueries({ queryKey: queryKeys.inboxPreferences(accountId) }),
  })
}

export function useProfile() {
  return useQuery({ queryKey: queryKeys.profile, queryFn: () => serviceRegistry.profile.get() })
}

/** The name and picture also show in the menu, private messages and the user list. */
export function useProfileActions() {
  const client = useQueryClient()
  const done = {
    onSuccess: (profile: Profile) => {
      client.setQueryData(queryKeys.profile, profile)
      void client.invalidateQueries({ queryKey: currentUserQueryKey })
      void client.invalidateQueries({ queryKey: ["administration", "users"] })
    },
  }
  return {
    save: useMutation({ mutationFn: (input: ProfileInput) => serviceRegistry.profile.save(input), ...done }),
    savePicture: useMutation({ mutationFn: (picture: Blob) => serviceRegistry.profile.savePicture(picture), ...done }),
    removePicture: useMutation({ mutationFn: () => serviceRegistry.profile.removePicture(), ...done }),
  }
}

export function useAppearancePreference(accountId: string) {
  return useQuery({
    queryKey: queryKeys.appearance(accountId),
    queryFn: () => serviceRegistry.appearance.get(),
    // Startup waits for this answer, so a failure falls back to the local choice at once.
    retry: false,
    refetchInterval: 60_000,
  })
}

const appearanceMutationKey = (accountId: string) => ["save-appearance", accountId] as const

export function useIsSavingAppearance(accountId: string) {
  return useIsMutating({ mutationKey: appearanceMutationKey(accountId) }) > 0
}

/** Saves run one at a time so the last choice always reaches the server last. */
export function useSaveAppearancePreference(accountId: string) {
  const client = useQueryClient()
  const key = queryKeys.appearance(accountId)
  return useMutation({
    mutationKey: appearanceMutationKey(accountId),
    scope: { id: `appearance:${accountId}` },
    mutationFn: (appearance: Appearance) => serviceRegistry.appearance.save(appearance),
    onMutate: (appearance) => {
      void client.cancelQueries({ queryKey: key })
      const previous = client.getQueryData<AccountAppearance>(key)
      client.setQueryData<AccountAppearance>(key, { ...appearance, saved: true })
      return { previous }
    },
    onError: (_error, _appearance, context) => {
      if (client.isMutating({ mutationKey: appearanceMutationKey(accountId) }) === 1) {
        client.setQueryData(key, context?.previous)
      }
    },
    onSettled: () => {
      if (client.isMutating({ mutationKey: appearanceMutationKey(accountId) }) === 1) {
        void client.invalidateQueries({ queryKey: key })
      }
    },
  })
}

export function useInboxPlatformCounts(providers: NonNullable<InboxListQuery["provider"]>[], query: InboxListQuery) {
  return useQueries({ queries: providers.map((provider) => queryOptions({
    // Same REST scope and counters as the list; one row bounds inactive-platform traffic.
    queryKey: [...queryKeys.inboxCases({ ...query, provider }), "counts"],
    queryFn: () => serviceRegistry.inbox.list(undefined, { ...query, provider }, 1),
    refetchInterval: (state) => Math.min(15_000, Math.max(2_000, state.state.data?.attentionRefreshInMs ?? 15_000)),
  })) })
}

export function useDirectConversations(accountId: string, search: string) {
  return useInfiniteQuery({
    queryKey: [...queryKeys.directConversations(accountId), search],
    queryFn: ({ pageParam }) => serviceRegistry.directMessages.conversations(search, pageParam),
    initialPageParam: undefined as string | undefined,
    getNextPageParam: (page) => page.nextCursor,
    refetchInterval: 15_000,
  })
}

/**
 * Navigation badges. Both reuse authoritative list endpoints under the existing
 * query prefixes, so realtime hints refresh them without a separate contract.
 */
export function useRailCounts(accountId: string | undefined, options: { cases: boolean }) {
  const cases = useQuery({
    queryKey: ["support-inbox", "cases", "rail", accountId],
    queryFn: () => serviceRegistry.inbox.list(undefined, { view: "active", quickView: "all", actionableQueue: true }, 1),
    enabled: Boolean(accountId) && options.cases,
    refetchInterval: 60_000,
    retry: false,
  })
  const direct = useInfiniteQuery({
    queryKey: [...queryKeys.directConversations(accountId ?? ""), ""],
    queryFn: ({ pageParam }) => serviceRegistry.directMessages.conversations("", pageParam),
    initialPageParam: undefined as string | undefined,
    getNextPageParam: (page) => page.nextCursor,
    enabled: Boolean(accountId),
    refetchInterval: 60_000,
    retry: false,
  })
  return {
    unreadCases: options.cases ? cases.data?.quickViewCounts?.unread : undefined,
    unreadDirectMessages: direct.data?.pages.reduce((total, page) =>
      total + (page.items ?? []).reduce((sum, item) => sum + item.unreadCount, 0), 0),
  }
}

export function useDirectRecipients(accountId: string, search: string, enabled: boolean) {
  return useInfiniteQuery({
    queryKey: queryKeys.directRecipients(accountId, search),
    queryFn: ({ pageParam }) => serviceRegistry.directMessages.recipients(search, pageParam),
    initialPageParam: undefined as string | undefined,
    getNextPageParam: (page) => page.nextCursor,
    enabled,
  })
}

export function useDirectConversation(accountId: string, id: string) {
  return useQuery({
    queryKey: queryKeys.directConversation(accountId, id),
    queryFn: () => serviceRegistry.directMessages.conversation(id),
    enabled: Boolean(id),
    refetchInterval: 15_000,
  })
}

export function useDirectHistory(accountId: string, id: string) {
  return useInfiniteQuery({
    queryKey: queryKeys.directHistory(accountId, id),
    queryFn: ({ pageParam }) => serviceRegistry.directMessages.messages(id, pageParam),
    initialPageParam: undefined as string | undefined,
    getNextPageParam: (page) => page.nextCursor,
    refetchInterval: 15_000,
  })
}

export function useDirectMessageActions(accountId: string) {
  const queryClient = useQueryClient()
  const service = serviceRegistry.directMessages
  const refreshSummary = (id: string) => {
    void queryClient.invalidateQueries({ queryKey: queryKeys.directConversations(accountId) })
    void queryClient.invalidateQueries({ queryKey: queryKeys.directConversation(accountId, id) })
  }
  const start = useMutation({
    mutationFn: (id: string) => service.start(id),
    onSuccess: (conversation) => {
      queryClient.setQueryData(queryKeys.directConversation(accountId, conversation.id), conversation)
      refreshSummary(conversation.id)
    },
  })
  const send = useMutation({
    mutationFn: (input: DirectSendInput) => service.send(input),
    onSuccess: (_, input) => {
      void queryClient.invalidateQueries({ queryKey: queryKeys.directHistory(accountId, input.conversationId) })
      refreshSummary(input.conversationId)
    },
  })
  const markRead = useMutation({
    mutationFn: ({ id, messageId }: { id: string; messageId: string }) => service.markRead(id, messageId),
    onSuccess: (_, { id }) => refreshSummary(id),
    retry: 1,
  })
  return { start, send, markRead }
}

export function useInboxCases(query?: InboxListQuery, enabled = true) {
  return useInfiniteQuery({
    queryKey: queryKeys.inboxCases(query),
    enabled,
    queryFn: ({ pageParam }) => serviceRegistry.inbox.list(pageParam, query),
    refetchInterval: 15_000,
    initialPageParam: undefined as string | undefined,
    getNextPageParam: (page) => page.nextCursor,
  })
}

export function useMessageReaction(caseId: string, messageId: string) {
  const client = useQueryClient()
  return useMutation({
    mutationFn: ({ emoji, active }: { emoji: string; active: boolean }) => serviceRegistry.inbox.setReaction(messageId, emoji, active),
    onSuccess: () => client.invalidateQueries({ queryKey: queryKeys.inboxMessages(caseId) }),
  })
}

export function useInboxMessageMutations(caseId: string) {
  const client = useQueryClient()
  const refresh = () => {
    void client.invalidateQueries({ queryKey: queryKeys.inboxMessages(caseId) })
    void client.invalidateQueries({ queryKey: queryKeys.inboxCases() })
    void client.invalidateQueries({ queryKey: queryKeys.inboxActivity(caseId) })
  }
  const mutate = useMutation({
    mutationFn: ({ messageId, input }: { messageId: string; input: InboxMessageMutationInput }) => serviceRegistry.inbox.mutateMessage(messageId, input),
    onSuccess: refresh,
  })
  const retry = useMutation({
    mutationFn: ({ messageId, operationId, key }: { messageId: string; operationId: string; key: string }) =>
      serviceRegistry.inbox.retryMessageMutation(messageId, operationId, key),
    onSuccess: refresh,
  })
  return { mutate, retry }
}

export function useInboxFilterOptions() {
  return useQuery({
    queryKey: queryKeys.inboxFilterOptions(),
    queryFn: () => serviceRegistry.inbox.getFilterOptions(),
    staleTime: 60_000,
  })
}

export function useSlaReminders() {
  const accountId = useCurrentUser().data?.id
  const queryClient = useQueryClient()
  const reminders = useQuery({
    queryKey: queryKeys.slaReminders(accountId),
    queryFn: () => serviceRegistry.inbox.listSlaReminders(),
    enabled: Boolean(accountId),
    refetchInterval: 15_000,
  })
  const markRead = useMutation({
    mutationFn: (deadlineId?: string) => serviceRegistry.inbox.markSlaRemindersRead(deadlineId),
    onSuccess: () => queryClient.invalidateQueries({ queryKey: queryKeys.slaReminders(accountId) }),
  })
  return { reminders, markRead }
}

export function useInboxActivity(caseId?: string) {
  return useInfiniteQuery({
    queryKey: queryKeys.inboxActivity(caseId ?? ""),
    queryFn: ({ pageParam }) => serviceRegistry.inbox.getActivity(caseId ?? "", pageParam),
    initialPageParam: undefined as string | undefined,
    getNextPageParam: (page) => page.nextCursor,
    enabled: Boolean(caseId),
  })
}

export function useInboxAssignees(caseId?: string, enabled = false) {
  return useQuery({
    queryKey: queryKeys.inboxAssignees(caseId ?? ""),
    queryFn: () => serviceRegistry.inbox.listAssignees(caseId ?? ""),
    enabled: Boolean(caseId) && enabled,
  })
}

export function useInboxCase(caseId?: string) {
  return useQuery({
    queryKey: queryKeys.inboxCase(caseId ?? ""),
    queryFn: () => serviceRegistry.inbox.getCase(caseId ?? ""),
    refetchInterval: (query) => query.state.data?.sla.operational || query.state.data?.sla.dueAt ? 15_000 : false,
    enabled: Boolean(caseId),
  })
}

export function useInboxMessages(caseId?: string) {
  useRealtimeCase(caseId)
  return useInfiniteQuery({
    queryKey: queryKeys.inboxMessages(caseId ?? ""),
    queryFn: ({ pageParam }) => serviceRegistry.inbox.getMessages(caseId ?? "", pageParam),
    initialPageParam: undefined as string | undefined,
    getNextPageParam: (page) => page.nextCursor,
    enabled: Boolean(caseId),
    refetchInterval: (query) => query.state.data?.pages[0]?.items.some(
      (message) => message.deliveryStatus === "queued" || message.deliveryStatus === "sending",
    ) ? 2_000 : false,
  })
}

export function useMarkInboxCaseRead() {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: ({ caseId, messageId }: { caseId: string; messageId: string }) =>
      serviceRegistry.inbox.markRead(caseId, messageId),
    onSuccess: () => queryClient.invalidateQueries({ queryKey: queryKeys.inboxCases() }),
  })
}

export function useInboxWorkflow(caseId?: string) {
  const queryClient = useQueryClient()
  const requireCaseId = () => {
    if (!caseId) throw new Error(t("Nie wybrano case’u."))
    return caseId
  }
  const invalidateCases = () =>
    queryClient.invalidateQueries({ queryKey: queryKeys.inboxCases() })
  const invalidateConversation = async () => {
    await Promise.all([
      invalidateCases(),
      queryClient.invalidateQueries({ queryKey: queryKeys.inboxCase(caseId ?? "") }),
      queryClient.invalidateQueries({
        queryKey: queryKeys.inboxMessages(caseId ?? ""),
      }),
      queryClient.invalidateQueries({ queryKey: queryKeys.inboxActivity(caseId ?? "") }),
    ])
  }

  const claim = useMutation({
    mutationFn: () => serviceRegistry.inbox.claim(requireCaseId()),
    onSuccess: invalidateConversation,
  })
  const ignore = useMutation({
    mutationFn: (input: InboxIgnoreInput) =>
      serviceRegistry.inbox.ignore(requireCaseId(), input),
    onSuccess: invalidateConversation,
  })
  const resolve = useMutation({
    mutationFn: (input: InboxResolveInput) =>
      serviceRegistry.inbox.resolve(requireCaseId(), input),
    onSuccess: invalidateConversation,
  })
  const snooze = useMutation({
    mutationFn: (input: InboxSnoozeInput) =>
      serviceRegistry.inbox.snooze(requireCaseId(), input),
    onSuccess: invalidateConversation,
  })
  const cancelSnooze = useMutation({
    mutationFn: () => serviceRegistry.inbox.cancelSnooze(requireCaseId()),
    onSuccess: invalidateConversation,
  })
  const assign = useMutation({
    mutationFn: ({ userId, reassign }: { userId: string; reassign: boolean }) =>
      serviceRegistry.inbox.assign(requireCaseId(), userId, reassign),
    onSuccess: invalidateConversation,
  })
  const unassign = useMutation({
    mutationFn: () => serviceRegistry.inbox.unassign(requireCaseId()),
    onSuccess: invalidateConversation,
  })
  const reopen = useMutation({
    mutationFn: (key: string) => serviceRegistry.inbox.reopen(requireCaseId(), key),
    onSuccess: invalidateConversation,
  })
  const forceResolve = useMutation({
    mutationFn: (input: InboxResolveInput) => serviceRegistry.inbox.forceResolve(requireCaseId(), input),
    onSuccess: invalidateConversation,
  })
  const addInternalNote = useMutation({
    mutationFn: (input: InboxInternalNoteInput) => serviceRegistry.inbox.addInternalNote(requireCaseId(), input),
    onSuccess: () => queryClient.invalidateQueries({ queryKey: queryKeys.inboxMessages(caseId ?? "") }),
  })
  const sendMessage = useMutation({
    mutationFn: (input: InboxSendInput) =>
      serviceRegistry.inbox.sendMessage(requireCaseId(), input),
    onSuccess: invalidateConversation,
  })
  const retryMessage = useMutation({
    mutationFn: (messageId: string) => serviceRegistry.inbox.retryMessage(messageId),
    onSuccess: invalidateConversation,
  })

  return { claim, ignore, resolve, snooze, cancelSnooze, assign, unassign, forceResolve, sendMessage, retryMessage, addInternalNote, reopen }
}

export function useMarkAllResolvedRead() {
  const queryClient = useQueryClient()
  return useMutation({
    mutationFn: (provider?: InboxListQuery["provider"]) => serviceRegistry.inbox.markAllResolvedRead(provider),
    onSuccess: () =>
      queryClient.invalidateQueries({ queryKey: queryKeys.inboxCases() }),
  })
}

export function useAdministrationUsers(query?: AdministrationUserQuery) {
  return useQuery({
    queryKey: queryKeys.administrationUsers(query),
    queryFn: () => serviceRegistry.administrationUsers.list(query),
    refetchInterval: 30_000,
  })
}

export function useCurrentAdministrationUser() {
  return useQuery({
    queryKey: queryKeys.currentAdministrationUser(),
    queryFn: () => serviceRegistry.administrationUsers.getCurrent(),
  })
}

export function useAdministrationUserActions() {
  const queryClient = useQueryClient()
  const invalidate = () =>
    Promise.all([
      queryClient.invalidateQueries({ queryKey: ["administration", "users"] }),
      queryClient.invalidateQueries({
        queryKey: queryKeys.currentAdministrationUser(),
      }),
    ])

  const save = useMutation({
    mutationFn: ({ input, id }: { input: AdministrationUserInput; id?: string }) =>
      serviceRegistry.administrationUsers.save(input, id),
    onSuccess: invalidate,
  })
  const deactivate = useMutation({
    mutationFn: (id: string) => serviceRegistry.administrationUsers.deactivate(id),
    onSuccess: invalidate,
  })
  const deleteUser = useMutation({
    mutationFn: (id: string) => serviceRegistry.administrationUsers.delete(id),
    onSuccess: invalidate,
  })
  const issueInvitation = useMutation({
    mutationFn: (id: string) => serviceRegistry.administrationUsers.issueInvitation(id),
  })
  const issuePasswordReset = useMutation({
    mutationFn: (id: string) => serviceRegistry.administrationUsers.issuePasswordReset(id),
  })
  return { save, deactivate, delete: deleteUser, issueInvitation, issuePasswordReset, supported: serviceRegistry.administrationUsers.supportsMutations !== false }
}

/** Loads only the sections these permissions open; asking for others would fail the whole page. */
export function useAdministrationSettings(permissions: readonly string[]) {
  return useQuery({
    queryKey: [...queryKeys.administrationSettings(), "sections", [...permissions].sort()],
    queryFn: () => serviceRegistry.administrationSettings.get(permissions),
    refetchInterval: 5000,
  })
}

export function useCustomerUsage() {
  return useQuery({
    queryKey: [...queryKeys.administrationSettings(), "customer-usage"],
    queryFn: () => serviceRegistry.administrationSettings.customerUsage(),
  })
}

export function useAdministrationSettingsActions() {
  const queryClient = useQueryClient()
  const invalidate = () =>
    queryClient.invalidateQueries({ queryKey: queryKeys.administrationSettings() })

  const saveSection = useMutation({
    mutationFn: (input: AdministrationSectionInput) =>
      serviceRegistry.administrationSettings.saveSection(
        input.key,
        input.value as never,
      ),
    onSuccess: invalidate,
  })
  const provisionTelegramCredentials = useMutation({
    mutationFn: ({ apiId, apiHash }: { apiId: number; apiHash: string }) =>
      serviceRegistry.administrationSettings.provisionTelegramCredentials(apiId, apiHash),
    gcTime: 0,
    onSuccess: () => queryClient.invalidateQueries({ queryKey: ["telegram-account", "availability"] }),
  })
  const createTelegramAccount = useMutation({
    mutationFn: () => serviceRegistry.administrationSettings.createTelegramAccount(),
    onSuccess: invalidate,
  })
  const configureIntegration = useMutation({
    mutationFn: (input: IntegrationConfigurationInput) =>
      serviceRegistry.administrationSettings.configureIntegration(input),
    onSuccess: invalidate,
  })
  const setIntegrationStatus = useMutation({
    mutationFn: ({ id, status }: { id: string; status: ManagedIntegration["status"] }) =>
      serviceRegistry.administrationSettings.setIntegrationStatus(id, status),
    onSuccess: invalidate,
  })
  const testIntegration = useMutation({
    mutationFn: (id: string) => serviceRegistry.administrationSettings.testIntegration(id),
    onSettled: invalidate,
  })
  const discoverChannels = useMutation({
    mutationFn: (id: string) => serviceRegistry.administrationSettings.discoverChannels(id),
    onSuccess: invalidate,
  })
  const setAutomaticDiscovery = useMutation({
    mutationFn: ({ id, automatic }: { id: string; automatic: boolean }) => serviceRegistry.administrationSettings.setAutomaticDiscovery(id, automatic),
    onSuccess: invalidate,
  })
  const retryTeamsAttachments = useMutation({
    mutationFn: (id: string) => serviceRegistry.administrationSettings.retryTeamsAttachments(id),
    onSuccess: invalidate,
  })
  const setTelegramMonitoring = useMutation({
    mutationFn: async ({ channels, monitored }: { channels: Array<{ id: string; integrationId: string }>; monitored: boolean }) => {
      const byIntegration = Map.groupBy(channels, (channel) => channel.integrationId)
      for (const [integrationId, group] of byIntegration) {
        for (let offset = 0; offset < group.length; offset += 200) {
          const channelIds = group.slice(offset, offset + 200).map(({ id }) => id)
          await serviceRegistry.administrationSettings.setTelegramMonitoring(integrationId, channelIds, monitored)
        }
      }
    },
    onSettled: invalidate,
  })
  const configureChannel = useMutation({
    mutationFn: ({ id, customerId, ignored, groupingStrategy }: { id: string; customerId?: string; ignored: boolean; groupingStrategy?: import("@/lib/domain/administration").ChannelGroupingStrategy }) =>
      serviceRegistry.administrationSettings.configureChannel(id, customerId, ignored, groupingStrategy),
    onSuccess: invalidate,
  })
  const setTeamsConversationMode = useMutation({
    mutationFn: (input: Parameters<typeof serviceRegistry.administrationSettings.setTeamsConversationMode>[0]) => serviceRegistry.administrationSettings.setTeamsConversationMode(input),
    onSuccess: invalidate,
  })
  const saveCustomer = useMutation({
    mutationFn: ({ id, name, externalRef }: { id?: string; name: string; externalRef?: string }) =>
      serviceRegistry.administrationSettings.saveCustomer({ name, externalRef }, id),
    onSuccess: invalidate,
  })
  const deactivateCustomer = useMutation({
    mutationFn: (id: string) => serviceRegistry.administrationSettings.deactivateCustomer(id),
    onSuccess: invalidate,
  })
  const toggleNotification = useMutation({
    mutationFn: ({ id, enabled }: { id: string; enabled: boolean }) =>
      serviceRegistry.administrationSettings.toggleNotification(id, enabled),
    onSuccess: invalidate,
  })
  const replayNotificationDelivery = useMutation({
    mutationFn: (id: string) => serviceRegistry.administrationSettings.replayNotificationDelivery(id),
    onSuccess: invalidate,
  })
  const testNotification = useMutation({
    mutationFn: (id: string) => serviceRegistry.administrationSettings.testNotification(id),
  })

  return {
    saveSection,
    configureIntegration,
    createTelegramAccount,
    provisionTelegramCredentials,
    setIntegrationStatus,
    testIntegration,
    discoverChannels,
    retryTeamsAttachments,
    setAutomaticDiscovery,
    configureChannel,
    setTelegramMonitoring,
    setTeamsConversationMode,
    saveCustomer,
    deactivateCustomer,
    toggleNotification,
    replayNotificationDelivery,
    testNotification,
  }
}

export function useAnalytics(filters: AnalyticsFilters) {
  return useQuery({
    queryKey: queryKeys.analytics(filters),
    queryFn: () => serviceRegistry.analytics.calculate(filters),
    placeholderData: (previous) => previous,
    refetchInterval: 5_000,
    refetchOnWindowFocus: true,
  })
}

export function useBulkInboxCases() {
  const client = useQueryClient()
  return useMutation({
    mutationFn: (input: import("./inbox").InboxBulkInput) => serviceRegistry.inbox.bulk(input),
    // A lost response can still mean committed effects; refresh on either outcome.
    onSettled: async () => {
      await Promise.all([
        client.invalidateQueries({ queryKey: ["support-inbox"] }),
        client.invalidateQueries({ queryKey: ["analytics"] }),
        client.invalidateQueries({ queryKey: ["administration", "users"] }),
      ])
    },
  })
}

export function useSelectMatchingCases() {
  return useMutation({
    mutationFn: (query: InboxListQuery) => collectMatchingCaseIds((cursor, filters) => serviceRegistry.inbox.list(cursor, filters), query),
  })
}

export function useIntegrationResync(id: string) {
  return useQuery({ queryKey: ["administration", "resync", id], queryFn: () => serviceRegistry.administrationSettings.getResync(id), refetchInterval: 5000 })
}
export function useIntegrationResyncActions(id: string) {
  const client = useQueryClient()
  const invalidate = () => client.invalidateQueries({ queryKey: ["administration", "resync", id] })
  const save = useMutation({ mutationFn: (settings: import("@/lib/domain/administration").IntegrationResyncSettings) => serviceRegistry.administrationSettings.saveResync(id, settings), onSuccess: invalidate })
  const start = useMutation({ mutationFn: (input: { mode: "from_date" | "all_history"; from?: string }) => serviceRegistry.administrationSettings.startResync(id, input.mode, input.from), onSuccess: invalidate })
  return { save, start }
}

export function useTelegramAccountAvailability() {
  return useQuery({
    queryKey: ["telegram-account", "availability"],
    queryFn: () => serviceRegistry.administrationSettings.telegramAccountAvailable(),
    retry: false,
  })
}

export function useTelegramAccount(id: string | undefined) {
  const repository = serviceRegistry.administrationSettings
  const queryClient = useQueryClient()
  const key = ["telegram-account", id]
  const refresh = () => queryClient.invalidateQueries({ queryKey: key })
  const state = useQuery({
    queryKey: key,
    queryFn: () => repository.telegramAccountState(id!),
    enabled: Boolean(id),
    refetchInterval: 2000,
    gcTime: 0,
    retry: false,
  })
  const authorize = useMutation({
    mutationFn: ({ action, value }: { action: Parameters<typeof repository.authorizeTelegramAccount>[1]; value?: string }) =>
      repository.authorizeTelegramAccount(id!, action, value),
    gcTime: 0,
    onSettled: refresh,
  })
  const discover = useMutation({
    mutationFn: () => repository.discoverTelegramAccount(id!),
    onSettled: refresh,
  })
  const disconnect = useMutation({
    mutationFn: () => repository.disconnectTelegramAccount(id!),
    onSettled: refresh,
  })
  const automatic = useMutation({
    mutationFn: (enabled: boolean) => repository.configureTelegramAutomaticDiscovery(id!, enabled),
    onSettled: refresh,
  })
  return { state, authorize, discover, disconnect, automatic }
}

export function useSlackInstallation(enabled: boolean) {
  return useQuery({ queryKey: ["administration", "slack-installation"], queryFn: () => serviceRegistry.administrationSettings.getSlackInstallation(), enabled })
}

export function useStartSlackOAuth() {
  return useMutation({ mutationFn: () => serviceRegistry.administrationSettings.startSlackOAuth() })
}

export function useCustomerNote(customerId?: string) {
  return useQuery({
    queryKey: queryKeys.customerNote(customerId ?? ""),
    queryFn: () => serviceRegistry.customerNotes.get(customerId!),
    enabled: Boolean(customerId),
  })
}

export function useSaveCustomerNote(customerId: string) {
  const client = useQueryClient()
  return useMutation({
    mutationFn: ({ note, version }: { note: string; version: number }) => serviceRegistry.customerNotes.update(customerId, note, version),
    onSuccess: (saved) => client.setQueryData(queryKeys.customerNote(customerId), saved),
    onError: () => client.invalidateQueries({ queryKey: queryKeys.customerNote(customerId) }),
  })
}

/** Most recent Cases of one customer across every channel, newest first; the server applies visibility. */
export function useCustomerHistory(customerId?: string) {
  return useQuery({
    queryKey: queryKeys.customerHistory(customerId ?? ""),
    queryFn: async () => (await serviceRegistry.inbox.list(undefined, { customerId, statusScope: "all" }, 11)).items,
    enabled: Boolean(customerId),
    staleTime: 30_000,
  })
}

export function useSavedReplies(options: { includeArchived?: boolean; enabled?: boolean } = {}) {
  return useQuery({
    queryKey: queryKeys.savedReplies(options.includeArchived),
    queryFn: () => serviceRegistry.savedReplies.list(options.includeArchived),
    enabled: options.enabled ?? true,
    staleTime: 60_000,
  })
}

export function useSavedReplyMutations() {
  const client = useQueryClient()
  const refresh = () => client.invalidateQueries({ queryKey: ["saved-replies"] })
  const save = useMutation({
    mutationFn: ({ id, input }: { id?: string; input: SavedReplyInput }) => id
      ? serviceRegistry.savedReplies.update(id, input)
      : serviceRegistry.savedReplies.create(input),
    onSuccess: refresh,
  })
  const archive = useMutation({
    mutationFn: ({ id, archived }: { id: string; archived: boolean }) => serviceRegistry.savedReplies.setArchived(id, archived),
    onSuccess: refresh,
  })
  return { save, archive }
}

/** Usage counting is best-effort: a failure never blocks the reply the agent is writing. */
export function useRecordSavedReplyUse() {
  const client = useQueryClient()
  return useMutation({
    mutationFn: (id: string) => serviceRegistry.savedReplies.recordUse(id),
    onSettled: () => client.invalidateQueries({ queryKey: ["saved-replies"] }),
  })
}

/** DEC-ROUTING-RULES-001: routing rules for administrators. */
export function useRoutingRules(enabled = true) {
  return useQuery({ queryKey: queryKeys.routingRules(), queryFn: () => serviceRegistry.routing.catalog(), enabled })
}

export function useRoutingRuleMutations() {
  const client = useQueryClient()
  const refresh = () => client.invalidateQueries({ queryKey: queryKeys.routingRules() })
  const save = useMutation({
    mutationFn: ({ id, input }: { id?: string; input: RoutingRuleInput }) => id
      ? serviceRegistry.routing.update(id, input)
      : serviceRegistry.routing.create(input),
    onSuccess: refresh,
  })
  const remove = useMutation({ mutationFn: (id: string) => serviceRegistry.routing.remove(id), onSuccess: refresh })
  const reorder = useMutation({
    mutationFn: (ids: string[]) => serviceRegistry.routing.reorder(ids),
    onMutate: async (ids) => {
      await client.cancelQueries({ queryKey: queryKeys.routingRules() })
      const previous = client.getQueryData<RoutingCatalog>(queryKeys.routingRules())
      if (previous) client.setQueryData<RoutingCatalog>(queryKeys.routingRules(), {
        ...previous,
        rules: ids.flatMap((id, position) => previous.rules.filter((rule) => rule.id === id).map((rule) => ({ ...rule, position }))),
      })
      return { previous }
    },
    onError: (_error, _ids, context) => { if (context?.previous) client.setQueryData(queryKeys.routingRules(), context.previous) },
    onSuccess: (catalog) => client.setQueryData(queryKeys.routingRules(), catalog),
  })
  return { save, remove, reorder }
}

/** The signed-in person's "away until"; round-robin routing skips them until then. */
export function useAwayStatus(accountId?: string) {
  return useQuery({
    queryKey: queryKeys.awayStatus(accountId ?? ""),
    queryFn: () => serviceRegistry.routing.getAway(),
    enabled: Boolean(accountId),
  })
}

export function useSaveAwayStatus(accountId: string) {
  const client = useQueryClient()
  return useMutation({
    mutationFn: (until?: string) => serviceRegistry.routing.setAway(until),
    onSuccess: (until) => {
      client.setQueryData(queryKeys.awayStatus(accountId), until)
      void client.invalidateQueries({ queryKey: queryKeys.routingRules() })
    },
  })
}

export function usePushStatus(accountId?: string) {
  return useQuery({
    queryKey: queryKeys.pushStatus(accountId ?? ""),
    queryFn: () => serviceRegistry.push.status(),
    enabled: Boolean(accountId),
  })
}

/** This device's push endpoint (null when it is not subscribed); the browser, not the API, knows it. */
export function usePushDevice(accountId?: string) {
  return useQuery({
    queryKey: queryKeys.pushDevice(accountId ?? ""),
    queryFn: () => deviceEndpoint(),
    enabled: Boolean(accountId),
  })
}

export function useSavePushPreferences(accountId: string) {
  const client = useQueryClient()
  return useMutation({
    mutationFn: (preferences: PushPreferences) => serviceRegistry.push.savePreferences(preferences),
    onSuccess: (preferences) => client.setQueryData<PushStatus>(queryKeys.pushStatus(accountId), (status) => status && { ...status, preferences }),
  })
}

export function usePushDeviceToggle(accountId: string) {
  const client = useQueryClient()
  return useMutation({
    mutationFn: async (input: { enable: true; publicKey: string } | { enable: false }) => input.enable
      ? enableDevicePush(serviceRegistry.push, input.publicKey)
      : disableDevicePush(serviceRegistry.push).then(() => null),
    onSuccess: (endpoint) => {
      client.setQueryData(queryKeys.pushDevice(accountId), endpoint)
      void client.invalidateQueries({ queryKey: queryKeys.pushStatus(accountId) })
    },
  })
}

/** DEC-AI-GEMINI-001 / DEC-TRANSLATION-001: what AI and translation can do right now; the server decides. */
export function useAiStatus(enabled = true) {
  return useQuery({ queryKey: queryKeys.aiStatus(), queryFn: () => serviceRegistry.ai.status(), enabled, staleTime: 60_000 })
}

export function useAiAdminSettings(enabled = true) {
  return useQuery({ queryKey: queryKeys.aiSettings(), queryFn: () => serviceRegistry.ai.adminSettings(), enabled })
}

export function useSaveAiSettings() {
  const client = useQueryClient()
  return useMutation({
    mutationFn: (input: AiSettingsInput) => serviceRegistry.ai.saveSettings(input),
    onSuccess: (settings) => {
      client.setQueryData<AiAdminSettings>(queryKeys.aiSettings(), settings)
      void client.invalidateQueries({ queryKey: queryKeys.aiStatus() })
    },
  })
}

/** DEC-AI-LIMIT-001: accepted only from the owner of the service. */
export function useSaveOwnAiLimit() {
  const client = useQueryClient()
  return useMutation({
    mutationFn: (limitCents: number) => serviceRegistry.ai.saveOwnLimit(limitCents),
    onSuccess: () => Promise.all([client.invalidateQueries({ queryKey: queryKeys.aiSettings() }), client.invalidateQueries({ queryKey: queryKeys.aiStatus() })]),
  })
}

/** Topic and urgency of the listed Cases; unclassified Cases are simply missing. */
export function useCaseInsights(caseIds: string[], enabled: boolean) {
  const ids = [...new Set(caseIds)].sort().slice(0, 200)
  return useQuery({
    queryKey: queryKeys.aiInsights(ids),
    queryFn: () => serviceRegistry.ai.insights(ids),
    // Tags appear in the background shortly after a Case is created or closed.
    refetchInterval: 60_000,
    enabled: enabled && ids.length > 0,
    staleTime: 30_000,
    placeholderData: (previous) => previous,
  })
}

/** A daily-limit answer refreshes the status so every AI button shows the limit message. */
function useAiTextMutation<T>(run: (input: T) => Promise<string>) {
  const client = useQueryClient()
  return useMutation({
    mutationFn: run,
    onError: () => void client.invalidateQueries({ queryKey: queryKeys.aiStatus() }),
  })
}

export function useAiSummary(caseId: string) {
  return useAiTextMutation<void>(() => serviceRegistry.ai.summary(caseId))
}

export function useAiReplySuggestion(caseId: string) {
  return useAiTextMutation((draft: string) => serviceRegistry.ai.replySuggestion(caseId, draft))
}

/** People that can be mentioned with "@"; read once the agent starts typing one. */
export function useMentionTargets(caseId: string | undefined, enabled: boolean) {
  return useQuery({
    queryKey: ["mention-targets", caseId ?? ""] as const,
    queryFn: () => serviceRegistry.inbox.getMentionTargets(caseId ?? ""),
    enabled: enabled && Boolean(caseId),
    staleTime: 5 * 60_000,
  })
}

export function useCaseTranslations(caseId: string | undefined, enabled: boolean) {
  return useQuery({
    queryKey: queryKeys.caseTranslations(caseId ?? ""),
    queryFn: () => serviceRegistry.ai.caseTranslations(caseId ?? ""),
    enabled: enabled && Boolean(caseId),
    staleTime: 30_000,
  })
}

export function useTranslateMessage(caseId: string) {
  const client = useQueryClient()
  return useMutation({
    mutationFn: (messageId: string) => serviceRegistry.ai.translateMessage(messageId),
    onSuccess: (translation) => client.setQueryData<CaseTranslations>(queryKeys.caseTranslations(caseId), (current) => current && {
      ...current, inbound: { ...current.inbound, [translation.messageId]: translation },
    }),
    onError: () => void client.invalidateQueries({ queryKey: queryKeys.aiStatus() }),
  })
}

/** The reply in the customer's language for review; asked once per text (no automatic retries — each call is billed). */
export function useTranslationPreview(text: string, targetLanguage: string, enabled: boolean) {
  const client = useQueryClient()
  return useQuery({
    queryKey: ["ai", "translation-preview", targetLanguage, text] as const,
    queryFn: async () => {
      try {
        return await serviceRegistry.ai.previewTranslation(text, targetLanguage)
      } catch (error) {
        void client.invalidateQueries({ queryKey: queryKeys.aiStatus() })
        throw error
      }
    },
    enabled: enabled && Boolean(text.trim()),
    retry: false,
    staleTime: Infinity,
    gcTime: 60_000,
    refetchOnWindowFocus: false,
  })
}

/** Keeps the agent's original next to a reply sent translated. Best-effort: the reply is already sent. */
export function useRecordTranslationOrigin(caseId: string) {
  const client = useQueryClient()
  return useMutation({
    mutationFn: ({ messageId, originalText, targetLanguage }: { messageId: string; originalText: string; targetLanguage: string }) =>
      serviceRegistry.ai.recordOrigin(messageId, originalText, targetLanguage),
    onSettled: () => client.invalidateQueries({ queryKey: queryKeys.caseTranslations(caseId) }),
  })
}

export function useEmailProviderDetection() {
  return useMutation({ mutationFn: (address: string) => serviceRegistry.emailMailboxes.detectProvider(address) })
}

export function useProviderSetup() {
  return useQuery({ queryKey: ["administration", "provider-setup"], queryFn: () => serviceRegistry.administrationSettings.getProviderSetup(), refetchInterval: 10000 })
}

export function useMailSettings() {
  return useQuery({
    queryKey: queryKeys.mailSettings,
    queryFn: () => serviceRegistry.mail.getSettings(),
  })
}

export function useMailNotificationRules() {
  return useQuery({
    queryKey: queryKeys.mailRules,
    queryFn: () => serviceRegistry.mail.listRules(),
  })
}

export function useMailDeliveries() {
  return useQuery({
    queryKey: queryKeys.mailDeliveries,
    queryFn: () => serviceRegistry.mail.listDeliveries(),
    refetchInterval: 30_000,
  })
}

export function useMailActions() {
  const client = useQueryClient()
  const saveSettings = useMutation({
    mutationFn: (input: MailSettingsInput) => serviceRegistry.mail.saveSettings(input),
    onSuccess: (settings) => client.setQueryData(queryKeys.mailSettings, settings),
  })
  const sendTest = useMutation({
    mutationFn: (recipient?: string) => serviceRegistry.mail.sendTest(recipient),
    onSettled: () => client.invalidateQueries({ queryKey: queryKeys.mailSettings }),
  })
  const saveRules = useMutation({
    mutationFn: (rules: MailNotificationRule[]) => serviceRegistry.mail.saveRules(rules),
    onSuccess: (rules) => client.setQueryData(queryKeys.mailRules, rules),
  })
  return { saveSettings, sendTest, saveRules }
}

export function useLogEntries(kind: LogKind, filters: LogFilters) {
  return useInfiniteQuery({
    queryKey: ["logs", kind, filters],
    queryFn: ({ pageParam }) => serviceRegistry.logs.search(kind, filters, pageParam),
    initialPageParam: undefined as string | undefined,
    getNextPageParam: (page) => page.nextCursor,
  })
}

/** Every entry behind the filters, newest first, up to the export limit. */
export function useLogExport(kind: LogKind) {
  return useMutation({
    mutationFn: async (filters: LogFilters) => {
      const items: LogEntry[] = []
      let cursor: string | undefined
      do {
        const page = await serviceRegistry.logs.search(kind, filters, cursor, 500)
        items.push(...page.items)
        cursor = page.nextCursor
      } while (cursor && items.length < LOG_EXPORT_LIMIT)
      return { items, complete: !cursor }
    },
  })
}

export function useLogOptions(kind: LogKind) {
  return useQuery({ queryKey: ["logs", kind, "options"], queryFn: () => serviceRegistry.logs.options(kind) })
}

export function usePlatformMailSettings() {
  return useQuery({
    queryKey: queryKeys.platformMailSettings,
    queryFn: () => serviceRegistry.mail.getPlatformSettings(),
  })
}

export function usePlatformMailActions() {
  const client = useQueryClient()
  const saveSettings = useMutation({
    mutationFn: ({ input, code }: { input: MailSettingsInput; code: string }) => serviceRegistry.mail.savePlatformSettings(input, code),
    onSuccess: (settings) => {
      client.setQueryData(queryKeys.platformMailSettings, settings)
      // The console says whether the deletion code can be sent.
      void client.invalidateQueries({ queryKey: queryKeys.platform() })
    },
  })
  const sendTest = useMutation({
    mutationFn: (recipient?: string) => serviceRegistry.mail.sendPlatformTest(recipient),
    onSettled: () => client.invalidateQueries({ queryKey: queryKeys.platformMailSettings }),
  })
  return { saveSettings, sendTest }
}

export function useEmailMailbox(integrationId: string | undefined) {
  return useQuery({
    queryKey: queryKeys.emailMailbox(integrationId ?? ""),
    queryFn: () => serviceRegistry.emailMailboxes.get(integrationId ?? ""),
    enabled: Boolean(integrationId),
  })
}

/** DEC-WHATSAPP-CHANNEL-001: one connected WhatsApp Business number. */
export function useWhatsAppNumber(integrationId: string | undefined) {
  return useQuery({
    queryKey: queryKeys.whatsAppNumber(integrationId ?? ""),
    queryFn: () => serviceRegistry.messagingChannels.getWhatsAppNumber(integrationId ?? ""),
    enabled: Boolean(integrationId),
  })
}

export function useWhatsAppNumberActions() {
  const client = useQueryClient()
  const refresh = () => client.invalidateQueries({ queryKey: queryKeys.administrationSettings() })
  const create = useMutation({
    mutationFn: (input: WhatsAppNumberInput) => serviceRegistry.messagingChannels.createWhatsAppNumber(input),
    onSuccess: (number) => {
      client.setQueryData(queryKeys.whatsAppNumber(number.integrationId), number)
      return refresh()
    },
  })
  const update = useMutation({
    mutationFn: ({ integrationId, input }: { integrationId: string; input: WhatsAppNumberInput }) =>
      serviceRegistry.messagingChannels.updateWhatsAppNumber(integrationId, input),
    onSuccess: (number) => {
      client.setQueryData(queryKeys.whatsAppNumber(number.integrationId), number)
      return refresh()
    },
  })
  return { create, update }
}

/** DEC-PROVIDER-TELEGRAM-001: one connected Telegram bot. */
export function useTelegramBot(integrationId: string | undefined) {
  return useQuery({
    queryKey: queryKeys.telegramBot(integrationId ?? ""),
    queryFn: () => serviceRegistry.messagingChannels.getTelegramBot(integrationId ?? ""),
    enabled: Boolean(integrationId),
  })
}

/** The token passes through once and is not kept in the mutation cache. */
export function useTelegramBotActions() {
  const client = useQueryClient()
  const saved = (bot: TelegramBot) => {
    client.setQueryData(queryKeys.telegramBot(bot.integrationId), bot)
    return client.invalidateQueries({ queryKey: queryKeys.administrationSettings() })
  }
  return {
    create: useMutation({ gcTime: 0, mutationFn: (input: TelegramBotInput) => serviceRegistry.messagingChannels.createTelegramBot(input), onSuccess: saved }),
    update: useMutation({ gcTime: 0, mutationFn: ({ integrationId, input }: { integrationId: string; input: TelegramBotInput }) =>
      serviceRegistry.messagingChannels.updateTelegramBot(integrationId, input), onSuccess: saved }),
  }
}

/** DEC-TEAMS-PERSONAL-001: one personal Teams account; polled while its sign-in or connection is in progress. */
export function useTeamsPersonalAccount(integrationId: string | undefined) {
  return useQuery({
    queryKey: queryKeys.teamsPersonal(integrationId ?? ""),
    queryFn: () => serviceRegistry.messagingChannels.getTeamsPersonalAccount(integrationId ?? ""),
    enabled: Boolean(integrationId),
    refetchInterval: (query) => query.state.data?.state === "READY" ? 15_000 : 2_000,
  })
}

export function useTeamsPersonalActions() {
  const client = useQueryClient()
  const refresh = () => client.invalidateQueries({ queryKey: queryKeys.administrationSettings() })
  const onSuccess = (account: TeamsPersonalAccount) => {
    client.setQueryData(queryKeys.teamsPersonal(account.integrationId), account)
    return refresh()
  }
  const channels = serviceRegistry.messagingChannels
  return {
    create: useMutation({ mutationFn: (input: TeamsPersonalInput) => channels.createTeamsPersonalAccount(input), onSuccess }),
    update: useMutation({ mutationFn: ({ integrationId, input }: { integrationId: string; input: TeamsPersonalInput }) => channels.updateTeamsPersonalAccount(integrationId, input), onSuccess }),
    login: useMutation({ mutationFn: (integrationId: string) => channels.loginTeamsPersonal(integrationId), onSuccess }),
    logout: useMutation({ mutationFn: (integrationId: string) => channels.logoutTeamsPersonal(integrationId), onSuccess }),
    refreshChats: useMutation({ mutationFn: (integrationId: string) => channels.refreshTeamsPersonalChats(integrationId), onSuccess: refresh }),
  }
}

/** DEC-DISCORD-CHANNEL-001: one connected Discord server. */
export function useDiscordServer(integrationId: string | undefined) {
  return useQuery({
    queryKey: queryKeys.discordServer(integrationId ?? ""),
    queryFn: () => serviceRegistry.messagingChannels.getDiscordServer(integrationId ?? ""),
    enabled: Boolean(integrationId),
  })
}

export function useDiscordServerActions() {
  const client = useQueryClient()
  const refresh = () => client.invalidateQueries({ queryKey: queryKeys.administrationSettings() })
  const create = useMutation({
    mutationFn: (input: DiscordServerInput) => serviceRegistry.messagingChannels.createDiscordServer(input),
    onSuccess: (server) => {
      client.setQueryData(queryKeys.discordServer(server.integrationId), server)
      return refresh()
    },
  })
  const update = useMutation({
    mutationFn: ({ integrationId, input }: { integrationId: string; input: DiscordServerInput }) =>
      serviceRegistry.messagingChannels.updateDiscordServer(integrationId, input),
    onSuccess: (server) => {
      client.setQueryData(queryKeys.discordServer(server.integrationId), server)
      return refresh()
    },
  })
  const refreshChannels = useMutation({
    mutationFn: (integrationId: string) => serviceRegistry.messagingChannels.refreshDiscordChannels(integrationId),
    onSuccess: () => refresh(),
  })
  return { create, update, refreshChannels }
}

export function useEmailMailboxActions() {
  const client = useQueryClient()
  const refresh = () => client.invalidateQueries({ queryKey: queryKeys.administrationSettings() })
  const create = useMutation({
    mutationFn: (input: EmailMailboxInput) => serviceRegistry.emailMailboxes.create(input),
    onSuccess: (mailbox) => {
      client.setQueryData(queryKeys.emailMailbox(mailbox.integrationId), mailbox)
      return refresh()
    },
  })
  const update = useMutation({
    mutationFn: ({ integrationId, input }: { integrationId: string; input: EmailMailboxInput }) =>
      serviceRegistry.emailMailboxes.update(integrationId, input),
    onSuccess: (mailbox) => {
      client.setQueryData(queryKeys.emailMailbox(mailbox.integrationId), mailbox)
      return refresh()
    },
  })
  return { create, update }
}

/** DEC-SENDER-MODE-001: the sender of one connection. */
export function useSenderMode(integrationId: string) {
  return useQuery({
    queryKey: queryKeys.senderMode(integrationId),
    queryFn: () => serviceRegistry.senderModes.get(integrationId),
  })
}

export function useSenderModeActions(integrationId: string) {
  const client = useQueryClient()
  const refresh = () => client.invalidateQueries({ queryKey: queryKeys.senderMode(integrationId) })
  const change = useMutation({
    mutationFn: ({ mode, version }: { mode: SenderModeValue; version: number }) =>
      serviceRegistry.senderModes.change(integrationId, mode, version),
    onSettled: refresh,
  })
  const plan = useMutation({ mutationFn: (mode: SenderModeValue) => serviceRegistry.senderModes.plan(integrationId, mode), onSettled: refresh })
  const connect = useMutation({ mutationFn: () => serviceRegistry.senderModes.startConnect(integrationId) })
  const disconnect = useMutation({ mutationFn: () => serviceRegistry.senderModes.disconnect(integrationId), onSettled: refresh })
  return { change, plan, connect, disconnect }
}

/** DEC-MANY-CONNECTIONS-001: the sender chosen in the wizard for the connection that is about to be added. */
export function useNextSender(provider: SenderModeProvider) {
  const client = useQueryClient()
  const state = useQuery({
    queryKey: queryKeys.nextSender(provider),
    queryFn: () => serviceRegistry.senderModes.getNext(provider),
  })
  const choose = useMutation({
    mutationFn: (mode: SenderModeValue) => serviceRegistry.senderModes.chooseNext(provider, mode),
    onSettled: () => client.invalidateQueries({ queryKey: queryKeys.nextSender(provider) }),
  })
  return { state, choose }
}

export function useTwoFactor() {
  return useQuery({ queryKey: queryKeys.twoFactor(), queryFn: () => serviceRegistry.twoFactor.status() })
}

/** Each opened setup form gets its own new key, which is dropped when the form closes. */
export function useTwoFactorSetup() {
  const form = useId()
  return useQuery({ queryKey: [...queryKeys.twoFactor(), "setup", form], queryFn: () => serviceRegistry.twoFactor.begin(),
    staleTime: Infinity, gcTime: 0, retry: false, refetchOnWindowFocus: false, refetchOnReconnect: false })
}

/** Secrets and codes pass through once and are not kept in the query cache. */
export function useTwoFactorActions() {
  const client = useQueryClient()
  const refresh = async () => {
    await Promise.all([
      client.invalidateQueries({ queryKey: queryKeys.twoFactor() }),
      client.invalidateQueries({ queryKey: currentUserQueryKey }),
    ])
  }
  return {
    confirm: useMutation({
      mutationFn: ({ password, code }: { password: string; code: string }) => serviceRegistry.twoFactor.confirm(password, code),
      gcTime: 0, onSuccess: refresh,
    }),
    disable: useMutation({
      mutationFn: ({ password, code }: { password: string; code: string }) => serviceRegistry.twoFactor.disable(password, code),
      gcTime: 0, onSuccess: refresh,
    }),
    reset: useMutation({ mutationFn: ({ userId, code }: { userId: string; code?: string }) => serviceRegistry.twoFactor.reset(userId, code), gcTime: 0 }),
  }
}

/** DEC-PLATFORM-001: refreshes quickly while the server agent works, otherwise now and then. */
export function usePlatform() {
  return useQuery({
    queryKey: queryKeys.platform(),
    queryFn: () => serviceRegistry.platform.overview(),
    refetchInterval: (query) => query.state.data?.environments.some((environment) => jobActive(environment.job)) ? 2_000 : 15_000,
  })
}

export function usePlatformActions() {
  const client = useQueryClient()
  const onSettled = () => client.invalidateQueries({ queryKey: queryKeys.platform() })
  const create = useMutation({ mutationFn: (input: EnvironmentInput) => serviceRegistry.platform.create(input), onSettled })
  const command = useMutation({
    mutationFn: ({ id, command: requested }: { id: string; command: EnvironmentCommand }) => serviceRegistry.platform.command(id, requested), onSettled,
  })
  const inviteAdmin = useMutation({
    mutationFn: ({ id, admin }: { id: string; admin: { email: string; fullName: string } }) => serviceRegistry.platform.inviteAdmin(id, admin), onSettled,
  })
  const takeLink = useMutation({
    mutationFn: ({ id, email }: { id: string; email: string }) => serviceRegistry.platform.takeLink(id, email), gcTime: 0, onSettled,
  })
  const archive = useMutation({
    mutationFn: ({ id, name, code }: { id: string; name: string; code: string }) => serviceRegistry.platform.archive(id, name, code), gcTime: 0, onSettled,
  })
  const restore = useMutation({ mutationFn: (id: string) => serviceRegistry.platform.restore(id), onSettled })
  const extend = useMutation({ mutationFn: ({ id, months }: { id: string; months: number }) => serviceRegistry.platform.extend(id, months), onSettled })
  const aiLimit = useMutation({ mutationFn: ({ id, limitCents }: { id: string; limitCents: number }) => serviceRegistry.platform.aiLimit(id, limitCents), onSettled })
  const sharedMail = useMutation({ mutationFn: ({ id, enabled }: { id: string; enabled: boolean }) => serviceRegistry.platform.sharedMail(id, enabled), onSettled })
  const enter = useMutation({ mutationFn: ({ id, code }: { id: string; code: string }) => serviceRegistry.platform.enter(id, code), gcTime: 0, onSettled })
  const sendDeletionCode = useMutation({ mutationFn: (id: string) => serviceRegistry.platform.sendDeletionCode(id), onSettled })
  const deleteNow = useMutation({ mutationFn: ({ id, code }: { id: string; code: string }) => serviceRegistry.platform.deleteNow(id, code), gcTime: 0, onSettled })
  const pending = [create, command, inviteAdmin, takeLink, archive, restore, extend, aiLimit, sharedMail, enter, sendDeletionCode, deleteNow].some((mutation) => mutation.isPending)
  return { create, command, inviteAdmin, takeLink, archive, restore, extend, aiLimit, sharedMail, enter, sendDeletionCode, deleteNow, pending }
}

/** DEC-SUPERADMIN-COMPANY-ACCESS-001: waits for the one-time link; the server hands it out once, so it is never fetched again. */
export function useCompanyEntry(id: string) {
  return useQuery({
    queryKey: ["platform-entry", id],
    queryFn: async () => (await serviceRegistry.platform.takeEntry(id)) ?? null,
    refetchInterval: (query) => query.state.data || query.state.error ? false : 1_500,
    refetchOnWindowFocus: false, refetchOnReconnect: false, retry: false, staleTime: Infinity, gcTime: 0,
  })
}
