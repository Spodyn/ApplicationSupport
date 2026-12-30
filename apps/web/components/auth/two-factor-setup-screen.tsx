"use client"

import { useRouter } from "next/navigation"
import { Button } from "@/components/ui/button"
import { useT } from "@/lib/i18n/provider"
import { useLogout } from "@/lib/services/auth-queries"
import { AuthScreen } from "./auth-screen"
import { TwoFactorSetupForm } from "./two-factor-setup-form"

/**
 * DEC-MANDATORY-TWO-FACTOR-001: replaces the whole application until the second step works. The server refuses
 * everything else for this session, so leaving the page or changing the address does not skip it.
 */
export function TwoFactorSetupScreen() {
  const t = useT()
  const router = useRouter()
  const logout = useLogout()
  const signOut = async () => {
    try {
      await logout.mutateAsync()
      router.replace("/login")
    } catch {
      // The button stays available to try again.
    }
  }
  return (
    <AuthScreen>
      <div className="usi-auth-card">
        <div>
          <h1>{t("Zabezpiecz swoje konto")}</h1>
          <p>{t("Twoja organizacja wymaga drugiego kroku logowania. Ustawiasz go raz i zajmuje to około minuty.")}</p>
        </div>
        <TwoFactorSetupForm submitLabel={t("Zapisz i przejdź do aplikacji")} />
      </div>
      <Button variant="link" size="sm" className="justify-self-center" disabled={logout.isPending} onClick={() => void signOut()}>{t("Wyloguj się")}</Button>
    </AuthScreen>
  )
}
