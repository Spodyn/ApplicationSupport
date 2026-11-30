"use client"

import type { TeamsConversationMode, TeamsConversationSelection } from "@/lib/domain/administration"
import { useT } from "@/lib/i18n/provider"
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from "@/components/ui/select"
import { Label } from "@/components/ui/label"

export function TeamsConversationModeControl({ id, selection, effective, integration = false, pending, onChange }: {
  id: string; selection: TeamsConversationSelection; effective: TeamsConversationMode; integration?: boolean;
  pending: boolean; onChange: (value: TeamsConversationSelection) => void
}) {
  const t = useT()
  const labels = { THREAD_BASED: t("Wątki"), CHANNEL_BASED: t("Cały kanał"), INHERIT: t("Dziedzicz ustawienia integracji") }
  return <div className="grid min-w-44 gap-2 text-xs">
    <Label htmlFor={`teams-mode-${id}`}>{integration ? t("Domyślny tryb konwersacji") : t("Tryb konwersacji")}</Label>
    <Select value={selection} disabled={pending} onValueChange={(value) => onChange(value as TeamsConversationSelection)}>
      <SelectTrigger id={`teams-mode-${id}`} aria-describedby={`teams-mode-help-${id}`}><SelectValue>{labels[selection]}</SelectValue></SelectTrigger>
      <SelectContent className="w-max min-w-(--anchor-width)">
        {!integration && <SelectItem value="INHERIT">{labels.INHERIT}</SelectItem>}
        <SelectItem value="THREAD_BASED">{labels.THREAD_BASED}</SelectItem>
        <SelectItem value="CHANNEL_BASED">{labels.CHANNEL_BASED}</SelectItem>
      </SelectContent>
    </Select>
    <p className="text-muted-foreground">{t("Efektywny tryb")}: {labels[effective]}</p>
    <p id={`teams-mode-help-${id}`} className="max-w-72 text-muted-foreground">{effective === "CHANNEL_BASED"
      ? t("Jeden aktywny Case na kanał. Odpowiedzi supportu są nowymi wiadomościami na kanale.")
      : t("Każdy główny post tworzy osobny Case. Odpowiedzi supportu trafiają do jego wątku.")}</p>
  </div>
}
