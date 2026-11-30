/** Interface appearance: two looks, each in light and dark. Personal, never workspace-wide. */
export const looks = ["violet", "precision"] as const
export type Look = (typeof looks)[number]

export const appearanceModes = ["light", "dark"] as const
export type AppearanceMode = (typeof appearanceModes)[number]

export interface Appearance {
  look: Look
  mode: AppearanceMode
}

/** `saved` is false until the account stores its own choice on the server. */
export interface AccountAppearance extends Appearance {
  saved: boolean
}

export const DEFAULT_APPEARANCE: Appearance = { look: "violet", mode: "dark" }

/** Product names, deliberately not translated. */
export const lookNames: Record<Look, string> = { violet: "Violet Aura", precision: "Azure Precision" }

/** Server-readable cache of the last look, so the first paint needs no script. */
export const LOOK_COOKIE = "usi-look"
/** The pre-redesign light/dark key, kept so explicit choices survive the upgrade. */
export const MODE_STORAGE_KEY = "support-inbox-theme"
/** Account that last applied an appearance in this browser. */
export const OWNER_STORAGE_KEY = "usi-appearance-owner"

export function isLook(value: unknown): value is Look {
  return looks.includes(value as Look)
}

export function isAppearanceMode(value: unknown): value is AppearanceMode {
  return appearanceModes.includes(value as AppearanceMode)
}

export function parseLook(value: unknown): Look {
  return isLook(value) ? value : DEFAULT_APPEARANCE.look
}

/**
 * Chooses what a signed-in account sees.
 *
 * A stored server preference always wins. Without one, the browser's local
 * choice is adopted only if nobody else owns it: either an explicit light/dark
 * choice made before per-account preferences existed (migrated once), or this
 * account's own choice whose save did not reach the server. Another account's
 * local choice is never inherited.
 */
export function resolveAccountAppearance({ accountId, server, localLook, localMode, localOwner }: {
  accountId: string
  server: AccountAppearance
  localLook: Look
  localMode: string | null
  localOwner: string | null
}): { appearance: Appearance; persist: boolean } {
  if (server.saved) return { appearance: { look: server.look, mode: server.mode }, persist: false }
  if (isAppearanceMode(localMode) && localOwner === null) {
    return { appearance: { look: DEFAULT_APPEARANCE.look, mode: localMode }, persist: true }
  }
  if (isAppearanceMode(localMode) && localOwner === accountId) {
    const appearance = { look: localLook, mode: localMode }
    const isDefault = appearance.look === DEFAULT_APPEARANCE.look && appearance.mode === DEFAULT_APPEARANCE.mode
    return { appearance, persist: !isDefault }
  }
  return { appearance: DEFAULT_APPEARANCE, persist: false }
}
