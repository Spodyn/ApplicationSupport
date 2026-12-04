import type { ApiSavedReplyServiceSavedReplyCatalog, ApiSavedReplyServiceSavedReplyInput, ApiSavedReplyServiceSavedReplyView, ApiTransport } from "@usi/api-client/generated"
import { createApiClient } from "@usi/api-client/generated"
import type { SavedReply, SavedReplyCatalog, SavedReplyInput } from "@/lib/domain/saved-replies"
import type { SavedReplyRepository } from "../saved-replies"
import { browserApiTransport } from "./http-transport"

export function mapSavedReply(view: ApiSavedReplyServiceSavedReplyView): SavedReply {
  return {
    id: view.id ?? "",
    scope: view.scope === "TEAM" ? "team" : "personal",
    mine: view.mine,
    name: view.name ?? "",
    shortcut: view.shortcut ?? undefined,
    category: view.category ?? undefined,
    language: view.language === "en" ? "en" : "pl",
    body: view.body ?? "",
    archived: view.archived,
    usageCount: view.usageCount,
    lastUsedAt: view.lastUsedAt ?? undefined,
    updatedAt: view.updatedAt ?? undefined,
    version: view.version,
    editable: view.editable,
  }
}

export function mapSavedReplyCatalog(catalog: ApiSavedReplyServiceSavedReplyCatalog): SavedReplyCatalog {
  const hours = catalog.businessHours
  return {
    replies: (catalog.replies ?? []).map(mapSavedReply).filter((reply) => reply.id),
    businessHours: hours?.timezone ? {
      timezone: hours.timezone,
      intervals: (hours.intervals ?? []).flatMap((interval) => interval.start && interval.end
        ? [{ dayOfWeek: interval.dayOfWeek, start: interval.start, end: interval.end }] : []),
    } : undefined,
  }
}

function toBody(input: SavedReplyInput): ApiSavedReplyServiceSavedReplyInput {
  const optional = (value?: string) => value?.trim() ? value.trim() : undefined
  return {
    scope: input.scope === "team" ? "TEAM" : input.scope === "personal" ? "PERSONAL" : undefined,
    name: input.name.trim(),
    shortcut: optional(input.shortcut),
    category: optional(input.category),
    language: input.language,
    body: input.body,
    version: input.version,
  }
}

export function createSavedReplyRepository(transport: ApiTransport): SavedReplyRepository {
  const client = createApiClient(transport)
  return {
    async list(includeArchived = false) {
      return mapSavedReplyCatalog(await client.apiSavedReplyControllerList({ includeArchived }))
    },
    async create(input) {
      return mapSavedReply(await client.apiSavedReplyControllerCreate({ body: toBody(input) }))
    },
    async update(id, input) {
      return mapSavedReply(await client.apiSavedReplyControllerUpdate({ replyId: id, body: toBody(input) }))
    },
    async setArchived(id, archived) {
      return mapSavedReply(await client.apiSavedReplyControllerArchive({ replyId: id, body: { archived } }))
    },
    async recordUse(id) {
      await client.apiSavedReplyControllerRecordUse({ replyId: id })
    },
  }
}

export const apiSavedReplyRepository = createSavedReplyRepository(browserApiTransport)
