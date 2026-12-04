"use client"

import Link from "next/link"
import { useT } from "@/lib/i18n/provider"
import { useCurrentUser, useInboxPreferences, useSaveInboxPreferences } from "@/lib/services/queries"
import { AwayStatusCard } from "./away-status-card"
import { PushNotificationsCard } from "./push-notifications-card"
import { saveSendShortcut, useSendShortcut } from "@/lib/services/send-shortcut"
import { Button } from "@/components/ui/button"
import { SettingsSection } from "./settings-section"

export function InboxPreferencesPanel() {
  const t = useT()
  const user = useCurrentUser()
  const preference = useInboxPreferences(user.data?.id)
  const save = useSaveInboxPreferences(user.data?.id ?? "")
  const sendShortcut = useSendShortcut(user.data?.id)
  return (
    <SettingsSection title={t("Preferencje skrzynki")} description={t("Wybierz sposób wyświetlania spraw. Ustawienie jest zapisywane na Twoim koncie.")}
      actions={<Button variant="outline" size="sm" render={<Link href="/cases" />}>{t("Wróć do skrzynki")}</Button>}>
      <div className="usi-card grid max-w-2xl gap-3 p-4">
        {preference.isPending ? <p role="status">{t("Wczytywanie…")}</p> : preference.isError ? <div role="alert" className="grid justify-items-start gap-2">
          <p>{t("Nie udało się wczytać preferencji skrzynki.")}</p>
          <Button variant="outline" onClick={() => void preference.refetch()}>{t("Spróbuj ponownie")}</Button>
        </div> : <fieldset disabled={save.isPending} className="grid gap-2.5">
          <legend className="sr-only">{t("Tryb skrzynki")}</legend>
          {([
            ["unified", "Wspólna skrzynka", "Wszystkie platformy na jednej liście spraw."],
            ["separate_by_platform", "Osobno według platformy", "Przełączaj platformy nad listą spraw."],
          ] as const).map(([mode, label, description]) => <label key={mode} className="flex cursor-pointer items-start gap-3 rounded-[var(--usi-r)] border border-border p-3.5 has-checked:border-primary has-checked:bg-soft">
            <input type="radio" name="inbox-mode" value={mode} checked={preference.data === mode}
              className="mt-0.5 size-4 accent-[var(--usi-ac)]" onChange={() => save.mutate(mode)} />
            <span><span className="block font-medium">{t(label)}</span><span className="text-[12.5px] text-muted-foreground">{t(description)}</span></span>
          </label>)}
        </fieldset>}
        {save.isPending && <p role="status" className="text-[13px] text-muted-foreground">{t("Zapisywanie…")}</p>}
        {save.isError && <p role="alert" className="text-[13px] text-destructive">{t("Nie udało się zapisać preferencji skrzynki.")}</p>}
      </div>
      <fieldset data-send-shortcut className="usi-card mt-3 grid max-w-2xl gap-2.5 p-4">
        <legend className="sr-only">{t("Wysyłanie odpowiedzi")}</legend>
        <p className="font-medium">{t("Wysyłanie odpowiedzi")}</p>
        {([
          ["enter", "Enter wysyła", "Shift+Enter dodaje nowy wiersz."],
          ["ctrl_enter", "Ctrl+Enter wysyła", "Enter dodaje nowy wiersz, więc pół zdania nie trafi do klienta przez pomyłkę."],
        ] as const).map(([value, label, description]) => <label key={value} className="flex cursor-pointer items-start gap-3 rounded-[var(--usi-r)] border border-border p-3.5 has-checked:border-primary has-checked:bg-soft">
          <input type="radio" name="send-shortcut" value={value} checked={sendShortcut === value} disabled={!user.data}
            className="mt-0.5 size-4 accent-[var(--usi-ac)]" onChange={() => user.data && saveSendShortcut(user.data.id, value)} />
          <span><span className="block font-medium">{t(label)}</span><span className="text-[12.5px] text-muted-foreground">{t(description)}</span></span>
        </label>)}
      </fieldset>
      <AwayStatusCard />
      <PushNotificationsCard />
    </SettingsSection>
  )
}
