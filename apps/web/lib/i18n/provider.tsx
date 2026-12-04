"use client"

import { createContext, useCallback, useContext, useLayoutEffect, useRef, useState, type ReactNode } from "react"
import { I18nextProvider, useTranslation } from "react-i18next"
import { createI18n, DEFAULT_LANGUAGE, language, translationOptions, type Language } from "./catalog"

type LanguagePreference = {
  accountId: string | null
  selectedLanguage: Language
  activate: (accountId: string | null) => void
  setLanguage: (selected: Language) => void
}

const LanguageContext = createContext<LanguagePreference | null>(null)

function preferenceKey(accountId: string) {
  return "usi-language:" + accountId
}

/** First supported language from the browser settings, e.g. pl-PL → pl. */
export function preferredBrowserLanguage(languages?: readonly string[]): Language {
  const candidates = languages ?? (typeof navigator === "undefined" ? [] : navigator.languages?.length ? navigator.languages : [navigator.language])
  for (const candidate of candidates) {
    const base = candidate?.toLowerCase().split("-")[0]
    if (base === "pl" || base === "en") return base
  }
  return DEFAULT_LANGUAGE
}

/**
 * Before sign-in the browser language decides (screen review #14); a switch on the login page applies only to the
 * current visit. A signed-in account keeps its own stored choice and falls back to the browser language.
 */
function readLanguage(accountId: string | null): Language {
  if (!accountId) return preferredBrowserLanguage()
  try {
    const stored = localStorage.getItem(preferenceKey(accountId))
    return stored ? language(stored) : preferredBrowserLanguage()
  } catch {
    return preferredBrowserLanguage()
  }
}

function syncDocument(selected: Language) {
  document.documentElement.lang = selected
  document.querySelector<HTMLLinkElement>('link[rel="manifest"]')?.setAttribute("href", "/pwa/manifest/" + selected)
}

export function LanguageProvider({ children, initialLanguage }: { children: ReactNode; initialLanguage: Language }) {
  const [instance] = useState(() => createI18n(initialLanguage))
  // null before sign-in, also in the server render so pages without JavaScript still show their content.
  const [accountId, setAccountId] = useState<string | null>(null)
  const activated = useRef(false)
  const [selectedLanguage, setSelectedLanguage] = useState(initialLanguage)

  useLayoutEffect(() => { syncDocument(selectedLanguage) }, [selectedLanguage])

  const applyLanguage = useCallback((selected: Language) => {
    syncDocument(selected)
    void instance.changeLanguage(selected)
    setSelectedLanguage(selected)
  }, [instance])

  const activate = useCallback((next: string | null) => {
    if (activated.current && next === accountId) return
    activated.current = true
    applyLanguage(readLanguage(next))
    setAccountId(next)
  }, [accountId, applyLanguage])

  const setLanguage = (selected: Language) => {
    if (accountId) {
      try {
        localStorage.setItem(preferenceKey(accountId), selected)
      } catch {
        // The current interface can still switch if browser storage is unavailable.
      }
    }
    applyLanguage(selected)
  }

  return (
    <I18nextProvider i18n={instance}>
      <LanguageContext.Provider value={{ accountId, selectedLanguage, activate, setLanguage }}>
        {children}
      </LanguageContext.Provider>
    </I18nextProvider>
  )
}

export function useLanguagePreference() {
  const value = useContext(LanguageContext)
  if (!value) throw new Error("LanguageProvider is required")
  return value
}

// The server renders the English session shell. Account content mounts only
// after the authenticated identity and its browser preference are available.
export function LanguageScope({ accountId, children }: { accountId: string | null; children: ReactNode }) {
  const { accountId: activeId, activate } = useLanguagePreference()
  useLayoutEffect(() => { activate(accountId) }, [accountId, activate])
  return activeId === accountId ? children : null
}

export function useT() {
  const { t } = useTranslation()
  return useCallback((key: string, values?: Record<string, unknown>): string => String(t(key, translationOptions(key, values))), [t])
}

export function LanguageSelector() {
  const { selectedLanguage, setLanguage } = useLanguagePreference()
  const t = useT()
  return (
    <label className="inline-flex items-center justify-between gap-2.5 text-[13px] text-muted-foreground">
      <span>{t("Język interfejsu")}</span>
      <select value={selectedLanguage} className="h-8 rounded-md border border-input bg-[var(--usi-inp)] px-2 text-[13px] font-medium text-foreground" onChange={(event) => setLanguage(language(event.target.value))}>
        <option value="en" lang="en">English</option>
        <option value="pl" lang="pl">Polski</option>
      </select>
    </label>
  )
}
