/**
 * DEC-ROUTING-RULES-001: routing rules give a new Case its owner when it is created. The backend evaluates them in
 * order; a rule matches when ANY of its conditions match (a rule without conditions matches every new Case), and
 * round-robin skips people who are away or inactive. A rule only sets the owner.
 */

export type RoutingTargetType = "user" | "round_robin"

export interface RoutingRule {
  id: string
  position: number
  name: string
  enabled: boolean
  channelIds: string[]
  customerIds: string[]
  phrases: string[]
  /** AI topics (DEC-AI-GEMINI-001); checked once background classification has picked a topic. */
  topics: string[]
  targetType: RoutingTargetType
  targetUserIds: string[]
  lastAssignedUserId?: string
  version: number
}

export interface RoutingPerson {
  id: string
  displayName: string
  assignable: boolean
  awayUntil?: string
}

export interface RoutingCatalog {
  rules: RoutingRule[]
  people: RoutingPerson[]
}

export interface RoutingRuleInput {
  name: string
  enabled: boolean
  channelIds: string[]
  customerIds: string[]
  phrases: string[]
  topics: string[]
  targetType: RoutingTargetType
  targetUserIds: string[]
  version?: number
}

export const maxPhraseLength = 100

/** Moves one item to a new index (drag and drop or the arrow buttons). */
export function moveItem<T>(items: readonly T[], from: number, to: number): T[] {
  if (from === to || from < 0 || from >= items.length || to < 0 || to >= items.length) return [...items]
  const next = [...items]
  const [moved] = next.splice(from, 1)
  next.splice(to, 0, moved)
  return next
}

/** Phrases typed one per line or separated by commas; blanks and case-insensitive repeats are dropped. */
export function parsePhrases(text: string): string[] {
  const seen = new Set<string>()
  return text.split(/[\n,]/).map((phrase) => phrase.trim()).filter((phrase) => {
    const key = phrase.toLocaleLowerCase()
    if (!phrase || seen.has(key)) return false
    seen.add(key)
    return true
  })
}

/** True when a person is away now (an away time in the past no longer counts). */
export function isAway(person: Pick<RoutingPerson, "awayUntil"> | undefined, now = Date.now()) {
  return Boolean(person?.awayUntil && Date.parse(person.awayUntil) > now)
}

/** Who round-robin would pick next, mirroring the backend: after the last assignee, skipping unavailable people. */
export function nextRoundRobin(rule: Pick<RoutingRule, "targetUserIds" | "lastAssignedUserId">, people: RoutingPerson[], now = Date.now()) {
  const targets = rule.targetUserIds
  if (!targets.length) return undefined
  const start = rule.lastAssignedUserId ? targets.indexOf(rule.lastAssignedUserId) + 1 : 0
  for (let offset = 0; offset < targets.length; offset++) {
    const id = targets[(start + offset) % targets.length]
    const person = people.find((item) => item.id === id)
    if (person?.assignable && !isAway(person, now)) return id
  }
  return undefined
}

export function validateRule(input: RoutingRuleInput): string | undefined {
  if (!input.name.trim()) return "Podaj nazwę reguły."
  if (!input.targetUserIds.length) return "Wybierz co najmniej jedną osobę."
  if (input.targetType === "user" && input.targetUserIds.length !== 1) return "Reguła dla jednej osoby wymaga dokładnie jednej osoby."
  if (input.phrases.some((phrase) => phrase.length > maxPhraseLength)) return "Fraza może mieć najwyżej 100 znaków."
  return undefined
}

function pad(value: number) {
  return String(value).padStart(2, "0")
}

/** ISO time → value for an <input type="datetime-local"> in the browser's time zone. */
export function toLocalInput(iso: string) {
  const date = new Date(iso)
  return `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())}T${pad(date.getHours())}:${pad(date.getMinutes())}`
}

/** Next working morning at 09:00 local time — the default end of an absence. */
export function defaultAwayUntil(now = new Date()) {
  const next = new Date(now)
  next.setDate(next.getDate() + 1)
  while (next.getDay() === 0 || next.getDay() === 6) next.setDate(next.getDate() + 1)
  next.setHours(9, 0, 0, 0)
  return next
}
