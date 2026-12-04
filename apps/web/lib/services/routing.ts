import type { RoutingCatalog, RoutingRule, RoutingRuleInput } from "@/lib/domain/routing"

/** DEC-ROUTING-RULES-001: administrator routing rules and the personal "away until" setting. */
export interface RoutingRepository {
  catalog(): Promise<RoutingCatalog>
  create(input: RoutingRuleInput): Promise<RoutingRule>
  update(id: string, input: RoutingRuleInput): Promise<RoutingRule>
  remove(id: string): Promise<void>
  reorder(ids: string[]): Promise<RoutingCatalog>
  /** The ISO time the signed-in person is away until, or null when they are available. */
  getAway(): Promise<string | null>
  setAway(until?: string): Promise<string | null>
}
