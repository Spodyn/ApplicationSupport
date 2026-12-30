"use client"

import { useT } from "@/lib/i18n/provider"
import { InboxDraftProvider } from "@/components/cases/inbox-drafts"
import { useEffect, useMemo, useState, type ReactNode } from "react"
import { usePathname, useRouter } from "next/navigation"
import { Button } from "@/components/ui/button"
import { Sheet, SheetContent, SheetTitle } from "@/components/ui/sheet"
import { AppRail } from "@/components/layout/app-rail"
import { ShellProvider } from "@/components/layout/shell-context"
import { MobileNavigation } from "@/components/layout/mobile-navigation"
import { ConnectionStatusBanner } from "@/components/layout/connection-status-banner"
import { TwoFactorSetupScreen } from "@/components/auth/two-factor-setup-screen"
import { RealtimeProvider } from "@/components/realtime/realtime-provider"
import { API_AUTHENTICATION_REQUIRED_EVENT } from "@/lib/services/api/http-transport"
import { AuthenticationRequiredError } from "@/lib/services/current-user"
import { useCurrentUser } from "@/lib/services/queries"

import { LanguageScope } from "@/lib/i18n/provider"
import { AccountAppearanceProvider } from "@/components/appearance/account-appearance"

interface AppShellProps {
  children: ReactNode
}

export function AppShell({ children }: AppShellProps) {
  const pathname = usePathname()

  if (pathname === "/login" || pathname === "/activate" || pathname === "/forgot-password" || pathname === "/entry") {
    return <LanguageScope accountId={null}>{children}</LanguageScope>
  }

  return <AuthenticatedAppShell>{children}</AuthenticatedAppShell>
}

function AuthenticatedAppShell({ children }: AppShellProps) {
  const t = useT()
  const router = useRouter()
  const currentUser = useCurrentUser()
  const [mobileNavOpen, setMobileNavOpen] = useState(false)
  const [unreadCases, setUnreadCases] = useState<number | undefined>(undefined)
  const shellValue = useMemo(() => ({
    openMobileNav: () => setMobileNavOpen(true),
    reportUnreadCases: setUnreadCases,
  }), [])

  useEffect(() => {
    if (currentUser.error instanceof AuthenticationRequiredError) {
      router.replace("/login")
    }
  }, [currentUser.error, router])

  useEffect(() => {
    const handleAuthenticationRequired = () => router.replace("/login")
    window.addEventListener(API_AUTHENTICATION_REQUIRED_EVENT, handleAuthenticationRequired)
    return () => window.removeEventListener(API_AUTHENTICATION_REQUIRED_EVENT, handleAuthenticationRequired)
  }, [router])

  const checkingSession = (
    <main className="grid min-h-svh place-items-center bg-background">
      <p role="status" className="text-sm text-muted-foreground">{t("Sprawdzanie sesji…")}</p>
    </main>
  )

  if (currentUser.isPending || currentUser.error instanceof AuthenticationRequiredError) {
    return checkingSession
  }

  if (currentUser.isError) {
    return (
      <main className="grid min-h-svh place-items-center bg-background px-4">
        <div className="space-y-3 text-center">
          <p className="text-sm text-destructive">{t("Nie udało się sprawdzić bieżącej sesji.")}</p>
          <Button variant="outline" onClick={() => void currentUser.refetch()}>
            {t("Spróbuj ponownie")} </Button>
        </div>
      </main>
    )
  }

  if (currentUser.data.twoFactorSetupRequired) {
    // Preferences are not readable yet, so the screen uses the language chosen on the sign-in page.
    return <LanguageScope accountId={null}><TwoFactorSetupScreen /></LanguageScope>
  }

  return (
    <LanguageScope accountId={currentUser.data.id}>
    <AccountAppearanceProvider key={currentUser.data.id} accountId={currentUser.data.id} fallback={checkingSession}>
    <InboxDraftProvider key={currentUser.data.id}>
    <RealtimeProvider accountId={currentUser.data.id}>
      <ShellProvider value={shellValue}>
        <div className="flex h-svh w-full overflow-hidden bg-background">
          <a href="#main-content" className="sr-only z-[100] rounded-md bg-background px-3 py-2 text-sm font-medium focus:not-sr-only focus:fixed focus:left-3 focus:top-3 focus:ring-2 focus:ring-ring">
            {t("Przejdź do treści")} </a>
          <div className="hidden lg:flex">
            <AppRail unreadCases={unreadCases} />
          </div>

          <Sheet open={mobileNavOpen} onOpenChange={setMobileNavOpen}>
            <SheetContent side="left" className="w-[min(88vw,22rem)] gap-0 p-0">
              <SheetTitle className="sr-only">{t("Nawigacja")}</SheetTitle>
              <MobileNavigation onNavigate={() => setMobileNavOpen(false)} />
            </SheetContent>
          </Sheet>

          <div className="flex min-w-0 flex-1 flex-col overflow-hidden">
            <ConnectionStatusBanner />
            <div id="main-content" tabIndex={-1} className="flex min-h-0 flex-1 flex-col overflow-hidden outline-none">
              {children}
            </div>
          </div>
        </div>
      </ShellProvider>
    </RealtimeProvider>
    </InboxDraftProvider>
    </AccountAppearanceProvider>
    </LanguageScope>
  )
}
