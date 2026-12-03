"use client"

import { useT } from "@/lib/i18n/provider"
import Link from "next/link"
import { useEffect, useState, type FormEvent } from "react"
import { Button } from "@/components/ui/button"
import { Input } from "@/components/ui/input"
import { Label } from "@/components/ui/label"
import {
  useAcceptInvitation,
  useCompletePasswordReset,
} from "@/lib/services/auth-queries"

type CredentialMode = "invitation" | "reset"

export function CredentialForm() {
  const t = useT()
  const [mode, setMode] = useState<CredentialMode>("invitation")
  const [token, setToken] = useState("")
  const [password, setPassword] = useState("")
  const [confirmation, setConfirmation] = useState("")
  const [completed, setCompleted] = useState(false)
  const invitation = useAcceptInvitation()
  const reset = useCompletePasswordReset()
  const mutation = mode === "invitation" ? invitation : reset

  // E-mailed links carry the one-time token in the URL fragment, which browsers never send to a
  // server or put in a Referer header. Read it once, then drop it from the address bar and history.
  useEffect(() => {
    const match = /^#(reset|invitation)=([A-Za-z0-9_-]{16,256})$/.exec(window.location.hash)
    if (!match) return
    window.history.replaceState(null, "", window.location.pathname)
    // eslint-disable-next-line react-hooks/set-state-in-effect -- one-time import from the URL fragment
    setMode(match[1] === "reset" ? "reset" : "invitation")
    setToken(match[2])
  }, [])

  const submit = async (event: FormEvent<HTMLFormElement>) => {
    event.preventDefault()
    if (password !== confirmation) return

    try {
      await mutation.mutateAsync({ token: token.trim(), password })
      setToken("")
      setPassword("")
      setConfirmation("")
      setCompleted(true)
    } catch {
      // The mutation state renders a safe error without revealing account data.
    }
  }

  if (completed) {
    return (
      <div className="usi-auth-card">
        <div>
          <h1>{t("Hasło ustawione")}</h1>
          <p>{t("Możesz teraz zalogować się do Unified Support Inbox.")}</p>
        </div>
        <Link className="usi-btn usi-btn-p h-10 text-sm font-semibold" href="/login">
          {t("Przejdź do logowania")} </Link>
      </div>
    )
  }

  const mismatch = confirmation.length > 0 && password !== confirmation

  return (
    <form method="post" className="usi-auth-card" onSubmit={(event) => void submit(event)}>
      <div>
        <h1>{t("Ustaw hasło")}</h1>
        <p>{t("Użyj jednorazowego tokenu z e-maila albo otrzymanego od administratora.")}</p>
      </div>
      <fieldset className="grid grid-cols-2 gap-2">
        <legend className="sr-only">{t("Rodzaj tokenu")}</legend>
        <Button type="button" variant={mode === "invitation" ? "default" : "outline"} aria-pressed={mode === "invitation"} onClick={() => setMode("invitation")}>
          {t("Zaproszenie")} </Button>
        <Button type="button" variant={mode === "reset" ? "default" : "outline"} aria-pressed={mode === "reset"} onClick={() => setMode("reset")}>
          {t("Reset hasła")} </Button>
      </fieldset>
      <div className="usi-field">
        <Label htmlFor="credential-token">{t("auth.oneTimeTokenLabel")}</Label>
        <Input id="credential-token" autoComplete="off" required value={token} onChange={(event) => setToken(event.target.value)} />
      </div>
      <div className="usi-field">
        <Label htmlFor="new-password">{t("Nowe hasło")}</Label>
        <Input id="new-password" type="password" autoComplete="new-password" required minLength={12} maxLength={128} value={password} onChange={(event) => setPassword(event.target.value)} />
        <p className="text-xs text-muted-foreground">{t("Od 12 do 128 znaków, w jednej linii.")}</p>
      </div>
      <div className="usi-field">
        <Label htmlFor="confirm-password">{t("Powtórz hasło")}</Label>
        <Input id="confirm-password" type="password" autoComplete="new-password" required minLength={12} maxLength={128} value={confirmation} onChange={(event) => setConfirmation(event.target.value)} />
      </div>
      {mismatch ? <p role="alert" className="text-[13px] text-destructive">{t("Hasła nie są identyczne.")}</p> : null}
      {mutation.isError ? <p role="alert" className="text-[13px] text-destructive">{t("Token jest nieprawidłowy, wygasł albo nie pasuje do wybranej operacji.")}</p> : null}
      <Button type="submit" size="lg" className="w-full" disabled={mutation.isPending || mismatch}>
        {mutation.isPending ? t("Zapisywanie…") : t("Ustaw hasło")}
      </Button>
      <Link className="inline-flex h-9 w-full items-center justify-center rounded-md px-4 text-[13px] font-medium text-link hover:underline" href="/login">
        {t("Wróć do logowania")} </Link>
    </form>
  )
}
