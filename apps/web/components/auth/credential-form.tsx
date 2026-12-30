"use client"

import { useT } from "@/lib/i18n/provider"
import Link from "next/link"
import { useEffect, useState, type FormEvent } from "react"
import { Button } from "@/components/ui/button"
import { Input } from "@/components/ui/input"
import { Label } from "@/components/ui/label"
import { codeDigits } from "@/lib/domain/two-factor"
import { problemCode } from "@/lib/i18n/errors"
import { useCompleteCredential } from "@/lib/services/auth-queries"
import { TwoFactorRequiredError } from "@/lib/services/current-user"

export function CredentialForm() {
  const t = useT()
  const [token, setToken] = useState("")
  const [password, setPassword] = useState("")
  const [confirmation, setConfirmation] = useState("")
  const [completed, setCompleted] = useState(false)
  const [fromLink, setFromLink] = useState(false)
  const [code, setCode] = useState("")
  const [codeNeeded, setCodeNeeded] = useState(false)
  // One form for invitations and password resets: the token itself says which it is.
  const mutation = useCompleteCredential()

  // E-mailed links carry the one-time token in the URL fragment, which browsers never send to a
  // server or put in a Referer header. Read it once, then drop it from the address bar and history.
  useEffect(() => {
    const match = /^#(reset|invitation)=([A-Za-z0-9_-]{16,256})$/.exec(window.location.hash)
    if (!match) return
    window.history.replaceState(null, "", window.location.pathname)
    // eslint-disable-next-line react-hooks/set-state-in-effect -- one-time import from the URL fragment
    setToken(match[2])
    setFromLink(true)
  }, [])

  const submit = async (event: FormEvent<HTMLFormElement>) => {
    event.preventDefault()
    if (password !== confirmation) return

    try {
      await mutation.mutateAsync({ token: token.trim(), password, ...(codeNeeded ? { twoFactorCode: code } : {}) })
      setToken("")
      setPassword("")
      setConfirmation("")
      setCompleted(true)
    } catch (error) {
      // The mutation state renders a safe error without revealing account data.
      if (error instanceof TwoFactorRequiredError) setCodeNeeded(true)
      setCode("")
    }
  }

  if (completed) {
    return (
      <div className="usi-auth-card">
        <div>
          <h1>{t("Hasło ustawione")}</h1>
          <p>{t("Możesz teraz zalogować się do HDInbox.")}</p>
        </div>
        <Link className="usi-btn usi-btn-p h-10 text-sm font-semibold" href="/login">
          {t("Przejdź do logowania")} </Link>
      </div>
    )
  }

  const failure = !mutation.isError || mutation.error instanceof TwoFactorRequiredError ? null
    : problemCode(mutation.error) === "TWO_FACTOR_CODE_INVALID" ? t("Kod się nie zgadza. Wpisz aktualny kod z aplikacji.")
    : problemCode(mutation.error) === "RATE_LIMITED" ? t("Za dużo prób. Odczekaj chwilę i spróbuj ponownie.")
    : fromLink ? t("Link wygasł albo został już użyty.") : t("Token jest nieprawidłowy albo wygasł.")
  const linkSpent = failure !== null && !["TWO_FACTOR_CODE_INVALID", "RATE_LIMITED"].includes(problemCode(mutation.error) ?? "")

  const mismatch = confirmation.length > 0 && password !== confirmation

  return (
    <form method="post" className="usi-auth-card" onSubmit={(event) => void submit(event)}>
      <div>
        <h1>{t("Ustaw hasło")}</h1>
        <p>{codeNeeded ? t("To konto ma włączone 2FA. Otwórz na telefonie Google Authenticator i przepisz 6 cyfr.")
          : fromLink ? t("Wpisz nowe hasło do swojego konta.") : t("Użyj jednorazowego tokenu z e-maila albo otrzymanego od administratora.")}</p>
      </div>
      {codeNeeded ? (
        <div className="usi-field">
          <Label htmlFor="credential-code">{t("Kod z aplikacji")}</Label>
          <Input id="credential-code" inputMode="numeric" autoComplete="one-time-code" placeholder="123456" autoFocus required pattern="[0-9]{6}" value={code}
            onChange={(event) => setCode(codeDigits(event.target.value))} />
          <p className="text-xs text-muted-foreground">{t("Nie masz telefonu? Poproś administratora, żeby wyłączył Ci drugi krok.")}</p>
        </div>
      ) : <>
      {!fromLink && <div className="usi-field">
        <Label htmlFor="credential-token">{t("auth.oneTimeTokenLabel")}</Label>
        <Input id="credential-token" autoComplete="off" required value={token} onChange={(event) => setToken(event.target.value)} />
      </div>}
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
      </>}
      {failure ? <p role="alert" className="text-[13px] text-destructive">{failure}</p> : null}
      {linkSpent ? <Link className="text-[13px] font-medium text-link hover:underline" href="/forgot-password">{t("Wyślij nowy link")}</Link> : null}
      <Button type="submit" size="lg" className="w-full" disabled={mutation.isPending || mismatch}>
        {mutation.isPending ? t("Zapisywanie…") : t("Ustaw hasło")}
      </Button>
      <Link className="inline-flex h-9 w-full items-center justify-center rounded-md px-4 text-[13px] font-medium text-link hover:underline" href="/login">
        {t("Wróć do logowania")} </Link>
    </form>
  )
}
