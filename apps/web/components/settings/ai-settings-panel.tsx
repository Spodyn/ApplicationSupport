"use client"

import { useState } from "react"
import { Info, TriangleAlert } from "lucide-react"
import { Input } from "@/components/ui/input"
import { ErrorState } from "@/components/design-system/data-states"
import { notify } from "@/components/design-system/notify"
import {
  maxTopicLength, maxTopics, parseTopics, topicsProblem, translationLimitRange, translationUsagePercent, type AiAdminSettings,
} from "@/lib/domain/ai"
import { locale } from "@/lib/i18n/catalog"
import { userError } from "@/lib/i18n/errors"
import { useLanguagePreference, useT } from "@/lib/i18n/provider"
import { PLATFORM_OPERATOR } from "@/lib/domain/platform"
import { useAiAdminSettings, useCurrentUser, useSaveAiSettings } from "@/lib/services/queries"
import { AiLimit } from "./ai-limit"
import { Field, Notice, SaveButton, SettingSwitch, SettingsCard } from "./settings-primitives"

/** DEC-AI-GEMINI-001 / DEC-TRANSLATION-001: both features are off until the administrator turns them on here. */
export function AiSettingsPanel() {
  const t = useT()
  const settings = useAiAdminSettings()
  if (settings.isPending) return <div className="usi-card p-4"><p role="status">{t("Wczytywanie…")}</p></div>
  if (settings.isError) return <div className="usi-card"><ErrorState onRetry={() => void settings.refetch()} /></div>
  return <AiSettingsForm key={settings.data.version} settings={settings.data} />
}

function AiSettingsForm({ settings }: { settings: AiAdminSettings }) {
  const t = useT()
  const language = useLanguagePreference().selectedLanguage
  const save = useSaveAiSettings()
  const owner = useCurrentUser().data?.effectivePermissions?.includes(PLATFORM_OPERATOR) ?? false
  const [aiEnabled, setAiEnabled] = useState(settings.aiEnabled)
  const [translationEnabled, setTranslationEnabled] = useState(settings.translationEnabled)
  const [tagOnClose, setTagOnClose] = useState(settings.tagOnClose)
  const [limit, setLimit] = useState(String(settings.translationMonthlyLimit))
  const [topicsText, setTopicsText] = useState(settings.topics.join("\n"))
  const topics = parseTopics(topicsText)
  const limitValue = Number(limit)
  const limitValid = Number.isInteger(limitValue) && limitValue >= translationLimitRange.min && limitValue <= translationLimitRange.max
  const problem = topicsProblem(topics) ?? (tagOnClose && topics.length === 0 ? "Dodaj co najmniej jeden tag albo wyłącz tagowanie." : undefined)
  const used = settings.translationUsedThisMonth
  const percent = translationUsagePercent(used, settings.translationMonthlyLimit)
  const number = (value: number) => value.toLocaleString(locale(language))

  const submit = () => save.mutate({ aiEnabled, translationEnabled, translationMonthlyLimit: limitValue, topics, tagOnClose, version: settings.version }, {
    onSuccess: () => notify.success(t("Zapisano ustawienia AI i tłumaczenia.")),
    onError: (error) => notify.error(t("Nie udało się zapisać ustawień AI."), userError(error)),
  })

  return (
    <div data-ai-settings className="grid gap-6">
      <SettingsCard title={t("Asystent AI")}
        description={t("Podsumowanie rozmowy, propozycja odpowiedzi oraz automatyczny temat i znacznik „Pilne” dla nowych spraw. Odpowiedź zawsze wysyła człowiek.")}>
        {!settings.aiConfigured && <Notice tone="info" icon={Info} title={t("Brak klucza na serwerze.")}>
          {" "}{t("Administrator serwera musi ustawić klucz Gemini (USI_GEMINI_API_KEY lub plik sekretu usi.ai.gemini-api-key). Do tego czasu funkcje AI są niedostępne.")}
        </Notice>}
        {settings.aiQuotaExhausted && <Notice tone="warn" icon={TriangleAlert} title={t("Limit AI na dziś wyczerpany")}>
          {" "}{t("Darmowy limit dostawcy odnowi się automatycznie. Do tego czasu przyciski AI są nieaktywne.")}
        </Notice>}
        <SettingSwitch label={t("Włącz asystenta AI")} checked={aiEnabled} onChange={setAiEnabled}
          description={settings.aiConfigured ? t("Dostawca: {{provider}}", { provider: settings.aiProvider ?? "Gemini" }) : t("Wymaga klucza na serwerze.")} />
        <AiLimit key={settings.aiLimitCents} settings={settings} owner={owner} />
        <SettingSwitch label={t("Taguj sprawy po zamknięciu")} checked={tagOnClose} onChange={setTagOnClose}
          description={t("Po rozwiązaniu sprawy AI czyta całą rozmowę i nadaje jeden tag z listy poniżej. Tagi są widoczne przy sprawie i w statystykach. Działa także przy wyłączonym asystencie i obejmuje sprawy zamknięte w ostatnich 7 dniach.")} />
        <p className="text-xs text-muted-foreground">{t("Do dostawcy trafia treść rozmowy z etykietami „Klient” i „Zespół”, bez imion, nazwisk i notatek wewnętrznych.")}</p>
        <Field label={t("Tagi spraw")} hint={t("Jeden tag w wierszu, najwyżej {{max}} tagów po {{length}} znaków. AI wybiera jeden z nich; tagu można też użyć jako tematu w regułach przydziału.", { max: maxTopics, length: maxTopicLength })}>
          <textarea data-ai-topics value={topicsText} onChange={(event) => setTopicsText(event.target.value)} className="usi-textarea h-36" />
        </Field>
        {problem && <p role="alert" className="text-[12.5px] text-destructive">{t(problem, { max: maxTopics, length: maxTopicLength })}</p>}
      </SettingsCard>

      <SettingsCard title={t("Tłumaczenie")}
        description={t("Wiadomość klienta w innym języku dostaje przycisk „Przetłumacz”. Odpowiedź można wysłać w języku klienta po podglądzie i edycji tłumaczenia.")}>
        {!settings.translationConfigured && <Notice tone="info" icon={Info} title={t("Brak klucza na serwerze.")}>
          {" "}{t("Administrator serwera musi ustawić klucz Google Cloud Translation (USI_GOOGLE_TRANSLATE_API_KEY lub plik sekretu usi.ai.google-translate-api-key).")}
        </Notice>}
        <SettingSwitch label={t("Włącz tłumaczenie")} checked={translationEnabled} onChange={setTranslationEnabled}
          description={t("Tłumaczenie odbywa się tylko po kliknięciu; zapisane tłumaczenia nie są liczone ponownie.")} />
        <Field label={t("Miesięczny limit znaków")} hint={t("Po osiągnięciu limitu tłumaczenie zostaje zablokowane do końca miesiąca. Ostrzeżenie pojawia się przy 80%.")}>
          <Input type="number" inputMode="numeric" min={translationLimitRange.min} max={translationLimitRange.max} step={1000} value={limit}
            aria-invalid={!limitValid} onChange={(event) => setLimit(event.target.value)} className="max-w-48" />
        </Field>
        {!limitValid && <p role="alert" className="text-[12.5px] text-destructive">{t("Limit musi wynosić od {{min}} do {{max}} znaków.", { min: number(translationLimitRange.min), max: number(translationLimitRange.max) })}</p>}
        <div data-translation-usage={percent} className="grid gap-1.5">
          <div className="flex flex-wrap justify-between gap-2 text-[13px]">
            <span>{t("Wykorzystano w tym miesiącu")}</span>
            <span className={settings.translationWarning ? "font-medium text-[var(--usi-rkt)]" : "text-ink2"}>
              {t("{{used}} z {{limit}} znaków ({{percent}}%)", { used: number(used), limit: number(settings.translationMonthlyLimit), percent })}
            </span>
          </div>
          <div role="progressbar" aria-label={t("Wykorzystanie limitu tłumaczeń")} aria-valuemin={0} aria-valuemax={100} aria-valuenow={percent}
            className="h-1.5 overflow-hidden rounded-full bg-soft">
            <div className={settings.translationWarning ? "h-full bg-[var(--usi-rkt)]" : "h-full bg-primary"} style={{ width: `${percent}%` }} />
          </div>
          {settings.translationWarning && <p role="status" className="text-[12.5px] text-[var(--usi-rkt)]">
            {percent >= 100 ? t("Limit tłumaczeń na ten miesiąc został osiągnięty.") : t("Wykorzystano ponad 80% miesięcznego limitu tłumaczeń.")}
          </p>}
        </div>
        <SaveButton pending={save.isPending} disabled={!limitValid || Boolean(problem)} onClick={submit} />
      </SettingsCard>
    </div>
  )
}
