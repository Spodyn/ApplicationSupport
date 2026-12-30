"use client"

import type { KeyboardEvent } from "react"
import { AtSign, Bold, Code, Italic, Link2, List, SquareCode, Strikethrough, TextQuote, Underline } from "lucide-react"
import { applyRichTool, type RichTool } from "@/lib/domain/rich-text"
import { useT } from "@/lib/i18n/provider"

const tools: Array<{ tool: RichTool; icon: typeof Bold; label: string; keys?: string }> = [
  { tool: "bold", icon: Bold, label: "Pogrubienie", keys: "Ctrl+B" },
  { tool: "italic", icon: Italic, label: "Kursywa", keys: "Ctrl+I" },
  { tool: "underline", icon: Underline, label: "Podkreślenie", keys: "Ctrl+U" },
  { tool: "strike", icon: Strikethrough, label: "Przekreślenie", keys: "Ctrl+Shift+X" },
  { tool: "code", icon: Code, label: "Kod w tekście", keys: "Ctrl+E" },
  { tool: "block", icon: SquareCode, label: "Blok kodu" },
  { tool: "quote", icon: TextQuote, label: "Cytat" },
  { tool: "list", icon: List, label: "Lista" },
  { tool: "link", icon: Link2, label: "Odnośnik", keys: "Ctrl+K" },
]

/** Replaces only the changed part through the browser's editing command, so Ctrl+Z also undoes toolbar changes. */
export function replaceText(element: HTMLTextAreaElement, next: string, selectionStart: number, selectionEnd: number, onChange: (value: string) => void) {
  const current = element.value
  let from = 0
  while (from < current.length && from < next.length && current[from] === next[from]) from++
  let tail = 0
  while (tail < current.length - from && tail < next.length - from && current.at(-1 - tail) === next.at(-1 - tail)) tail++
  element.focus()
  element.setSelectionRange(from, current.length - tail)
  const inserted = next.slice(from, next.length - tail)
  const done = typeof document.execCommand === "function" && document.execCommand(inserted ? "insertText" : "delete", false, inserted)
  if (!done || element.value !== next) onChange(next)
  requestAnimationFrame(() => element.setSelectionRange(selectionStart, selectionEnd))
}

export function useRichTool(element: () => HTMLTextAreaElement | null, onChange: (value: string) => void) {
  const apply = (tool: RichTool) => {
    const field = element()
    if (!field || field.disabled) return
    const result = applyRichTool(field.value, field.selectionStart, field.selectionEnd, tool)
    replaceText(field, result.text, result.start, result.end, onChange)
  }
  /** Returns true when the key was a formatting shortcut. */
  const onKey = (event: KeyboardEvent<HTMLElement>): boolean => {
    if (!(event.ctrlKey || event.metaKey) || event.altKey) return false
    const key = event.key.toLowerCase()
    const tool: RichTool | undefined = event.shiftKey ? (key === "x" ? "strike" : undefined)
      : ({ b: "bold", i: "italic", u: "underline", e: "code", k: "link" } as const)[key as "b"]
    if (!tool) return false
    event.preventDefault()
    event.stopPropagation()
    apply(tool)
    return true
  }
  return { apply, onKey }
}

export function RichToolbar({ onTool, onMention, disabled }: { onTool: (tool: RichTool) => void; onMention?: () => void; disabled?: boolean }) {
  const t = useT()
  const button = "inline-flex size-7 items-center justify-center rounded text-ink2 hover:bg-soft hover:text-foreground disabled:pointer-events-none disabled:opacity-50"
  return (
    <div role="toolbar" aria-label={t("Formatowanie")} data-rich-toolbar className="flex flex-wrap items-center gap-0.5 px-2 pt-1.5">
      {tools.map(({ tool, icon: Icon, label, keys }) => (
        // Keeping focus in the field keeps the selected words selected.
        <button key={tool} type="button" data-rich-tool={tool} disabled={disabled} className={button} aria-label={t(label)}
          title={keys ? `${t(label)} (${keys})` : t(label)} onMouseDown={(event) => event.preventDefault()} onClick={() => onTool(tool)}>
          <Icon aria-hidden="true" className="size-[15px]" />
        </button>
      ))}
      {onMention && <button type="button" data-rich-tool="mention" disabled={disabled} className={button} aria-label={t("Oznacz osobę")} title={t("Oznacz osobę (@)")}
        onMouseDown={(event) => event.preventDefault()} onClick={onMention}><AtSign aria-hidden="true" className="size-[15px]" /></button>}
    </div>
  )
}
