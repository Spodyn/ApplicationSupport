import { translate as t } from "@/lib/i18n/catalog"
import { createApiClient } from "@usi/api-client/generated"
import type {
  ApiTransport,
  AttachmentUploadResponse,
  CaseDetail,
  CaseListItem,
  CaseMessage,
  CaseResolutionCategory,
  MessageReactionInput,
} from "@usi/api-client/generated"
import type { InboxActivity, InboxCase, InboxMessage } from "@/lib/domain/inbox"
import type { Channel, SlaState } from "@/lib/domain/shared"
import {
  InboxConflictError,
  type InboxPendingAttachment,
  type InboxRepository,
} from "@/lib/services/inbox"
import { attachmentLimitError } from "@/lib/services/attachment-limits"
import { fileViewer, supportsInlineImage } from "@/lib/files/file-preview"
import { mapApiChannel } from "./channel-adapter"
import { ApiHttpError, browserApiTransport } from "./http-transport"

function mapSlaState(value: string | null): SlaState | "unknown" {
  switch (value) {
    case "ON_TRACK": return "on_track"
    case "WARNING": return "at_risk"
    case "BREACHED": return "breached"
    case "PAUSED": return "paused"
    default: return "unknown"
  }
}

function commonCase(input: {
  id: string
  reference: string
  status: CaseListItem["status"]
  workflowStatus?: CaseListItem["workflowStatus"]
  closureReason?: CaseListItem["closureReason"]
  customerId: string | null
  customerName: string
  channelName: string
  provider: CaseListItem["provider"]
  ownerUserId: string | null
  ownerDisplayName: string | null
  slaState: string | null
  slaDueAt: string | null
  responseSla?: CaseListItem["responseSla"]
  operationalDeadline?: CaseListItem["operationalDeadline"]
  ignoreScore: number
  waitingUntil: string | null
  createdAt: string
  updatedAt: string
  subject: string
  preview: string
  unread: boolean
  snoozedUntil: string | null
  lastMessageId?: string | null
  availableActions?: string[]
}): InboxCase {
  const deadline = input.operationalDeadline
  const channelName = input.channelName?.trim() ?? ""
  return {
    id: input.id,
    reference: input.reference,
    subject: input.subject,
    platform: mapApiChannel(input.provider),
    sourceChannel: input.provider === "SLACK" && channelName && !channelName.startsWith("#")
      ? `#${channelName}` : channelName,
    customer: { id: !input.customerId || input.customerId === "00000000-0000-0000-0000-000000000000" ? "unassigned" : input.customerId, name: input.customerName, contactName: input.customerName },
    status: input.status.toLowerCase() as InboxCase["status"],
    workflowStatus: input.workflowStatus,
    closureReason: input.closureReason ?? (input.status === "IGNORED" ? "IGNORED" : undefined),
    owner: input.ownerUserId && input.ownerDisplayName
      ? { id: input.ownerUserId, fullName: input.ownerDisplayName }
      : undefined,
    lastMessageId: input.lastMessageId ?? undefined,
    availableActions: input.availableActions,
    unreadForCurrentUser: input.unread,
    snoozedForCurrentUserUntil: input.snoozedUntil ?? undefined,
    currentUserRestrictedByIgnore: false,
    lastMessagePreview: input.preview,
    createdAt: input.createdAt,
    updatedAt: input.updatedAt,
    sla: {
      state: mapSlaState(input.responseSla?.state ?? input.slaState),
      dueAt: (input.responseSla ? input.responseSla.dueAt : input.slaDueAt) ?? undefined,
      kind: input.responseSla?.kind ?? undefined,
      previouslyBreached: input.responseSla?.historicallyBreached,
      remainingBusinessSeconds: input.responseSla?.remainingBusinessSeconds ?? undefined,
      operational: deadline ? {
        id: deadline.id, kind: deadline.kind, state: deadline.state, dueAt: Date.parse(deadline.dueAt),
        targetMillis: deadline.targetMillis,
        warningAt: deadline.warningAt === null ? null : Date.parse(deadline.warningAt),
        observedAt: Date.parse(deadline.observedAt), receivedAt: performance.now(),
        clockValidUntil: Date.parse(deadline.clockValidUntil), remainingMillis: deadline.remainingMillis,
        businessIntervals: deadline.businessIntervals?.map((range) => ({
          start: Date.parse(range.start), end: Date.parse(range.end),
        })) ?? null,
      } : undefined,
    },
    ignoreVotes: { current: input.ignoreScore, required: 2, voters: [] },
    metadata: { priority: "Nieustalony", category: "", product: "", environment: "", tags: [] },
    waitingUntil: input.waitingUntil ?? undefined,
    activity: [],
  }
}

export function mapCaseListItem(item: CaseListItem): InboxCase {
  const preview = item.lastMessagePreview ?? ""
  return {
    ...commonCase({
      ...item,
      subject: preview || item.reference,
      preview,
      unread: item.unreadForCurrentUser,
      lastMessageId: item.lastMessageId,
    }),
    lastMessageAt: item.lastMessageAt ?? undefined,
    lastMessageDeleted: item.lastMessageDeleted ?? false,
    lastMessageAuthor: item.lastMessageAuthor ?? undefined,
    lastMessageKind: item.lastMessageKind?.toLowerCase() as InboxCase["lastMessageKind"],
    lastMessageFile: item.lastMessageFile ?? undefined,
    searchMatch: item.searchMatch ?? undefined,
  }
}

export function mapCaseDetail(detail: CaseDetail): InboxCase {
  return {
    ...commonCase({
      id: detail.id,
      reference: detail.reference,
      status: detail.status,
      workflowStatus: detail.workflowStatus,
      closureReason: detail.closureReason,
      customerId: detail.customer.id,
      customerName: detail.customer.name,
      channelName: detail.channel.name,
      provider: detail.integration.provider,
      ownerUserId: detail.owner.id,
      ownerDisplayName: detail.owner.displayName,
      responseSla: detail.responseSla,
      operationalDeadline: detail.operationalDeadline,
      slaState: detail.sla?.state ?? null,
      slaDueAt: detail.sla?.firstResponseDueAt ?? null,
      ignoreScore: detail.ignoreScore,
      waitingUntil: detail.waitingUntil,
      createdAt: detail.createdAt,
      updatedAt: detail.updatedAt,
      subject: detail.reference,
      preview: "",
      unread: false,
      snoozedUntil: detail.personalState.snoozedUntil,
      availableActions: detail.availableActions,
    }),
    snoozedForCurrentUserAt: detail.personalState.snoozedAt ?? undefined,
    currentUserHasActiveIgnoreVote: detail.currentUserHasActiveIgnoreVote ?? false,
    relatedCase: detail.relatedCase.reference
      ? { id: detail.relatedCase.id ?? undefined, reference: detail.relatedCase.reference, subject: detail.relatedCase.reference }
      : undefined,
    resolutionCategory: detail.resolutionCategory ?? undefined,
    replyWindowClosesAt: detail.replyWindowClosesAt ?? undefined,
    integration: {
      name: detail.integration.displayName,
      workspace: detail.integration.workspaceName ?? detail.integration.workspaceExternalId ?? undefined,
      ...(/^tdlib-account(:|$)/.test(detail.integration.workspaceExternalId ?? "") ? { telegramAccount: true } : {}),
      externalChannelId: detail.channel.externalChannelId,
    },
  }
}

export function mapCaseMessage(message: CaseMessage, caseId?: string): InboxMessage
export function mapCaseMessage(caseId: string, message: CaseMessage): InboxMessage
export function mapCaseMessage(first: CaseMessage | string, second?: string | CaseMessage): InboxMessage {
  const message = typeof first === "string" ? second as CaseMessage : first
  const caseId = typeof first === "string" ? first : typeof second === "string" ? second : undefined
  return {
    id: message.id,
    kind: message.kind.toLowerCase() as InboxMessage["kind"],
    sender: message.authorName ?? undefined,
    body: message.body,
    format: message.bodyFormat === "MARKDOWN" ? "markdown" : undefined,
    createdAt: message.providerCreatedAt ?? message.createdAt,
    addedAt: message.createdAt,
    recoverySource: message.recoverySource ?? undefined,
    replyable: message.replyable ?? false,
    reactions: message.reactions?.length ? message.reactions : undefined,
    canReact: message.canReact ?? false,
    mutation: message.mutation ? {
      isAuthor: message.mutation.isAuthor, canEdit: message.mutation.canEdit, canDelete: message.mutation.canDelete,
      revision: message.mutation.revision, editUnavailable: message.mutation.editUnavailable ?? undefined,
      deleteUnavailable: message.mutation.deleteUnavailable ?? undefined, operationId: message.mutation.operationId ?? undefined,
      action: message.mutation.action?.toLowerCase() as "edit" | "delete" | undefined,
      state: message.mutation.state?.toLowerCase() as NonNullable<InboxMessage["mutation"]>["state"],
      errorCode: message.mutation.errorCode ?? undefined, canRetry: message.mutation.canRetry,
    } : undefined,
    edited: Boolean(message.editedAt),
    deleted: Boolean(message.deletedAt),
    deliveryStatus: message.deliveryStatus?.toLowerCase() as InboxMessage["deliveryStatus"],
    retryAllowed: message.retryAllowed ?? false,
    deliveryErrorCode: message.deliveryErrorCode ?? undefined,
    nextRetryAt: message.nextRetryAt ?? undefined,
    attachments: message.attachments.map((item) => {
      const url = caseId && item.scanStatus === "CLEAN"
        ? "/api/v1/cases/" + encodeURIComponent(caseId) + "/attachments/" + encodeURIComponent(item.id)
        : undefined
      return {
        id: item.id,
        fileName: item.fileName,
        size: formatBytes(item.sizeBytes),
        type: item.detectedContentType?.startsWith("image/") ? "image" : "document",
        scanStatus: item.scanStatus,
        failureStage: item.failureStage ?? undefined,
        processingStage: item.processingStage ?? undefined,
        requiredSlackScope: item.requiredSlackScope ?? undefined,
        errorCode: item.errorCode ?? undefined,
        downloadUrl: url,
        previewUrl: url && supportsInlineImage(item.detectedContentType) ? url + "/preview" : undefined,
        viewer: url ? fileViewer(item.detectedContentType, item.fileName) : undefined,
      }
    }),
  }
}

function mapPendingAttachment(uploaded: AttachmentUploadResponse): InboxPendingAttachment {
  return {
    id: uploaded.attachmentId, fileName: uploaded.filename, size: formatBytes(uploaded.sizeBytes),
    sizeBytes: uploaded.sizeBytes, type: uploaded.contentType?.startsWith("image/") ? "image" : "document",
    scanStatus: uploaded.scanStatus.toLowerCase() as InboxPendingAttachment["scanStatus"],
    scanError: uploaded.scanError,
  }
}

function formatBytes(bytes: number): string {
  if (bytes < 1024) return `${bytes} B`
  if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(1)} KB`
  return `${(bytes / (1024 * 1024)).toFixed(1)} MB`
}

export function createApiInboxRepository(transport: ApiTransport): InboxRepository {
  const client = createApiClient(transport)
  const uploadedByDraft = new WeakMap<object, Map<File, InboxPendingAttachment>>()
  const repository: InboxRepository = {
    async mutateMessage(messageId, input) {
      const receipt = await client.mutateCaseMessage({ messageId, "Idempotency-Key": input.idempotencyKey,
        body: { action: input.action === "edit" ? "EDIT" : "DELETE", body: input.body ?? null,
          ...(input.bodyFormat ? { bodyFormat: input.bodyFormat === "markdown" ? "MARKDOWN" as const : "PLAIN_TEXT" as const } : {}), expectedRevision: input.expectedRevision } })
      return { operationId: receipt.operationId }
    },
    async getMentionTargets(caseId) {
      return client.getCaseMentionTargets({ caseId })
    },
    async setReaction(messageId, emoji, active) {
      await client.setCaseMessageReaction({ messageId, body: { emoji: emoji as MessageReactionInput["emoji"], active } })
    },
    async retryMessageMutation(messageId, operationId, idempotencyKey) {
      const receipt = await client.retryCaseMessageMutation({ messageId, operationId, "Idempotency-Key": idempotencyKey })
      return { operationId: receipt.operationId }
    },
    async bulk(input) {
      if (!input.caseIds.length || input.caseIds.length > 1000) throw new Error(t("Select 1 to 1000 Cases."))
      const results: import("../inbox").InboxBulkResult[] = []
      for (let offset = 0; offset < input.caseIds.length; offset += 100) {
        const response = await client.bulkCases({
          "Idempotency-Key": `${input.idempotencyKey}:${offset / 100}`,
          body: { caseIds: input.caseIds.slice(offset, offset + 100), action: input.action, targetUserId: input.targetUserId ?? null },
        })
        results.push(...response.items)
      }
      return results
    },
    async list(cursor, query = {}, pageSize = 50) {
      const page = await client.listCases({
        cursor,
        limit: pageSize,
        view: query.view?.toUpperCase() as "ACTIVE" | "SNOOZED" | undefined,
        quickView: query.quickView?.toUpperCase() as "UNASSIGNED" | "MINE" | "SLA" | "ALL" | undefined,
        mine: query.mine,
        unassigned: query.unassigned,
        unread: query.unread,
        slaAttention: query.slaAttention,
        status: query.status?.toUpperCase() as CaseListItem["status"] | undefined,
        workflowStatus: query.workflowStatus,
        actionableQueue: query.actionableQueue,
        statusScope: query.statusScope?.toUpperCase() as "ALL" | "ACTIVE" | "TERMINAL" | undefined,
        customerId: query.customerId,
        channelId: query.channelId,
        provider: query.provider?.toUpperCase() as CaseListItem["provider"] | undefined,
        ownerId: query.ownerId,
        search: query.search,
        sort: query.sort === "sla_due" ? "SLA_DUE" : undefined,
      })
      return {
        items: page.items.map(mapCaseListItem), nextCursor: page.nextCursor ?? undefined, quickViewCounts: page.quickViewCounts,
        attentionRefreshInMs: page.nextAttentionAt && page.observedAt
          ? Date.parse(page.nextAttentionAt) - Date.parse(page.observedAt) : undefined,
      }
    },
    async listSlaReminders() {
      const page = await client.listOperationalSlaReminders()
      return { unreadCount: page.unreadCount, items: page.items.map((item) => ({
        id: item.id, caseId: item.caseId, reference: item.reference, kind: item.kind,
        channel: mapApiChannel(item.provider), remindedAt: item.remindedAt, unread: item.unread,
      })) }
    },
    async markSlaRemindersRead(deadlineId) {
      await client.readOperationalSlaReminders({ body: { deadlineId } })
    },
    async getFilterOptions() {
      const options = await client.getCaseFilterOptions()
      return {
        customers: options.customers,
        channels: options.channels,
        owners: options.owners,
        providers: options.providers.map((provider) => provider.toLowerCase() as Channel),
      }
    },
    async getCase(caseId) {
      return mapCaseDetail(await client.getCaseDetail({ caseId }))
    },
    async getMessages(caseId, before) {
      const page = await client.getCaseMessages({ caseId, before, limit: 50, includeInternalNotes: true })
      return { items: page.items.map((message) => mapCaseMessage(message, caseId)), nextCursor: page.nextCursor ?? undefined }
    },
    async getActivity(caseId, cursor) {
      const page = await client.getCaseActivity({ caseId, cursor, limit: 50 })
      return {
        items: page.items.map((item): InboxActivity => ({
          id: item.id,
          label: item.actionDescription,
          createdAt: item.occurredAt,
          author: item.actorLabel,
          action: item.action,
          snoozedAt: item.snoozedAt ?? undefined,
          snoozedUntil: item.snoozedUntil ?? undefined,
          historicalSlaBreach: item.historicalSlaBreach,
        })),
        nextCursor: page.nextCursor ?? undefined,
      }
    },
    async markRead(caseId, messageId) {
      await client.markCaseRead({ caseId, body: { messageId } })
    },
    async markAllResolvedRead(provider) {
      await client.markResolvedCasesRead({ "Idempotency-Key": crypto.randomUUID(), provider: provider?.toUpperCase() as CaseListItem["provider"] | undefined })
    },
    async claim(caseId) {
      try {
        await client.claimCase({ caseId, "Idempotency-Key": crypto.randomUUID() })
      } catch (error) {
        if (error instanceof ApiHttpError && error.status === 409 && error.problem?.code === "CASE_ALREADY_CLAIMED") {
          throw new InboxConflictError()
        }
        throw error
      }
    },
    async ignore(caseId, input) {
      await client.ignoreCase({
        caseId,
        "Idempotency-Key": crypto.randomUUID(),
        body: { reason: input.reason ?? null },
      })
    },
    async resolve(caseId, input) {
      await client.resolveCase({
        caseId,
        "Idempotency-Key": input.idempotencyKey ?? crypto.randomUUID(),
        body: { resolutionCategory: input.category as CaseResolutionCategory | undefined },
      })
    },
    async snooze(caseId, input) {
      const intent = typeof input === "string" ? { until: input } : input
      const { idempotencyKey, ...body } = intent
      await client.snoozeCase({
        caseId,
        "Idempotency-Key": idempotencyKey ?? crypto.randomUUID(),
        body,
      })
    },
    async cancelSnooze(caseId) {
      await client.cancelCaseSnooze({ caseId, "Idempotency-Key": crypto.randomUUID() })
    },
    async listAssignees(caseId) {
      return (await client.listCaseAssignees({ caseId })).map((item) => ({
        id: item.id,
        displayName: item.displayName,
        eligible: item.eligible,
        ignoreWeight: item.ignoreWeight,
        ignoreWeightValidUntil: item.ignoreWeightValidUntil ?? undefined,
      }))
    },
    async assign(caseId, userId, reassign) {
      const input = { caseId, "Idempotency-Key": crypto.randomUUID(), body: { targetUserId: userId } }
      if (reassign) await client.reassignCase(input)
      else await client.assignCase(input)
    },
    async unassign(caseId) {
      await client.unassignCase({ caseId, "Idempotency-Key": crypto.randomUUID() })
    },
    reopen(caseId, idempotencyKey) {
      return client.reopenCase({ caseId, "Idempotency-Key": idempotencyKey })
    },
    async forceResolve(caseId, input) {
      await client.forceResolveCase({
        caseId,
        "Idempotency-Key": input.idempotencyKey ?? crypto.randomUUID(),
        body: { resolutionCategory: input.category as CaseResolutionCategory | undefined },
      })
    },
    async addInternalNote(caseId, input) {
      await client.addCaseInternalNote({ caseId, "Idempotency-Key": input.idempotencyKey, body: { body: input.body } })
    },
    async sendMessage(caseId, input) {
      if (input.simulateFailure) throw new Error(t("Symulowanie błędu jest dostępne wyłącznie w trybie demonstracyjnym."))
      const body = input.body.trim()
      const attachments = input.attachments ?? []
      if (!body && attachments.length === 0) throw new Error(t("Wiadomość nie może być pusta."))
      const files = attachments.filter((attachment): attachment is File => attachment instanceof File)
      const pending = attachments.filter((attachment): attachment is InboxPendingAttachment => !(attachment instanceof File) && "id" in attachment && "scanStatus" in attachment)
      if (files.length + pending.length !== attachments.length) throw new Error(t("Nieobsługiwany format załącznika."))
      if (pending.some((attachment) => attachment.scanStatus !== "clean")) throw new Error(t("Wiadomość może zawierać tylko poprawnie zeskanowane załączniki."))
      const limitError = attachmentLimitError(files, pending.map((attachment) => attachment.sizeBytes))
      if (limitError) throw limitError

      // A lost response may already have committed the message. Keep the same
      // attachment IDs when the composer retries its unchanged submission.
      const uploaded = uploadedByDraft.get(input) ?? new Map<File, InboxPendingAttachment>()
      uploadedByDraft.set(input, uploaded)
      for (const file of files) {
        const previous = uploaded.get(file)
        if (previous?.scanStatus === "clean") continue
        const result = !previous
          ? await repository.uploadAttachment(caseId, file)
          : previous.scanStatus === "infected" || previous.scanError?.startsWith("POLICY_")
            ? previous
            : mapPendingAttachment(await client.retryCaseAttachmentScan({ caseId, attachmentId: previous.id }))
        uploaded.set(file, result)
        if (result.scanStatus !== "clean") {
          let key = "Trwa skanowanie pliku {{value0}}. Spróbuj ponownie za chwilę."
          if (result.scanStatus === "infected") key = "W pliku {{value0}} wykryto zagrożenie."
          else if (result.scanError?.startsWith("POLICY_")) key = "Typ pliku {{value0}} jest niedozwolony."
          else if (result.scanStatus === "error") key = "Nie udało się zeskanować pliku {{value0}}. Spróbuj ponownie."
          throw new Error(t(key, { value0: file.name }))
        }
      }
      const accepted = await client.sendCaseMessage({
        caseId,
        "Idempotency-Key": input.idempotencyKey ?? crypto.randomUUID(),
        body: { body, bodyFormat: input.bodyFormat === "markdown" ? "MARKDOWN" : "PLAIN_TEXT", attachmentIds: [...pending, ...uploaded.values()].map((item) => item.id),
          replyToMessageId: input.replyToMessageId },
      })
      const history = await client.getCaseMessages({ caseId, limit: 50 })
      const persisted = history.items.find((message) => message.id === accepted.messageId)
      if (!persisted) throw new Error(t("Wysłana wiadomość nie pojawiła się w historii case’u."))
      uploadedByDraft.delete(input)
      return mapCaseMessage(persisted, caseId)
    },
    async uploadAttachment(caseId, file) {
      const body = new FormData()
      body.append("file", file)
      try {
        return mapPendingAttachment(await client.uploadCaseAttachment({ caseId, body }))
      } catch (error) {
        if (error instanceof ApiHttpError) {
          if (error.problem?.code === "ATTACHMENT_TYPE_REJECTED") {
            throw new Error(t("Typ pliku {{value0}} jest niedozwolony.", { value0: file.name }))
          }
          if (error.status === 413 || error.problem?.code === "ATTACHMENT_TOO_LARGE") {
            throw new Error(t("Pojedynczy plik nie może przekraczać 25 MiB."))
          }
        }
        throw error
      }
    },
    async removePendingAttachment(caseId, attachmentId) {
      await client.removePendingCaseAttachment({ caseId, attachmentId })
    },
    async retryMessage(messageId, idempotencyKey) {
      await client.retryMessageDelivery({
        messageId,
        "Idempotency-Key": idempotencyKey ?? crypto.randomUUID(),
      })
    },
  }
  return repository
}

export const apiInboxRepository = createApiInboxRepository(browserApiTransport)
