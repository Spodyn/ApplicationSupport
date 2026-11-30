"use client"

import { createContext, useContext } from "react"

interface ShellContextValue {
  openMobileNav: () => void
  /** The inbox reports its own unassigned count so the rail never refetches it there. */
  reportUnassignedCases?: (count: number | undefined) => void
}

const ShellContext = createContext<ShellContextValue | null>(null)

export const ShellProvider = ShellContext.Provider

export function useShell() {
  const ctx = useContext(ShellContext)
  return ctx
}
