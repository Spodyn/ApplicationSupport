"use client"

import { useT } from "@/lib/i18n/provider"
import { LoginForm } from "@/components/auth/login-form"
import { AuthScreen } from "@/components/auth/auth-screen"
import Link from "next/link"

export default function LoginPage() {
  const t = useT()
  return (
    <AuthScreen>
      <LoginForm />
      <p className="text-center text-[13px] text-muted-foreground">
        <Link className="font-medium text-link underline-offset-4 hover:underline" href="/forgot-password">
          {t("Nie pamiętasz hasła?")} </Link>
      </p>
      <p className="text-center text-[13px] text-muted-foreground">
        {t("Masz token zaproszenia lub resetu?")}{" "}
        <Link className="font-medium text-link underline-offset-4 hover:underline" href="/activate">
          {t("Ustaw hasło")} </Link>
      </p>
    </AuthScreen>
  )
}
