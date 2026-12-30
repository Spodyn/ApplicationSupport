"use client"

import Link from "next/link"
import { useEffect, useRef, type KeyboardEvent } from "react"
import { Search } from "lucide-react"
import type { SavedReply } from "@/lib/domain/saved-replies"
import { useT } from "@/lib/i18n/provider"
import { cn } from "@/lib/utils"
import { RichMessage } from "./rich-message"

/**
 * Saved-reply list shown above the composer. It opens from "/" typed at the start of an empty reply or from the
 * templates button; the composer owns the query and keyboard focus for the "/" variant.
 */
export function SavedReplyPicker({
  results, activeIndex, loading, failed, searchable, query, preview, formatted, onQueryChange, onActiveChange, onPick, onClose, onKeyDown,
}: {
  results: SavedReply[]
  activeIndex: number
  loading: boolean
  failed: boolean
  /** True when opened from the button: the picker shows its own search field. */
  searchable: boolean
  query: string
  /** The highlighted reply with variables filled and formatted for the Case's platform. */
  preview?: string
  /** Whether the preview shows formatting instead of plain words. */
  formatted?: boolean
  onQueryChange: (query: string) => void
  onActiveChange: (index: number) => void
  onPick: (reply: SavedReply) => void
  onClose: () => void
  onKeyDown: (event: KeyboardEvent<HTMLElement>) => void
}) {
  const t = useT()
  const search = useRef<HTMLInputElement>(null)
  const list = useRef<HTMLUListElement>(null)
  useEffect(() => { if (searchable) search.current?.focus() }, [searchable])
  useEffect(() => {
    list.current?.querySelector<HTMLElement>(`[data-index="${activeIndex}"]`)?.scrollIntoView?.({ block: "nearest" })
  }, [activeIndex])
  const active = results[activeIndex]
  return (
    <div data-saved-reply-picker className="absolute inset-x-0 bottom-full z-30 mb-2 overflow-hidden rounded-[var(--usi-r)] border border-line2 bg-popover text-popover-foreground shadow-lg">
      <div className="flex items-center gap-2 border-b border-border px-3 py-2">
        <Search aria-hidden="true" className="size-3.5 shrink-0 text-muted-foreground" />
        {searchable ? (
          <input ref={search} value={query} onChange={(event) => onQueryChange(event.target.value)} onKeyDown={onKeyDown}
            role="combobox" aria-expanded="true" aria-controls="saved-reply-options" aria-activedescendant={active ? `saved-reply-${active.id}` : undefined}
            aria-label={t("Szukaj gotowej odpowiedzi")} placeholder={t("Szukaj po nazwie, skrócie lub treści…")}
            className="min-w-0 flex-1 bg-transparent text-sm !outline-none placeholder:text-muted-foreground" />
        ) : (
          <span className="min-w-0 flex-1 truncate text-[12.5px] text-muted-foreground">
            {query ? t("Szablony pasujące do „/{{query}}”", { query }) : t("Gotowe odpowiedzi")}
          </span>
        )}
        <span className="hidden shrink-0 text-[11.5px] text-muted-foreground sm:inline">{t("↑↓ wybór · Enter wstawia · Esc zamyka")}</span>
      </div>
      <div className="grid max-h-72 min-h-0 sm:grid-cols-[minmax(0,15rem)_minmax(0,1fr)]">
        {loading ? <p role="status" className="p-3 text-[13px] text-muted-foreground">{t("Wczytywanie szablonów…")}</p>
          : failed ? <p role="alert" className="p-3 text-[13px] text-destructive">{t("Nie udało się wczytać gotowych odpowiedzi.")}</p>
          : results.length === 0 ? <p className="p-3 text-[13px] text-muted-foreground">{t("Brak pasujących szablonów.")}</p>
          : <>
            <ul ref={list} id="saved-reply-options" role="listbox" aria-label={t("Gotowe odpowiedzi")} className="usi-scroll min-h-0 overflow-y-auto border-border p-1 sm:border-r">
              {results.map((reply, index) => (
                <li key={reply.id} id={`saved-reply-${reply.id}`} role="option" aria-selected={index === activeIndex} data-index={index}
                  onMouseEnter={() => onActiveChange(index)} onMouseDown={(event) => { event.preventDefault(); onPick(reply) }}
                  className={cn("cursor-pointer rounded px-2.5 py-1.5", index === activeIndex && "bg-soft")}>
                  <span className="block truncate text-[13px] font-medium">{reply.name}</span>
                  <span className="flex min-w-0 gap-1.5 text-[11.5px] text-muted-foreground">
                    {reply.shortcut && <span className="font-mono">/{reply.shortcut}</span>}
                    <span className="truncate">{reply.category ?? ""}</span>
                    {reply.scope === "personal" && <span className="ml-auto shrink-0">{t("Moja")}</span>}
                  </span>
                </li>
              ))}
            </ul>
            <div data-saved-reply-preview className="usi-scroll hidden min-h-0 overflow-y-auto whitespace-pre-wrap p-3 text-[13px] leading-normal text-ink2 sm:block">
              {preview && formatted ? <div className="usi-body !mt-0 !text-[13px]"><RichMessage content={preview} /></div> : preview}
            </div>
          </>}
      </div>
      <div className="flex items-center justify-between gap-2 border-t border-border px-3 py-1.5 text-[12px]">
        <Link href="/settings?tab=replies" className="text-primary hover:underline">{t("Zarządzaj szablonami")}</Link>
        <button type="button" className="text-muted-foreground hover:text-foreground" onMouseDown={(event) => event.preventDefault()} onClick={onClose}>{t("Zamknij")}</button>
      </div>
    </div>
  )
}
