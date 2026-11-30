// @vitest-environment node

import { describe, expect, it } from "vitest"
import { buildCsv, buildXlsx, crc32, sheetNames, type ExportSheet } from "@/lib/services/analytics-export"
import { buildAnalyticsResult } from "@/lib/services/analytics"
import type { AnalyticsRecord } from "@/lib/domain/analytics"

const sheets: ExportSheet[] = [
  { name: "Klienci", header: ["Klient", "Utworzone"], rows: [
    ["=HYPERLINK(\"https://example.test\")", 3], ["Zażółć, \"Sp. z o.o.\"", 0.5], ["+48 <b>&", null], ["@cmd", -2],
  ] },
  { name: "Wskaźniki", header: ["Wskaźnik"], rows: [[Number.NaN]] },
]

/** Reads the uncompressed ZIP entries written by buildXlsx. */
function unzip(bytes: Uint8Array) {
  const view = new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength)
  const entries: Record<string, string> = {}
  let offset = 0
  while (view.getUint32(offset, true) === 0x04034b50) {
    const checksum = view.getUint32(offset + 14, true)
    const size = view.getUint32(offset + 18, true)
    const nameLength = view.getUint16(offset + 26, true)
    const name = new TextDecoder().decode(bytes.subarray(offset + 30, offset + 30 + nameLength))
    const data = bytes.subarray(offset + 30 + nameLength, offset + 30 + nameLength + size)
    expect(crc32(data), name).toBe(checksum)
    entries[name] = new TextDecoder().decode(data)
    offset += 30 + nameLength + size
  }
  // The central directory follows and the end record counts every entry.
  expect(view.getUint32(offset, true)).toBe(0x02014b50)
  expect(view.getUint32(bytes.length - 22, true)).toBe(0x06054b50)
  expect(view.getUint16(bytes.length - 12, true)).toBe(Object.keys(entries).length)
  expect(view.getUint32(bytes.length - 6, true)).toBe(offset)
  return entries
}

describe("statistics export", () => {
  it("neutralizes spreadsheet formulas from provider names and quotes separators in CSV", () => {
    const csv = buildCsv(sheets)
    expect(csv.startsWith("﻿Klienci\r\nKlient,Utworzone\r\n")).toBe(true)
    expect(csv).toContain("\"'=HYPERLINK(\"\"https://example.test\"\")\",3")
    expect(csv).toContain("\"Zażółć, \"\"Sp. z o.o.\"\"\",0.5")
    expect(csv).toContain("'+48 <b>&,")
    // Negative numbers stay numbers; only text is prefixed.
    expect(csv).toContain("'@cmd,-2")
    expect(csv).toContain("Wskaźniki\r\nWskaźnik\r\n\r\n")
  })

  it("writes a valid XLSX package with escaped inline strings and numeric cells", () => {
    const files = unzip(buildXlsx(sheets))
    expect(Object.keys(files)).toEqual(["[Content_Types].xml", "_rels/.rels", "xl/workbook.xml", "xl/_rels/workbook.xml.rels", "xl/worksheets/sheet1.xml", "xl/worksheets/sheet2.xml"])
    expect(files["xl/workbook.xml"]).toContain('<sheet name="Wskaźniki" sheetId="2" r:id="rId2"/>')
    const first = files["xl/worksheets/sheet1.xml"]
    expect(first).toContain('<c r="A4" t="inlineStr"><is><t xml:space="preserve">+48 &lt;b&gt;&amp;</t></is></c></row>')
    expect(first).toContain('<c r="B2"><v>3</v></c>')
    expect(first).not.toContain("<f>")
    expect(files["xl/worksheets/sheet2.xml"]).toContain('<row r="2"></row>')
  })

  it("uses the standard CRC-32 and legal unique sheet names", () => {
    expect(crc32(new TextEncoder().encode("123456789"))).toBe(0xcbf43926)
    expect(sheetNames(["A/B: [x]*?", "a b   x", "", "n".repeat(40), "n".repeat(40)]))
      .toEqual(["A B   x", "a b   x 2", "Sheet 3", "n".repeat(31), `${"n".repeat(29)} 2`])
  })
})

describe("additional statistics filters", () => {
  const record = (id: string, extra: Partial<AnalyticsRecord>): AnalyticsRecord => ({
    id, createdAt: "2026-11-20T10:00:00Z", customerId: "c", customerName: "Customer", platform: "slack", sourceChannel: "support",
    status: "verification", statusLabel: "OPEN", priority: "medium", tags: [], slaState: "met", ...extra,
  })
  const records = [
    record("open", { operationalDeadlineKind: "NRT", operationalDeadlineState: "BREACHED" }),
    record("solved", { status: "resolved", resolvedAt: "2026-11-20T11:00:00Z", resolutionReason: "resolved" }),
    record("spam", { status: "ignored", resolvedAt: "2026-11-20T11:00:00Z", resolutionReason: "spam" }),
  ]
  const filters = { dateFrom: "2026-11-20", dateTo: "2026-11-20" }

  it("narrows by closure type and by the current deadline state without changing definitions", () => {
    const build = (extra: object) => buildAnalyticsResult(records, [], { ...filters, ...extra }, "2026-11-20T12:00:00Z")
    expect(build({}).kpis).toMatchObject({ created: 3, resolved: 1, ignored: 1 })
    expect(build({ resolutionReason: "spam" }).kpis).toMatchObject({ created: 1, resolved: 0, ignored: 1 })
    expect(build({ deadlineState: "BREACHED" }).kpis).toMatchObject({ created: 1, resolved: 0, backlog: 1 })
    expect(build({ deadlineState: "FOLLOW_UP_DUE" }).kpis.created).toBe(0)
  })
})
