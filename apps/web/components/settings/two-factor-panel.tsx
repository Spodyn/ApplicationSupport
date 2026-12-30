"use client"

import { useState, type FormEvent } from "react"
import { ShieldCheck } from "lucide-react"
import { TwoFactorSetupForm } from "@/components/auth/two-factor-setup-form"
import { notify } from "@/components/design-system/notify"
import { Button } from "@/components/ui/button"
import { Input } from "@/components/ui/input"
import { codeDigits } from "@/lib/domain/two-factor"
import { userError } from "@/lib/i18n/errors"
import { useT } from "@/lib/i18n/provider"
import { useTwoFactor, useTwoFactorActions } from "@/lib/services/queries"
import { Field, SettingsCard } from "./settings-primitives"

/** Every person protects their own account; codes and keys never leave this screen. */
export function TwoFactorPanel() {
  const t = useT()
  const status = useTwoFactor()
  const { disable } = useTwoFactorActions()
  const [password, setPassword] = useState("")
  const [code, setCode] = useState("")
  const [setup, setSetup] = useState(false)

  const switchOff = async (event: FormEvent) => {
    event.preventDefault()
    try {
      await disable.mutateAsync({ password, code })
      notify.success(t("Logowanie dwuetapowe jest wyłączone."))
      setPassword("")
    } catch (error) {
      notify.error(t("Nie udało się wyłączyć. Sprawdź hasło i kod."), userError(error))
    } finally {
      setCode("")
    }
  }

  return (
    <SettingsCard title={t("Bezpieczeństwo konta")}
      description={t("Drugi krok logowania: poza hasłem aplikacja poprosi o kod z telefonu. Ktoś, kto pozna Twoje hasło, i tak się nie zaloguje.")}>
      {status.isPending ? <p role="status" className="text-[13px]">{t("Wczytywanie…")}</p> : status.isError ? (
        <div role="alert" className="grid justify-items-start gap-2 text-[13px]">
          <p>{t("Nie udało się wczytać danych. Spróbuj ponownie.")}</p>
          <Button variant="outline" size="sm" onClick={() => void status.refetch()}>{t("Spróbuj ponownie")}</Button>
        </div>
      ) : status.data.enabled ? (
        <div className="grid max-w-md gap-3">
          <p className="flex items-center gap-2 text-[13px]"><ShieldCheck aria-hidden="true" className="size-4 text-[var(--usi-okt)]" />{t("Logowanie dwuetapowe jest włączone.")}</p>
          <p className="text-[12.5px] text-muted-foreground">{t("Zmieniasz telefon albo go zgubisz? Administrator wyłączy Ci drugi krok i ustawisz go od nowa.")}</p>
          {status.data.required ? <p className="text-[12.5px] text-muted-foreground">{t("Twoja organizacja go wymaga, więc nie można go wyłączyć.")}</p> : (
            <form className="grid gap-3" onSubmit={(event) => void switchOff(event)}>
              <Field label={t("Hasło")}><Input type="password" autoComplete="current-password" required maxLength={128} value={password} onChange={(event) => setPassword(event.target.value)} /></Field>
              <Field label={t("Kod z aplikacji")}><Input inputMode="numeric" autoComplete="one-time-code" required pattern="[0-9]{6}" value={code} onChange={(event) => setCode(codeDigits(event.target.value))} /></Field>
              <Button type="submit" variant="outline" className="justify-self-start" disabled={disable.isPending}>{t("Wyłącz logowanie dwuetapowe")}</Button>
            </form>
          )}
        </div>
      ) : setup ? (
        <div className="max-w-md">
          <TwoFactorSetupForm submitLabel={t("Włącz")} onDone={() => { setSetup(false); notify.success(t("Logowanie dwuetapowe jest włączone.")) }}
            secondary={<Button type="button" variant="ghost" onClick={() => setSetup(false)}>{t("Anuluj")}</Button>} />
        </div>
      ) : (
        <div className="grid justify-items-start gap-3">
          <p className="text-[13px]">{t("Logowanie dwuetapowe jest wyłączone.")}</p>
          <Button onClick={() => setSetup(true)}>{t("Włącz logowanie dwuetapowe")}</Button>
        </div>
      )}
    </SettingsCard>
  )
}
