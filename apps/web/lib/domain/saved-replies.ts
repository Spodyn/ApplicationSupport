import type { Channel } from "./shared"

export type SavedReplyScope = "personal" | "team"
export type SavedReplyLanguage = "pl" | "en"

export interface SavedReply {
  id: string
  scope: SavedReplyScope
  /** True for the current user's own personal reply. */
  mine: boolean
  name: string
  shortcut?: string
  category?: string
  language: SavedReplyLanguage
  /** Canonical format: plain text with **bold**, "- " lists and [text](https://link). */
  body: string
  archived: boolean
  usageCount: number
  lastUsedAt?: string
  updatedAt?: string
  version: number
  /** Server decision: personal replies by their author, team replies by administrators. */
  editable: boolean
}

export interface SavedReplyInput {
  scope?: SavedReplyScope
  name: string
  shortcut?: string
  category?: string
  language: SavedReplyLanguage
  body: string
  version?: number
}

export interface BusinessHoursSummary {
  timezone: string
  /** ISO day of week: 1 = Monday … 7 = Sunday. */
  intervals: Array<{ dayOfWeek: number; start: string; end: string }>
}

export interface SavedReplyCatalog {
  replies: SavedReply[]
  businessHours?: BusinessHoursSummary
}

export const replyVariables = ["klient", "osoba", "agent", "kanał", "numer_sprawy", "godziny_pracy"] as const
export type ReplyVariable = (typeof replyVariables)[number]
export type ReplyContext = Partial<Record<ReplyVariable, string | undefined>>

export const replyVariableLabels: Record<ReplyVariable, string> = {
  klient: "Nazwa klienta",
  osoba: "Imię autora wiadomości",
  agent: "Twoje imię",
  kanał: "Kanał",
  numer_sprawy: "Numer sprawy",
  godziny_pracy: "Godziny pracy",
}

const variablePattern = /\{\{\s*([\p{L}_]+)\s*\}\}/gu

function isVariable(name: string): name is ReplyVariable {
  return (replyVariables as readonly string[]).includes(name)
}

/**
 * Substitutes known variables. A variable without a value stays as {{name}} so the composer can highlight it
 * and block sending until the agent fills it in; it is never sent empty.
 */
export function fillVariables(body: string, context: ReplyContext): { text: string; missing: ReplyVariable[] } {
  const missing: ReplyVariable[] = []
  const text = body.replace(variablePattern, (match, raw: string) => {
    const name = raw.toLowerCase()
    if (!isVariable(name)) return match
    const value = context[name]?.trim()
    if (value) return value
    if (!missing.includes(name)) missing.push(name)
    return `{{${name}}}`
  })
  return { text, missing }
}

/** Known variables still present in a draft (unfilled placeholders). */
export function unresolvedVariables(text: string): ReplyVariable[] {
  const found: ReplyVariable[] = []
  for (const match of text.matchAll(variablePattern)) {
    const name = match[1].toLowerCase()
    if (isVariable(name) && !found.includes(name)) found.push(name)
  }
  return found
}

const boldPattern = /\*\*(.+?)\*\*/g
const linkPattern = /\[([^\]\n]+)\]\((https?:\/\/[^\s)]+)\)/g
const bulletPattern = /^[ \t]*[-*][ \t]+/gm

export function hasFormatting(body: string) {
  return /\*\*.+?\*\*/.test(body) || /\[[^\]\n]+\]\(https?:\/\/[^\s)]+\)/.test(body) || /^[ \t]*[-*][ \t]+/m.test(body)
}

/**
 * One canonical template, translated to what each platform renders: Slack mrkdwn, Teams markdown, and plain
 * text for Telegram (sent without entities) and e-mail (plain-text SMTP).
 */
export function formatForPlatform(body: string, platform: Channel): { text: string; markdown: boolean } {
  if (platform === "teams") return { text: body.replace(bulletPattern, "- "), markdown: hasFormatting(body) }
  const bullets = body.replace(bulletPattern, "• ")
  if (platform === "slack") {
    return { text: bullets.replace(boldPattern, "*$1*").replace(linkPattern, "<$2|$1>"), markdown: hasFormatting(body) }
  }
  return { text: bullets.replace(boldPattern, "$1").replace(linkPattern, "$1 ($2)"), markdown: false }
}

const dayNames: Record<SavedReplyLanguage, string[]> = {
  pl: ["pon.", "wt.", "śr.", "czw.", "pt.", "sob.", "niedz."],
  en: ["Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun"],
}

/** "pon.–pt. 08:00–16:00" — consecutive days with the same hours are grouped. */
export function formatBusinessHours(summary: BusinessHoursSummary | undefined, language: SavedReplyLanguage): string | undefined {
  if (!summary || summary.intervals.length === 0) return undefined
  const byDay = new Map<number, string>()
  for (const interval of [...summary.intervals].sort((a, b) => a.dayOfWeek - b.dayOfWeek || a.start.localeCompare(b.start))) {
    const hours = `${interval.start.slice(0, 5)}–${interval.end.slice(0, 5)}`
    byDay.set(interval.dayOfWeek, byDay.has(interval.dayOfWeek) ? `${byDay.get(interval.dayOfWeek)}, ${hours}` : hours)
  }
  const groups: Array<{ from: number; to: number; hours: string }> = []
  for (const day of [1, 2, 3, 4, 5, 6, 7]) {
    const hours = byDay.get(day)
    if (!hours) continue
    const last = groups.at(-1)
    if (last && last.to === day - 1 && last.hours === hours) last.to = day
    else groups.push({ from: day, to: day, hours })
  }
  const names = dayNames[language]
  return groups.map((group) => `${names[group.from - 1]}${group.to > group.from ? `–${names[group.to - 1]}` : ""} ${group.hours}`).join(", ")
}

const fold = (value: string) => value.normalize("NFD").replace(/\p{M}/gu, "").toLowerCase()

/** Matches name, shortcut and body, ignoring case and Polish diacritics; shortcut prefix matches rank first. */
export function searchReplies(replies: SavedReply[], query: string): SavedReply[] {
  const needle = fold(query.trim().replace(/^\//, ""))
  const active = replies.filter((reply) => !reply.archived)
  if (!needle) return active
  const scored = active.flatMap((reply) => {
    const shortcut = fold(reply.shortcut ?? "")
    const score = shortcut.startsWith(needle) ? 0 : fold(reply.name).includes(needle) ? 1 : shortcut.includes(needle) ? 2
      : fold(reply.body).includes(needle) || fold(reply.category ?? "").includes(needle) ? 3 : -1
    return score < 0 ? [] : [{ reply, score }]
  })
  return scored.sort((a, b) => a.score - b.score || a.reply.name.localeCompare(b.reply.name)).map((item) => item.reply)
}
