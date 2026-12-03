"use client"

import { useEffect, useRef, type Ref } from "react"
import { File as FileIcon, Paperclip, Send, X } from "lucide-react"
import { useT } from "@/lib/i18n/provider"
import { userError } from "@/lib/i18n/errors"
import { cn } from "@/lib/utils"

export function Composer({
  noteMode, draft, noteDraft, files, canReply, canNote, submitting, hasContent, error, replyTarget,
  onModeChange, onDraftChange, onNoteChange, onAddFiles, onRemoveFile, onSend, inputRef,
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
}) {
  const t = useT()
  const composing = useRef(false)
  const canWrite = noteMode ? canNote : canReply
  return (
    <div className="w-full max-w-[900px] shrink-0 self-center px-3 pb-3.5 sm:px-6">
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
        <textarea ref={inputRef} aria-describedby="composer-help" onCompositionStart={() => { composing.current = true }} onCompositionEnd={() => { composing.current = false }} onKeyDown={(event) => {
          if (event.key === "Enter" && !event.shiftKey && !event.nativeEvent.isComposing && !composing.current && event.nativeEvent.keyCode !== 229) {
            event.preventDefault()
            if (!event.repeat) onSend()
          }
        }} onPaste={(event) => {
          if (noteMode) return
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
          else onDraftChange(event.target.value)
        }} disabled={!canWrite || submitting} placeholder={canWrite ? t(noteMode ? "Napisz notatkę..." : "Napisz odpowiedź...") : t("Przejmij case, aby odpowiedzieć")} aria-label={t(noteMode ? "Treść notatki" : "Treść odpowiedzi")} className="block h-[66px] w-full resize-none bg-transparent px-3.5 py-[11px] text-sm leading-normal text-foreground !outline-none placeholder:text-muted-foreground disabled:cursor-not-allowed" />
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
        <div className="flex min-w-0 items-center gap-2.5 py-1.5 pl-3 pr-2 pb-2">
          {!noteMode && (
            <label className={cn("inline-flex cursor-pointer items-center gap-1.5 whitespace-nowrap rounded text-[12.5px] text-ink2 focus-within:ring-2 focus-within:ring-ring", !canReply && "pointer-events-none opacity-50")}>
              <Paperclip aria-hidden="true" className="size-[15px]" /> {t("Dodaj pliki")}
              <input type="file" multiple disabled={!canReply || submitting} className="sr-only" onChange={(event) => { onAddFiles(Array.from(event.target.files ?? [])); event.target.value = "" }} />
            </label>
          )}
          <p id="composer-help" className="hidden min-w-0 truncate text-[11.5px] text-muted-foreground min-[420px]:block">{t(noteMode ? "Enter zapisuje · Shift+Enter dodaje nowy wiersz" : "Enter wysyła · Shift+Enter dodaje nowy wiersz")}</p>
          <button type="button" data-case-action aria-busy={submitting} onClick={onSend} disabled={!canWrite || !hasContent || submitting}
            className={cn("usi-btn ml-auto h-9 px-4", noteMode ? "border-transparent bg-[var(--usi-nlb)] text-[var(--usi-bg)]" : "usi-btn-p")}>
            {!submitting && <Send aria-hidden="true" className="size-3.5" />}
            {noteMode ? t(submitting ? "Zapisywanie…" : "Zapisz notatkę") : t(submitting ? "Wysyłanie…" : "Wyślij")}
          </button>
        </div>
      </div>
      {error && <p role="alert" className="mt-2 text-[13px] text-destructive">{userError(error)}</p>}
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
