"use client"

import { useState } from "react"
import { Button } from "@/components/ui/button"
import { Input } from "@/components/ui/input"
import { aiLimitPercent, formatUsd, maxAiLimitCents, usdToCents, type AiAdminSettings } from "@/lib/domain/ai"
import { notify } from "@/components/design-system/notify"
import { locale } from "@/lib/i18n/catalog"
import { userError } from "@/lib/i18n/errors"
import { useLanguagePreference, useT } from "@/lib/i18n/provider"
import { useSaveOwnAiLimit } from "@/lib/services/queries"
import { Field } from "./settings-primitives"

/** Estimated cost of AI this month against the limit (DEC-AI-LIMIT-001). */
export function AiCost({ limitCents, costMicroUsd, requests }: { limitCents: number; costMicroUsd: number; requests?: number }) {
  const t = useT()
  const format = locale(useLanguagePreference().selectedLanguage)
  const percent = aiLimitPercent(costMicroUsd, limitCents)
  const warning = percent >= 80
  return (
    <div data-ai-cost={percent} className="grid gap-1.5">
      <div className="flex flex-wrap justify-between gap-2 text-[13px]">
        <span>{t("Koszt AI w tym miesiącu")}</span>
        <span className={warning ? "font-medium text-[var(--usi-rkt)]" : "text-ink2"}>
          {t("{{used}} z {{limit}} ({{percent}}%)", { used: formatUsd(costMicroUsd, format), limit: formatUsd(limitCents * 10_000, format), percent })}
        </span>
      </div>
      <div role="progressbar" aria-label={t("Wykorzystanie limitu AI")} aria-valuemin={0} aria-valuemax={100} aria-valuenow={percent}
        className="h-1.5 overflow-hidden rounded-full bg-soft">
        <div className={warning ? "h-full bg-[var(--usi-rkt)]" : "h-full bg-primary"} style={{ width: `${percent}%` }} />
      </div>
      {requests !== undefined && <p className="text-xs text-muted-foreground">{t("Zapytania: {{count}}. Koszt jest szacowany z cennika Google, także na darmowym planie.", { count: requests.toLocaleString(format) })}</p>}
      {warning && <p role="status" className="text-[12.5px] text-[var(--usi-rkt)]">
        {limitCents === 0 ? t("AI jest wyłączone dla tej firmy (limit 0 USD).")
          : percent >= 100 ? t("Miesięczny limit AI został osiągnięty. AI wróci pierwszego dnia miesiąca albo po podniesieniu limitu.")
            : t("Wykorzystano ponad 80% miesięcznego limitu AI.")}
      </p>}
    </div>
  )
}

/** The amount as typed and the cents it means; undefined while it is not a valid limit. */
export function AiLimitInput({ value, onChange }: { value: string; onChange: (value: string) => void }) {
  const t = useT()
  const valid = usdToCents(value) !== undefined
  return (
    <div className="grid gap-1.5">
      <Field label={t("Miesięczny limit AI (USD)")} hint={t("Po osiągnięciu limitu AI zatrzymuje się do końca miesiąca. Reszta aplikacji działa normalnie. 0 wyłącza AI.")}>
        <Input inputMode="decimal" autoComplete="off" value={value} aria-invalid={!valid} onChange={(event) => onChange(event.target.value)} className="max-w-48" />
      </Field>
      {!valid && <p role="alert" className="text-[12.5px] text-destructive">{t("Wpisz kwotę od 0 do {{max}} USD, na przykład 3 albo 2,50.", { max: maxAiLimitCents / 100 })}</p>}
    </div>
  )
}

/** Everyone who opens AI settings sees the cost; only the owner of the service changes the limit. */
export function AiLimit({ settings, owner }: { settings: AiAdminSettings; owner: boolean }) {
  const t = useT()
  const save = useSaveOwnAiLimit()
  const [value, setValue] = useState(String(settings.aiLimitCents / 100))
  const cents = usdToCents(value)
  return (
    <div className="grid gap-3 rounded-lg border p-3">
      <AiCost limitCents={settings.aiLimitCents} costMicroUsd={settings.aiCostMicroUsd} requests={settings.aiRequestsThisMonth} />
      {owner ? (
        <>
          <AiLimitInput value={value} onChange={setValue} />
          <div><Button size="sm" variant="outline" disabled={cents === undefined || cents === settings.aiLimitCents || save.isPending}
            onClick={() => cents !== undefined && save.mutate(cents, {
              onSuccess: () => notify.success(t("Zapisano limit AI.")),
              onError: (error) => notify.error(t("Nie udało się zapisać limitu AI."), userError(error)),
            })}>{t("Zapisz limit")}</Button></div>
        </>
      ) : <p className="text-xs text-muted-foreground">{t("Limit ustala właściciel usługi.")}</p>}
    </div>
  )
}
