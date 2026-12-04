import type {
  ApiAssignmentRuleAdminServiceCatalog, ApiAssignmentRuleAdminServiceRuleInput, ApiAssignmentRuleAdminServiceRuleView, ApiTransport,
} from "@usi/api-client/generated"
import { createApiClient } from "@usi/api-client/generated"
import type { RoutingCatalog, RoutingRule, RoutingRuleInput } from "@/lib/domain/routing"
import type { RoutingRepository } from "../routing"
import { browserApiTransport } from "./http-transport"

export function mapRoutingRule(view: ApiAssignmentRuleAdminServiceRuleView): RoutingRule {
  return {
    id: view.id ?? "",
    position: view.position,
    name: view.name ?? "",
    enabled: view.enabled,
    channelIds: view.channelIds ?? [],
    customerIds: view.customerIds ?? [],
    phrases: view.phrases ?? [],
    topics: view.topics ?? [],
    targetType: view.targetType === "ROUND_ROBIN" ? "round_robin" : "user",
    targetUserIds: view.targetUserIds ?? [],
    lastAssignedUserId: view.lastAssignedUserId ?? undefined,
    version: view.version,
  }
}

export function mapRoutingCatalog(catalog: ApiAssignmentRuleAdminServiceCatalog): RoutingCatalog {
  return {
    rules: (catalog.rules ?? []).map(mapRoutingRule).filter((rule) => rule.id),
    people: (catalog.people ?? []).flatMap((person) => person.id ? [{
      id: person.id, displayName: person.displayName ?? "", assignable: person.assignable, awayUntil: person.awayUntil ?? undefined,
    }] : []),
  }
}

function toBody(input: RoutingRuleInput): ApiAssignmentRuleAdminServiceRuleInput {
  return {
    name: input.name.trim(),
    enabled: input.enabled,
    channelIds: input.channelIds,
    customerIds: input.customerIds,
    phrases: input.phrases,
    topics: input.topics,
    targetType: input.targetType === "round_robin" ? "ROUND_ROBIN" : "USER",
    targetUserIds: input.targetUserIds,
    version: input.version,
  }
}

export function createRoutingRepository(transport: ApiTransport): RoutingRepository {
  const client = createApiClient(transport)
  return {
    async catalog() {
      return mapRoutingCatalog(await client.apiAssignmentRuleControllerList())
    },
    async create(input) {
      return mapRoutingRule(await client.apiAssignmentRuleControllerCreate({ body: toBody(input) }))
    },
    async update(id, input) {
      return mapRoutingRule(await client.apiAssignmentRuleControllerUpdate({ ruleId: id, body: toBody(input) }))
    },
    async remove(id) {
      await client.apiAssignmentRuleControllerDelete({ ruleId: id })
    },
    async reorder(ids) {
      return mapRoutingCatalog(await client.apiAssignmentRuleControllerReorder({ body: { ruleIds: ids } }))
    },
    async getAway() {
      return (await client.apiAwayStatusControllerGet()).awayUntil ?? null
    },
    async setAway(until) {
      return (await client.apiAwayStatusControllerSave({ body: until ? { awayUntil: until } : {} })).awayUntil ?? null
    },
  }
}

export const apiRoutingRepository = createRoutingRepository(browserApiTransport)
