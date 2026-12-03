"use client"

import { useT } from "@/lib/i18n/provider"
import Link from "next/link"
import { useState, type FormEvent } from "react"
import { Button } from "@/components/ui/button"
import { Input } from "@/components/ui/input"
import { Label } from "@/components/ui/label"
import { useRequestPasswordReset } from "@/lib/services/auth-queries"

export function ForgotPasswordForm() {
  const t = useT()
  const [email, setEmail] = useState("")
  const [sent, setSent] = useState(false)
  const request = useRequestPasswordReset()

  const submit = async (event: FormEvent<HTMLFormElement>) => {
    event.preventDefault()
    try {
      await request.mutateAsync(email)
      setSent(true)
    } catch {
      // The mutation state renders a neutral error; account existence is never revealed.
    }
  }

  if (sent) {
    return (
      <div className="usi-auth-card" role="status">
        <div>
          <h1>{t("Sprawdź skrzynkę e-mail")}</h1>
          <p>
            {t("Jeśli konto o tym adresie istnieje, wyślemy na nie jednorazowy link do ustawienia nowego hasła. Link jest ważny 30 minut.")}{" "}
            {t("Nie dostałeś wiadomości? Sprawdź folder spam albo poproś administratora o link resetu.")}
          </p>
        </div>
        <Link className="usi-btn usi-btn-p h-10 text-sm font-semibold" href="/login">
          {t("Wróć do logowania")} </Link>
      </div>
    )
  }

  return (
    <form method="post" className="usi-auth-card" onSubmit={(event) => void submit(event)}>
      <div>
        <h1>{t("Nie pamiętasz hasła?")}</h1>
        <p>{t("Podaj adres e-mail konta. Wyślemy jednorazowy link do ustawienia nowego hasła.")}</p>
      </div>
      <div className="usi-field">
        <Label htmlFor="reset-email">{t("Adres e-mail")}</Label>
        <Input id="reset-email" type="email" autoComplete="email" required maxLength={320} value={email}
          onChange={(event) => setEmail(event.target.value)} />
      </div>
      {request.isError ? <p role="alert" className="text-[13px] text-destructive">{t("Nie udało się wysłać prośby. Spróbuj ponownie za chwilę.")}</p> : null}
      <Button type="submit" size="lg" className="w-full" disabled={request.isPending}>
        {request.isPending ? t("Wysyłanie…") : t("Wyślij link")}
      </Button>
      <Link className="inline-flex h-9 w-full items-center justify-center rounded-md px-4 text-[13px] font-medium text-link hover:underline" href="/login">
        {t("Wróć do logowania")} </Link>
    </form>
  )
}
