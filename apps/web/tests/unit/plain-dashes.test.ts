import { readdirSync, readFileSync } from "node:fs"
import { join } from "node:path"
import { describe, expect, it } from "vitest"

const root = join(__dirname, "../..")

function files(directory: string): string[] {
  return readdirSync(join(root, directory), { withFileTypes: true }).flatMap((entry) => {
    const path = join(directory, entry.name)
    return entry.isDirectory() ? files(path) : /\.(tsx?|json)$/.test(entry.name) ? [path] : []
  })
}

/** People read hyphens, commas and full stops here; long dashes make the texts look generated. */
describe("interface texts", () => {
  it("contain no long dashes", () => {
    const found = ["app", "components", "lib"].flatMap(files).flatMap((path) =>
      readFileSync(join(root, path), "utf8").split("\n").flatMap((line, index) =>
        /[\u2013\u2014]/.test(line) && !/^\s*(\/\/|\*|\/\*|\{\/\*)/.test(line) && !line.includes("//") && !line.includes(".replace(/^Klient") ? [`${path}:${index + 1}`] : []))
    expect(found).toEqual([])
  })
})
