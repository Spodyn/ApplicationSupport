"use client"

import { useDeferredValue, useState } from "react"
import Link from "next/link"
import { ArrowRight, Download, ScrollText } from "lucide-react"
import { Badge } from "@/components/ui/badge"
import { Button } from "@/components/ui/button"
import { Input } from "@/components/ui/input"
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from "@/components/ui/select"
import { Skeleton } from "@/components/ui/skeleton"
import { Switch } from "@/components/ui/switch"
import { EmptyState, ErrorState } from "@/components/design-system/data-states"
import { notify } from "@/components/design-system/notify"
import { emptyLogFilters, logActionLabel, logFieldLabels, logTime, type LogEntry, type LogFilters, type LogKind } from "@/lib/domain/logs"
import { userError } from "@/lib/i18n/errors"
import { useT } from "@/lib/i18n/provider"
import { buildCsv, downloadFile } from "@/lib/services/analytics-export"
import { useLogEntries, useLogExport, useLogOptions } from "@/lib/services/queries"
import { Field } from "./settings-primitives"
import { SettingsSection } from "./settings-section"

const texts = {
  audit: { title: "Audit Logs", description: "Kto i kiedy zmienił ustawienia, konta i uprawnienia, oraz logowania. Wpisów nie można zmienić ani usunąć." },
  app: { title: "App Logs", description: "Praca na sprawach, wysyłka wiadomości i błędy z ostatnich 100 dni. Treści wiadomości tu nie ma." },
} as const

type Translate = ReturnType<typeof useT>

const value = (raw: string | undefined, t: Translate) =>
  raw === undefined || raw === "" ? t("puste") : raw === "true" ? t("tak") : raw === "false" ? t("nie") : raw
const field = (name: string, t: Translate) => logFieldLabels[name] ? t(logFieldLabels[name]) : name
const who = (entry: LogEntry, t: Translate) => entry.actorEmail ?? (entry.actorType === "PROVIDER" ? t("Klient") : t("System"))

/** One list for both logs; the kind decides what it holds (DEC-LOG-VIEWS-001). */
export function LogViewPanel({ kind }: { kind: LogKind }) {
  const t = useT()
  const [filters, setFilters] = useState<LogFilters>(emptyLogFilters)
  const search = useDeferredValue(filters.search)
  const exporter = useLogExport(kind)
  const exporting = exporter.isPending
  const query = useLogEntries(kind, { ...filters, search })
  const options = useLogOptions(kind)
  const entries = query.data?.pages.flatMap((page) => page.items) ?? []
  const change = (next: Partial<LogFilters>) => setFilters((current) => ({ ...current, ...next }))
  const filtered = JSON.stringify(filters) !== JSON.stringify(emptyLogFilters)

  const save = async () => {
    try {
      const { items: all, complete } = await exporter.mutateAsync(filters)
      const csv = buildCsv([{
        name: texts[kind].title,
        header: [t("Czas UTC"), t("Osoba"), t("Zdarzenie"), t("Kod"), t("Dotyczy"), t("Wynik"), t("Zmiany i szczegóły"), t("Numer zgłoszenia błędu")],
        rows: all.map((entry) => [logTime(entry.occurredAt), who(entry, t), t(logActionLabel(entry.action)), entry.action, entry.subject ?? "",
          entry.failed ? [t("Błąd"), entry.httpStatus, entry.errorCode].filter(Boolean).join(" ") : "OK",
          [...entry.changes.map((item) => item.hidden ? `${field(item.field, t)}: ${t("zmieniono")}` : `${field(item.field, t)}: ${value(item.before, t)} → ${value(item.after, t)}`), ...entry.details].join("; "),
          entry.correlationId ?? ""]),
      }])
      downloadFile(`hdinbox-${kind}-logs-${new Date().toISOString().slice(0, 10)}.csv`, csv, "text/csv;charset=utf-8")
      if (!complete) notify.info(t("Plik ma tylko 10 000 najnowszych wpisów"), t("Zawęź daty, aby pobrać starsze."))
    } catch (error) {
      notify.error(t("Nie udało się pobrać pliku"), userError(error))
    }
  }

  return (
    <SettingsSection title={texts[kind].title} description={t(texts[kind].description)}
      actions={<Button variant="outline" size="sm" disabled={exporting || entries.length === 0} onClick={() => void save()}><Download /> {exporting ? t("Przygotowywanie…") : t("Pobierz CSV")}</Button>}>
      <div className="usi-card grid min-w-0 gap-3 p-4 sm:grid-cols-2 xl:grid-cols-3">
        <Field label={t("Szukaj")}><Input type="search" value={filters.search} maxLength={200} placeholder={t("Osoba, sprawa, kanał lub kod błędu")} onChange={(event) => change({ search: event.target.value })} /></Field>
        <Field label={t("Osoba")}><Picker label={t("Osoba")} selected={filters.person} all={t("Wszyscy")} items={(options.data?.people ?? []).map((person) => [person, person])} onChange={(person) => change({ person })} /></Field>
        <Field label={t("Zdarzenie")}><Picker label={t("Zdarzenie")} selected={filters.action} all={t("Wszystkie")} items={(options.data?.actions ?? []).map((action) => [action, t(logActionLabel(action))])} onChange={(action) => change({ action })} /></Field>
        <Field label={t("Od dnia (UTC)")}><Input type="date" value={filters.from} max={filters.to || undefined} onChange={(event) => change({ from: event.target.value })} /></Field>
        <Field label={t("Do dnia (UTC)")}><Input type="date" value={filters.to} min={filters.from || undefined} onChange={(event) => change({ to: event.target.value })} /></Field>
        <div className="flex flex-wrap items-end justify-between gap-3">
          <label className="flex min-h-9 items-center gap-2 text-[13px] font-medium"><Switch checked={filters.errorsOnly} onCheckedChange={(errorsOnly) => change({ errorsOnly })} />{t("Tylko błędy")}</label>
          {filtered && <Button variant="ghost" size="sm" onClick={() => setFilters(emptyLogFilters)}>{t("Wyczyść filtry")}</Button>}
        </div>
      </div>
      <div className="usi-card min-w-0 overflow-hidden" aria-busy={query.isFetching}>
        {query.isLoading ? <div className="grid gap-2 p-4">{Array.from({ length: 6 }, (_, index) => <Skeleton key={index} className="h-10" />)}</div>
          : query.isError ? <ErrorState onRetry={() => void query.refetch()} />
          : entries.length === 0 ? <EmptyState icon={ScrollText} title="Brak wpisów" description={filtered ? "Zmień filtry, aby zobaczyć więcej." : "Wpisy pojawią się tu same."} />
          : <ul aria-label={texts[kind].title} className="divide-y">{entries.map((entry) => <Row key={entry.id} entry={entry} />)}</ul>}
      </div>
      {query.hasNextPage && <Button variant="outline" className="justify-self-center self-center" disabled={query.isFetchingNextPage} onClick={() => void query.fetchNextPage()}>{query.isFetchingNextPage ? t("Wczytywanie…") : t("Wczytaj starsze")}</Button>}
    </SettingsSection>
  )
}

function Row({ entry }: { entry: LogEntry }) {
  const t = useT()
  return (
    <li className="grid gap-x-4 gap-y-1 px-4 py-2.5 text-[13px] md:grid-cols-[170px_minmax(0,1fr)_minmax(0,230px)]">
      <time dateTime={entry.occurredAt} className="font-mono text-xs leading-5 text-muted-foreground">{logTime(entry.occurredAt)}</time>
      <div className="grid min-w-0 gap-1">
        <p className="flex min-w-0 flex-wrap items-center gap-x-2 gap-y-1">
          <span className="font-medium">{t(logActionLabel(entry.action))}</span>
          {entry.caseId && entry.caseReference ? <Link className="usi-link text-xs underline underline-offset-2" href={`/cases?caseId=${encodeURIComponent(entry.caseId)}`}>{entry.caseReference}</Link>
            : entry.subject && entry.subject !== entry.actorEmail && <span className="min-w-0 break-all text-muted-foreground">{entry.subject}</span>}
          {entry.failed && <Badge variant="destructive">{[t("Błąd"), entry.httpStatus].filter(Boolean).join(" ")}</Badge>}
          {entry.errorCode && <code className="text-xs text-muted-foreground">{entry.errorCode}</code>}
        </p>
        {entry.changes.map((item) => (
          <p key={item.field} className="flex min-w-0 flex-wrap items-center gap-1.5 text-xs">
            <span className="text-muted-foreground">{field(item.field, t)}:</span>
            {item.hidden ? <span>{t("zmieniono")}</span> : <>
              <span className="min-w-0 break-words text-muted-foreground line-through decoration-1">{value(item.before, t)}</span>
              <ArrowRight aria-label={t("zmieniono na")} className="size-3 shrink-0" />
              <span className="min-w-0 break-words font-medium">{value(item.after, t)}</span>
            </>}
          </p>
        ))}
        {entry.details.map((detail) => <p key={detail} className="break-all font-mono text-xs text-muted-foreground">{detail}</p>)}
      </div>
      <p className="min-w-0 break-all text-xs leading-5 text-muted-foreground md:text-right" title={entry.actorName}>{who(entry, t)}</p>
    </li>
  )
}

function Picker({ label, selected, all, items, onChange }: { label: string; selected: string; all: string; items: [string, string][]; onChange: (value: string) => void }) {
  return (
    <Select value={selected || "all"} onValueChange={(next) => onChange(!next || next === "all" ? "" : next)}>
      <SelectTrigger aria-label={label} className="w-full"><SelectValue>{items.find(([key]) => key === selected)?.[1] ?? all}</SelectValue></SelectTrigger>
      <SelectContent><SelectItem value="all">{all}</SelectItem>{items.map(([key, name]) => <SelectItem key={key} value={key}>{name}</SelectItem>)}</SelectContent>
    </Select>
  )
}
