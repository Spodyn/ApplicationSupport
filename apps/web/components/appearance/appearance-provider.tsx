"use client"

import { createContext, useCallback, useContext, useMemo, useState, useSyncExternalStore, type ReactNode } from "react"
import { useTheme } from "next-themes"
import {
  DEFAULT_APPEARANCE,
  isAppearanceMode,
  LOOK_COOKIE,
  type Appearance,
  type AppearanceMode,
  type Look,
} from "@/lib/domain/appearance"

interface AppearanceContextValue {
  look: Look
  /** Undefined until the browser has resolved the stored light/dark choice. */
  mode: AppearanceMode | undefined
  /** Applies a selection to this browser immediately. Saving is the caller's job. */
  apply: (appearance: Appearance) => void
}

const AppearanceContext = createContext<AppearanceContextValue | null>(null)

const subscribe = () => () => {}
const clientSnapshot = () => true
const serverSnapshot = () => false

function rememberLook(look: Look) {
  const secure = window.location.protocol === "https:" ? "; Secure" : ""
  document.cookie = `${LOOK_COOKIE}=${look}; Path=/; Max-Age=31536000; SameSite=Lax${secure}`
}

export function AppearanceProvider({ initialLook, children }: { initialLook: Look; children: ReactNode }) {
  const [look, setLook] = useState<Look>(initialLook)
  const { resolvedTheme, setTheme } = useTheme()
  const mounted = useSyncExternalStore(subscribe, clientSnapshot, serverSnapshot)
  const mode = mounted && isAppearanceMode(resolvedTheme) ? resolvedTheme : undefined

  const apply = useCallback((appearance: Appearance) => {
    // Paint in this frame; next-themes persists and re-applies the same class.
    const root = document.documentElement
    root.dataset.look = appearance.look
    root.classList.remove("light", "dark")
    root.classList.add(appearance.mode)
    root.style.colorScheme = appearance.mode
    setLook(appearance.look)
    rememberLook(appearance.look)
    setTheme(appearance.mode)
  }, [setTheme])

  const value = useMemo(() => ({ look, mode, apply }), [look, mode, apply])
  return <AppearanceContext.Provider value={value}>{children}</AppearanceContext.Provider>
}

export function useAppearance(): AppearanceContextValue {
  const context = useContext(AppearanceContext)
  return context ?? { look: DEFAULT_APPEARANCE.look, mode: undefined, apply: () => {} }
}
