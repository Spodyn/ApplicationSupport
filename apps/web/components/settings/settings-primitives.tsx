"use client"

import type { ReactNode } from "react"
import { CheckCircle2, Info, Save, Unplug } from "lucide-react"
import { Button } from "@/components/ui/button"
import { Switch } from "@/components/ui/switch"
import type { NotificationType } from "@/lib/domain/administration"
import { useT } from "@/lib/i18n/provider"
import { SettingsSection } from "./settings-section"

/** Shared building blocks of the administration settings sections. */

export function Notice({ tone, icon: Icon, title, children }: { tone: "info" | "warn"; icon: typeof Info; title: string; children: ReactNode }) {
  return (
    <div role="note" className={tone === "info" ? "usi-alert usi-a-info" : "usi-alert usi-a-warn"}>
      <Icon aria-hidden="true" className="size-4" />
      <div className="min-w-0"><b>{title}</b>{children}</div>
    </div>
  )
}

export function SettingsCard({ title, description, actions, children }: { title: string; description: string; actions?: ReactNode; children: ReactNode }) {
  return (
    <SettingsSection title={title} description={description} actions={actions}>
      <div data-slot="card" className="usi-card grid min-w-0 gap-4 p-4">{children}</div>
    </SettingsSection>
  )
}

export function Field({ label, hint, children }: { label: string; hint?: string; children: ReactNode }) {
  return <label className="grid gap-1.5 text-[13px]"><span className="font-medium">{label}</span>{children}{hint && <span className="text-xs text-muted-foreground">{hint}</span>}</label>
}

export function SettingSwitch({ label, description, checked, disabled = false, onChange }: { label: string; description: string; checked: boolean; disabled?: boolean; onChange: (checked: boolean) => void }) {
  return <div className="flex items-center justify-between gap-4 rounded-lg border p-3"><div><p className="text-sm font-medium">{label}</p><p className="text-xs text-muted-foreground">{description}</p></div><Switch aria-label={label} checked={checked} disabled={disabled} onCheckedChange={onChange} /></div>
}

export function EnabledState({ enabled }: { enabled: boolean }) {
  const t = useT()
  return <span className={`inline-flex items-center gap-1 text-xs ${enabled ? "text-[var(--usi-okt)]" : "text-muted-foreground"}`}>{enabled ? <CheckCircle2 className="size-3.5" /> : <Unplug className="size-3.5" />}{enabled ? t("Włączone") : t("Wyłączone")}</span>
}

export function SaveButton({ pending, disabled = false, onClick }: { pending: boolean; disabled?: boolean; onClick: () => void }) {
  const t = useT()
  return <div className="flex justify-end border-t pt-4"><Button onClick={onClick} disabled={pending || disabled}><Save /> {pending ? t("Zapisywanie…") : t("Zapisz zmiany")}</Button></div>
}

export const notificationTypeLabels: Record<NotificationType, string> = {
  unclaimed_too_long: "Nieprzejęty zbyt długo",
  in_progress_too_long: "W trakcie zbyt długo",
  sla_warning: "Ostrzeżenie SLA",
  sla_breached: "Przekroczone SLA",
  integration_disconnected: "Rozłączona integracja",
}
