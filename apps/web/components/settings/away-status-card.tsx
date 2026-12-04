"use client"

import { useState } from "react"
import { Button } from "@/components/ui/button"
import { notify } from "@/components/design-system/notify"
import { defaultAwayUntil, toLocalInput } from "@/lib/domain/routing"
import { formatDateTime } from "@/lib/format"
import { userError } from "@/lib/i18n/errors"
import { useT } from "@/lib/i18n/provider"
import { useAwayStatus, useCurrentUser, useSaveAwayStatus } from "@/lib/services/queries"

/** DEC-ROUTING-RULES-001: a person marks themselves away; round-robin rules skip them until that time. */
export function AwayStatusCard() {
  const t = useT()
  const user = useCurrentUser()
  const away = useAwayStatus(user.data?.id)
  const save = useSaveAwayStatus(user.data?.id ?? "")
  const [value, setValue] = useState<string>()
  const current = away.data ?? undefined
  const input = value ?? toLocalInput((current ? new Date(current) : defaultAwayUntil()).toISOString())
  const submit = (until?: string) => save.mutate(until, {
    onSuccess: (saved) => notify.success(saved ? t("Zapisano nieobecność do {{date}}.", { date: formatDateTime(saved) }) : t("Witaj z powrotem — reguły znów przydzielają Ci sprawy.")),
    onError: (error) => notify.error(t("Nie udało się zapisać nieobecności."), userError(error)),
  })
  return (
    <section data-away-status aria-labelledby="away-status-title" className="usi-card mt-3 grid max-w-2xl gap-2.5 p-4">
      <p id="away-status-title" className="font-medium">{t("Nieobecność")}</p>
      <p className="text-[12.5px] text-muted-foreground">{t("Gdy jesteś poza biurem, reguły przydziału po kolei pomijają Cię przy nowych sprawach. Sprawy już przypisane zostają u Ciebie.")}</p>
      {away.isPending && user.data ? <p role="status" className="text-[13px]">{t("Wczytywanie…")}</p> : away.isError ? (
        <div role="alert" className="grid justify-items-start gap-2 text-[13px]">
          <p>{t("Nie udało się wczytać nieobecności.")}</p>
          <Button variant="outline" size="sm" onClick={() => void away.refetch()}>{t("Spróbuj ponownie")}</Button>
        </div>
      ) : (
        <>
          <p role="status" className="text-[13px]">{current
            ? t("Jesteś poza biurem do {{date}}.", { date: formatDateTime(current) })
            : t("Jesteś dostępny dla reguł przydziału.")}</p>
          <div className="flex flex-wrap items-end gap-2">
            <label className="grid gap-1.5 text-[13px]">
              <span className="font-medium">{t("Poza biurem do")}</span>
              <input type="datetime-local" value={input} min={toLocalInput(new Date().toISOString())} disabled={!user.data || save.isPending}
                onChange={(event) => setValue(event.target.value)} className="usi-textarea !h-9 !py-1.5" />
            </label>
            <Button size="sm" disabled={!user.data || save.isPending || !input} onClick={() => { setValue(undefined); submit(new Date(input).toISOString()) }}>
              {current ? t("Zmień termin") : t("Ustaw nieobecność")}
            </Button>
            {current && <Button size="sm" variant="outline" disabled={save.isPending} onClick={() => { setValue(undefined); submit(undefined) }}>{t("Jestem z powrotem")}</Button>}
          </div>
        </>
      )}
    </section>
  )
}
