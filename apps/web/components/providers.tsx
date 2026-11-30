"use client"

import { useState, type ComponentType, type PropsWithChildren, type ReactNode } from "react"
import { QueryClient, QueryClientProvider } from "@tanstack/react-query"
import { ThemeProvider, type ThemeProviderProps } from "next-themes"
import { TooltipProvider } from "@/components/ui/tooltip"
import { Toaster } from "@/components/ui/sonner"
import { ServiceWorkerRegistration } from "@/components/pwa/service-worker-registration"
import { AppearanceProvider } from "@/components/appearance/appearance-provider"
import { DEFAULT_APPEARANCE, MODE_STORAGE_KEY, type Look } from "@/lib/domain/appearance"

import { LanguageProvider } from "@/lib/i18n/provider"
import type { Language } from "@/lib/i18n/catalog"

const AppThemeProvider = ThemeProvider as ComponentType<PropsWithChildren<ThemeProviderProps>>

export function Providers({ children, nonce, initialLanguage, initialLook }: { children: ReactNode; nonce?: string; initialLanguage: Language; initialLook: Look }) {
  const [queryClient] = useState(
    () =>
      new QueryClient({
        defaultOptions: {
          queries: {
            staleTime: 30_000,
            refetchOnWindowFocus: false,
            retry: 1,
          },
        },
      }),
  )

  return (
    <LanguageProvider initialLanguage={initialLanguage}>
    <AppThemeProvider
      nonce={nonce}
      attribute="class"
      defaultTheme={DEFAULT_APPEARANCE.mode}
      enableSystem={false}
      themes={["light", "dark"]}
      storageKey={MODE_STORAGE_KEY}
      disableTransitionOnChange
    >
      <AppearanceProvider initialLook={initialLook}>
        <QueryClientProvider client={queryClient}>
          <TooltipProvider delay={200}>{children}</TooltipProvider>
          <Toaster richColors position="top-right" />
          <ServiceWorkerRegistration />
        </QueryClientProvider>
      </AppearanceProvider>
    </AppThemeProvider>
    </LanguageProvider>
  )
}
