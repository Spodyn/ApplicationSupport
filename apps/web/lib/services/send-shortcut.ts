"use client"

import { useSyncExternalStore } from "react"

/** Personal composer preference: send with Enter (default, DEC-UX-PRESENTATION-001) or with Ctrl/Cmd+Enter. */
export type SendShortcut = "enter" | "ctrl_enter"

const listeners = new Set<() => void>()
const key = (accountId: string) => "usi-send-shortcut:" + accountId

export function readSendShortcut(accountId?: string): SendShortcut {
  if (!accountId) return "enter"
  try {
    return localStorage.getItem(key(accountId)) === "ctrl_enter" ? "ctrl_enter" : "enter"
  } catch {
    return "enter"
  }
}

export function saveSendShortcut(accountId: string, value: SendShortcut) {
  try {
    localStorage.setItem(key(accountId), value)
  } catch {
    // The choice still applies until the page is reloaded.
  }
  listeners.forEach((listener) => listener())
}

export function useSendShortcut(accountId?: string): SendShortcut {
  return useSyncExternalStore((listener) => { listeners.add(listener); return () => { listeners.delete(listener) } },
    () => readSendShortcut(accountId), () => "enter")
}
