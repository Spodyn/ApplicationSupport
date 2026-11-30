"use client"

import { Check, Moon, Sun } from "lucide-react"
import { useAccountAppearance } from "@/components/appearance/account-appearance"
import { useAppearance } from "@/components/appearance/appearance-provider"
import { Button } from "@/components/ui/button"
import { appearanceModes, lookNames, looks, type Appearance, type AppearanceMode, type Look } from "@/lib/domain/appearance"
import { useT } from "@/lib/i18n/provider"
import { cn } from "@/lib/utils"
import { SettingsSection } from "./settings-section"

const lookDescriptions: Record<Look, string> = {
  violet: "Fioletowe akcenty, miękkie zaokrąglenia i głębokie powierzchnie.",
  precision: "Niebieskie akcenty, neutralne tła i ostrzejsze krawędzie.",
}

/** Theme and light/dark are independent choices stored on the signed-in account. */
export function PersonalizationPanel() {
  const t = useT()
  const account = useAccountAppearance()
  const local = useAppearance()
  const appearance: Appearance = account?.appearance ?? { look: local.look, mode: local.mode ?? "dark" }
  const select = (change: Partial<Appearance>) => {
    if (account) account.select(change)
    else local.apply({ ...appearance, ...change })
  }
  return (
    <SettingsSection title={t("Personalizacja")} description={t("Wygląd interfejsu jest zapisywany na Twoim koncie i nie wpływa na innych użytkowników.")}>
      <fieldset className="grid gap-3">
        <legend className="usi-lbl mb-3">{t("Motyw")}</legend>
        <div className="grid gap-3.5 md:grid-cols-2">
          {looks.map((look) => {
            const selected = appearance.look === look
            return (
              <label key={look} data-look-card={look} data-selected={selected || undefined}
                className={cn("usi-card flex cursor-pointer flex-col gap-3 p-3.5 focus-within:ring-3 focus-within:ring-ring/40",
                  selected && "!border-primary ring-1 ring-primary")}>
                <ThemePreview look={look} mode={appearance.mode} />
                <span className="flex items-start gap-3">
                  <input type="radio" name="usi-theme" value={look} checked={selected} onChange={() => select({ look })}
                    aria-describedby={`theme-description-${look}`} className="mt-0.5 size-4 shrink-0 accent-[var(--usi-ac)]" />
                  <span className="min-w-0 flex-1">
                    <span className="block text-[15px] font-semibold">{lookNames[look]}</span>
                    <span id={`theme-description-${look}`} aria-hidden="true" className="block text-[12.5px] text-muted-foreground">{t(lookDescriptions[look])}</span>
                  </span>
                  {selected && (
                    <span aria-hidden="true" className="usi-chip usi-c-vi shrink-0"><Check className="size-[13px]" strokeWidth={2.5} />{t("Wybrany")}</span>
                  )}
                </span>
              </label>
            )
          })}
        </div>
      </fieldset>

      <fieldset className="usi-card flex flex-wrap items-center justify-between gap-3 p-3.5">
        <legend className="sr-only">{t("Tryb wyglądu")}</legend>
        <div className="min-w-0">
          <p aria-hidden="true" className="text-[13.5px] font-semibold">{t("Tryb wyglądu")}</p>
          <p className="text-[12.5px] text-muted-foreground">{t("Dotyczy wybranego motywu i działa od razu.")}</p>
        </div>
        <div className="inline-flex gap-1 rounded-md border border-line2 bg-[var(--usi-inp)] p-1">
          {appearanceModes.map((mode) => (
            <label key={mode} className={cn("relative inline-flex h-8 cursor-pointer items-center gap-2 rounded px-3 text-[13px] font-medium focus-within:ring-2 focus-within:ring-ring",
              appearance.mode === mode ? "bg-primary text-primary-foreground" : "text-ink2 hover:bg-surface2")}>
              <input type="radio" name="usi-mode" value={mode} checked={appearance.mode === mode} onChange={() => select({ mode })} className="absolute inset-0 size-full cursor-pointer appearance-none opacity-0" />
              {mode === "light" ? <Sun aria-hidden="true" className="size-4" /> : <Moon aria-hidden="true" className="size-4" />}
              {mode === "light" ? t("Jasny") : t("Ciemny")}
            </label>
          ))}
        </div>
      </fieldset>

      {account && (
        <div aria-live="polite" className="min-h-5 text-[12.5px]">
          {account.saveFailed ? (
            <p role="alert" className="flex flex-wrap items-center gap-2 text-destructive">
              {t("Nie udało się zapisać wyglądu na koncie.")}
              <Button size="sm" variant="outline" onClick={account.retry}>{t("Spróbuj ponownie")}</Button>
            </p>
          ) : account.loadFailed ? (
            <p role="alert" className="flex flex-wrap items-center gap-2 text-destructive">
              {t("Nie udało się wczytać zapisanego wyglądu.")}
              <Button size="sm" variant="outline" onClick={account.retry}>{t("Spróbuj ponownie")}</Button>
            </p>
          ) : (
            <p role="status" data-appearance-state={account.saving ? "saving" : "saved"} className="text-muted-foreground">
              {account.saving ? t("Zapisywanie…") : t("Ustawienia wyglądu są zapisane na Twoim koncie.")}
            </p>
          )}
        </div>
      )}
    </SettingsSection>
  )
}

/** A miniature inbox drawn with the previewed theme's own tokens. */
function ThemePreview({ look, mode }: { look: Look; mode: AppearanceMode }) {
  return (
    <span aria-hidden="true" data-look={look} data-theme-preview={look}
      className={cn("usi-theme-scope flex h-40 overflow-hidden rounded-[var(--usi-r)] border", mode)}
      style={{ background: "var(--usi-bg)", borderColor: "var(--usi-bd)", color: "var(--usi-tx)" }}>
      <span className="flex w-9 shrink-0 flex-col items-center gap-2 border-r py-2.5" style={{ background: "var(--usi-rail)", borderColor: "var(--usi-bd)" }}>
        <span className="size-4" style={{ background: "var(--usi-ac)", clipPath: "polygon(50% 0, 93% 25%, 93% 75%, 50% 100%, 7% 75%, 7% 25%)" }} />
        <span className="mt-1 size-5 rounded-[var(--usi-rs)]" style={{ background: "var(--usi-soft)" }} />
        <span className="size-1.5 rounded-full" style={{ background: "var(--usi-mu)" }} />
        <span className="size-1.5 rounded-full" style={{ background: "var(--usi-mu)" }} />
      </span>
      <span className="flex w-[34%] shrink-0 flex-col gap-1.5 border-r p-2" style={{ background: "var(--usi-panel)", borderColor: "var(--usi-bd)" }}>
        <span className="h-2 w-1/2 rounded-sm" style={{ background: "var(--usi-tx)" }} />
        {(["var(--usi-brl)", "var(--usi-rkl)", "var(--usi-okl)"] as const).map((status, index) => (
          <span key={status} className="flex flex-col gap-1 rounded-[var(--usi-rs)] border p-1.5"
            style={{ background: "var(--usi-card)", borderColor: index === 0 ? "var(--usi-ac)" : "var(--usi-bd2)", borderLeft: `3px solid ${status}` }}>
            <span className="h-1.5 w-3/4 rounded-sm" style={{ background: "var(--usi-tx2)" }} />
            <span className="h-1 w-1/2 rounded-sm" style={{ background: "var(--usi-mu)" }} />
          </span>
        ))}
      </span>
      <span className="flex min-w-0 flex-1 flex-col justify-end gap-1.5 p-2.5">
        <span className="h-6 w-3/5 rounded-[var(--usi-r)] border" style={{ background: "var(--usi-them)", borderColor: "var(--usi-bd)" }} />
        <span className="h-6 w-1/2 self-end rounded-[var(--usi-r)] border" style={{ background: "var(--usi-me)", borderColor: "var(--usi-mebd)" }} />
        <span className="flex items-center justify-end gap-1.5 rounded-[var(--usi-r)] border p-1.5" style={{ background: "var(--usi-inp)", borderColor: "var(--usi-bd2)" }}>
          <span className="h-4 w-10 rounded-[var(--usi-rs)]" style={{ background: "var(--usi-ac)" }} />
        </span>
      </span>
    </span>
  )
}
