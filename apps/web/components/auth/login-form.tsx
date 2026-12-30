"use client"

import { useT } from "@/lib/i18n/provider"
import { useState, type FormEvent } from "react"
import { useRouter } from "next/navigation"
import { Button } from "@/components/ui/button"
import { Input } from "@/components/ui/input"
import { Label } from "@/components/ui/label"
import { AuthenticationRequiredError, TwoFactorRequiredError } from "@/lib/services/current-user"
import { codeDigits } from "@/lib/domain/two-factor"
import { useLogin } from "@/lib/services/auth-queries"

export function LoginForm() {
  const t = useT()
  const router = useRouter()
  const login = useLogin()
  const [email, setEmail] = useState("")
  const [password, setPassword] = useState("")

  const [code, setCode] = useState("")
  const [codeNeeded, setCodeNeeded] = useState(false)

  const submit = async (event: FormEvent<HTMLFormElement>) => {
    event.preventDefault()
    try {
      await login.mutateAsync(codeNeeded ? { email, password, code } : { email, password })
      router.replace("/cases")
      setPassword("")
    } catch (error) {
      // Mutation state renders the generic error without exposing account state.
      const needed = error instanceof TwoFactorRequiredError
      setCodeNeeded(needed)
      // The password stays only for the moment the code is typed.
      if (!needed) setPassword("")
    } finally {
      setCode("")
    }
  }

  const restart = () => {
    setCodeNeeded(false)
    setPassword("")
    login.reset()
  }

  const message = codeNeeded
    ? login.variables?.code ? t("Kod się nie zgadza. Wpisz aktualny kod z aplikacji.") : null
    : login.error instanceof AuthenticationRequiredError
      ? t("Nieprawidłowy e-mail lub hasło.")
      : login.error
        ? t("Nie udało się zalogować. Spróbuj ponownie.")
        : null

  return (
    <form method="post" className="usi-auth-card" onSubmit={(event) => void submit(event)}>
      <div>
        <h1>{t("Zaloguj się")}</h1>
        <p>{t("Użyj konta HDInbox, aby przejść do skrzynki wsparcia.")}</p>
      </div>
      {codeNeeded ? (
        <div className="usi-field">
          <Label htmlFor="code">{t("Kod z aplikacji")}</Label>
          <Input id="code" name="code" inputMode="numeric" autoComplete="one-time-code" placeholder="123456" autoFocus required pattern="[0-9]{6}" value={code}
            onChange={(event) => setCode(codeDigits(event.target.value))} />
          <p className="text-[12.5px] text-muted-foreground">{t("Otwórz na telefonie Google Authenticator i przepisz 6 cyfr. Nie masz telefonu? Administrator wyłączy Ci drugi krok.")}</p>
          <Button type="button" variant="link" size="sm" className="justify-self-start px-0" onClick={restart}>{t("Zaloguj się innym kontem")}</Button>
        </div>
      ) : <>
      <div className="usi-field">
        <Label htmlFor="email">{t("E-mail")}</Label>
        <Input
          id="email"
          name="email"
          type="email"
          autoComplete="username"
          required
          maxLength={320}
          value={email}
          onChange={(event) => setEmail(event.target.value)}
        />
      </div>
      <div className="usi-field">
        <Label htmlFor="password">{t("Hasło")}</Label>
        <Input
          id="password"
          name="password"
          type="password"
          autoComplete="current-password"
          required
          maxLength={128}
          value={password}
          onChange={(event) => setPassword(event.target.value)}
        />
      </div>
      </>}
      {message ? (
        <p role="alert" className="text-[13px] text-destructive">
          {message}
        </p>
      ) : null}
      <Button type="submit" size="lg" className="mt-0.5 w-full" disabled={login.isPending}>
        {login.isPending ? t("Logowanie…") : t("Zaloguj się")}
      </Button>
    </form>
  )
}
