"use client"

import Link from "next/link"
import { useState } from "react"
import { Pencil } from "lucide-react"
import { PlatformMark } from "@/components/design-system/platform-mark"
import { InboxStatusBadge } from "@/components/design-system/inbox-status-badge"
import { customerNoteMaxLength } from "@/lib/domain/customer-note"
import { channelLabels } from "@/lib/domain/labels"
import { formatDateTime } from "@/lib/format"
import { userError } from "@/lib/i18n/errors"
import { useT } from "@/lib/i18n/provider"
import { useCustomerHistory, useCustomerNote, useSaveCustomerNote } from "@/lib/services/queries"
import { longDateTimeLabel } from "./case-presentation"

const historyLimit = 10

/**
 * DEC-CUSTOMER-HISTORY-001: the customer's team note and their other Cases from every channel. This is context
 * for the agent, not a CRM: no contacts, pipelines or offers.
 */
export function CustomerContext({ customerId, customerName, currentCaseId }: { customerId: string; customerName: string; currentCaseId: string }) {
  return (
    <>
      <hr className="border-border" />
      <CustomerNoteSection customerId={customerId} customerName={customerName} />
      <hr className="border-border" />
      <CustomerHistorySection customerId={customerId} currentCaseId={currentCaseId} />
    </>
  )
}

function CustomerNoteSection({ customerId, customerName }: { customerId: string; customerName: string }) {
  const t = useT()
  const note = useCustomerNote(customerId)
  const save = useSaveCustomerNote(customerId)
  const [draft, setDraft] = useState<string | null>(null)
  const editing = draft !== null
  const submit = () => {
    if (draft === null || !note.data) return
    save.mutate({ note: draft, version: note.data.version }, { onSuccess: () => setDraft(null) })
  }
  return (
    <section data-customer-note aria-label={t("Notatka o kliencie {{name}}", { name: customerName })}>
      <div className="mb-1.5 flex items-center justify-between gap-2">
        <h3 className="usi-lbl">{t("Notatka o kliencie")}</h3>
        {!editing && note.data && (
          <button type="button" className="inline-flex items-center gap-1 text-xs text-link hover:underline"
            onClick={() => { save.reset(); setDraft(note.data.note ?? "") }}>
            <Pencil aria-hidden="true" className="size-3" />{note.data.note ? t("Edytuj") : t("Dodaj")}
          </button>
        )}
      </div>
      {note.isPending ? <p className="text-xs text-muted-foreground">{t("Wczytywanie…")}</p>
        : note.isError ? <p role="alert" className="text-xs text-destructive">{t("Nie udało się wczytać notatki o kliencie.")}</p>
        : editing ? (
          <form className="grid gap-2" onSubmit={(event) => { event.preventDefault(); submit() }}>
            <textarea autoFocus value={draft} maxLength={customerNoteMaxLength} onChange={(event) => setDraft(event.target.value)}
              aria-label={t("Notatka o kliencie")} placeholder={t("Np. klient premium, eskalować do Ani")} className="usi-textarea h-20 text-[13px]"
              onKeyDown={(event) => { if (event.key === "Escape") { event.preventDefault(); setDraft(null) } }} />
            {save.isError && <p role="alert" className="text-xs text-destructive">{userError(save.error)}</p>}
            <div className="flex justify-end gap-1.5">
              <button type="button" className="usi-btn usi-btn-g usi-btn-sm" disabled={save.isPending} onClick={() => setDraft(null)}>{t("Anuluj")}</button>
              <button type="submit" className="usi-btn usi-btn-p usi-btn-sm" disabled={save.isPending}>{save.isPending ? t("Zapisywanie…") : t("Zapisz")}</button>
            </div>
            <p className="text-[11.5px] text-muted-foreground">{t("Widoczna dla całego zespołu.")}</p>
          </form>
        ) : note.data?.note ? (
          <div>
            <p data-customer-note-text className="whitespace-pre-wrap rounded-[var(--usi-r)] bg-[var(--usi-nbg,var(--usi-inp))] px-2.5 py-2 text-[13px] [overflow-wrap:anywhere]">{note.data.note}</p>
            {note.data.updatedAt && (
              <p className="mt-1 text-[11.5px] text-muted-foreground">
                {note.data.updatedBy ? t("{{author}} · {{date}}", { author: note.data.updatedBy, date: formatDateTime(note.data.updatedAt) }) : formatDateTime(note.data.updatedAt)}
              </p>
            )}
          </div>
        ) : <p className="text-xs text-muted-foreground">{t("Brak notatki. Dodaj informacje ważne dla zespołu.")}</p>}
    </section>
  )
}

function CustomerHistorySection({ customerId, currentCaseId }: { customerId: string; currentCaseId: string }) {
  const t = useT()
  const history = useCustomerHistory(customerId)
  const previous = (history.data ?? []).filter((item) => item.id !== currentCaseId).slice(0, historyLimit)
  return (
    <section data-customer-history aria-label={t("Poprzednie zgłoszenia tego klienta")}>
      <h3 className="usi-lbl mb-1.5">{t("Poprzednie zgłoszenia tego klienta")}</h3>
      {history.isPending ? <p className="text-xs text-muted-foreground">{t("Wczytywanie…")}</p>
        : history.isError ? <p role="alert" className="text-xs text-destructive">{t("Nie udało się wczytać historii klienta.")}</p>
        : previous.length === 0 ? <p className="text-xs text-muted-foreground">{t("To pierwsze zgłoszenie tego klienta.")}</p>
        : (
          <ul className="grid gap-1">
            {previous.map((item) => (
              <li key={item.id}>
                <Link href={`/cases?caseId=${encodeURIComponent(item.id)}`} data-customer-history-case={item.reference}
                  className="grid gap-0.5 rounded-[var(--usi-r)] px-2 py-1.5 hover:bg-soft focus-visible:bg-soft">
                  <span className="flex min-w-0 items-center gap-1.5">
                    <PlatformMark channel={item.platform} />
                    <span className="sr-only">{channelLabels[item.platform]}</span>
                    <span className="usi-ref usi-mono text-[11.5px]">{item.reference}</span>
                    <time dateTime={item.createdAt} className="truncate text-[11.5px] text-muted-foreground">{longDateTimeLabel(item.createdAt)}</time>
                    <InboxStatusBadge status={item.status} compact className="ml-auto shrink-0" />
                  </span>
                  <span className="truncate text-[12.5px] text-ink2">{item.lastMessageDeleted ? t("Wiadomość została usunięta.")
                    : firstLine(item.lastMessagePreview) || (item.lastMessageFile ? t("Plik: {{value0}}", { value0: item.lastMessageFile }) : t("Bez treści"))}</span>
                </Link>
              </li>
            ))}
          </ul>
        )}
    </section>
  )
}

function firstLine(text: string) {
  return text.split("\n").find((line) => line.trim())?.trim() ?? ""
}
