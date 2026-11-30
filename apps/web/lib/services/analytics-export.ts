/**
 * Spreadsheet export of exactly what the dashboard shows for the active filters.
 * It runs on data the viewer already received, so it adds no data access path.
 * Provider-supplied names are treated as untrusted: CSV cells cannot start a
 * formula, and XLSX stores them as inline strings.
 */
export type ExportCell = string | number | null

export interface ExportSheet {
  name: string
  header: string[]
  rows: ExportCell[][]
}

function csvCell(value: ExportCell): string {
  if (value === null) return ""
  if (typeof value === "number") return Number.isFinite(value) ? String(value) : ""
  const safe = /^[=+\-@\t\r]/.test(value) ? `'${value}` : value
  return /[",\r\n;]/.test(safe) ? `"${safe.replaceAll('"', '""')}"` : safe
}

/** One UTF-8 file with a titled block per sheet; the BOM keeps Polish text intact in Excel. */
export function buildCsv(sheets: ExportSheet[]): string {
  const blocks = sheets.map((sheet) =>
    [[sheet.name], sheet.header, ...sheet.rows].map((row) => row.map(csvCell).join(",")).join("\r\n"))
  return `﻿${blocks.join("\r\n\r\n")}\r\n`
}

const crcTable = Array.from({ length: 256 }, (_, index) => {
  let value = index
  for (let bit = 0; bit < 8; bit += 1) value = value & 1 ? 0xedb88320 ^ (value >>> 1) : value >>> 1
  return value >>> 0
})

export function crc32(bytes: Uint8Array): number {
  let crc = 0xffffffff
  for (const byte of bytes) crc = crcTable[(crc ^ byte) & 0xff] ^ (crc >>> 8)
  return (crc ^ 0xffffffff) >>> 0
}

/** A minimal uncompressed ZIP container, which is all an XLSX package needs. */
function zip(files: { name: string; content: string }[]): Uint8Array<ArrayBuffer> {
  const encoder = new TextEncoder()
  const parts: Uint8Array[] = []
  const directory: Uint8Array[] = []
  let offset = 0
  const record = (fields: [number, 2 | 4][], extra: Uint8Array) => {
    const bytes = new Uint8Array(fields.reduce((total, [, size]) => total + size, 0) + extra.length)
    const view = new DataView(bytes.buffer)
    let position = 0
    for (const [value, size] of fields) {
      if (size === 2) view.setUint16(position, value, true)
      else view.setUint32(position, value, true)
      position += size
    }
    bytes.set(extra, position)
    return bytes
  }
  for (const file of files) {
    const name = encoder.encode(file.name)
    const data = encoder.encode(file.content)
    const checksum = crc32(data)
    // Flag 0x0800 marks UTF-8 names; the timestamp is the ZIP epoch.
    const common: [number, 2 | 4][] = [[20, 2], [0x0800, 2], [0, 2], [0, 2], [0x21, 2], [checksum, 4], [data.length, 4], [data.length, 4], [name.length, 2], [0, 2]]
    const local = record([[0x04034b50, 4], ...common], name)
    directory.push(record([[0x02014b50, 4], [20, 2], ...common, [0, 2], [0, 2], [0, 2], [0, 4], [offset, 4]], name))
    parts.push(local, data)
    offset += local.length + data.length
  }
  const directorySize = directory.reduce((total, entry) => total + entry.length, 0)
  const end = record([[0x06054b50, 4], [0, 2], [0, 2], [files.length, 2], [files.length, 2], [directorySize, 4], [offset, 4], [0, 2]], new Uint8Array())
  const all = [...parts, ...directory, end]
  const result = new Uint8Array(all.reduce((total, part) => total + part.length, 0))
  let position = 0
  for (const part of all) {
    result.set(part, position)
    position += part.length
  }
  return result
}

function xml(value: string): string {
  // XML 1.0 cannot carry most control characters, even escaped.
  return value.replace(/[\u0000-\u0008\u000b\u000c\u000e-\u001f￾￿]/g, "")
    .replaceAll("&", "&amp;").replaceAll("<", "&lt;").replaceAll(">", "&gt;").replaceAll('"', "&quot;")
}

function columnName(index: number): string {
  let name = ""
  for (let value = index + 1; value > 0; value = Math.floor((value - 1) / 26)) {
    name = String.fromCharCode(65 + ((value - 1) % 26)) + name
  }
  return name
}

function worksheet(sheet: ExportSheet): string {
  const rows = [sheet.header, ...sheet.rows].map((row, rowIndex) => {
    const cells = row.map((value, columnIndex) => {
      if (value === null) return ""
      const reference = `${columnName(columnIndex)}${rowIndex + 1}`
      if (typeof value === "number") return Number.isFinite(value) ? `<c r="${reference}"><v>${value}</v></c>` : ""
      return `<c r="${reference}" t="inlineStr"><is><t xml:space="preserve">${xml(value)}</t></is></c>`
    }).join("")
    return `<row r="${rowIndex + 1}">${cells}</row>`
  }).join("")
  return `<?xml version="1.0" encoding="UTF-8" standalone="yes"?><worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><sheetData>${rows}</sheetData></worksheet>`
}

/** Excel limits sheet names to 31 characters, without \ / ? * [ ] : and unique. */
export function sheetNames(names: string[]): string[] {
  const used = new Set<string>()
  return names.map((name, index) => {
    const base = name.replace(/[\\/?*[\]:]/g, " ").slice(0, 31).trim() || `Sheet ${index + 1}`
    let candidate = base
    for (let suffix = 2; used.has(candidate.toLowerCase()); suffix += 1) {
      candidate = `${base.slice(0, 31 - String(suffix).length - 1)} ${suffix}`
    }
    used.add(candidate.toLowerCase())
    return candidate
  })
}

export function buildXlsx(sheets: ExportSheet[]): Uint8Array<ArrayBuffer> {
  const names = sheetNames(sheets.map((sheet) => sheet.name))
  const header = '<?xml version="1.0" encoding="UTF-8" standalone="yes"?>'
  return zip([
    {
      name: "[Content_Types].xml",
      content: `${header}<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Default Extension="xml" ContentType="application/xml"/><Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/>${sheets.map((_, index) => `<Override PartName="/xl/worksheets/sheet${index + 1}.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/>`).join("")}</Types>`,
    },
    {
      name: "_rels/.rels",
      content: `${header}<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/></Relationships>`,
    },
    {
      name: "xl/workbook.xml",
      content: `${header}<workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"><sheets>${names.map((name, index) => `<sheet name="${xml(name)}" sheetId="${index + 1}" r:id="rId${index + 1}"/>`).join("")}</sheets></workbook>`,
    },
    {
      name: "xl/_rels/workbook.xml.rels",
      content: `${header}<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">${sheets.map((_, index) => `<Relationship Id="rId${index + 1}" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet${index + 1}.xml"/>`).join("")}</Relationships>`,
    },
    ...sheets.map((sheet, index) => ({ name: `xl/worksheets/sheet${index + 1}.xml`, content: worksheet(sheet) })),
  ])
}

/** Saves a generated file through a short-lived object URL. */
export function downloadFile(fileName: string, content: BlobPart, type: string) {
  const url = URL.createObjectURL(new Blob([content], { type }))
  const link = document.createElement("a")
  link.href = url
  link.download = fileName
  document.body.append(link)
  link.click()
  link.remove()
  window.setTimeout(() => URL.revokeObjectURL(url), 1_000)
}
