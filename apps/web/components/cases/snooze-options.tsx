"use client"

import { useT } from "@/lib/i18n/provider"
import { snoozeMinutePresets, type SnoozeBusinessPreset } from "@/lib/domain/snooze"

export function SnoozeOptions({ minutes, preset, until, onMinutes, onPreset, onCustom }: {
  minutes: number | null
  preset: SnoozeBusinessPreset | null
  until: string
  onMinutes: (minutes: number) => void
  onPreset: (preset: SnoozeBusinessPreset) => void
  onCustom: (until: string) => void
}) {
  const t = useT()
  const labels = [t("1 minuta"), t("5 minut"), t("15 minut"), t("30 minut"), t("1 godzina")]
  const presets: Array<[SnoozeBusinessPreset, string]> = [["TOMORROW", t("Jutro")], ["NEXT_WEEK", t("W przyszłym tygodniu")]]
  const custom = minutes === null && preset === null
  return <>
    <div className="mt-1 flex flex-wrap gap-1.5" role="group" aria-label={t("Czas odłożenia")}>
      {snoozeMinutePresets.map((value, index) => <button key={value} type="button"
        aria-pressed={minutes === value} onClick={() => onMinutes(value)}
        className="usi-pre">{labels[index]}</button>)}
      {presets.map(([value, label]) => <button key={value} type="button"
        aria-pressed={preset === value} onClick={() => onPreset(value)}
        className="usi-pre">{label}</button>)}
      <button type="button" aria-pressed={custom} onClick={() => onCustom(until)}
        className="usi-pre">{t("Własna data i godzina")}</button>
    </div>
    {preset && <p className="mt-3 text-xs text-ink2" data-snooze-preset-description>
      {preset === "TOMORROW" ? t("Do początku godzin pracy następnego dnia roboczego.") : t("Do początku godzin pracy w najbliższy poniedziałek.")}
    </p>}
    {custom && <input aria-label={t("Data i godzina zakończenia odłożenia")} type="datetime-local" step="1"
      value={until} onChange={(event) => onCustom(event.target.value)}
      className="usi-textarea mt-3" />}
    <p className="mt-3 text-xs text-muted-foreground">{t("Odłożenie musi trwać od 1 minuty do 30 dni.")}</p>
  </>
}
