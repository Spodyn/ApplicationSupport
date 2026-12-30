"use client"

import { ChevronDown, Clock3, TriangleAlert } from "lucide-react"
import type { InboxActivity, InboxCase } from "@/lib/domain/inbox"
import type { CaseInsight } from "@/lib/domain/ai"
import type { useInboxActivity } from "@/lib/services/queries"
import { useT } from "@/lib/i18n/provider"
import { formatDuration } from "@/lib/format"
import { InitialsAvatar } from "@/components/design-system/initials-avatar"
import { compactTimeLabel, longDateTimeLabel, timeLabel, type CasePresentation } from "./case-presentation"
import { CustomerContext } from "./customer-context"

export function CaseDetails({ item, record, activity, items, contactName, currentUserId, insight }: {
  item: CasePresentation
  record?: InboxCase
  activity: ReturnType<typeof useInboxActivity>
  items: InboxActivity[]
  /** Latest customer participant seen in the loaded conversation. */
  contactName?: string
  currentUserId?: string
  /** DEC-AI-GEMINI-001: topic and urgency chosen by background classification. */
  insight?: CaseInsight
}) {
  const t = useT()
  const owner = record ? record.owner?.fullName : item.unassigned ? undefined : item.owner
  const ownerId = record ? record.owner?.id : item.ownerId
  const breached = Boolean(record && ((record.sla.previouslyBreached && item.slaTone !== "breached") || (item.terminal && record.sla.state === "breached")))
  const SlaIcon = item.slaTone === "breached" || item.slaTone === "warning" ? TriangleAlert : Clock3
  return (
    <div className="flex flex-col gap-3.5 px-4 pb-4 pt-3.5 text-[13px]">
      <div className="usi-slabox rounded-[var(--usi-r)] px-[13px] py-[11px]" data-sla-tone={item.slaTone}>
        <div className="flex items-center gap-1.5 text-sm font-semibold">
          <SlaIcon aria-hidden="true" className="size-[15px] shrink-0" />
          <span data-sla-countdown data-sla-tone={item.slaTone} title={item.slaTitle} className="usi-tm tabular-nums">{item.sla}</span>
        </div>
        {(item.slaDueAt || breached) && (
          <p className="mt-0.5 text-xs leading-normal opacity-90">
            {item.slaDueAt && <span>{t("Termin {{time}}", { time: compactTimeLabel(item.slaDueAt) })}</span>}
            {record?.sla.operational?.businessIntervals && <>{" · "}<span>{t("godziny pracy")}</span></>}
            {breached && <>{item.slaDueAt ? " · " : ""}<span data-sla-breach-note>{item.terminal ? t("Termin SLA w tej sprawie został przekroczony.") : t("Termin SLA był już raz przekroczony; obowiązuje nowy termin.")}</span></>}
          </p>
        )}
      </div>

      <dl className="grid gap-0.5 [overflow-wrap:anywhere]">
        {record && <div className="usi-row">
          <dt>{t("Utworzono")}</dt>
          <dd><time dateTime={record.createdAt} title={timeLabel(record.createdAt)}>{longDateTimeLabel(record.createdAt)}</time></dd>
        </div>}
        {insight && <div className="usi-row" data-case-detail-insight>
          <dt>{t("Tag (AI)")}</dt>
          <dd className="flex flex-wrap items-center justify-end gap-1.5">
            {insight.urgent && <span className="usi-chip usi-c-br h-[18px] text-[10.5px]">{t("Pilne")}</span>}
            <span>{insight.topic ?? "-"}</span>
          </dd>
        </div>}
        <div className="usi-row">
          <dt>{t("Właściciel")}</dt>
          <dd className="flex items-center justify-end gap-1.5">
            {owner && <InitialsAvatar name={owner} size={20} tone={ownerId === currentUserId ? "me" : "soft"} />}
            <span data-case-detail-owner>{owner || t("Nieprzypisane")}</span>
          </dd>
        </div>
        {record?.closureReason === "IGNORED" && <div className="usi-row">
          <dt>{t("Powód zamknięcia")}</dt>
          <dd>{t("Zignorowane")}</dd>
        </div>}
        {record && <div className="usi-row">
          <dt>{t("Punkty ignorowania")}</dt>
          <dd>{record.ignoreVotes.current} / {record.ignoreVotes.required}</dd>
        </div>}
        {record?.integration && <div className="usi-row flex-wrap">
          <dt>{t("Klient")}</dt>
          <dd className="ml-auto">{record.customer.id === "unassigned" ? t("Nie przypisano") : record.customer.name}</dd>
          {contactName && contactName !== record.customer.name && <dd className="-mt-2.5 basis-full text-xs text-muted-foreground">{contactName}</dd>}
        </div>}
      </dl>

      {record && record.customer.id !== "unassigned" && (
        <CustomerContext customerId={record.customer.id} customerName={record.customer.name} currentCaseId={record.id} />
      )}

      {record?.integration && <>
        <hr className="border-border" />
        <section>
          <h3 className="usi-lbl mb-1.5">{t("Integracja")}</h3>
          <dl className="[overflow-wrap:anywhere]">
            <div className="usi-row"><dt>{t("Połączenie")}</dt><dd>{record.integration.name}</dd></div>
            {record.integration.workspace && <div className="usi-row"><dt>{t("Obszar roboczy")}</dt><dd>{record.integration.workspace}</dd></div>}
            <div className="usi-row"><dt>{t("Kanał")}</dt><dd data-channel-name title={record.integration.externalChannelId ? `${t("Identyfikator kanału")}: ${record.integration.externalChannelId}` : undefined}>{item.source}</dd></div>
          </dl>
        </section>
      </>}

      {record?.relatedCase?.id && <>
        <hr className="border-border" />
        <section>
          <h3 className="usi-lbl mb-1.5">{t("Powiązany:")}</h3>
          <a href={"/cases?caseId=" + encodeURIComponent(record.relatedCase.id)} className="block text-[13px] text-link hover:underline">
            <span className="usi-ref usi-mono text-xs">{record.relatedCase.reference}</span>
          </a>
        </section>
      </>}

      <hr className="border-border" />
      <details className="group/activity" open>
        <summary className="flex cursor-pointer list-none items-center justify-between gap-2 rounded text-[13px] font-semibold [&::-webkit-details-marker]:hidden">
          <span>{t("Historia aktywności (")}{items.length})</span>
          <ChevronDown aria-hidden="true" className="size-[15px] -rotate-90 text-muted-foreground transition-transform group-open/activity:rotate-0" />
        </summary>
        {activity.isLoading && <p className="mt-2 text-xs text-muted-foreground">{t("Wczytywanie…")}</p>}
        {activity.isError && <p role="alert" className="mt-2 text-xs text-destructive">{t("Nie udało się wczytać historii aktywności.")}</p>}
        {items.length === 0 && activity.isSuccess && <p className="mt-2 text-xs text-muted-foreground">{t("Brak aktywności.")}</p>}
        <ol className="mt-2.5 flex flex-col gap-2 [overflow-wrap:anywhere]">
          {items.map((event) => (
            <li key={event.id} className="usi-ev" data-tone={event.historicalSlaBreach || event.action === "CASE_CUSTOMER_REPLY" ? "bad" : undefined}>
              <span aria-hidden="true" className="usi-evd" />
              <span><ActivityDescription event={event} /></span>
              <time dateTime={event.createdAt} title={timeLabel(event.createdAt)} className="usi-tm text-muted-foreground">{compactTimeLabel(event.createdAt)}</time>
            </li>
          ))}
        </ol>
        {activity.hasNextPage && <button type="button" onClick={() => activity.fetchNextPage()} className="mt-2 text-xs text-link">{t("Wczytaj starsze")}</button>}
      </details>
    </div>
  )
}

export function SnoozeTime({ until, from }: { until: string; from?: string }) {
  const t = useT()
  const minutes = from ? (Date.parse(until) - Date.parse(from)) / 60_000 : 0
  return <time dateTime={until}>
    {t("Odłożono do {{time}}", { time: timeLabel(until) })}
    {minutes > 0 && ` · ${formatDuration(Math.round(minutes))}`}
  </time>
}

export function ActivityDescription({ event }: { event: InboxActivity }) {
  const t = useT()
  if (event.action === "CASE_CUSTOMER_REPLY") return <>{t("Klient odpowiedział")}</>
  if (event.action === "CASE_SNOOZE" && event.snoozedUntil) {
    return <SnoozeTime until={event.snoozedUntil} from={event.snoozedAt} />
  }
  return <>{t(event.label)} · {t(event.author ?? "System")}{event.historicalSlaBreach && <> · {t("po terminie SLA")}</>}{event.snoozedUntil && <> · <SnoozeTime until={event.snoozedUntil} from={event.snoozedAt} /></>}</>
}
