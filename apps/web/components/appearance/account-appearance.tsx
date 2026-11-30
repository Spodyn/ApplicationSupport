"use client"

import { createContext, useCallback, useContext, useEffect, useLayoutEffect, useMemo, useRef, useState, type ReactNode } from "react"
import { useAppearance } from "./appearance-provider"
import {
  MODE_STORAGE_KEY,
  OWNER_STORAGE_KEY,
  parseLook,
  resolveAccountAppearance,
  type Appearance,
} from "@/lib/domain/appearance"
import { useAppearancePreference, useIsSavingAppearance, useSaveAppearancePreference } from "@/lib/services/queries"

interface AccountAppearanceValue {
  appearance: Appearance
  /** Applies immediately and stores the choice on the signed-in account. */
  select: (change: Partial<Appearance>) => void
  saving: boolean
  loadFailed: boolean
  saveFailed: boolean
  retry: () => void
}

const AccountAppearanceContext = createContext<AccountAppearanceValue | null>(null)

function readStorage(key: string): string | null {
  try {
    return window.localStorage.getItem(key)
  } catch {
    return null
  }
}

function writeStorage(key: string, value: string) {
  try {
    window.localStorage.setItem(key, value)
  } catch {
    // Private windows may refuse storage; the server preference still applies.
  }
}

/**
 * Loads the signed-in account's appearance before the workspace renders, keeps
 * this browser in step with it (including changes made on another device), and
 * owns saving. Mount it with key={accountId}.
 */
export function AccountAppearanceProvider({ accountId, fallback, children }: {
  accountId: string
  fallback: ReactNode
  children: ReactNode
}) {
  const { look, mode, apply } = useAppearance()
  const preference = useAppearancePreference(accountId)
  const save = useSaveAppearancePreference(accountId)
  const saving = useIsSavingAppearance(accountId)
  const [ready, setReady] = useState(false)
  const lookRef = useRef(look)
  const migrated = useRef(false)
  const handled = useRef<typeof preference.data>(undefined)
  const data = preference.data
  // A repeated request clears the error state until it settles, so remember that one failed.
  const unavailable = preference.errorUpdateCount > 0 && !data
  const { mutate } = save
  const saveFailed = save.isError

  useEffect(() => { lookRef.current = look }, [look])

  useLayoutEffect(() => {
    // Only a changed account value repaints. A selection made here is already on
    // screen, and re-reading the older value before its save starts would flash it.
    if (!data || saving || handled.current === data) return
    handled.current = data
    const resolved = resolveAccountAppearance({
      accountId,
      server: data,
      localLook: parseLook(lookRef.current),
      localMode: readStorage(MODE_STORAGE_KEY),
      localOwner: readStorage(OWNER_STORAGE_KEY),
    })
    writeStorage(OWNER_STORAGE_KEY, accountId)
    lookRef.current = resolved.appearance.look
    apply(resolved.appearance)
    // Reveal the workspace only after the document carries the account theme.
    // A microtask still runs before the browser paints.
    queueMicrotask(() => setReady(true))
    if (resolved.persist && !migrated.current) {
      migrated.current = true
      mutate(resolved.appearance)
    }
  }, [accountId, apply, data, mutate, saving, saveFailed])

  const appearance = useMemo<Appearance>(() => ({ look, mode: mode ?? data?.mode ?? "dark" }), [look, mode, data?.mode])

  const select = useCallback((change: Partial<Appearance>) => {
    const next = { ...appearance, ...change }
    writeStorage(OWNER_STORAGE_KEY, accountId)
    lookRef.current = next.look
    apply(next)
    // After a failed save, show the account's stored choice again.
    mutate(next, { onError: () => { handled.current = undefined } })
  }, [accountId, appearance, apply, mutate])

  const { refetch } = preference
  const lastAttempt = save.variables
  const retry = useCallback(() => {
    if (saveFailed && lastAttempt) {
      apply(lastAttempt)
      mutate(lastAttempt)
    } else {
      void refetch()
    }
  }, [saveFailed, lastAttempt, apply, mutate, refetch])

  const value = useMemo(
    () => ({ appearance, select, saving, loadFailed: preference.isError, saveFailed, retry }),
    [appearance, select, saving, preference.isError, saveFailed, retry],
  )

  // Never block the workspace on a preference that cannot be loaded.
  if (!ready && !unavailable) return <>{fallback}</>
  return <AccountAppearanceContext.Provider value={value}>{children}</AccountAppearanceContext.Provider>
}

export function useAccountAppearance(): AccountAppearanceValue | null {
  return useContext(AccountAppearanceContext)
}
