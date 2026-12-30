"use client"

import { useEffect, useRef } from "react"
import { AtSign, UsersRound } from "lucide-react"
import type { MentionTarget } from "@/lib/domain/rich-text"
import { foldText } from "@/lib/domain/saved-replies"
import { InitialsAvatar } from "@/components/design-system/initials-avatar"
import { useT } from "@/lib/i18n/provider"
import { cn } from "@/lib/utils"

/** The unfinished "@name" directly before the caret. */
export function mentionQuery(text: string, caret: number): { start: number; query: string } | undefined {
  const match = /(?:^|[\s(])@([\p{L}\p{N}._-]*(?: [\p{L}\p{N}._-]+){0,2})$/u.exec(text.slice(0, caret))
  return match ? { start: caret - match[1].length - 1, query: match[1] } : undefined
}

export function searchMentions(targets: MentionTarget[], query: string): MentionTarget[] {
  const needle = foldText(query)
  return targets.filter((target) => foldText(target.name).split(/\s+/).some((_, index, words) => words.slice(index).join(" ").startsWith(needle))).slice(0, 8)
}

export function MentionPicker({ results, activeIndex, onActiveChange, onPick }: {
  results: MentionTarget[]
  activeIndex: number
  onActiveChange: (index: number) => void
  onPick: (target: MentionTarget) => void
}) {
  const t = useT()
  const list = useRef<HTMLUListElement>(null)
  useEffect(() => { list.current?.children[activeIndex]?.scrollIntoView?.({ block: "nearest" }) }, [activeIndex])
  return (
    <div data-mention-picker className="absolute bottom-full left-0 z-30 mb-2 w-full max-w-sm overflow-hidden rounded-[var(--usi-r)] border border-line2 bg-popover text-popover-foreground shadow-lg">
      <p className="flex items-center gap-2 border-b border-border px-3 py-2 text-[12.5px] text-muted-foreground"><AtSign aria-hidden="true" className="size-3.5" />{t("Kogo oznaczyć?")}</p>
      <ul ref={list} id="mention-options" role="listbox" aria-label={t("Osoby i grupy")} className="usi-scroll max-h-64 overflow-y-auto p-1">
        {results.map((target, index) => (
          <li key={target.id} id={`mention-${index}`} role="option" aria-selected={index === activeIndex} onMouseEnter={() => onActiveChange(index)}
            onMouseDown={(event) => { event.preventDefault(); onPick(target) }}
            className={cn("flex cursor-pointer items-center gap-2 rounded px-2.5 py-1.5 text-[13px]", index === activeIndex && "bg-soft")}>
            {target.kind === "GROUP" ? <span className="flex size-[22px] items-center justify-center rounded-full bg-soft"><UsersRound aria-hidden="true" className="size-3.5" /></span>
              : <InitialsAvatar name={target.name} size={22} tone="soft" />}
            <span className="min-w-0 truncate font-medium">{target.name}</span>
            {target.kind === "GROUP" && <span className="ml-auto shrink-0 text-[11.5px] text-muted-foreground">{t("Grupa")}</span>}
          </li>
        ))}
      </ul>
    </div>
  )
}
