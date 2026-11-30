"use client"

import { useT } from "@/lib/i18n/provider"
import { snoozeCalendarDeadline, snoozeMinutePresets } from "@/lib/domain/snooze"

export function SnoozeOptions({ minutes, until, onMinutes, onCustom }: {
  minutes: number | null
  until: string
  onMinutes: (minutes: number) => void
  onCustom: (until: string) => void
}) {
  const t = useT()
  const labels = [t("1 minuta"), t("5 minut"), t("15 minut"), t("30 minut"), t("1 godzina")]
  return <>
    <div className="mt-4 flex flex-wrap gap-2" role="group" aria-label={t("Czas odłożenia")}>
      {snoozeMinutePresets.map((value, index) => <button key={value} type="button"
        aria-pressed={minutes === value} onClick={() => onMinutes(value)}
        className="rounded-md border border-white/10 px-3 py-1.5 text-xs aria-pressed:border-blue-400 aria-pressed:bg-blue-500/20">{labels[index]}</button>)}
      {[[t("Jutro"), 1], [t("W przyszłym tygodniu"), 7]].map(([label, days]) => <button key={label} type="button"
        onClick={() => onCustom(snoozeCalendarDeadline(new Date(), Number(days)))}
        className="rounded-md border border-white/10 px-3 py-1.5 text-xs">{label}</button>)}
      <button type="button" aria-pressed={minutes === null} onClick={() => onCustom(until)}
        className="rounded-md border border-white/10 px-3 py-1.5 text-xs aria-pressed:border-blue-400 aria-pressed:bg-blue-500/20">{t("Własna data i godzina")}</button>
    </div>
    {minutes === null && <input aria-label={t("Data i godzina zakończenia odłożenia")} type="datetime-local" step="1"
      value={until} onChange={(event) => onCustom(event.target.value)}
      className="mt-3 w-full rounded-lg border border-white/10 bg-[#08111f] p-2 text-sm" />}
    <p className="mt-3 text-xs text-[#aeb9ca]">{t("Odłożenie musi trwać od 1 minuty do 30 dni.")}</p>
  </>
}
