import { describe, expect, it } from "vitest"
import { isTypingTarget, shortcutAction } from "@/lib/domain/shortcuts"

const key = (k: string, extra: Partial<KeyboardEvent> = {}) => ({ key: k, ctrlKey: false, metaKey: false, altKey: false, repeat: false, isComposing: false, ...extra })

describe("inbox keyboard shortcuts", () => {
  it("maps J/K/R/I/E/? and ignores modified keys", () => {
    expect(["j", "K", "r", "i", "e", "?"].map((k) => shortcutAction(key(k)))).toEqual(["next", "previous", "reply", "note", "resolve", "help"])
    // N stays the global notifications shortcut.
    expect(shortcutAction(key("n"))).toBeNull()
    expect(shortcutAction(key("r", { ctrlKey: true }))).toBeNull()
    expect(shortcutAction(key("x"))).toBeNull()
  })

  it("never fires while the agent types in a field", () => {
    expect(isTypingTarget(document.createElement("textarea"))).toBe(true)
    expect(isTypingTarget(document.createElement("input"))).toBe(true)
    const checkbox = document.createElement("input"); checkbox.type = "checkbox"
    expect(isTypingTarget(checkbox)).toBe(false)
    expect(isTypingTarget(document.createElement("button"))).toBe(false)
  })
})
