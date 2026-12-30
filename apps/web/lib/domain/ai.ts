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
  aiAvailable: false, aiQuotaExhausted: false, translationAvailable: false, translationLimitReached: false, targetLanguage: "pl", topics: [], caseTagsAvailable: false,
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
  if (code === "RATE_LIMITED") return feature === "ai" ? "Limit AI na dziś wyczerpany" : "Osiągnięto miesięczny limit tłumaczeń."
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
