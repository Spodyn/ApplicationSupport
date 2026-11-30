import { ImageResponse } from "next/og"
import tokens from "@/design/tokens.json"

/** The product hexagon in the default (Violet Aura dark) colours. Install icons cannot follow a preference. */
export function createPwaIcon(size: number, maskable = false) {
  const mark = Math.round(size * (maskable ? 0.64 : 0.84))
  const theme = tokens.violet.dark
  return new ImageResponse(
    <div style={{ width: "100%", height: "100%", display: "flex", alignItems: "center", justifyContent: "center", background: theme.rail }}>
      <svg width={mark} height={mark} viewBox="0 0 100 100">
        <polygon points="50,0 93,25 93,75 50,100 7,75 7,25" fill={theme.ac} />
        <polygon points="50,19 76.6,34.5 76.6,65.5 50,81 23.4,65.5 23.4,34.5" fill={theme.rail} />
        <rect x="37" y="37" width="26" height="26" rx="8" fill={theme.softink} />
      </svg>
    </div>,
    { width: size, height: size },
  )
}
