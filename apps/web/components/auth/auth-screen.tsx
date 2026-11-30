"use client"

import type { ReactNode } from "react"
import { BrandMark } from "@/components/layout/brand-mark"
import { LanguageSelector, useT } from "@/lib/i18n/provider"
import { ConnectionFlow } from "./connection-flow"

/** Shared frame of the signed-out screens: environment banner, header and artwork. */
export function AuthScreen({ children }: { children: ReactNode }) {
  const t = useT()
  return (
    <div data-auth-screen className="flex min-h-svh flex-col bg-background">
      <div role="status" className="usi-auth-env">
        <span aria-hidden="true" className="size-1.5 rounded-full bg-current" />
        {t("Środowisko STAGING")}
      </div>
      <header className="relative z-[2] flex min-h-[60px] shrink-0 flex-wrap items-center gap-x-4 gap-y-1 border-b border-border bg-background px-4 py-2 sm:px-6">
        <div className="flex items-center gap-2.5 [--usi-logo-hole:var(--usi-bg)]">
          <BrandMark size="sm" />
          <span className="text-sm font-semibold">Unified Support Inbox</span>
        </div>
        <div className="ml-auto">
          <LanguageSelector />
        </div>
      </header>
      <main className="relative flex flex-1 items-center justify-center overflow-hidden px-5 py-12">
        <ConnectionFlow />
        <div className="relative z-[1] flex w-full max-w-[380px] flex-col gap-4">{children}</div>
      </main>
    </div>
  )
}
