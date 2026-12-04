/** Inbox keyboard shortcuts (DEC-SHORTCUTS-001). Frontend only: the server still decides which actions exist. */
export type CaseShortcutAction = "next" | "previous" | "reply" | "note" | "resolve" | "help"

export const caseShortcuts: Array<{ key: string; action: CaseShortcutAction; label: string }> = [
  { key: "J", action: "next", label: "Następna sprawa na liście" },
  { key: "K", action: "previous", label: "Poprzednia sprawa na liście" },
  { key: "R", action: "reply", label: "Odpowiedz klientowi" },
  // "I" (internal note): N already opens notifications on every screen.
  { key: "I", action: "note", label: "Dodaj notatkę wewnętrzną" },
  { key: "E", action: "resolve", label: "Rozwiąż sprawę" },
  { key: "?", action: "help", label: "Pokaż skróty klawiaturowe" },
]

const byKey = new Map(caseShortcuts.map((shortcut) => [shortcut.key.toLowerCase(), shortcut.action]))

/** Fields where letters are text, not commands. */
export function isTypingTarget(target: EventTarget | null) {
  if (!(target instanceof HTMLElement)) return false
  if (target.isContentEditable) return true
  const tag = target.tagName
  if (tag === "TEXTAREA" || tag === "SELECT") return true
  if (tag !== "INPUT") return false
  const type = (target as HTMLInputElement).type
  return !["checkbox", "radio", "button", "submit", "reset", "range", "color", "file"].includes(type)
}

export function shortcutAction(event: Pick<KeyboardEvent, "key" | "ctrlKey" | "metaKey" | "altKey" | "repeat" | "isComposing">): CaseShortcutAction | null {
  if (event.ctrlKey || event.metaKey || event.altKey || event.isComposing) return null
  return byKey.get(event.key.toLowerCase()) ?? null
}
