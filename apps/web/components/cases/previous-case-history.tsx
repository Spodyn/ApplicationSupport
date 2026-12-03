"use client"

import { useMemo, useState } from "react"
import { ChevronDown, History } from "lucide-react"
import type { InboxCase } from "@/lib/domain/inbox"
import { useInboxMessages, type useInboxWorkflow } from "@/lib/services/queries"
import { useT } from "@/lib/i18n/provider"
import { cn } from "@/lib/utils"
import { MessageTimeline } from "./message-timeline"
import type { CasePresentation } from "./case-presentation"

/**
 * DEC-CASE-CONTINUATION-HISTORY-001: a Case opened after a terminal Case keeps its
 * own workflow, but the earlier conversation stays readable in place. History is
 * fetched only when expanded and is never actionable from the successor.
 */
export function PreviousCaseHistory({ related, item, workflow, canManageIntegrations }: {
  related: NonNullable<InboxCase["relatedCase"]> & { id: string }
  item: CasePresentation
  workflow: ReturnType<typeof useInboxWorkflow>
  canManageIntegrations: boolean
}) {
  const t = useT()
  const [open, setOpen] = useState(false)
  const query = useInboxMessages(open ? related.id : undefined)
  const messages = useMemo(() => (query.data?.pages.flatMap((page) => page.items) ?? []).slice().reverse(), [query.data])
  return (
    <section data-previous-case-history={related.id} className="flex flex-col gap-3.5" aria-label={t("Historia poprzedniej sprawy {{reference}}", { reference: related.reference })}>
      <button type="button" aria-expanded={open} onClick={() => setOpen(!open)} className="usi-btn usi-btn-g usi-btn-sm self-center !text-link">
        <History className="size-3.5" aria-hidden="true" />
        {open ? t("Ukryj historię poprzedniej sprawy") : t("Pokaż historię poprzedniej sprawy {{reference}}", { reference: related.reference })}
        <ChevronDown className={cn("size-3.5 transition-transform", open && "rotate-180")} aria-hidden="true" />
      </button>
      {open && <div className="flex flex-col gap-3.5 opacity-80">
        {query.isLoading ? <p role="status" className="text-center text-[13px] text-muted-foreground">{t("Wczytywanie wiadomości…")}</p>
          : query.isError ? <p role="alert" className="text-center text-[13px] text-destructive">{t("Nie udało się wczytać wiadomości.")}</p>
          : <>
            {query.hasNextPage && <button type="button" onClick={() => void query.fetchNextPage()} disabled={query.isFetchingNextPage} className="usi-btn usi-btn-g usi-btn-sm self-center !text-link">{t("Wczytaj starsze wiadomości")}</button>}
            <MessageTimeline readOnly item={item} messages={messages} activity={[]} hasOlderMessages={Boolean(query.hasNextPage)}
              workflow={workflow} canManageIntegrations={canManageIntegrations} />
          </>}
        <p className="usi-sysmsg">{t("Koniec poprzedniej sprawy {{reference}} · nowa rozmowa poniżej", { reference: related.reference })}</p>
      </div>}
    </section>
  )
}
