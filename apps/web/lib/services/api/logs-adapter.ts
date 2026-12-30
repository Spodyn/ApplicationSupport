import type { ApiAuditLogViewServiceEntry, ApiTransport } from "@usi/api-client/generated"
import { createApiClient } from "@usi/api-client/generated"
import type { LogChange, LogEntry, LogKind } from "@/lib/domain/logs"
import type { LogRepository } from "../logs"
import { browserApiTransport } from "./http-transport"

const kindToApi = { audit: "AUDIT", app: "APP" } as const satisfies Record<LogKind, string>
const text = (value: unknown) => value === undefined || value === null ? "" : Array.isArray(value) ? value.join(", ") : String(value)

function metadata(value: string | null | undefined): Record<string, unknown> {
  try {
    const parsed: unknown = JSON.parse(value || "{}")
    return parsed && typeof parsed === "object" && !Array.isArray(parsed) ? parsed as Record<string, unknown> : {}
  } catch {
    return {}
  }
}

/** Entries written before the common format kept the two values under their own names. */
const pairs = [["previousPermissions", "newPermissions", "permissions"], ["previousMode", "mode", "mode"], ["before", "after", "mode"]] as const

function changes(data: Record<string, unknown>): LogChange[] {
  if (Array.isArray(data.changes)) {
    return data.changes.filter((item): item is Record<string, unknown> => Boolean(item) && typeof item === "object").map((item) => ({
      field: text(item.field), hidden: item.hidden === true,
      ...(item.hidden === true ? {} : { before: text(item.before), after: text(item.after) }),
    }))
  }
  return pairs.filter(([before, after]) => before in data && after in data)
    .map(([before, after, field]) => ({ field, before: text(data[before]), after: text(data[after]), hidden: false }))
}

export function mapLogEntry(entry: ApiAuditLogViewServiceEntry): LogEntry {
  const data = metadata(entry.metadataJson)
  return {
    id: entry.id ?? "",
    occurredAt: entry.occurredAt ?? "",
    actorType: entry.actorType ?? "SYSTEM",
    actorEmail: entry.actorEmail ?? undefined,
    actorName: entry.actorName ?? undefined,
    action: entry.action ?? "",
    subject: entry.subject ?? undefined,
    caseId: entry.caseId ?? undefined,
    caseReference: entry.caseReference ?? undefined,
    failed: entry.failed ?? false,
    errorCode: entry.errorCode ?? undefined,
    httpStatus: entry.httpStatus ?? undefined,
    correlationId: entry.correlationId ?? undefined,
    changes: changes(data),
    details: [data.route && `${text(data.method)} ${text(data.route)}`, data.address && `IP ${text(data.address)}`].filter((item): item is string => Boolean(item)),
  }
}

const nextDay = (day: string) => new Date(Date.parse(`${day}T00:00:00Z`) + 86_400_000).toISOString()

export function createLogRepository(transport: ApiTransport): LogRepository {
  const client = createApiClient(transport)
  return {
    async search(kind, filters, cursor, limit = 50) {
      const page = await client.apiAuditLogViewControllerSearch({
        kind: kindToApi[kind], limit, errorsOnly: filters.errorsOnly,
        ...(filters.from ? { from: `${filters.from}T00:00:00Z` } : {}),
        ...(filters.to ? { to: nextDay(filters.to) } : {}),
        ...(filters.person ? { person: filters.person } : {}),
        ...(filters.action ? { action: filters.action } : {}),
        ...(filters.search.trim() ? { search: filters.search.trim() } : {}),
        ...(cursor ? { cursor } : {}),
      })
      return { items: (page.items ?? []).map(mapLogEntry), nextCursor: page.nextCursor ?? undefined }
    },
    async options(kind) {
      const options = await client.apiAuditLogViewControllerOptions({ kind: kindToApi[kind] })
      return { actions: options.actions ?? [], people: options.people ?? [] }
    },
  }
}

export const apiLogRepository = createLogRepository(browserApiTransport)
