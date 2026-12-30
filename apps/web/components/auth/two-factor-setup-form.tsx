"use client"

import { useEffect, useRef, useState, type FormEvent, type ReactNode } from "react"
import { Button } from "@/components/ui/button"
import { Input } from "@/components/ui/input"
import { Label } from "@/components/ui/label"
import { codeDigits } from "@/lib/domain/two-factor"
import { problemCode, userError } from "@/lib/i18n/errors"
import { useT } from "@/lib/i18n/provider"
import { useTwoFactorActions, useTwoFactorSetup } from "@/lib/services/queries"

/** One screen for the whole setup: scan, type the password and the code, done. */
export function TwoFactorSetupForm({ submitLabel, onDone, secondary }: { submitLabel: string; onDone?: () => void; secondary?: ReactNode }) {
  const t = useT()
  const setup = useTwoFactorSetup()
  const { confirm } = useTwoFactorActions()
  const [password, setPassword] = useState("")
  const [code, setCode] = useState("")
  const wrongPassword = problemCode(confirm.error) === "PASSWORD_INCORRECT"
  const wrongCode = problemCode(confirm.error) === "TWO_FACTOR_CODE_INVALID"

  const submit = async (event: FormEvent) => {
    event.preventDefault()
    try {
      await confirm.mutateAsync({ password, code })
      onDone?.()
    } catch (error) {
      // Only the wrong field has to be typed again.
      if (problemCode(error) === "PASSWORD_INCORRECT") setPassword("")
      else setCode("")
    }
  }

  if (setup.isPending) return <p role="status" className="text-[13px]">{t("Wczytywanie…")}</p>
  if (setup.isError) return (
    <div role="alert" className="grid justify-items-start gap-2 text-[13px]">
      <p>{t("Nie udało się wczytać danych. Spróbuj ponownie.")}</p>
      <div className="flex gap-2">
        <Button variant="outline" size="sm" onClick={() => void setup.refetch()}>{t("Spróbuj ponownie")}</Button>
        {secondary}
      </div>
    </div>
  )
  return (
    <form className="grid gap-4" onSubmit={(event) => void submit(event)}>
      <Step number={1} title={t("Otwórz na telefonie Google Authenticator")}>
        <p className="text-[12.5px] text-muted-foreground">{t("Nie masz tej aplikacji? Pobierz ją za darmo z Google Play albo App Store.")}</p>
      </Step>
      <Step number={2} title={t("Dotknij plusa i zeskanuj ten kod")}>
        <SetupQr uri={setup.data.uri} />
        <details className="text-[12.5px] text-muted-foreground">
          <summary className="cursor-pointer">{t("Nie możesz zeskanować?")}</summary>
          <p className="mt-1.5">{t("Wpisz ten klucz ręcznie:")} <span className="usi-mono-p break-all">{setup.data.secret}</span></p>
          <p className="mt-1.5"><a className="font-medium text-link underline-offset-4 hover:underline" href={setup.data.uri}>{t("Jesteś teraz na telefonie? Dodaj konto do aplikacji")}</a></p>
        </details>
      </Step>
      <Step number={3} title={t("Wpisz swoje hasło i 6 cyfr z telefonu")}>
        <div className="usi-field">
          <Label htmlFor="two-factor-password">{t("Hasło")}</Label>
          <Input id="two-factor-password" type="password" autoComplete="current-password" required maxLength={128} value={password}
            aria-invalid={wrongPassword || undefined} onChange={(event) => setPassword(event.target.value)} />
        </div>
        <div className="usi-field">
          <Label htmlFor="two-factor-code">{t("Kod z aplikacji")}</Label>
          <Input id="two-factor-code" inputMode="numeric" autoComplete="one-time-code" placeholder="123456" required pattern="[0-9]{6}" value={code}
            aria-invalid={wrongCode || undefined} onChange={(event) => setCode(codeDigits(event.target.value))} />
        </div>
      </Step>
      {confirm.isError && <p role="alert" className="text-[13px] text-destructive">{userError(confirm.error)}</p>}
      <div className="flex flex-wrap gap-2">
        <Button type="submit" className="flex-1" disabled={confirm.isPending}>{confirm.isPending ? t("Zapisywanie…") : submitLabel}</Button>
        {secondary}
      </div>
    </form>
  )
}

function Step({ number, title, children }: { number: number; title: string; children: ReactNode }) {
  return (
    <section className="grid grid-cols-[24px_minmax(0,1fr)] gap-x-2.5 gap-y-2">
      <span aria-hidden="true" className="grid size-6 place-items-center rounded-full bg-primary text-xs font-semibold text-primary-foreground">{number}</span>
      <h2 className="self-center text-[13.5px] font-medium">{title}</h2>
      <div className="col-start-2 grid gap-2.5">{children}</div>
    </section>
  )
}

function SetupQr({ uri }: { uri: string }) {
  const t = useT()
  const canvas = useRef<HTMLCanvasElement>(null)
  const [unavailable, setUnavailable] = useState(false)
  useEffect(() => {
    let cancelled = false
    void import("qrcode")
      .then(({ toCanvas }) => { if (!cancelled && canvas.current) return toCanvas(canvas.current, uri, { width: 208, margin: 3 }) })
      .catch(() => { if (!cancelled) setUnavailable(true) })
    return () => { cancelled = true }
  }, [uri])
  if (unavailable) return <p role="alert" className="text-[13px]">{t("Kod QR jest niedostępny.")}</p>
  return <canvas ref={canvas} role="img" aria-label={t("Kod QR do aplikacji uwierzytelniającej")} className="rounded border border-border" />
}
