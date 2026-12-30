import type { MentionTarget } from "@/lib/domain/rich-text"
import { translate as t } from "@/lib/i18n/catalog"
import type { InboxAttachment, InboxActivity, InboxCase, InboxMessage, InboxStatus } from "@/lib/domain/inbox"
import type { Channel, User } from "@/lib/domain/shared"
import { businessPresetDeadline } from "@/lib/domain/snooze"
import { mockInboxCaseRecords, mockInboxMessages } from "@/mocks/inbox"
import { mockCurrentUser } from "@/mocks/users"
import {
  getCurrentAdministrationSettingsSnapshot,
} from "./administration"

export interface InboxIgnoreInput {
  reason?: string
}

export interface InboxResolveInput {
  category?: string
  idempotencyKey?: string
}

export type InboxSnoozePreset = "TOMORROW" | "NEXT_WEEK"

export type InboxSnoozeInput = string | ((
  | { until: string; durationMinutes?: never; preset?: never }
  | { durationMinutes: number; until?: never; preset?: never }
  | { preset: InboxSnoozePreset; until?: never; durationMinutes?: never }
) & { idempotencyKey?: string })

export type InboxQuickView = "unassigned" | "mine" | "sla" | "all"

export interface InboxListQuery {
  quickView?: InboxQuickView
  workflowStatus?: import("@/lib/domain/inbox").InboxWorkflowStatus
  actionableQueue?: boolean
  view?: "active" | "snoozed"
  mine?: boolean
  unassigned?: boolean
  unread?: boolean
  slaAttention?: boolean
  status?: InboxStatus
  statusScope?: "all" | "active" | "terminal"
  customerId?: string
  channelId?: string
  provider?: Channel
  ownerId?: string
  search?: string
  /** DEC-SCREEN-REVIEW-P2-001 (#17): "sla_due" orders active Cases by the nearest SLA deadline. */
  sort?: "priority" | "sla_due"
}

export interface InboxAssignee {
  id: string
  displayName: string
  eligible: boolean
  ignoreWeight: number
  ignoreWeightValidUntil?: string
}

export interface InboxFilterOptions {
  customers: Array<{ id: string; name: string }>
  channels: Array<{ id: string; name: string }>
  owners: Array<{ id: string; name: string }>
  providers: Channel[]
}

export interface InboxPendingAttachment extends InboxAttachment {
  sizeBytes: number
  scanError?: string | null
  scanStatus: "pending" | "scanning" | "clean" | "infected" | "error"
}

export interface InboxInternalNoteInput {
  body: string
  idempotencyKey: string
}

export interface InboxSendInput {
  replyToMessageId?: string
  body: string
  /** "markdown" when the reply carries formatting or mentions; otherwise plain text exactly as written. */
  bodyFormat?: "plain" | "markdown"
  attachments?: Array<File | InboxPendingAttachment | { fileName: string; size: string }>
  simulateFailure?: boolean
  idempotencyKey?: string
}

export interface InboxPage<T> {
  items: T[]
  nextCursor?: string
  /** Quick View totals plus `unread`: matching nonterminal Cases unread by the current user. */
  quickViewCounts?: Record<InboxQuickView, number> & { unread?: number }
  attentionRefreshInMs?: number
}

export interface InboxSlaReminder {
  id: string
  caseId: string
  reference: string
  channel: InboxCase["platform"]
  kind: "FRT" | "NRT" | "FOLLOW_UP"
  remindedAt: string
  unread: boolean
}

export interface InboxBulkInput {
  caseIds: string[]
  action: "ASSIGN" | "RESOLVE" | "IGNORE" | "CLAIM"
  targetUserId?: string
  idempotencyKey: string
}
export interface InboxBulkResult {
  caseId: string
  status: "SUCCEEDED" | "SKIPPED" | "FAILED"
  code: string
}

export interface InboxMessageMutationInput {
  action: "edit" | "delete"
  body?: string
  bodyFormat?: "plain" | "markdown"
  expectedRevision: number
  idempotencyKey: string
}

export interface InboxRepository {
  mutateMessage(messageId: string, input: InboxMessageMutationInput): Promise<{ operationId: string }>
  /** People and groups that can be mentioned in a reply; empty where the channel has no mentions. */
  getMentionTargets(caseId: string): Promise<MentionTarget[]>
  setReaction(messageId: string, emoji: string, active: boolean): Promise<void>
  retryMessageMutation(messageId: string, operationId: string, idempotencyKey: string): Promise<{ operationId: string }>
  listSlaReminders(): Promise<{ items: InboxSlaReminder[]; unreadCount: number }>
  markSlaRemindersRead(deadlineId?: string): Promise<void>
  bulk(input: InboxBulkInput): Promise<InboxBulkResult[]>
  list(cursor?: string, query?: InboxListQuery, pageSize?: number): Promise<InboxPage<InboxCase>>
  getFilterOptions(): Promise<InboxFilterOptions>
  getCase(caseId: string): Promise<InboxCase>
  getMessages(caseId: string, before?: string): Promise<InboxPage<InboxMessage>>
  getActivity(caseId: string, cursor?: string): Promise<InboxPage<InboxActivity>>
  markRead(caseId: string, messageId: string): Promise<void>
  markAllResolvedRead(provider?: InboxListQuery["provider"]): Promise<void>
  claim(caseId: string): Promise<void>
  ignore(caseId: string, input: InboxIgnoreInput): Promise<void>
  resolve(caseId: string, input: InboxResolveInput): Promise<void>
  snooze(caseId: string, input: InboxSnoozeInput): Promise<void>
  cancelSnooze(caseId: string): Promise<void>
  listAssignees(caseId: string): Promise<InboxAssignee[]>
  assign(caseId: string, userId: string, reassign: boolean): Promise<void>
  unassign(caseId: string): Promise<void>
  forceResolve(caseId: string, input: InboxResolveInput): Promise<void>
  reopen(caseId: string, idempotencyKey: string): Promise<{caseId: string; changed: boolean}>
  addInternalNote(caseId: string, input: InboxInternalNoteInput): Promise<void>
  sendMessage(caseId: string, input: InboxSendInput): Promise<InboxMessage>
  uploadAttachment(caseId: string, file: File): Promise<InboxPendingAttachment>
  removePendingAttachment(caseId: string, attachmentId: string): Promise<void>
  retryMessage(messageId: string, idempotencyKey?: string): Promise<void>
}

export class InboxConflictError extends Error {
  readonly status = 409
  readonly code = "CASE_ALREADY_CLAIMED"
  readonly owner?: Pick<User, "id" | "fullName">

  constructor(owner?: Pick<User, "id" | "fullName">) {
    super(
      owner
        ? t("Case został już przejęty przez: {{value0}}.", { value0: owner.fullName })
        : t("Case został już przejęty przez innego agenta."),
    )
    this.name = "InboxConflictError"
    this.owner = owner
  }
}

const wait = <T,>(value: T, delay = 180) =>
  new Promise<T>((resolve) => setTimeout(() => resolve(value), delay))

const createId = (prefix: string) =>
  `${prefix}-${Date.now()}-${Math.random().toString(36).slice(2, 8)}`

const getRecord = (caseId: string) => {
  const record = mockInboxCaseRecords.find((candidate) => candidate.id === caseId)
  if (!record) throw new Error(t("Nie znaleziono case’u."))
  return record
}

const markCurrentUserRead = (caseId: string) => {
  const record = getRecord(caseId)
  record.unreadForUserIds = record.unreadForUserIds.filter(
    (id) => id !== mockCurrentUser.id,
  )
}

const appendSystemEvent = (caseId: string, body: string) => {
  const createdAt = new Date().toISOString()
  const event: InboxMessage = {
    id: createId(`${caseId}-system`),
    kind: "system",
    body,
    createdAt,
  }
  mockInboxMessages[caseId] = [...(mockInboxMessages[caseId] ?? []), event]
  const record = getRecord(caseId)
  record.activity.push({
    id: createId(`${caseId}-activity`),
    label: body,
    createdAt,
    author: mockCurrentUser.fullName,
  })
  record.updatedAt = createdAt
}

const appendSupportMessage = (
  caseId: string,
  input: Omit<InboxSendInput, "simulateFailure">,
) => {
  const createdAt = new Date().toISOString()
  const message: InboxMessage = {
    id: createId(`${caseId}-message`),
    kind: "support",
    sender: mockCurrentUser.fullName,
    body: input.body,
    createdAt,
    attachments: input.attachments?.map((attachment, index) => ({
      id: createId(`${caseId}-attachment-${index}`),
      fileName: attachment instanceof File ? attachment.name : attachment.fileName,
      size: attachment instanceof File ? `${attachment.size} B` : attachment.size,
      type: "document",
    })),
    deliveryStatus: "sent",
  }
  mockInboxMessages[caseId] = [...(mockInboxMessages[caseId] ?? []), message]
  const record = getRecord(caseId)
  record.lastMessagePreview = input.body
  record.updatedAt = createdAt
  markCurrentUserRead(caseId)
  return message
}

const canUseUnassignedActions = (caseId: string) => {
  const record = getRecord(caseId)
  return (
    !record.owner &&
    !record.restrictedUserIds.includes(mockCurrentUser.id) &&
    (record.status === "new" || record.status === "partially_ignored")
  )
}

function matchesQuickView(item: InboxCase, view: Exclude<InboxQuickView, "all">) {
  if (item.status === "ignored" || item.status === "resolved") return false
  if (view === "unassigned") return !item.owner
  if (view === "mine") return item.owner?.id === mockCurrentUser.id
  return item.status !== "waiting_for_customer" && (item.sla.state === "breached" || item.sla.state === "at_risk")
}

export const mockInboxRepository: InboxRepository = {
  async getMentionTargets() { return [] },
  async mutateMessage() { throw new Error("Provider mutations require the API.") },
  async setReaction() { throw new Error("Provider reactions require the API.") },
  async retryMessageMutation() { throw new Error("Provider mutations require the API.") },
  async listSlaReminders() { return { items: [], unreadCount: 0 } },
  async markSlaRemindersRead() {},
  async bulk() { throw new Error(t("Bulk operations require the API.")) },
  async list(_cursor, query) {
    const cases = mockInboxCaseRecords.map(
      ({ unreadForUserIds, snoozedUntilByUser, restrictedUserIds, ...item }) => {
        const snoozedUntil = snoozedUntilByUser[mockCurrentUser.id]
        return {
          ...item,
          unreadForCurrentUser: unreadForUserIds.includes(mockCurrentUser.id),
          snoozedForCurrentUserUntil:
            snoozedUntil && new Date(snoozedUntil).getTime() > Date.now()
              ? snoozedUntil
              : undefined,
          currentUserRestrictedByIgnore: restrictedUserIds.includes(mockCurrentUser.id),
        }
      },
    )
    const needle = query?.search?.trim().toLowerCase()
    const bodyMatch = (caseId: string) => needle
      ? (mockInboxMessages[caseId] ?? []).findLast((message) => !message.deleted && message.body?.toLowerCase().includes(needle))?.body
      : undefined
    const matches = cases.map((item) => ({ ...item, searchMatch: bodyMatch(item.id) })).filter((item) => {
      const terminal = item.status === "ignored" || item.status === "resolved"
      // A search also finds the viewer's own snoozed Cases (DEC-SEARCH-MESSAGE-BODY-001).
      if (query?.view === "snoozed" ? terminal || !item.snoozedForCurrentUserUntil : !terminal && item.snoozedForCurrentUserUntil && !needle) return false
      if (query?.statusScope === "active" && terminal || query?.statusScope === "terminal" && !terminal) return false
      if (query?.mine && item.owner?.id !== mockCurrentUser.id || query?.unassigned && item.owner || query?.unread && !item.unreadForCurrentUser) return false
      const workflowStatus = item.status === "verification" ? "OPEN"
        : item.status === "waiting_for_customer" ? "WAITING_ON_CUSTOMER" : terminal ? "RESOLVED" : "NEW"
      if (query?.workflowStatus && query.workflowStatus !== workflowStatus) return false
      if (query?.actionableQueue && query.unassigned && (terminal || item.status === "waiting_for_customer")) return false
      if (query?.status && query.status !== item.status || query?.provider && query.provider !== item.platform) return false
      if (query?.customerId && query.customerId !== item.customer.id || query?.ownerId && query.ownerId !== item.owner?.id) return false
      if (needle && !item.searchMatch && ![item.reference, item.customer.name, item.sourceChannel, item.platform].some((value) => value.toLowerCase().includes(needle))) return false
      return !query?.slaAttention || matchesQuickView(item, "sla")
    })
    const views = {
      unassigned: matches.filter((item) => matchesQuickView(item, "unassigned")
        && (!query?.actionableQueue || item.status !== "waiting_for_customer")),
      mine: matches.filter((item) => matchesQuickView(item, "mine")),
      sla: matches.filter((item) => matchesQuickView(item, "sla")),
      all: matches,
    }
    return wait({ items: views[query?.quickView ?? "all"], quickViewCounts: {
      unassigned: views.unassigned.length, mine: views.mine.length, sla: views.sla.length, all: views.all.length,
      unread: matches.filter((item) => item.unreadForCurrentUser && item.status !== "ignored" && item.status !== "resolved").length,
    } })
  },

  async getFilterOptions() {
    const customers = [...new Map(mockInboxCaseRecords.map((item) => [item.customer.id, { id: item.customer.id, name: item.customer.name }])).values()]
    return wait({ customers, channels: [], owners: [{ id: mockCurrentUser.id, name: mockCurrentUser.fullName }], providers: ["slack", "teams", "telegram", "email"] })
  },

  async getCase(caseId) {
    const { unreadForUserIds, snoozedUntilByUser, restrictedUserIds, ...item } = getRecord(caseId)
    return wait({
      ...item,
      unreadForCurrentUser: unreadForUserIds.includes(mockCurrentUser.id),
      snoozedForCurrentUserUntil: Date.parse(snoozedUntilByUser[mockCurrentUser.id] ?? "") > Date.now()
        ? snoozedUntilByUser[mockCurrentUser.id] : undefined,
      currentUserRestrictedByIgnore: restrictedUserIds.includes(mockCurrentUser.id),
    })
  },

  async getMessages(caseId) {
    return wait({ items: [...(mockInboxMessages[caseId] ?? [])] }, 120)
  },

  async getActivity(caseId) {
    return wait({ items: [...getRecord(caseId).activity] })
  },

  async markRead(caseId) {
    markCurrentUserRead(caseId)
    await wait(undefined, 80)
  },

  async markAllResolvedRead() {
    for (const record of mockInboxCaseRecords) {
      if (record.status === "resolved") {
        record.unreadForUserIds = record.unreadForUserIds.filter(
          (id) => id !== mockCurrentUser.id,
        )
      }
    }
    await wait(undefined, 180)
  },

  async claim(caseId) {
    await wait(undefined, 260)
    const record = getRecord(caseId)
    if (record.owner) {
      throw new InboxConflictError(record.owner)
    }
    const canRecoverWaiting = record.status === "waiting_for_customer" && !record.restrictedUserIds.includes(mockCurrentUser.id)
    if (!canUseUnassignedActions(caseId) && !canRecoverWaiting) {
      throw new Error(t("Case nie może zostać przejęty w aktualnym stanie."))
    }
    record.owner = mockCurrentUser
    record.status = "verification"
    record.waitingUntil = undefined
    delete record.snoozedUntilByUser[mockCurrentUser.id]
    markCurrentUserRead(caseId)
    appendSystemEvent(caseId, t("{{value0}} przejęła case", { value0: mockCurrentUser.fullName }))
  },

  async ignore(caseId, input) {
    await wait(undefined, 260)
    if (!canUseUnassignedActions(caseId)) {
      throw new Error(t("Nie możesz oddać głosu dla tego case’u."))
    }
    const record = getRecord(caseId)
    record.ignoreVotes.current = Math.min(
      record.ignoreVotes.required,
      record.ignoreVotes.current + 1,
    )
    record.ignoreVotes.voters = [
      ...new Set([...record.ignoreVotes.voters, mockCurrentUser.fullName]),
    ]
    record.restrictedUserIds = [
      ...new Set([...record.restrictedUserIds, mockCurrentUser.id]),
    ]
    record.owner = undefined
    record.status =
      record.ignoreVotes.current >= record.ignoreVotes.required
        ? "ignored"
        : "partially_ignored"
    if (record.status === "ignored") {
      record.sla = { state: "paused", dueAt: undefined }
    }
    markCurrentUserRead(caseId)
    const reason = input.reason?.trim() ? t(" Powód: {{value0}}", { value0: input.reason.trim() }) : ""
    appendSystemEvent(
      caseId,
      t("{{value0}} oddała głos ignorowania.{{value1}}", { value0: mockCurrentUser.fullName, value1: reason }),
    )
  },

  async resolve(caseId, input) {
    await wait(undefined, 260)
    const record = getRecord(caseId)
    if (record.status === "resolved" || record.status === "ignored") {
      throw new Error(t("Case ma już status końcowy."))
    }
    if (record.status !== "verification" && record.status !== "waiting_for_customer") {
      throw new Error(t("Case nie może zostać rozwiązany w aktualnym stanie."))
    }
    if (record.owner?.id !== mockCurrentUser.id) {
      throw new Error(t("Tylko przypisany agent może rozwiązać ten case."))
    }
    record.status = "resolved"
    record.resolutionCategory = input.category?.trim() || undefined
    record.waitingUntil = undefined
    record.sla = { state: "paused", dueAt: undefined }
    markCurrentUserRead(caseId)
    appendSystemEvent(
      caseId,
      input.category
        ? t("Case oznaczony jako rozwiązany. Kategoria: {{value0}}", { value0: input.category })
        : t("Case oznaczony jako rozwiązany"),
    )
  },

  async snooze(caseId, input) {
    await wait(undefined, 180)
    const record = getRecord(caseId)
    if (record.status === "ignored" || record.status === "resolved") {
      throw new Error(t("Nie możesz odłożyć tego case’u."))
    }
    const now = Date.now()
    const until = typeof input === "string" ? input : input.until ? input.until
      : input.preset ? businessPresetDeadline(new Date(now), input.preset).toISOString()
      : new Date(now + input.durationMinutes! * 60_000).toISOString()
    const duration = Date.parse(until) - now
    if (!Number.isFinite(duration) || duration < 60_000 || duration > 30 * 86_400_000) {
      throw new Error(t("Odłożenie musi trwać od 1 minuty do 30 dni."))
    }
    const createdAt = new Date(now).toISOString()
    record.snoozedUntilByUser[mockCurrentUser.id] = until
    record.snoozedForCurrentUserAt = createdAt
    record.activity.unshift({ id: createId("mock-snooze"), action: "CASE_SNOOZE", label: "Case snoozed",
      createdAt, snoozedAt: createdAt, snoozedUntil: until, author: mockCurrentUser.fullName })
    markCurrentUserRead(caseId)
  },

  async cancelSnooze(caseId) {
    const record = getRecord(caseId)
    const until = record.snoozedUntilByUser[mockCurrentUser.id]
    if (until && Date.parse(until) > Date.now()) {
      record.activity.unshift({ id: createId("mock-snooze-cancel"), action: "CASE_SNOOZE_CANCELLED",
        label: "Snooze cancelled", createdAt: new Date().toISOString(), snoozedAt: record.snoozedForCurrentUserAt,
        snoozedUntil: until, author: mockCurrentUser.fullName })
    }
    delete record.snoozedUntilByUser[mockCurrentUser.id]
    await wait(undefined, 80)
  },

  async listAssignees() {
    return wait([{ id: mockCurrentUser.id, displayName: mockCurrentUser.fullName, eligible: true, ignoreWeight: 1 }])
  },

  async assign(caseId, userId) {
    const record = getRecord(caseId)
    record.owner = userId === mockCurrentUser.id ? mockCurrentUser : { id: userId, fullName: t("Agent") }
    record.status = "verification"
    await wait(undefined, 80)
  },

  async unassign(caseId) {
    const record = getRecord(caseId)
    record.owner = undefined
    record.status = "new"
    await wait(undefined, 80)
  },

  async reopen() { throw new Error(t("Ta operacja wymaga połączenia z API.")) },

  async forceResolve(caseId, input) {
    const record = getRecord(caseId)
    record.status = "resolved"
    record.resolutionCategory = input.category
    await wait(undefined, 80)
  },

  async addInternalNote() { throw new Error(t("Notatki wewnętrzne wymagają połączenia z API.")) },

  async sendMessage(caseId, input) {
    await wait(undefined, 650)
    const record = getRecord(caseId)
    if (
      record.owner?.id !== mockCurrentUser.id ||
      (record.status !== "verification" && record.status !== "waiting_for_customer") ||
      record.restrictedUserIds.includes(mockCurrentUser.id)
    ) {
      throw new Error(t("Odpowiadanie jest niedostępne w aktualnym stanie case’u."))
    }
    if (input.simulateFailure) {
      throw new Error(t("Symulowany błąd dostarczenia wiadomości."))
    }
    if (!input.body.trim() && !input.attachments?.length) throw new Error(t("Wiadomość nie może być pusta."))
    const message = appendSupportMessage(caseId, { body: input.body, attachments: input.attachments })
    if (record.status === "verification") {
      record.status = "waiting_for_customer"
      record.waitingUntil = new Date(Date.now() + 24 * 60 * 60_000).toISOString()
      if (getCurrentAdministrationSettingsSnapshot().sla?.pauseWhileWaiting) {
        record.sla = { state: "paused", dueAt: undefined }
      }
    }
    return message
  },

  async uploadAttachment(_caseId, file) {
    return wait({ id: createId("pending-attachment"), fileName: file.name, size: `${file.size} B`, sizeBytes: file.size, type: file.type.startsWith("image/") ? "image" as const : "document" as const, scanStatus: "clean" as const }, 100)
  },
  async removePendingAttachment() { await wait(undefined, 50) },
  async retryMessage(messageId) {
    for (const messages of Object.values(mockInboxMessages)) {
      const message = messages.find((item) => item.id === messageId)
      if (message?.deliveryStatus === "failed") message.deliveryStatus = "queued"
    }
    await wait(undefined, 120)
  },
}
