"use client"

import { AlarmClock, Search, Zap } from "lucide-react"
import type { CaseInsight } from "@/lib/domain/ai"
import { useT } from "@/lib/i18n/provider"
import { PlatformMark } from "@/components/design-system/platform-mark"
import { InitialsAvatar } from "@/components/design-system/initials-avatar"
import { cardTone, compactTimeLabel, timeLabel, type CasePresentation } from "./case-presentation"

export function CaseListItem({ item, selected, currentUserId, onSelect, insight }: {
  item: CasePresentation
  /** DEC-AI-GEMINI-001: topic and urgency once background classification has run. */
  insight?: CaseInsight
  selected: boolean
  currentUserId?: string
  onSelect: (trigger: HTMLButtonElement) => void
}) {
  const t = useT()
  const tone = cardTone(item)
  const mine = Boolean(currentUserId) && item.ownerId === currentUserId
  return (
    <button
      type="button"
      aria-pressed={selected}
      data-case-id={item.id}
      data-tone={tone}
      data-unread={item.unread}
      onClick={(event) => onSelect(event.currentTarget)}
      className="usi-qc"
    >
      <span className="flex min-w-0 items-center gap-2">
        <PlatformMark channel={item.platform} />
        <span className="usi-qch truncate" title={item.source}>{item.source}</span>
        {item.time && (
          <time dateTime={item.time} title={timeLabel(item.time)} className="usi-tm ml-auto shrink-0 whitespace-nowrap text-[11px] text-muted-foreground tabular-nums">
            {compactTimeLabel(item.time)}
          </time>
        )}
        {item.unread && <span role="img" className={item.time ? "usi-dot" : "usi-dot ml-auto"} aria-label={t("Nieodczytane")} />}
      </span>
      <span className="usi-qp" title={item.preview || undefined}>
        {item.preview ? <><b data-case-preview-author>{item.author}</b> · {item.preview}</> : " "}
      </span>
      {item.searchMatch && item.searchMatch !== item.preview && (
        <span data-case-search-match className="flex min-w-0 items-center gap-1 text-xs text-ink2" title={item.searchMatch}>
          <Search className="size-3 shrink-0" aria-hidden="true" />
          <span className="sr-only">{t("Dopasowanie wyszukiwania")}: </span>
          <span className="truncate">{item.searchMatch}</span>
        </span>
      )}
      <span className="flex min-w-0 flex-wrap items-center gap-x-2 gap-y-1">
        {item.unassigned ? (
          <span className="usi-un" data-case-owner>{item.owner}</span>
        ) : (
          <span className="flex min-w-0 items-center gap-1.5 whitespace-nowrap text-xs text-ink2" title={item.owner}>
            <InitialsAvatar name={item.owner} size={22} tone={mine ? "me" : "soft"} />
            <span data-case-owner className="truncate">{mine ? t("Ty") : item.owner}</span>
          </span>
        )}
        {insight?.urgent && !item.terminal && (
          <span data-case-urgent className="usi-chip usi-c-br h-[18px] shrink-0 gap-1 text-[10.5px]" title={t("Oznaczone przez AI jako pilne")}>
            <Zap className="size-3" aria-hidden="true" />{t("Pilne")}
          </span>
        )}
        {insight?.topic && (
          <span data-case-topic={insight.topic} className="usi-chip h-[18px] min-w-0 shrink truncate text-[10.5px]" title={t("Tag nadany przez AI")}>{insight.topic}</span>
        )}
        {item.snoozedUntil && (
          <span data-case-snoozed-until={item.snoozedUntil} title={timeLabel(item.snoozedUntil)} className="usi-chip h-[18px] shrink-0 gap-1 text-[10.5px]">
            <AlarmClock className="size-3" aria-hidden="true" />
            {t("Odłożone do {{time}}", { time: compactTimeLabel(item.snoozedUntil) })}
          </span>
        )}
        <span data-sla-countdown data-sla-tone={item.slaTone} title={item.slaTitle} className="usi-sl ml-auto">{item.sla}</span>
      </span>
      {!item.terminal && (
        <span className="usi-slabar" data-sla-tone={item.slaTone} aria-hidden="true">
          <i style={{ transform: `scaleX(${(item.slaProgress ?? 0) / 100})` }} />
        </span>
      )}
    </button>
  )
}
