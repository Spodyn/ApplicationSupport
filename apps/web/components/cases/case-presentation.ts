import { locale } from "@/lib/i18n/catalog"
import { slackMessagePreview } from "@/lib/security/external-message"
import { deadlineProgress, formatDeadlineDuration, operationalClock } from "@/lib/domain/operational-sla"
import type { InboxCase } from "@/lib/domain/inbox"
import { inboxStatusLabels, inboxWorkflowStatusLabels } from "@/lib/domain/inbox"
import type { Channel } from "@/lib/domain/shared"

export type SlaTone = "ok" | "warning" | "breached" | "paused"
export type StatusTone = "breached" | "info" | "verification" | "new" | "terminal"
/** Colour of a queue card: its urgency, or `terminal` for closed work. */
export type CardTone = SlaTone | "terminal"

type Translate = (key: string, values?: Record<string, unknown>) => string

export type CasePresentation = {
  id: string
  reference: string
  author: string
  company: string
  owner: string
  ownerId?: string
  terminal: boolean
  preview: string
  time?: string
  platform: Channel
  source: string
  status: string
  statusTone: StatusTone
  sla: string
  slaTitle?: string
  slaTone: SlaTone
  slaDueAt?: string
  /** Share of the current deadline window already used, 0–100. */
  slaProgress?: number
  unread: boolean
  unassigned: boolean
  /** Personal Snooze deadline of the viewer, shown on the card while it lasts. */
  snoozedUntil?: string
  /** Server-side search hit in a message body or internal note. */
  searchMatch?: string
}

export const statusChipClass: Record<StatusTone, string> = {
  breached: "usi-c-br",
  info: "usi-c-in",
  verification: "usi-c-vi",
  new: "usi-c-ok",
  terminal: "usi-c-pa",
}

export function cardTone(item: CasePresentation): CardTone {
  return item.terminal ? "terminal" : item.slaTone
}

export function providerLabel(provider: Channel) {
  return ({ slack: "Slack", teams: "Microsoft Teams", telegram: "Telegram", email: "E-mail", whatsapp: "WhatsApp", discord: "Discord", teams_personal: "Teams Free" })[provider] ?? provider
}

export function timeLabel(value: string): string {
  return new Intl.DateTimeFormat(locale(), { dateStyle: "short", timeStyle: "short" }).format(new Date(value))
}

function sameDay(left: Date, right: Date) {
  return left.getFullYear() === right.getFullYear() && left.getMonth() === right.getMonth() && left.getDate() === right.getDate()
}

/** Today shows the time only; older activity keeps the date so it stays unambiguous. */
export function compactTimeLabel(value: string, now = new Date()): string {
  const date = new Date(value)
  return new Intl.DateTimeFormat(locale(), sameDay(date, now)
    ? { hour: "2-digit", minute: "2-digit" }
    : { day: "2-digit", month: "2-digit", hour: "2-digit", minute: "2-digit" }).format(date)
}

export function longDateTimeLabel(value: string): string {
  return new Intl.DateTimeFormat(locale(), { dateStyle: "medium", timeStyle: "short" }).format(new Date(value))
}

/** "Pierwsza odpowiedź za 6 min" / "Kolejna odpowiedź spóźniona o 18 min" instead of FRT/NRT jargon. */
function deadlineLabel(kind: string | undefined, overdue: boolean, countdown: string, clock: string, t: Translate) {
  if (kind === "FRT") return overdue ? t("Pierwsza odpowiedź spóźniona o {{duration}}", { duration: countdown }) : t("Pierwsza odpowiedź za {{duration}}", { duration: countdown })
  if (kind === "NRT") return overdue ? t("Kolejna odpowiedź spóźniona o {{duration}}", { duration: countdown }) : t("Kolejna odpowiedź za {{duration}}", { duration: countdown })
  return `${clock} · ${overdue ? t("Po terminie o {{duration}}", { duration: countdown }) : countdown}`
}

export function toPresentation(record: InboxCase, t: Translate, now: number): CasePresentation {
  const statusTone: StatusTone = record.status === "resolved" || record.status === "ignored" ? "terminal"
    : record.status === "new" ? "new" : record.status === "verification" ? "verification"
    : record.status === "waiting_for_customer" ? "info" : "breached"
  const terminal = record.status === "resolved" || record.status === "ignored"
  const operational = record.sla.operational
  const reading = operational ? operationalClock(operational, now) : undefined
  const followUp = operational?.kind === "FOLLOW_UP"
  const paused = !operational && record.sla.state === "paused"
  const overdue = reading?.overdue ?? record.sla.state === "breached"
  const warning = reading?.warning ?? record.sla.state === "at_risk"
  const dueAt = operational ? new Date(operational.dueAt).toISOString() : record.sla.dueAt
  const remaining = record.sla.remainingBusinessSeconds ?? 0
  const kind = followUp ? undefined : operational?.kind ?? record.sla.kind
  const clock = followUp ? t("Kontakt z klientem") : kind ?? "SLA"
  // English uses the compact "h / min / sec" units that fit the queue cards.
  const countdown = formatDeadlineDuration(reading?.seconds ?? Math.ceil(Math.max(0, overdue ? -remaining : remaining)),
    locale() === "en-GB" ? "en" : locale(), overdue)
  const slaTone: SlaTone = terminal || paused || !dueAt ? "paused" : overdue ? followUp ? "warning" : "breached"
    : warning ? "warning" : followUp ? "paused" : "ok"
  const company = record.customer.id === "unassigned" ? record.sourceChannel : record.customer.name
  const bodyPreview = record.lastMessagePreview.trim()
  const preview = record.lastMessageDeleted ? t("Wiadomość została usunięta.") : bodyPreview
    ? record.platform === "slack" ? slackMessagePreview(bodyPreview) : bodyPreview
    : record.lastMessageFile ? t("Plik: {{value0}}", { value0: record.lastMessageFile }) : ""
  const used = operational ? deadlineProgress(operational, now) : overdue ? 1 : undefined
  const slaProgress = terminal || used === undefined ? undefined : used * 100
  return {
    id: record.id,
    reference: record.reference,
    author: record.lastMessageAuthor || t(record.lastMessageKind === "support" ? "Wsparcie" :
      record.lastMessageKind === "system" ? "System" : "Klient"),
    company,
    owner: record.owner?.fullName ?? t("Nieprzypisane"),
    ownerId: record.owner?.id,
    terminal,
    preview,
    time: record.lastMessageAt ?? (record.lastMessageId || bodyPreview ? record.createdAt : undefined),
    platform: record.platform,
    source: record.sourceChannel?.trim() || t("Nazwa kanału niedostępna"),
    status: t(record.workflowStatus ? inboxWorkflowStatusLabels[record.workflowStatus] : inboxStatusLabels[record.status]),
    statusTone,
    sla: paused && !terminal ? `SLA · ${t("Wstrzymane")}` : dueAt && !terminal
      ? deadlineLabel(kind, overdue, countdown, clock, t)
      : t("SLA -"),
    // The industry abbreviation stays available on hover for people who know it.
    slaTitle: dueAt && !terminal ? (kind === "FRT" || kind === "NRT" ? `${kind} · ${timeLabel(dueAt)}` : timeLabel(dueAt)) : undefined,
    slaDueAt: dueAt && !terminal ? dueAt : undefined,
    slaTone,
    slaProgress,
    unread: record.unreadForCurrentUser,
    unassigned: !record.owner,
    snoozedUntil: record.snoozedForCurrentUserUntil && !terminal ? record.snoozedForCurrentUserUntil : undefined,
    searchMatch: record.searchMatch,
  }
}
