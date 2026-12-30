// @vitest-environment node

import { readFileSync } from "node:fs"
import { fileURLToPath } from "node:url"
import { describe, expect, it } from "vitest"
import tokens from "../../design/tokens.json"
import { appearanceModes, DEFAULT_APPEARANCE, looks } from "@/lib/domain/appearance"

// A Windows checkout may use CRLF; the selectors below are matched with LF.
const read = (relative: string) => readFileSync(fileURLToPath(new URL(relative, import.meta.url)), "utf8").replace(/\r\n/g, "\n")
const css = read("../../app/design-tokens.css")
const globals = read("../../app/globals.css")
const system = read("../../app/design-system.css")

/** The declarations of the rule that carries one theme's tokens. */
function themeBlock(look: string, mode: string) {
  const suffix = mode === "dark" ? ".dark" : ":not(.dark)"
  const selector = `:root[data-look="${look}"]${suffix},\n.usi-theme-scope[data-look="${look}"]${suffix} {`
  const start = css.indexOf(selector)
  expect(start, `${look} ${mode} rule`).toBeGreaterThanOrEqual(0)
  const body = css.slice(start + selector.length, css.indexOf("}", start))
  return Object.fromEntries([...body.matchAll(/--usi-([a-z0-9]+):\s*([^;]+);/g)].map((match) => [match[1], match[2].trim()]))
}

describe("design handoff tokens", () => {
  it.each(looks.flatMap((look) => appearanceModes.map((mode) => [look, mode] as const)))(
    "%s %s declares exactly the handoff values", (look, mode) => {
      expect(themeBlock(look, mode)).toEqual(tokens[look][mode])
    })

  it("keeps Violet Aura dark as the default appearance", () => {
    expect(DEFAULT_APPEARANCE).toEqual({ look: "violet", mode: "dark" })
  })

  it("resolves every token the shared styles use in every theme", () => {
    const declared = new Set(Object.keys(tokens.violet.dark))
    const used = new Set([...(system + globals).matchAll(/var\(--usi-([a-z0-9]+)\)/g)].map((match) => match[1]))
    // Layout variables set by components, not theme tokens.
    for (const local of ["font"]) used.delete(local)
    expect([...used].filter((name) => !declared.has(name))).toEqual([])
  })

  it("never branches on a look outside the shared stylesheet", () => {
    // Components share one implementation; only CSS may differ between looks.
    expect(globals).not.toMatch(/data-look="(violet|precision)"/)
    expect(system.match(/data-look="violet"/g)).toBeNull()
  })
})
