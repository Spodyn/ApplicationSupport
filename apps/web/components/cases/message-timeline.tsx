"use client"

import Link from "next/link"
import { Lock, RotateCcw, UserRound } from "lucide-react"
import type { InboxActivity, InboxMessage } from "@/lib/domain/inbox"
import { deliveryStatusLabels } from "@/lib/domain/labels"
import { deliveryPresentation } from "@/lib/i18n/delivery-presentation"
import { useT } from "@/lib/i18n/provider"
import type { useInboxWorkflow } from "@/lib/services/queries"
import { InitialsAvatar } from "@/components/design-system/initials-avatar"
import { MessageMutationControls } from "./message-mutation-controls"
import { MessageAttachments } from "./message-attachments"
import { MessageReactions } from "./message-reactions"
import { MessageBody } from "./rich-message"
import { compactTimeLabel, timeLabel, type CasePresentation } from "./case-presentation"
import { MessageTranslationLine } from "./ai-assist"
import type { CaseTranslations } from "@/lib/domain/ai"

/** Shared workflow changes shown between messages; personal and message events stay in history. */
const timelineAction = /^CASE_(CLAIM|ASSIGN|REASSIGN|UNASSIGN|RESOLVE|FORCE_RESOLVE|REOPEN|IGNORE)/

type Entry =
  | { type: "message"; at: number; message: InboxMessage }
  | { type: "event"; at: number; event: InboxActivity }

export function timelineEntries(messages: InboxMessage[], activity: InboxActivity[], hasOlderMessages: boolean): Entry[] {
  const oldest = messages.length ? Date.parse(messages[0].createdAt) : 0
  const events: Entry[] = activity
    .filter((event) => event.action && timelineAction.test(event.action))
    .map((event): Entry => ({ type: "event", at: Date.parse(event.createdAt), event }))
    // Events older than the loaded history would appear at the wrong place.
    .filter((entry) => !hasOlderMessages || entry.at >= oldest)
    .sort((left, right) => left.at - right.at)
  const result: Entry[] = []
  let next = 0
  for (const message of messages) {
    const at = Date.parse(message.createdAt)
    while (next < events.length && events[next].at < at) result.push(events[next++])
    result.push({ type: "message", at, message })
  }
  return [...result, ...events.slice(next)]
}

export interface TimelineTranslations {
  data: CaseTranslations
  /** Translation is on and the monthly limit is not reached. */
  available: boolean
  pendingId?: string
  onTranslate: (messageId: string) => void
}

export function MessageTimeline({ item, messages, activity, hasOlderMessages, workflow, canManageIntegrations, currentUserName, newMessageId, onReply, inlineReply, readOnly, translations }: {
  item: CasePresentation
  messages: InboxMessage[]
  activity: InboxActivity[]
  hasOlderMessages: boolean
  workflow: ReturnType<typeof useInboxWorkflow>
  canManageIntegrations: boolean
  currentUserName?: string
  newMessageId?: string
  onReply?: (message: InboxMessage) => void
  inlineReply?: boolean
  /** Earlier linked Case history: no message actions and no workflow events from the current Case. */
  readOnly?: boolean
  /** DEC-TRANSLATION-001: detected languages, translations and originals of translated replies. */
  translations?: TimelineTranslations
}) {
  const t = useT()
  return (
    <div className="flex w-full flex-col gap-3.5">
      {timelineEntries(messages, activity, hasOlderMessages).map((entry) => {
        if (entry.type === "event") {
          return (
            <p key={`event-${entry.event.id}`} data-timeline-event={entry.event.action} className="usi-sysmsg">
              <UserRound aria-hidden="true" className="size-[13px] shrink-0" />
              <span>{t(entry.event.label)} · {t(entry.event.author ?? "System")} · <time dateTime={entry.event.createdAt}>{compactTimeLabel(entry.event.createdAt)}</time></span>
            </p>
          )
        }
        const message = entry.message
        const sender = message.sender || t(message.kind === "support" ? "Wsparcie" : message.kind === "customer" ? "Klient" : "System")
        const time = <time className="usi-tm" dateTime={message.createdAt} title={timeLabel(message.createdAt)}>{compactTimeLabel(message.createdAt)}</time>
        if (message.kind === "internal_note") {
          return (
            <article key={message.id} data-message-kind="internal_note" data-side="out" className="usi-msg">
              <span aria-hidden="true" className="flex size-8 shrink-0 items-center justify-center text-[var(--usi-nlb)]"><Lock className="size-[15px]" /></span>
              <div className="usi-bub">
                <div className="usi-meta">
                  {time}
                  <span className="text-[12.5px] font-semibold text-[var(--usi-nlb)]">{t("Notatka wewnętrzna")} · <span data-message-author>{message.sender}</span></span>
                </div>
                <p className="usi-body">{message.body}</p>
              </div>
            </article>
          )
        }
        if (message.kind === "system") {
          return (
            <article key={message.id} data-message-id={message.id} data-message-kind="system" className="usi-sysmsg flex-wrap justify-center !gap-1">
              <div className="min-w-0 whitespace-pre-wrap [overflow-wrap:anywhere]"><MessageBody message={message} slack={item.platform === "slack"} /></div>
              <span className="sr-only" data-message-author>{sender}</span>
              <span aria-hidden="true">·</span>
              {time}
              <MessageAttachments attachments={message.attachments} canManageIntegrations={canManageIntegrations} />
            </article>
          )
        }
        const outgoing = message.kind === "support"
        const isNew = message.id === newMessageId
        return (
          <article key={message.id} data-message-id={message.id} data-message-kind={message.kind} data-side={outgoing ? "out" : "in"}
            data-new={isNew || undefined} data-message-deleted={message.deleted || undefined}
            aria-label={message.deleted ? t("Usunięta wiadomość") : undefined}
            className={message.deleted ? "usi-msg grayscale" : "usi-msg"}>
            <InitialsAvatar name={sender} size={32} tone={outgoing && sender === currentUserName ? "me" : "soft"} />
            <BubbleShell readOnly={readOnly} message={message} caseId={item.id}
              onReply={onReply && message.replyable && !message.deleted ? () => onReply(message) : undefined}
              footer={<>
                {inlineReply && onReply && message.replyable && message.kind === "customer" && !message.deleted && (
                  <button type="button" className="usi-btn usi-btn-g usi-btn-sm mt-1" onClick={() => onReply(message)}>
                    {t("Odpowiedz na wiadomość")}
                  </button>
                )}
                <MessageAttachments attachments={message.attachments} canManageIntegrations={canManageIntegrations} />
                <MessageReactions message={message} caseId={item.id} readOnly={readOnly} />
                <DeliveryNotice message={message} canManageIntegrations={canManageIntegrations} />
                {message.retryAllowed && !readOnly && <button type="button" onClick={() => workflow.retryMessage.mutate(message.id)} disabled={workflow.retryMessage.isPending} className="usi-btn usi-btn-sm usi-btn-danger mt-2"><RotateCcw className="size-3.5" aria-hidden="true" /> {t("Ponów wysyłkę")}</button>}
              </>}>
                <div className="usi-meta">
                  {!outgoing && <b data-message-author>{sender}</b>}
                  {time}
                  {message.deliveryStatus && <span>{outgoing ? "· " : ""}{t(deliveryStatusLabels[message.deliveryStatus])}</span>}
                  {message.edited && <span>· {t("Edytowano")}</span>}
                  {outgoing && <b data-message-author>{sender}</b>}
                  {isNew && <span className="usi-chip h-[18px] bg-primary text-[10.5px] text-primary-foreground">{t("Nowa")}</span>}
                </div>
                {message.deleted && <p className="mt-1 text-xs italic text-muted-foreground">{t("Wiadomość została usunięta.")}</p>}
                {message.recoverySource && <p data-recovery-source={message.recoverySource} className="mt-1 text-xs font-medium text-[var(--usi-orange)]" title={message.addedAt ? `${t("Dodano do HDInbox")}: ${new Date(message.addedAt).toLocaleString()}` : undefined}>{t("Pominięta wiadomość · odzyskana przez resync")}</p>}
                {message.body && <div className={message.deleted ? "usi-body !text-muted-foreground" : "usi-body"}>
                  <MessageBody message={message} slack={item.platform === "slack"} />
                </div>}
                {translations && !message.deleted && <MessageTranslationLine
                  translation={outgoing ? translations.data.outbound[message.id] : translations.data.inbound[message.id]}
                  available={translations.available} pending={translations.pendingId === message.id}
                  onTranslate={() => translations.onTranslate(message.id)} />}
            </BubbleShell>
          </article>
        )
      })}
    </div>
  )
}

function BubbleShell({ readOnly, children, footer, ...controls }: Parameters<typeof MessageMutationControls>[0] & { readOnly?: boolean }) {
  if (!readOnly) return <MessageMutationControls {...controls} footer={footer}>{children}</MessageMutationControls>
  return <div className="usi-bub">{children}{footer}</div>
}

function DeliveryNotice({ message, canManageIntegrations }: { message: InboxMessage; canManageIntegrations: boolean }) {
  const t = useT()
  const presentation = deliveryPresentation(message.deliveryErrorCode)
  if (message.deliveryStatus === "queued" && message.nextRetryAt) {
    return (
      <p className="mt-2 text-xs text-[var(--usi-rkt)]">
        {t(presentation.retryMessage ?? "Zaplanowano automatyczne ponowienie.")}{" "}
        {t("Następna próba: {{time}}", { time: timeLabel(message.nextRetryAt) })}
      </p>
    )
  }
  if (message.deliveryStatus !== "failed") return null
  return (
    <div className="mt-2 text-xs text-destructive">
      <p>{t(presentation.message)}</p>
      {presentation.requiredScope && canManageIntegrations && (
        <p>{t("Brakujące uprawnienie Slacka: {{scope}}", { scope: presentation.requiredScope })}</p>
      )}
      {presentation.integration && canManageIntegrations && (
        <Link className="mt-1 inline-block underline" href="/settings?tab=integrations">{t("Otwórz ustawienia integracji")}</Link>
      )}
    </div>
  )
}
