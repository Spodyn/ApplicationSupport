"use client"

import { useEffect, useLayoutEffect, useRef, useState, type KeyboardEvent, type ReactNode, type Ref } from "react"
import { File as FileIcon, MessageSquareText, Paperclip, Send, TriangleAlert, X } from "lucide-react"
import type { Channel } from "@/lib/domain/shared"
import {
  fillVariables, formatBusinessHours, formatForPlatform, replyVariableLabels, searchReplies, unresolvedVariables,
  type ReplyContext, type SavedReply,
} from "@/lib/domain/saved-replies"
import { useRecordSavedReplyUse, useSavedReplies } from "@/lib/services/queries"
import type { SendShortcut } from "@/lib/services/send-shortcut"
import { useT } from "@/lib/i18n/provider"
import { userError } from "@/lib/i18n/errors"
import { cn } from "@/lib/utils"
import { SavedReplyPicker } from "./saved-reply-picker"

export interface ComposerSavedReplies {
  platform: Channel
  /** Values for {{variables}} known from the Case; anything missing stays highlighted in the draft. */
  context: ReplyContext
  /** Replaces the reply draft; markdown is true when the inserted text uses the platform's formatting. */
  onInsert: (body: string, markdown: boolean) => void
}

const slashCommand = /^\/[^\s]*$/

function assignRef<T>(ref: Ref<T> | undefined, value: T | null) {
  if (typeof ref === "function") ref(value)
  else if (ref) (ref as { current: T | null }).current = value
}

export function Composer({
  noteMode, draft, noteDraft, files, canReply, canNote, submitting, hasContent, error, replyTarget,
  onModeChange, onDraftChange, onNoteChange, onAddFiles, onRemoveFile, onSend, inputRef, savedReplies, sendShortcut = "enter", assist, assistError,
  attachmentsAllowed = true, replyLimit, replyUnavailable,
}: {
  noteMode: boolean
  draft: string
  noteDraft: string
  files: File[]
  canReply: boolean
  /** Internal notes need only read access to the Case; the API enforces eligibility. */
  canNote: boolean
  submitting: boolean
  hasContent: boolean
  error: Error | null
  /** Where a public reply goes, shown next to the mode switch. */
  replyTarget: string
  onModeChange: (noteMode: boolean) => void
  onDraftChange: (body: string) => void
  onNoteChange: (note: string) => void
  onAddFiles: (files: File[]) => void
  onRemoveFile: (index: number) => void
  onSend: () => void
  inputRef?: Ref<HTMLTextAreaElement>
  /** Saved replies for public replies; omitted where templates are not offered. */
  savedReplies?: ComposerSavedReplies
  /** Personal preference from Preferencje skrzynki. */
  sendShortcut?: SendShortcut
  /** AI and translation actions (DEC-AI-GEMINI-001 / DEC-TRANSLATION-001), shown next to the templates. */
  assist?: ReactNode
  assistError?: string
  /** False where the provider carries text only (WhatsApp, Discord). */
  attachmentsAllowed?: boolean
  /** The provider's maximum reply length; the server enforces it again. */
  replyLimit?: number
  /** Why a public reply cannot be sent right now (the WhatsApp 24-hour window); notes stay available. */
  replyUnavailable?: string
}) {
  const t = useT()
  const composing = useRef(false)
  const textarea = useRef<HTMLTextAreaElement | null>(null)
  const canWrite = noteMode ? canNote : canReply
  const value = noteMode ? noteDraft : draft
  // Grows with the text up to 40% of the window, then scrolls.
  useLayoutEffect(() => {
    const element = textarea.current
    if (!element) return
    element.style.height = "auto"
    element.style.height = `${Math.min(Math.max(element.scrollHeight, 66), Math.round(window.innerHeight * 0.4))}px`
  }, [value])
  const templatesAvailable = Boolean(savedReplies) && !noteMode && canReply && !submitting
  const [browsing, setBrowsing] = useState(false)
  const [browseQuery, setBrowseQuery] = useState("")
  const [dismissedSlash, setDismissedSlash] = useState<string | null>(null)
  const [activeIndex, setActiveIndex] = useState(0)
  const slashOpen = templatesAvailable && slashCommand.test(draft) && dismissedSlash !== draft
  const pickerOpen = templatesAvailable && (browsing || slashOpen)
  const query = browsing ? browseQuery : slashOpen ? draft.slice(1) : ""
  const catalog = useSavedReplies({ enabled: pickerOpen })
  const recordUse = useRecordSavedReplyUse()
  const results = pickerOpen ? searchReplies(catalog.data?.replies ?? [], query).slice(0, 30) : []
  const active = results[Math.min(activeIndex, Math.max(results.length - 1, 0))]
  const render = (reply: SavedReply) => {
    const filled = fillVariables(reply.body, {
      ...savedReplies?.context,
      godziny_pracy: formatBusinessHours(catalog.data?.businessHours, reply.language),
    })
    return formatForPlatform(filled.text, savedReplies?.platform ?? "telegram")
  }
  const missing = noteMode || !savedReplies ? [] : unresolvedVariables(draft)
  const tooLong = !noteMode && replyLimit !== undefined && draft.length > replyLimit
  const showLength = !noteMode && replyLimit !== undefined && draft.length > replyLimit * 0.8
  const blocked = missing.length > 0

  const selectPlaceholder = (body: string) => {
    const element = textarea.current
    const start = body.search(/\{\{[^}]+\}\}/)
    if (!element) return
    element.focus()
    if (start < 0) { element.setSelectionRange(body.length, body.length); return }
    element.setSelectionRange(start, body.indexOf("}}", start) + 2)
  }
  const closePicker = () => {
    if (browsing) setBrowsing(false)
    if (slashOpen) setDismissedSlash(draft)
    setActiveIndex(0)
    textarea.current?.focus()
  }
  const pick = (reply: SavedReply) => {
    if (!savedReplies) return
    const formatted = render(reply)
    const base = slashOpen ? "" : draft.replace(/\s+$/, "")
    const body = base ? `${base}\n\n${formatted.text}` : formatted.text
    savedReplies.onInsert(body, formatted.markdown)
    recordUse.mutate(reply.id)
    setBrowsing(false)
    setBrowseQuery("")
    setActiveIndex(0)
    // Let React render the new draft, then select the first placeholder the agent still has to fill in.
    requestAnimationFrame(() => selectPlaceholder(body))
  }
  const pickerKeys = (event: KeyboardEvent<HTMLElement>) => {
    if (!pickerOpen) return false
    if (event.key === "ArrowDown" || event.key === "ArrowUp") {
      event.preventDefault()
      if (results.length) setActiveIndex((index) => (Math.min(index, results.length - 1) + (event.key === "ArrowDown" ? 1 : results.length - 1)) % results.length)
      return true
    }
    if (event.key === "Escape") { event.preventDefault(); closePicker(); return true }
    if (event.key === "Enter" && !event.shiftKey) {
      event.preventDefault()
      if (active) pick(active)
      return true
    }
    return false
  }
  const send = () => {
    if (blocked) { selectPlaceholder(draft); return }
    if (tooLong) return
    onSend()
  }
  return (
    <div className="w-full max-w-[900px] shrink-0 self-center px-3 pb-3.5 sm:px-6">
      <div className="relative">
      {pickerOpen && (
        <SavedReplyPicker results={results} activeIndex={active ? results.indexOf(active) : 0} loading={catalog.isPending} failed={catalog.isError}
          searchable={browsing} query={query} preview={active ? render(active).text : undefined}
          onQueryChange={(value) => { setBrowseQuery(value); setActiveIndex(0) }} onActiveChange={setActiveIndex}
          onPick={pick} onClose={closePicker} onKeyDown={(event) => { pickerKeys(event) }} />
      )}
      <div className={cn("overflow-hidden rounded-[calc(var(--usi-r)+2px)] border bg-[var(--usi-inp)] focus-within:border-primary",
        noteMode ? "border-[var(--usi-nbd)]" : "border-line2")}>
        <div role="group" aria-label={t("Tryb edytora")} className="flex flex-wrap items-center gap-1 border-b border-border px-2 py-1.5">
          <button type="button" className="usi-seg" aria-pressed={!noteMode} disabled={submitting}
            onClick={() => onModeChange(false)}>{t("Odpowiedź publiczna")}</button>
          <button type="button" className="usi-seg usi-seg-note" aria-pressed={noteMode} disabled={submitting || !canNote}
            onClick={() => onModeChange(true)}>{t("Notatka wewnętrzna")}</button>
          <span className="ml-auto min-w-0 truncate pl-2 text-xs text-muted-foreground">
            {noteMode ? <span className="text-[var(--usi-nlb)]">{t("Widoczna tylko w USI")}</span> : replyTarget}
          </span>
        </div>
        {!noteMode && replyUnavailable && (
          <div role="status" data-reply-unavailable className="flex items-start gap-1.5 border-b border-border px-3.5 py-2 text-[12.5px] text-ink2">
            <TriangleAlert aria-hidden="true" className="mt-px size-3.5 shrink-0 text-[var(--usi-orange)]" />
            <span>{replyUnavailable}</span>
          </div>
        )}
        <textarea ref={(element) => { textarea.current = element; assignRef(inputRef, element) }} aria-describedby="composer-help"
          aria-expanded={savedReplies && !noteMode ? pickerOpen : undefined} aria-controls={pickerOpen ? "saved-reply-options" : undefined}
          aria-activedescendant={pickerOpen && !browsing && active ? `saved-reply-${active.id}` : undefined}
          onCompositionStart={() => { composing.current = true }} onCompositionEnd={() => { composing.current = false }} onKeyDown={(event) => {
          if (event.nativeEvent.isComposing || composing.current || event.nativeEvent.keyCode === 229) return
          if (!browsing && pickerKeys(event)) return
          if (event.key === "Enter" && !event.shiftKey) {
            const modified = event.ctrlKey || event.metaKey
            if (sendShortcut === "ctrl_enter" && !modified) return
            event.preventDefault()
            if (!event.repeat) send()
          }
        }} onPaste={(event) => {
          if (noteMode || !attachmentsAllowed) return
          const clipboard = event.clipboardData
          const pasted = clipboard.files.length > 0 ? Array.from(clipboard.files) : Array.from(clipboard.items)
            .filter((item) => item.kind === "file")
            .flatMap((item) => item.getAsFile() ?? [])
          const images = pasted
            .filter((file) => file.type.startsWith("image/"))
            .map((file) => {
              if (file.name) return file
              const extension = file.type.split("/")[1] === "jpeg" ? "jpg" : file.type.split("/")[1]
              return new File([file], `${t("Zrzut ekranu")}.${extension}`, { type: file.type })
            })
          if (!images.length) return
          if (!event.clipboardData.types.includes("text/plain")) event.preventDefault()
          onAddFiles(images)
        }} value={noteMode ? noteDraft : draft} maxLength={noteMode ? 10000 : undefined} onChange={(event) => {
          if (noteMode) onNoteChange(event.target.value)
          else { onDraftChange(event.target.value); setActiveIndex(0) }
        }} disabled={!canWrite || submitting} placeholder={canWrite ? t(noteMode ? "Napisz notatkę..." : "Napisz odpowiedź...") : !noteMode && replyUnavailable ? t("Odpowiedź niedostępna") : t("Przejmij case, aby odpowiedzieć")} aria-label={t(noteMode ? "Treść notatki" : "Treść odpowiedzi")} className="block h-[66px] max-h-[40vh] w-full resize-none overflow-y-auto bg-transparent px-3.5 py-[11px] text-sm leading-normal text-foreground !outline-none placeholder:text-muted-foreground disabled:cursor-not-allowed" />
        {!noteMode && files.length > 0 && (
          <div className="flex flex-wrap gap-1.5 px-3 pb-1.5">
            {files.map((file, index) => (
              <button key={`${file.name}-${file.size}-${index}`} type="button" disabled={submitting} onClick={() => onRemoveFile(index)}
                className="usi-file !text-ink2 text-left" title={t("Usuń plik")}>
                <AttachmentPreview file={file} />
                <span className="min-w-0">{file.name}</span>
                <X aria-hidden="true" className="size-[13px] shrink-0 text-muted-foreground" />
              </button>
            ))}
          </div>
        )}
        {blocked && (
          <div role="alert" data-unresolved-variables className="flex flex-wrap items-center gap-1.5 px-3 pb-1.5 text-[12.5px] text-[var(--usi-rkl)]">
            <TriangleAlert aria-hidden="true" className="size-3.5 shrink-0" />
            <span>{t("Uzupełnij pola przed wysłaniem:")}</span>
            {missing.map((variable) => (
              <button key={variable} type="button" className="rounded bg-soft px-1.5 py-0.5 font-mono text-[11.5px] text-ink2 hover:text-foreground"
                title={t(replyVariableLabels[variable])} onClick={() => {
                  const element = textarea.current
                  const start = draft.indexOf(`{{${variable}}}`)
                  if (!element || start < 0) return
                  element.focus()
                  element.setSelectionRange(start, start + variable.length + 4)
                }}>{`{{${variable}}}`}</button>
            ))}
          </div>
        )}
        <div className="flex min-w-0 items-center gap-2.5 py-1.5 pl-3 pr-2 pb-2">
          {!noteMode && attachmentsAllowed && (
            <label className={cn("inline-flex cursor-pointer items-center gap-1.5 whitespace-nowrap rounded text-[12.5px] text-ink2 focus-within:ring-2 focus-within:ring-ring", !canReply && "pointer-events-none opacity-50")}>
              <Paperclip aria-hidden="true" className="size-[15px]" /> {t("Dodaj pliki")}
              <input type="file" multiple disabled={!canReply || submitting} className="sr-only" onChange={(event) => { onAddFiles(Array.from(event.target.files ?? [])); event.target.value = "" }} />
            </label>
          )}
          {savedReplies && !noteMode && (
            <button type="button" data-saved-replies-trigger aria-haspopup="listbox" aria-expanded={browsing} disabled={!templatesAvailable}
              onClick={() => { setBrowsing((open) => !open); setBrowseQuery(""); setActiveIndex(0) }}
              className="inline-flex items-center gap-1.5 whitespace-nowrap rounded text-[12.5px] text-ink2 hover:text-foreground disabled:pointer-events-none disabled:opacity-50">
              <MessageSquareText aria-hidden="true" className="size-[15px]" /> {t("Szablony")}
            </button>
          )}
          {assist}
          <p id="composer-help" className="hidden min-w-0 truncate text-[11.5px] text-muted-foreground min-[420px]:block">{sendShortcut === "ctrl_enter"
            ? t(noteMode ? "Ctrl+Enter zapisuje · Enter dodaje nowy wiersz" : "Ctrl+Enter wysyła · Enter dodaje nowy wiersz")
            : t(noteMode ? "Enter zapisuje · Shift+Enter dodaje nowy wiersz" : savedReplies ? "Enter wysyła · Shift+Enter nowy wiersz · / szablony" : "Enter wysyła · Shift+Enter dodaje nowy wiersz")}</p>
          {showLength && (
            <span data-reply-length aria-live="polite" className={cn("ml-auto whitespace-nowrap text-[11.5px] tabular-nums", tooLong ? "text-destructive" : "text-muted-foreground")}
              title={t("Maksymalna długość odpowiedzi w tym kanale")}>
              {draft.length} / {replyLimit}
            </span>
          )}
          <button type="button" data-case-action aria-busy={submitting} onClick={send} disabled={!canWrite || !hasContent || submitting || blocked || tooLong}
            className={cn("usi-btn ml-auto h-9 px-4", showLength && "ml-0", noteMode ? "border-transparent bg-[var(--usi-nlb)] text-[var(--usi-bg)]" : "usi-btn-p")}>
            {!submitting && <Send aria-hidden="true" className="size-3.5" />}
            {noteMode ? t(submitting ? "Zapisywanie…" : "Zapisz notatkę") : t(submitting ? "Wysyłanie…" : "Wyślij")}
          </button>
        </div>
      </div>
      </div>
      {error && <p role="alert" className="mt-2 text-[13px] text-destructive">{userError(error)}</p>}
      {assistError && <p role="alert" data-ai-error className="mt-2 text-[13px] text-destructive">{assistError}</p>}
    </div>
  )
}

function AttachmentPreview({ file }: { file: File }) {
  const image = useRef<HTMLImageElement>(null)
  useEffect(() => {
    const element = image.current
    if (!element) return
    const preview = URL.createObjectURL(file)
    element.src = preview
    return () => URL.revokeObjectURL(preview)
  }, [file])
  if (!["image/png", "image/jpeg", "image/gif", "image/webp", "image/avif", "image/bmp"].includes(file.type)) {
    return <FileIcon aria-hidden="true" className="size-3.5 shrink-0" />
  }
  // Local object URLs need no Next.js image optimization.
  // eslint-disable-next-line @next/next/no-img-element
  return <img ref={image} alt="" className="size-8 shrink-0 rounded object-cover" />
}
