/**
 * DEC-AI-GEMINI-001 / DEC-TRANSLATION-001: optional AI assistance (summary, reply suggestion, background topic and
 * urgency) and translation on click. Both are off until an administrator turns them on and the server has a key.
 * The server decides availability; the UI only hides what the status says is unavailable.
 */

export interface AiStatus {
  aiAvailable: boolean
  aiQuotaExhausted: boolean
  translationAvailable: boolean
  translationLimitReached: boolean
  /** The organization's language: what customer messages are translated into. */
  targetLanguage: string
  topics: string[]
  /** DEC-AI-CASE-TAGS-001: resolved Cases get a tag, also when the assistant itself is off. */
  caseTagsAvailable: boolean
  /** DEC-AI-LIMIT-001: nothing more is sent this month. */
  aiLimitReached: boolean
}

export interface AiAdminSettings {
  aiEnabled: boolean
  translationEnabled: boolean
  translationMonthlyLimit: number
  topics: string[]
  version: number
  aiConfigured: boolean
  aiProvider?: string
  aiQuotaExhausted: boolean
  translationConfigured: boolean
  translationUsedThisMonth: number
  translationWarning: boolean
  tagOnClose: boolean
  aiLimitCents: number
  /** Millionths of a US dollar. */
  aiCostMicroUsd: number
  aiRequestsThisMonth: number
}

export interface AiSettingsInput {
  aiEnabled: boolean
  translationEnabled: boolean
  translationMonthlyLimit: number
  topics: string[]
  version: number
  tagOnClose: boolean
}

export interface CaseInsight {
  caseId: string
  topic?: string
  urgent: boolean
}

/** Per message: the detected language of a customer message, its translation once requested, or the original of a translated reply. */
export interface MessageTranslation {
  messageId: string
  direction: "inbound" | "outbound"
  sourceLanguage?: string
  targetLanguage?: string
  text?: string
}

export interface CaseTranslations {
  targetLanguage: string
  inbound: Record<string, MessageTranslation>
  outbound: Record<string, MessageTranslation>
}

export const unavailableAiStatus: AiStatus = {
  aiAvailable: false, aiQuotaExhausted: false, translationAvailable: false, translationLimitReached: false, targetLanguage: "pl", topics: [], caseTagsAvailable: false, aiLimitReached: false,
}

export const maxTopics = 30
export const maxTopicLength = 60
export const translationLimitRange = { min: 1_000, max: 100_000_000 } as const
export const maxTranslatedCharacters = 5_000

/** Topics typed one per line; blanks and case-insensitive repeats are dropped. */
export function parseTopics(text: string): string[] {
  const seen = new Set<string>()
  return text.split("\n").map((topic) => topic.trim()).filter((topic) => {
    const key = topic.toLocaleLowerCase()
    if (!topic || seen.has(key)) return false
    seen.add(key)
    return true
  })
}

/** What is wrong with the topic list before saving, or undefined. */
export function topicsProblem(topics: string[]): string | undefined {
  if (topics.length > maxTopics) return "Możesz dodać najwyżej {{max}} tematów."
  if (topics.some((topic) => topic.length > maxTopicLength)) return "Temat może mieć najwyżej {{length}} znaków."
  return undefined
}

/** Share of the monthly translation limit already used, 0–100. */
export function translationUsagePercent(used: number, limit: number) {
  if (limit <= 0) return 100
  return Math.min(100, Math.max(0, Math.round((used / limit) * 100)))
}

export const maxAiLimitCents = 100_000

/** "2,50" and "2.5" both mean 250 cents; undefined when it is not an amount from 0 to the maximum. */
export function usdToCents(text: string): number | undefined {
  if (!/^\d{1,4}([.,]\d{1,2})?$/.test(text.trim())) return undefined
  const cents = Math.round(Number(text.trim().replace(",", ".")) * 100)
  return cents <= maxAiLimitCents ? cents : undefined
}

/** Small amounts keep more digits, so a few requests do not look free. */
export function formatUsd(microUsd: number, locale: string) {
  const digits = microUsd > 0 && microUsd < 1_000_000 ? 4 : 2
  return (microUsd / 1_000_000).toLocaleString(locale, { style: "currency", currency: "USD", minimumFractionDigits: 2, maximumFractionDigits: digits })
}

/** Share of the monthly AI limit already used; it says 100 only once the limit is really reached. */
export function aiLimitPercent(costMicroUsd: number, limitCents: number) {
  const limit = limitCents * 10_000
  if (costMicroUsd >= limit) return 100
  return Math.min(99, Math.round((costMicroUsd / limit) * 100))
}

/** Why the AI buttons are inactive although AI is on, or undefined. */
export function aiPauseReason(status: Pick<AiStatus, "aiLimitReached" | "aiQuotaExhausted">): string | undefined {
  if (status.aiLimitReached) return "Limit AI na ten miesiąc wyczerpany"
  return status.aiQuotaExhausted ? "Limit AI na dziś wyczerpany" : undefined
}

/** A language's name in the interface language, e.g. "angielski"; falls back to the code. */
export function languageName(code: string | undefined, interfaceLanguage: string) {
  if (!code) return ""
  try {
    return new Intl.DisplayNames([interfaceLanguage === "en" ? "en-GB" : "pl-PL"], { type: "language" }).of(code) ?? code
  } catch {
    return code
  }
}

/** Groups the server's translation items by message for the timeline. */
export function groupTranslations(targetLanguage: string, items: MessageTranslation[]): CaseTranslations {
  const result: CaseTranslations = { targetLanguage, inbound: {}, outbound: {} }
  for (const item of items) {
    if (!item.messageId) continue
    result[item.direction][item.messageId] = item
  }
  return result
}

/** Interface copy for AI and translation problem codes; other codes use the generic message. */
export function aiProblemText(code: string | undefined, feature: "ai" | "translation"): string | undefined {
  if (code === "RATE_LIMITED") return feature === "ai" ? "Limit AI wyczerpany" : "Osiągnięto miesięczny limit tłumaczeń."
  if (code === "CONFLICT") return feature === "ai" ? "Funkcje AI są wyłączone." : "Tłumaczenie jest wyłączone."
  if (code === "PROVIDER_FAILURE") return feature === "ai" ? "Usługa AI jest chwilowo niedostępna. Spróbuj ponownie później." : "Usługa tłumaczenia jest chwilowo niedostępna. Spróbuj ponownie później."
  return undefined
}

/** The reply language offered for "Send in …": the language of the latest customer message that differs from ours. */
export function replyLanguage(translations: CaseTranslations | undefined, customerMessageIds: string[]): string | undefined {
  if (!translations) return undefined
  for (const id of [...customerMessageIds].reverse()) {
    const language = translations.inbound[id]?.sourceLanguage
    if (language && language !== translations.targetLanguage) return language
  }
  return undefined
}
