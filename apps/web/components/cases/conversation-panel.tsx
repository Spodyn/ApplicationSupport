"use client"

import { useImperativeHandle, useLayoutEffect, useRef, useState, type Ref, type RefObject } from "react"
import { AlarmClock, ArrowLeft, Check, Languages, PanelRight, RotateCcw, ShieldCheck, Sparkles, ThumbsDown, UserRound } from "lucide-react"
import type { InboxActivity, InboxCase, InboxMessage } from "@/lib/domain/inbox"
import { localSnoozeDateTime, validCustomSnooze, type SnoozeBusinessPreset } from "@/lib/domain/snooze"
import { attachmentLimitError } from "@/lib/services/attachment-limits"
import type { InboxSendInput } from "@/lib/services/inbox"
import {
  useAiReplySuggestion, useAiStatus, useAiSummary, useCaseTranslations, useCurrentUser, useInboxAssignees, useRecordTranslationOrigin,
  useTranslateMessage, type useInboxWorkflow,
} from "@/lib/services/queries"
import { aiError, userError } from "@/lib/i18n/errors"
import { languageName, replyLanguage } from "@/lib/domain/ai"
import { useLanguagePreference, useT } from "@/lib/i18n/provider"
import { cn } from "@/lib/utils"
import { Dialog, DialogContent, DialogTitle } from "@/components/ui/dialog"
import { InitialsAvatar } from "@/components/design-system/initials-avatar"
import { notify } from "@/components/design-system/notify"
import { channelLabels } from "@/lib/domain/labels"
import { applyMentions, hasRichFormatting, richWords } from "@/lib/domain/rich-text"
import { acceptsAttachments, acceptsFormatting, acceptsMentions, replyLengthLimit, whatsappWindowClosed } from "@/lib/domain/messaging-channels"
import type { ReplyContext } from "@/lib/domain/saved-replies"
import { useSendShortcut } from "@/lib/services/send-shortcut"
import { useInboxDraft } from "./inbox-drafts"
import { SnoozeOptions } from "./snooze-options"
import { MessageTimeline } from "./message-timeline"
import { Composer } from "./composer"
import { PreviousCaseHistory } from "./previous-case-history"
import { SnoozeTime } from "./case-details"
import { statusChipClass, type CasePresentation } from "./case-presentation"
import { ConversationSummary, SendTranslatedDialog } from "./ai-assist"

/** Keyboard shortcuts reach the open conversation through this handle; each returns false when unavailable. */
export interface ConversationShortcuts {
  reply: () => boolean
  note: () => boolean
  resolve: () => boolean
}

export function ConversationPanel({
  item, record, detailError, messages, messagesLoading, messagesError, hasOlderMessages, loadOlderMessages, activity, workflow, onBack, onRedirect, detailsOpen, onToggleDetails, detailsToggleRef, conversationTitleRef, className,
  shortcutsRef, onResolved,
}: {
  item: CasePresentation
  record?: InboxCase
  detailError: boolean
  messages: InboxMessage[]
  messagesLoading: boolean
  messagesError: boolean
  hasOlderMessages: boolean
  loadOlderMessages: () => void
  activity: InboxActivity[]
  workflow: ReturnType<typeof useInboxWorkflow>
  onBack: () => void
  onRedirect: (caseId: string) => void
  detailsOpen: boolean
  onToggleDetails: () => void
  detailsToggleRef: RefObject<HTMLButtonElement | null>
  conversationTitleRef: RefObject<HTMLHeadingElement | null>
  className: string
  shortcutsRef?: Ref<ConversationShortcuts>
  /** Called after this Case was resolved, so the inbox can open the next one in the current view. */
  onResolved?: () => void
}) {
  const t = useT()
  const [savedDraft, updateDraft] = useInboxDraft(item.id)
  const { body: draft, note: noteDraft, noteMode, files } = savedDraft
  const setDraft = (body: string) => updateDraft({ body, submission: undefined, ...(body.trim() ? {} : { mentions: undefined }) })
  const setNoteDraft = (note: string) => updateDraft({ note, noteKey: undefined })
  const setNoteMode = (noteMode: boolean) => updateDraft({ noteMode })
  const setFiles = (files: File[]) => updateDraft({ files, submission: undefined })
  const [noteError, setNoteError] = useState<Error | null>(null)
  const [sendError, setSendError] = useState<Error | null>(null)
  const [actionDialog, setActionDialog] = useState<"ignore" | "resolve" | "snooze" | "reopen" | "admin" | "force" | null>(null)
  const [actionText, setActionText] = useState("")
  const [resolutionCategory, setResolutionCategory] = useState("")
  const [snoozeUntil, setSnoozeUntil] = useState(() => localSnoozeDateTime(new Date(Date.now() + 60 * 60_000)))
  const [snoozeMinutes, setSnoozeMinutes] = useState<number | null>(60)
  const [snoozePreset, setSnoozePreset] = useState<SnoozeBusinessPreset | null>(null)
  const [assigneeId, setAssigneeId] = useState("")
  const [actionError, setActionError] = useState<Error | null>(null)
  // Remember whether the Case was unread when it was opened, so the new customer
  // message stays marked after the read acknowledgement.
  const [openedUnread] = useState(item.unread)
  const sending = useRef(false)
  const replyInput = useRef<HTMLTextAreaElement>(null)
  const workflowActionKey = useRef<string | null>(null)
  const canClaim = Boolean(record?.availableActions?.includes("CLAIM"))
  const canReply = Boolean(record?.availableActions?.includes("REPLY"))
  // DEC-NOTE-ANY-VIEWER-001: anyone who can open the Case may leave an internal note.
  const canNote = Boolean(record)
  const canIgnore = Boolean(record?.availableActions?.includes("IGNORE"))
  const canResolve = Boolean(record?.availableActions?.includes("RESOLVE"))
  const canReopen = Boolean(record?.availableActions?.includes("REOPEN"))
  const canSnooze = Boolean(record?.availableActions?.includes("SNOOZE"))
  // P2 #24 (DEC-SCREEN-REVIEW-P2-001): reassignment and force resolve are two separate admin actions with their own dialogs.
  const canReassign = Boolean(record?.availableActions?.some((action) => ["ASSIGN", "REASSIGN", "UNASSIGN"].includes(action)))
  const canForceResolve = Boolean(record?.availableActions?.includes("FORCE_RESOLVE"))
  const assignees = useInboxAssignees(record?.id, actionDialog === "admin")
  const { data: currentUser } = useCurrentUser()
  const sendShortcut = useSendShortcut(currentUser?.id)
  const canManageIntegrations = currentUser?.role === "admin" && currentUser.effectivePermissions.includes("manage_integrations")
  // DEC-AI-GEMINI-001 / DEC-TRANSLATION-001: the server's status decides which assistance is offered.
  const interfaceLanguage = useLanguagePreference().selectedLanguage
  const ai = useAiStatus().data
  const summary = useAiSummary(item.id)
  const suggestion = useAiReplySuggestion(item.id)
  const translations = useCaseTranslations(record?.id, Boolean(ai?.translationAvailable))
  const translateMessage = useTranslateMessage(item.id)
  const recordOrigin = useRecordTranslationOrigin(item.id)
  const [translatedOpen, setTranslatedOpen] = useState(false)
  const [translatedError, setTranslatedError] = useState<string | null>(null)
  const translatedAttempt = useRef<{ text: string; key: string } | null>(null)
  const availableAssignees = (assignees.data ?? []).filter((agent) => agent.eligible && agent.id !== record?.owner?.id)
  const validAssignee = availableAssignees.some((agent) => agent.id === assigneeId)
  const actionPending = workflow.ignore.isPending
    || workflow.resolve.isPending
    || workflow.snooze.isPending
    || workflow.assign.isPending
    || workflow.unassign.isPending
    || workflow.forceResolve.isPending
    || workflow.reopen.isPending

  const hasContent = noteMode ? Boolean(noteDraft.trim()) : Boolean(draft.trim() || files.length)
  const submitting = savedDraft.sending || workflow.sendMessage.isPending || workflow.addInternalNote.isPending

  // The selected target belongs to the draft, so it survives navigation together with the typed reply.
  const quotedId = savedDraft.replyToMessageId
  const setQuotedId = (replyToMessageId?: string) => updateDraft({ replyToMessageId, submission: undefined })
  const quoted = messages.find((message) => message.id === quotedId && !message.deleted)
  const lastCustomer = messages.findLast((message) => message.kind === "customer")
  const newMessageId = openedUnread && messages.at(-1)?.kind === "customer" ? messages.at(-1)?.id : undefined
  const channelReply = item.platform === "slack" ? t("Odpowiedź w wątku Slack")
    : item.platform === "teams" ? t("Odpowiedź w Microsoft Teams")
    : item.platform === "email" ? t("Odpowiedź e-mailem")
    : item.platform === "whatsapp" ? t("Odpowiedź w WhatsApp")
    : item.platform === "teams_personal" ? t("Odpowiedź w prywatnym Teams")
    : item.platform === "discord" ? t("Odpowiedź w Discordzie") : t("Odpowiedź w Telegramie")
  // The server withholds REPLY once the window closes; the banner only explains why (DEC-WHATSAPP-CHANNEL-001).
  const windowClosed = Boolean(record) && whatsappWindowClosed(item.platform, record?.replyWindowClosesAt)
  const replyTarget = lastCustomer?.sender ? `${channelReply} · ${lastCustomer.sender}` : channelReply
  const firstName = (name?: string) => name?.trim().split(/\s+/)[0]
  const replyContext: ReplyContext = {
    klient: record?.customer.id === "unassigned" ? undefined : item.company,
    osoba: firstName(quoted?.sender ?? lastCustomer?.sender),
    agent: firstName(currentUser?.fullName),
    kanał: channelLabels[item.platform],
    numer_sprawy: item.reference,
  }

  const addFiles = (selected: File[]) => {
    if (!canReply || noteMode || submitting || sending.current || !selected.length) return
    if (!acceptsAttachments(item.platform)) return
    const next = [...files, ...selected]
    const error = attachmentLimitError(next)
    setSendError(error ?? null)
    if (error) return
    setFiles(next)
  }

  /** Text without formatting is sent exactly as written. */
  const formatted = (text: string): Pick<InboxSendInput, "body" | "bodyFormat"> => {
    if (!acceptsFormatting(item.platform)) return { body: text, bodyFormat: "plain" }
    const body = acceptsMentions(item.platform) ? applyMentions(text, savedDraft.mentions) : text
    return { body, bodyFormat: hasRichFormatting(body) ? "markdown" : "plain" }
  }

  const send = async () => {
    if (!(noteMode ? canNote : canReply) || !hasContent || sending.current || submitting) return
    sending.current = true
    updateDraft({ sending: true })
    if (noteMode) {
      const noteKey = savedDraft.noteKey ?? crypto.randomUUID()
      updateDraft({ noteKey })
      setNoteError(null)
      try {
        await workflow.addInternalNote.mutateAsync({ body: noteDraft, idempotencyKey: noteKey })
        updateDraft({ note: "", noteKey: undefined })
      } catch (error) {
        setNoteError(error instanceof Error ? error : new Error(t("Nie udało się zapisać notatki.")))
      } finally {
        sending.current = false
        updateDraft({ sending: false })
      }
      return
    }
    const submission: InboxSendInput = savedDraft.submission ?? {
      ...formatted(draft), attachments: files, idempotencyKey: crypto.randomUUID(), replyToMessageId: quotedId,
    }
    updateDraft({ submission })
    setSendError(null)
    try {
      await workflow.sendMessage.mutateAsync(submission)
      updateDraft({ body: "", files: [], submission: undefined, replyToMessageId: undefined, mentions: undefined })
    } catch (error) {
      setSendError(error instanceof Error ? error : new Error(t("Nie udało się wysłać odpowiedzi.")))
    } finally {
      sending.current = false
      updateDraft({ sending: false })
    }
  }

  // The customer's language for "Wyślij po …": the latest customer message written in another language.
  const customerLanguage = ai?.translationAvailable
    ? replyLanguage(translations.data, messages.filter((message) => message.kind === "customer" && !message.deleted).map((message) => message.id))
    : undefined

  const suggestReply = () => suggestion.mutate(draft, {
    onSuccess: (text) => {
      if (!text.trim()) return
      updateDraft({ body: text, submission: undefined })
      requestAnimationFrame(() => replyInput.current?.focus())
    },
  })

  /** Sends only the reviewed translation, then keeps the agent's original next to the sent message. */
  const sendTranslated = async (translated: string) => {
    if (!canReply || !customerLanguage || sending.current || submitting || !translated.trim()) return
    sending.current = true
    updateDraft({ sending: true })
    setTranslatedError(null)
    // A retry of the same text reuses its key, so a lost response cannot send the reply twice.
    if (translatedAttempt.current?.text !== translated) translatedAttempt.current = { text: translated, key: crypto.randomUUID() }
    const original = draft
    try {
      const sent = await workflow.sendMessage.mutateAsync({
        ...formatted(translated), attachments: files, idempotencyKey: translatedAttempt.current.key, replyToMessageId: quotedId,
      })
      translatedAttempt.current = null
      updateDraft({ body: "", files: [], submission: undefined, replyToMessageId: undefined, mentions: undefined })
      setTranslatedOpen(false)
      if (sent.id) recordOrigin.mutate({ messageId: sent.id, originalText: original, targetLanguage: customerLanguage })
    } catch (error) {
      setTranslatedError(userError(error))
    } finally {
      sending.current = false
      updateDraft({ sending: false })
    }
  }

  const closeDialog = () => {
    setActionDialog(null)
    setActionError(null)
    workflowActionKey.current = null
  }

  const performAction = async () => {
    if (actionPending) return
    setActionError(null)
    let resolved = false
    try {
      if (actionDialog === "ignore") {
        await workflow.ignore.mutateAsync({ reason: actionText.trim() || undefined })
      } else if (actionDialog === "resolve") {
        workflowActionKey.current ??= crypto.randomUUID()
        await workflow.resolve.mutateAsync({ category: resolutionCategory || undefined, idempotencyKey: workflowActionKey.current })
        resolved = true
      } else if (actionDialog === "reopen") {
        workflowActionKey.current ??= crypto.randomUUID()
        const result = await workflow.reopen.mutateAsync(workflowActionKey.current)
        if (result.caseId !== item.id) onRedirect(result.caseId)
      } else if (actionDialog === "snooze") {
        if (snoozeMinutes === null && snoozePreset === null && !validCustomSnooze(snoozeUntil, Date.now())) {
          throw new Error(t("Odłożenie musi trwać od 1 minuty do 30 dni."))
        }
        workflowActionKey.current ??= crypto.randomUUID()
        await workflow.snooze.mutateAsync({
          ...(snoozePreset ? { preset: snoozePreset }
            : snoozeMinutes === null ? { until: new Date(snoozeUntil).toISOString() } : { durationMinutes: snoozeMinutes }),
          idempotencyKey: workflowActionKey.current,
        })
      }
      setActionDialog(null)
      setActionText("")
      workflowActionKey.current = null
      if (resolved) onResolved?.()
    } catch (error) {
      setActionError(error instanceof Error ? error : new Error(t("Nie udało się wykonać akcji.")))
    }
  }

  useImperativeHandle(shortcutsRef, () => ({
    reply: () => {
      if (!canReply || submitting) return false
      setNoteMode(false)
      requestAnimationFrame(() => replyInput.current?.focus())
      return true
    },
    note: () => {
      if (!canNote || submitting) return false
      setNoteMode(true)
      requestAnimationFrame(() => replyInput.current?.focus())
      return true
    },
    resolve: () => {
      if (!canResolve || actionPending) return false
      setActionDialog("resolve")
      return true
    },
  }))

  const performAdminAction = async (action: "assign" | "reassign" | "unassign" | "forceResolve") => {
    if (actionPending) return
    setActionError(null)
    try {
      if (action === "assign" || action === "reassign") {
        if (!validAssignee) throw new Error(t("Wybierz agenta."))
        await workflow.assign.mutateAsync({ userId: assigneeId, reassign: action === "reassign" })
      } else if (action === "unassign") {
        await workflow.unassign.mutateAsync()
      } else {
        workflowActionKey.current ??= crypto.randomUUID()
        await workflow.forceResolve.mutateAsync({ category: resolutionCategory || undefined, idempotencyKey: workflowActionKey.current })
      }
      setActionDialog(null)
      workflowActionKey.current = null
      if (action === "forceResolve") onResolved?.()
    } catch (error) {
      setActionError(error instanceof Error ? error : new Error(t("Nie udało się wykonać akcji administratora.")))
    }
  }

  const company = item.company !== item.source ? item.company : undefined
  const owner = record?.owner

  // Open a conversation at its newest message and follow new messages while the
  // agent stays near the bottom; scrolling up to read history pauses following.
  const scroller = useRef<HTMLDivElement>(null)
  const following = useRef(true)
  const scrolledCase = useRef<string | null>(null)
  const lastMessageId = messages.at(-1)?.id
  useLayoutEffect(() => {
    const element = scroller.current
    if (!element || messagesLoading || !lastMessageId) return
    const opened = scrolledCase.current !== item.id
    if (opened || following.current) {
      element.scrollTop = element.scrollHeight
      scrolledCase.current = item.id
      following.current = true
    }
  }, [item.id, lastMessageId, messagesLoading])

  return (
    <section className={cn(className, "conversation-panel min-h-0 min-w-0 flex-col bg-background")} aria-label={t("Rozmowa {{value0}}", { value0: item.company })}>
      <header data-case-action-region className="shrink-0 border-b border-border bg-background px-3 pb-3 pt-3.5 sm:px-6">
        <div className="flex min-w-0 flex-wrap items-center gap-2.5">
          <button type="button" onClick={onBack} className="usi-btn usi-btn-g usi-btn-i size-8 md:hidden" aria-label={t("Wróć do listy")}><ArrowLeft className="size-4" aria-hidden="true" /></button>
          <div className="min-w-0 flex-1 basis-40">
            <h2 ref={conversationTitleRef} tabIndex={-1} className="usi-h2 truncate">{item.source}</h2>
            {/* Wraps instead of truncating: customer, Case number and owner are what the agent looks for. */}
            <div className="mt-px flex min-w-0 flex-wrap items-center gap-x-1.5 gap-y-0.5 text-xs text-ink2">
              {company && <><span className="[overflow-wrap:anywhere]">{company}</span><span aria-hidden="true" className="text-muted-foreground">·</span></>}
              <span>{channelLabels[item.platform]}</span>
              <span aria-hidden="true" className="text-muted-foreground">·</span>
              <button type="button" data-case-reference className="usi-ref rounded hover:text-foreground" title={t("Kopiuj numer sprawy")}
                aria-label={t("Kopiuj numer sprawy {{reference}}", { reference: item.reference })}
                onClick={() => { void navigator.clipboard?.writeText(item.reference).then(() => notify.success(t("Skopiowano numer sprawy."))).catch(() => undefined) }}>{item.reference}</button>
              {record && <><span aria-hidden="true" className="text-muted-foreground">·</span>
                <span data-case-owner={owner?.id ?? "unassigned"} className="inline-flex min-w-0 items-center gap-1" title={t("Właściciel sprawy")}>
                  {owner ? <><InitialsAvatar name={owner.fullName} size={16} tone={owner.id === currentUser?.id ? "me" : "soft"} />
                    <span className="truncate"><span className="sr-only">{t("Właściciel sprawy")}: </span>{owner.fullName}</span></>
                    : <><UserRound className="size-3.5 shrink-0" aria-hidden="true" /><span className="truncate">{t("Nieprzypisane")}</span></>}
                </span></>}
            </div>
          </div>
          <span data-case-status data-status-tone={item.statusTone} className={cn("usi-chip", statusChipClass[item.statusTone])}>{item.status}</span>
          {item.slaTitle && <span data-sla-countdown data-sla-tone={item.slaTone} title={item.slaTitle} className="usi-chip usi-sl">{item.sla}</span>}
          <button ref={detailsToggleRef} type="button" onClick={onToggleDetails}
            className={cn("usi-btn usi-btn-i size-8", detailsOpen && "usi-btn-soft")} aria-label={t("Szczegóły sprawy")}
            aria-expanded={detailsOpen} aria-controls={detailsOpen ? "case-details" : undefined}><PanelRight className="size-4" aria-hidden="true" /></button>
        </div>
        <div className="mt-3 flex flex-wrap items-center gap-1.5">
          <button type="button" onClick={() => workflow.claim.mutate()} disabled={!canClaim || workflow.claim.isPending} aria-busy={workflow.claim.isPending} className="usi-btn usi-btn-sm"><UserRound className="size-4" aria-hidden="true" />{workflow.claim.isPending ? t("Przejmowanie…") : t("Przejmij")}</button>
          <button type="button" onClick={() => record?.snoozedForCurrentUserUntil ? workflow.cancelSnooze.mutate() : setActionDialog("snooze")} disabled={workflow.cancelSnooze.isPending || (!record?.snoozedForCurrentUserUntil && !canSnooze)} className="usi-btn usi-btn-sm"><AlarmClock className="size-4" aria-hidden="true" />{record?.snoozedForCurrentUserUntil ? t("Anuluj odłożenie") : t("Odłóż")}</button>
          <button type="button" onClick={() => setActionDialog("ignore")} disabled={!canIgnore} className="usi-btn usi-btn-sm"
            title={t("Sprawa zostanie zignorowana, gdy zagłosuje wymagana liczba osób. Zignorowana sprawa nie liczy się do SLA.")}><ThumbsDown className="size-4" aria-hidden="true" /> {record
            ? t(record.currentUserHasActiveIgnoreVote ? "Głos oddany ({{current}} z {{required}})" : "Zgłoś do zignorowania ({{current}} z {{required}})", { current: record.ignoreVotes.current, required: record.ignoreVotes.required })
            : t("Zgłoś do zignorowania")}</button>
          <button type="button" onClick={() => setActionDialog("resolve")} disabled={!canResolve} className="usi-btn usi-btn-sm usi-btn-p"><Check className="size-4" aria-hidden="true" strokeWidth={2} /> {t("Rozwiąż")}</button>
          {canReopen && <button type="button" onClick={() => setActionDialog("reopen")} className="usi-btn usi-btn-sm usi-btn-soft">
            <RotateCcw className="size-3.5" aria-hidden="true" />{t("Cofnij rozwiązanie")}
          </button>}
          {canReassign && <button type="button" onClick={() => setActionDialog("admin")} className="usi-btn usi-btn-sm usi-btn-adm"><ShieldCheck className="size-[15px]" aria-hidden="true" />{t("Przypisz innemu agentowi…")}</button>}
          {canForceResolve && <button type="button" onClick={() => setActionDialog("force")} className="usi-btn usi-btn-sm usi-btn-adm"><ShieldCheck className="size-[15px]" aria-hidden="true" />{t("Wymuś rozwiązanie…")}</button>}
          {ai?.aiAvailable && record && <button type="button" data-ai-summary-trigger onClick={() => summary.mutate()}
            disabled={summary.isPending || ai.aiQuotaExhausted || messages.length === 0} aria-busy={summary.isPending}
            title={ai.aiQuotaExhausted ? t("Limit AI na dziś wyczerpany") : t("Krótkie podsumowanie rozmowy przygotowane przez AI")}
            className="usi-btn usi-btn-sm usi-btn-g sm:ml-auto"><Sparkles className="size-4" aria-hidden="true" />{summary.isPending ? t("Podsumowywanie…") : t("Podsumuj")}</button>}
        </div>
        {record?.snoozedForCurrentUserUntil && <p className="mt-2 text-xs text-ink2" data-active-snooze>
          <SnoozeTime until={record.snoozedForCurrentUserUntil} from={record.snoozedForCurrentUserAt} />
        </p>}
        {detailError && <p role="alert" className="mt-2 text-xs text-destructive">{t("Nie udało się wczytać szczegółów case’u.")}</p>}
        {workflow.claim.isError && <p role="alert" className="mt-2 text-xs text-destructive">{userError(workflow.claim.error)}</p>}
        {(workflow.cancelSnooze.isError || workflow.retryMessage.isError) && <p role="alert" className="mt-2 text-xs text-destructive">{t("Nie udało się odświeżyć stanu sprawy.")}</p>}
      </header>
      <ConversationSummary text={summary.data} pending={summary.isPending} error={summary.error} onClose={() => summary.reset()} />

      <div ref={scroller} data-conversation-scroller onScroll={(event) => {
        const element = event.currentTarget
        following.current = element.scrollHeight - element.scrollTop - element.clientHeight < 80
      }} onLoadCapture={(event) => {
        // A picture gets its height only after it loads and would push the newest message out of view.
        if (following.current) event.currentTarget.scrollTop = event.currentTarget.scrollHeight
      }} className="usi-scroll min-h-0 min-w-0 flex-1 overflow-y-auto">
        <div className="mx-auto flex w-full max-w-[900px] flex-col gap-3.5 px-3 py-[18px] sm:px-6">
          {record?.relatedCase?.id && !hasOlderMessages && <PreviousCaseHistory key={record.relatedCase.id}
            related={{ ...record.relatedCase, id: record.relatedCase.id }} item={item} workflow={workflow}
            canManageIntegrations={canManageIntegrations} />}
          {hasOlderMessages && <button type="button" onClick={loadOlderMessages} className="usi-btn usi-btn-g usi-btn-sm self-center !text-link">{t("Wczytaj starsze wiadomości")}</button>}
          {messagesLoading ? <p role="status" className="text-[13px] text-muted-foreground">{t("Wczytywanie wiadomości…")}</p>
            : messagesError ? <p role="alert" className="text-[13px] text-destructive">{t("Nie udało się wczytać wiadomości.")}</p>
            : messages.length === 0 ? <p className="text-center text-[13px] text-muted-foreground">{t("Brak wiadomości.")}</p> : (
              <MessageTimeline item={item} messages={messages} activity={activity} hasOlderMessages={hasOlderMessages} workflow={workflow}
                inlineReply={item.platform === "telegram" && record?.integration?.telegramAccount}
                onReply={canReply && !noteMode && !submitting ? (message) => {
                  setQuotedId(message.id)
                  replyInput.current?.focus()
                } : undefined}
                canManageIntegrations={canManageIntegrations} currentUserName={currentUser?.fullName} newMessageId={newMessageId}
                translations={translations.data && {
                  data: translations.data,
                  available: Boolean(ai?.translationAvailable && !ai.translationLimitReached),
                  pendingId: translateMessage.isPending ? translateMessage.variables : undefined,
                  onTranslate: (messageId) => translateMessage.mutate(messageId, {
                    onError: (error) => notify.error(t("Nie udało się przetłumaczyć wiadomości."), aiError(error, "translation")),
                  }),
                }} />
            )}
        </div>
      </div>

      {quotedId && !noteMode && (
        <div data-quoted-message className="flex items-center justify-between gap-2 border-t border-border px-3 py-1 text-xs">
          <span className="min-w-0 truncate">{quoted ? (quoted.format === "markdown" ? richWords(quoted.body) : quoted.body) || quoted.attachments?.map((file) => file.fileName).join(", ") : t("Wybrana wiadomość")}</span>
          <button type="button" disabled={submitting} className="usi-btn usi-btn-g usi-btn-sm shrink-0" onClick={() => setQuotedId(undefined)}>
            {t("Usuń cytowaną wiadomość")}
          </button>
        </div>
      )}
      <Composer inputRef={replyInput} noteMode={noteMode} draft={draft} noteDraft={noteDraft} files={files} canReply={canReply} canNote={canNote} submitting={submitting}
        hasContent={hasContent} error={noteMode ? noteError : sendError} replyTarget={!quoted?.sender ? replyTarget
          : item.platform === "slack" ? `${channelReply} · ${quoted.sender}`
          : t("Odpowiedź na wiadomość od {{author}}", { author: quoted.sender })}
        onModeChange={setNoteMode} onDraftChange={setDraft} onNoteChange={setNoteDraft} onAddFiles={addFiles}
        onRemoveFile={(index) => { setFiles(files.filter((_, itemIndex) => itemIndex !== index)); setSendError(null) }}
        onSend={() => void send()} sendShortcut={sendShortcut}
        attachmentsAllowed={acceptsAttachments(item.platform)} replyLimit={replyLengthLimit(item.platform)}
        replyUnavailable={windowClosed ? t("Okno odpowiedzi zamknięte, możesz odpisać, gdy klient napisze ponownie") : undefined}
        assist={!noteMode && canReply && (ai?.aiAvailable || customerLanguage) ? <>
          {ai?.aiAvailable && (ai.aiQuotaExhausted
            ? <span data-ai-quota className="whitespace-nowrap text-[12.5px] text-muted-foreground">{t("Limit AI na dziś wyczerpany")}</span>
            : <button type="button" data-ai-suggest onClick={suggestReply} disabled={submitting || suggestion.isPending} aria-busy={suggestion.isPending}
              title={t("AI przygotuje szkic na podstawie rozmowy i tego, co już napisałeś. Sprawdź go przed wysłaniem.")}
              className="inline-flex items-center gap-1.5 whitespace-nowrap rounded text-[12.5px] text-ink2 hover:text-foreground disabled:pointer-events-none disabled:opacity-50">
              <Sparkles aria-hidden="true" className="size-[15px]" /> {suggestion.isPending ? t("Przygotowywanie…") : t("Zaproponuj odpowiedź")}
            </button>)}
          {customerLanguage && <button type="button" data-send-translated-trigger onClick={() => { setTranslatedError(null); setTranslatedOpen(true) }}
            disabled={submitting || !draft.trim() || Boolean(ai?.translationLimitReached)}
            title={ai?.translationLimitReached ? t("Osiągnięto miesięczny limit tłumaczeń.") : undefined}
            className="inline-flex items-center gap-1.5 whitespace-nowrap rounded text-[12.5px] text-ink2 hover:text-foreground disabled:pointer-events-none disabled:opacity-50">
            <Languages aria-hidden="true" className="size-[15px]" /> {t("Wyślij po: {{language}}", { language: languageName(customerLanguage, interfaceLanguage) })}
          </button>}
        </> : undefined}
        assistError={suggestion.isError && !noteMode ? aiError(suggestion.error, "ai") : undefined}
        savedReplies={{
          platform: item.platform,
          context: replyContext,
          onInsert: (body) => updateDraft({ body, submission: undefined }),
        }}
        formatting={acceptsFormatting(item.platform) ? {
          slack: item.platform === "slack",
          mentionCaseId: acceptsMentions(item.platform) ? record?.id : undefined,
          mentions: savedDraft.mentions,
          onMention: (target) => updateDraft({ mentions: { ...savedDraft.mentions, [target.name]: target.id }, submission: undefined }),
        } : undefined} />

      {translatedOpen && customerLanguage && <SendTranslatedDialog draft={draft} language={customerLanguage} submitting={submitting}
        sendError={translatedError} onClose={() => setTranslatedOpen(false)} onSend={(text) => void sendTranslated(text)} />}

      <Dialog open={Boolean(actionDialog)} onOpenChange={(open) => { if (!open && !actionPending) closeDialog() }}>
        <DialogContent showCloseButton={false} className="conversation-panel sm:max-w-md">
          <DialogTitle>{actionDialog === "ignore" ? t("Głos ignorowania") : actionDialog === "resolve" ? t("Rozwiąż sprawę") : actionDialog === "snooze" ? t("Odłóż sprawę") : actionDialog === "reopen" ? t("Cofnij rozwiązanie") : actionDialog === "force" ? t("Wymuś rozwiązanie sprawy") : t("Przypisz innemu agentowi")}</DialogTitle>
          <div className="min-w-0">
            {actionDialog === "reopen" && <p className="text-[13px] text-ink2">{t("Sprawa wróci do kolejki. Jeśli ten wątek ma już aktywną sprawę, otworzy się ona.")}</p>}
            {actionDialog === "ignore" && <textarea autoFocus value={actionText} onChange={(event) => setActionText(event.target.value)} className="usi-textarea h-24" placeholder={t("Powód (opcjonalnie)")} />}
            {actionDialog === "force" && <p className="mb-3 text-[13px] text-ink2">{t("Sprawa zostanie rozwiązana bez udziału przypisanego agenta. Akcja trafi do dziennika audytu.")}</p>}
            {(actionDialog === "resolve" || actionDialog === "force") && <label className="block text-xs text-muted-foreground">{t("Kategoria rozwiązania")}<select value={resolutionCategory} onChange={(event) => setResolutionCategory(event.target.value)} className="usi-textarea mt-1 !py-1.5"><option value="">{t("Bez kategorii")}</option><option value="SOLVED">{t("Rozwiązane")}</option><option value="NO_ACTION_REQUIRED">{t("Brak wymaganej akcji")}</option><option value="DUPLICATE">{t("Duplikat")}</option><option value="OTHER">{t("Inne")}</option></select></label>}
            {actionDialog === "snooze" && <SnoozeOptions minutes={snoozeMinutes} preset={snoozePreset} until={snoozeUntil}
              onMinutes={(minutes) => { setSnoozeMinutes(minutes); setSnoozePreset(null); workflowActionKey.current = null }}
              onPreset={(preset) => { setSnoozeMinutes(null); setSnoozePreset(preset); workflowActionKey.current = null }}
              onCustom={(until) => { setSnoozeMinutes(null); setSnoozePreset(null); setSnoozeUntil(until); workflowActionKey.current = null }} />}
            {actionDialog === "admin" && <label className="block text-xs text-muted-foreground">{t("Agent")}<select value={validAssignee ? assigneeId : ""} onChange={(event) => setAssigneeId(event.target.value)} className="usi-textarea mt-1 !py-1.5"><option value="">{t("Wybierz agenta")}</option>{availableAssignees.map((agent) => <option key={agent.id} value={agent.id}>{agent.displayName}{agent.ignoreWeight === 2 ? t(" · głos ignorowania ×2") : ""}</option>)}</select></label>}
            {actionError && <p role="alert" className="mt-3 text-[13px] text-destructive">{userError(actionError)}</p>}
          </div>
          <div data-case-action-region aria-busy={actionPending} className="flex flex-wrap justify-end gap-2">
            <button type="button" onClick={closeDialog} disabled={actionPending} className="usi-btn">{t("Anuluj")}</button>
            {actionDialog === "admin" ? <>
              {record?.availableActions?.includes("ASSIGN") && <button type="button" onClick={() => void performAdminAction("assign")} disabled={actionPending || !validAssignee} className="usi-btn usi-btn-p">{t("Przypisz")}</button>}
              {record?.availableActions?.includes("REASSIGN") && <button type="button" onClick={() => void performAdminAction("reassign")} disabled={actionPending || !validAssignee} className="usi-btn usi-btn-p">{t("Przypisz ponownie")}</button>}
              {record?.availableActions?.includes("UNASSIGN") && <button type="button" onClick={() => void performAdminAction("unassign")} disabled={actionPending} className="usi-btn !text-[var(--usi-rkt)]">{t("Cofnij przypisanie")}</button>}
            </> : actionDialog === "force" ? <button type="button" onClick={() => void performAdminAction("forceResolve")} disabled={actionPending} className="usi-btn usi-btn-danger">{actionPending ? t("Zapisywanie…") : t("Wymuś rozwiązanie")}</button>
            : <button type="button" onClick={() => void performAction()} disabled={actionPending} className="usi-btn usi-btn-p">{actionPending ? t("Zapisywanie…") : actionDialog === "reopen" ? t("Cofnij rozwiązanie") : t("Zatwierdź")}</button>}
          </div>
        </DialogContent>
      </Dialog>
    </section>
  )
}
