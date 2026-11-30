import type { CSSProperties } from "react"
import type { UserPresence } from "@/lib/domain/shared"
import { cn } from "@/lib/utils"

export function initials(name: string): string {
  return name.split(/\s+/).filter(Boolean).slice(0, 2).map((word) => Array.from(word)[0].toLocaleUpperCase("pl")).join("") || "?"
}

/** A stable per-person colour from the reference palette. */
export function avatarColor(seed: string): string {
  let hash = 0
  for (const character of seed) hash = (hash * 31 + character.codePointAt(0)!) >>> 0
  return `usi-avc${(hash % 7) + 1}`
}

/** Decorative initials; the person's name is always rendered next to it. */
export function InitialsAvatar({ name, size = 24, tone = "soft", seed, presence, presenceLabel, className, style }: {
  name: string
  size?: number
  /** `me` marks the signed-in user, `color` gives a stable palette colour. */
  tone?: "soft" | "me" | "color"
  seed?: string
  presence?: UserPresence
  presenceLabel?: string
  className?: string
  style?: CSSProperties
}) {
  return (
    <span
      className={cn("usi-av", tone === "me" && "usi-av-me", tone === "color" && avatarColor(seed ?? name), className)}
      style={{ width: size, height: size, fontSize: Math.max(9, Math.round(size * 0.34 * 2) / 2), ...style }}
    >
      <span aria-hidden="true">{initials(name)}</span>
      {presence && (
        <span className="usi-pres" data-presence={presence} title={presenceLabel}
          role={presenceLabel ? "img" : undefined} aria-label={presenceLabel} />
      )}
    </span>
  )
}
