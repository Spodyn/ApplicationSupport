import { readFileSync } from "node:fs"
import { join } from "node:path"
import { describe, expect, it } from "vitest"

const root = join(process.cwd(), "../..")
const read = (path: string) => readFileSync(join(root, path), "utf8")

/** DEC-PRODUCT-NAME-001: people only ever see the name HDInbox. "USI-123" stays: it is the stored Case number. */
describe("product name", () => {
  it.each([
    "apps/web/lib/i18n/pl.json",
    "apps/web/lib/i18n/en.json",
    "apps/web/lib/domain/setup-guides.ts",
    "apps/web/lib/pwa-manifest.ts",
    "apps/web/public/sw.js",
    "apps/web/app/layout.tsx",
    "apps/web/components/auth/auth-screen.tsx",
    "apps/api/src/main/resources/slack/manifest.template.json",
    "apps/api/src/main/resources/teams/manifest.template.json",
    "apps/api/src/main/java/com/unifiedsupportinbox/mail/internal/MailTemplates.java",
  ])("%s does not show a former name", (path) => {
    expect(read(path).match(/Unified Support Inbox|Application Support|\bUSI\b(?!-\d)/g) ?? []).toEqual([])
  })
})
