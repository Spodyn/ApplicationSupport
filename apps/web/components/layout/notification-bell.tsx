"use client"

import { Bell } from "lucide-react"
import { useEffect, useState } from "react"
import { PlatformMark } from "@/components/design-system/platform-mark"
import { Button } from "@/components/ui/button"
import { Popover, PopoverContent, PopoverTrigger } from "@/components/ui/popover"
import { Separator } from "@/components/ui/separator"
import { locale } from "@/lib/i18n/catalog"
import { useT } from "@/lib/i18n/provider"
import { useSlaReminders } from "@/lib/services/queries"

export function NotificationBell({ onSelect }: { onSelect: (caseId: string) => void }) {
  const t = useT()
  const [open, setOpen] = useState(false)
  const { reminders, markRead } = useSlaReminders()
  const unread = reminders.data?.unreadCount ?? 0
  const items = reminders.data?.items ?? []
  const date = new Intl.DateTimeFormat(locale(), { dateStyle: "short", timeStyle: "short" })
  useEffect(() => {
    // "N" opens notifications unless the user is typing or another control owns the key.
    const toggle = (event: KeyboardEvent) => {
      if (event.key.toLowerCase() !== "n" || event.repeat || event.ctrlKey || event.metaKey || event.altKey || event.defaultPrevented) return
      const target = event.target
      if (target instanceof HTMLElement && target.closest("input, textarea, select, [contenteditable='true'], [role='dialog'], [role='menu'], [role='listbox']")) return
      event.preventDefault()
      setOpen((value) => !value)
    }
    window.addEventListener("keydown", toggle)
    return () => window.removeEventListener("keydown", toggle)
  }, [])
  return (
    <Popover open={open} onOpenChange={setOpen}>
      <PopoverTrigger render={<Button variant="ghost" size="icon-sm" className="relative text-muted-foreground" aria-label={t("Powiadomienia")} aria-keyshortcuts="N" title={t("Powiadomienia (N)")}>
        <Bell className="size-[17px]" strokeWidth={1.8} />
        {unread > 0 && <span data-unread-reminders={unread} aria-hidden="true" className="absolute right-[5px] top-1 size-[7px] rounded-full border-2 border-panel bg-[var(--usi-brl)] [box-sizing:content-box]" />}
      </Button>} />
      <PopoverContent align="end" className="w-[min(20rem,calc(100vw-2rem))] p-0">
        <div className="flex flex-wrap items-center justify-between gap-2 p-3">
          <span className="text-[13px] font-semibold">{t("Powiadomienia")}{unread > 0 && <span className="usi-chip usi-c-br ml-2">{unread > 99 ? "99+" : unread}</span>}</span>
          <Button variant="link" size="xs" className="h-auto p-0" disabled={!unread || markRead.isPending}
            onClick={() => markRead.mutate(undefined)}>{t("Oznacz wszystkie jako przeczytane")}</Button>
        </div>
        <Separator />
        {reminders.isError && <p role="alert" className="p-3 text-[13px] text-destructive">{t("Nie udało się pobrać przypomnień.")}</p>}
        {reminders.isSuccess && !items.length && <p className="p-3 text-[13px] text-muted-foreground">{t("Brak przypomnień.")}</p>}
        <ul className="max-h-80 overflow-y-auto">
          {items.map((item) => (
            <li key={item.id}>
              <button type="button" className="flex w-full items-start gap-3 p-3 text-left hover:bg-muted"
                onClick={() => { if (item.unread) markRead.mutate(item.id); setOpen(false); onSelect(item.caseId) }}>
                <PlatformMark channel={item.channel} />
                <span className="flex min-w-0 flex-1 flex-col text-[13px]">
                  <span className={item.unread ? "font-semibold" : undefined}>
                    {item.kind === "FOLLOW_UP" ? t("Czas skontaktować się z klientem") : t("Przekroczony termin odpowiedzi")}
                    {item.unread && <span className="sr-only"> {t("Nieprzeczytane.")}</span>}
                  </span>
                  <span className="text-xs text-muted-foreground">{item.reference} · {date.format(new Date(item.remindedAt))}</span>
                </span>
              </button>
            </li>
          ))}
        </ul>
      </PopoverContent>
    </Popover>
  )
}
