/**
 * Reads accepted, CLEAN attachments for the built-in viewer. Everything happens in the browser: the file never
 * leaves the application, and the result is plain data that React renders as text, never as HTML from the file.
 */

export type FileViewer = "image" | "pdf" | "text" | "table" | "word" | "sheet"

const inlineImageTypes = new Set(["image/png", "image/jpeg", "image/gif", "image/webp", "image/avif", "image/bmp"])
const office = "application/vnd.openxmlformats-officedocument."

export function supportsInlineImage(type?: string | null): boolean {
  return inlineImageTypes.has(type ?? "")
}

export function fileExtension(name: string): string | undefined {
  return /[.]([a-z0-9]{1,12})$/i.exec(name)?.[1].toLowerCase()
}

/** Chosen by what the server detected in the content; the name only separates CSV from other text. */
export function fileViewer(type: string | null | undefined, name: string): FileViewer | undefined {
  if (supportsInlineImage(type)) return "image"
  if (type === "application/pdf") return "pdf"
  if (type === "text/plain") return fileExtension(name) === "csv" ? "table" : "text"
  if (type === `${office}wordprocessingml.document`) return "word"
  if (type === `${office}spreadsheetml.sheet`) return "sheet"
  return undefined
}

export const MAX_ROWS = 1000
export const MAX_COLUMNS = 60
const MAX_TEXT = 500_000
const MAX_ENTRY_BYTES = 40 * 1024 * 1024
const MAX_IMAGE_BYTES = 10 * 1024 * 1024

export interface TextPreview { text: string; truncated: boolean }
export interface SheetPreview { name: string; rows: string[][]; truncated: boolean }
export interface WordRun { text?: string; image?: string; bold?: boolean; italic?: boolean; underline?: boolean; strike?: boolean }
export type WordBlock =
  | { kind: "paragraph"; runs: WordRun[]; heading?: number; list?: number; align?: "center" | "right" | "justify" }
  | { kind: "table"; rows: WordBlock[][][] }

export function readText(bytes: Uint8Array): TextPreview {
  const text = new TextDecoder().decode(bytes)
  return { text: text.slice(0, MAX_TEXT), truncated: text.length > MAX_TEXT }
}

export function readCsv(bytes: Uint8Array): SheetPreview {
  const text = new TextDecoder().decode(bytes)
  const firstLine = text.slice(0, text.search(/[\r\n]|$/))
  const separator = [";", "\t", ","].reduce((best, candidate) =>
    firstLine.split(candidate).length > firstLine.split(best).length ? candidate : best, ",")
  const rows: string[][] = []
  let row: string[] = []
  let cell = ""
  let quoted = false
  let truncated = false
  const endCell = () => { if (row.length < MAX_COLUMNS) row.push(cell); else truncated = true; cell = "" }
  const endRow = () => { endCell(); rows.push(row); row = [] }
  let index = 0
  for (; index < text.length && rows.length < MAX_ROWS; index++) {
    const char = text[index]
    if (quoted) {
      if (char !== '"') cell += char
      else if (text[index + 1] === '"') { cell += '"'; index++ }
      else quoted = false
    } else if (char === '"' && !cell) quoted = true
    else if (char === separator) endCell()
    else if (char === "\n") endRow()
    else if (char !== "\r") cell += char
  }
  if (cell || row.length) endRow()
  return { name: "CSV", rows, truncated: truncated || index < text.length }
}

// --- Office packages (ZIP + XML) ---------------------------------------------------------------------------------

type Package = (name: string, limit?: number) => Promise<Uint8Array | undefined>

export function openPackage(bytes: Uint8Array): Package {
  const view = new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength)
  let end = bytes.length - 22
  while (end >= 0 && view.getUint32(end, true) !== 0x06054b50) end--
  if (end < 0) throw new Error("NOT_A_PACKAGE")
  const entries = new Map<string, { method: number; packed: number; offset: number }>()
  let at = view.getUint32(end + 16, true)
  for (let left = view.getUint16(end + 10, true); left > 0; left--) {
    if (view.getUint32(at, true) !== 0x02014b50) throw new Error("NOT_A_PACKAGE")
    const nameLength = view.getUint16(at + 28, true)
    entries.set(new TextDecoder().decode(bytes.subarray(at + 46, at + 46 + nameLength)), {
      method: view.getUint16(at + 10, true), packed: view.getUint32(at + 20, true), offset: view.getUint32(at + 42, true),
    })
    at += 46 + nameLength + view.getUint16(at + 30, true) + view.getUint16(at + 32, true)
  }
  return async (name, limit = MAX_ENTRY_BYTES) => {
    const entry = entries.get(name)
    if (!entry) return undefined
    const start = entry.offset + 30 + view.getUint16(entry.offset + 26, true) + view.getUint16(entry.offset + 28, true)
    const packed = bytes.slice(start, start + entry.packed)
    if (entry.method === 0) return packed
    if (entry.method !== 8) throw new Error("UNSUPPORTED_COMPRESSION")
    return inflate(packed, limit)
  }
}

/** Stops at the limit instead of trusting the size the archive declares. */
async function inflate(packed: Uint8Array<ArrayBuffer>, limit: number): Promise<Uint8Array> {
  const stream = new DecompressionStream("deflate-raw")
  const writer = stream.writable.getWriter()
  void writer.write(packed).then(() => writer.close()).catch(() => undefined)
  const reader = stream.readable.getReader()
  const chunks: Uint8Array[] = []
  let size = 0
  for (;;) {
    const { done, value } = await reader.read()
    if (done) break
    size += value.length
    if (size > limit) { void reader.cancel().catch(() => undefined); throw new Error("PREVIEW_TOO_LARGE") }
    chunks.push(value)
  }
  const result = new Uint8Array(size)
  let position = 0
  for (const chunk of chunks) { result.set(chunk, position); position += chunk.length }
  return result
}

async function readXml(open: Package, name: string): Promise<Document | undefined> {
  const bytes = await open(name)
  if (!bytes) return undefined
  const document = new DOMParser().parseFromString(new TextDecoder().decode(bytes), "application/xml")
  if (document.getElementsByTagName("parsererror").length) throw new Error("INVALID_XML")
  return document
}

const children = (node: Element | null | undefined, name?: string) =>
  [...(node?.children ?? [])].filter((child) => !name || child.localName === name)
const child = (node: Element | null | undefined, name: string) => children(node, name)[0] as Element | undefined
const all = (node: Document | Element | undefined, name: string) => [...(node?.getElementsByTagNameNS("*", name) ?? [])]
const attribute = (node: Element | undefined, name: string) =>
  [...(node?.attributes ?? [])].find((item) => item.localName === name)?.value

function relationships(document: Document | undefined): Map<string, string> {
  return new Map(all(document, "Relationship").filter((item) => item.getAttribute("TargetMode") !== "External")
    .map((item) => [item.getAttribute("Id") ?? "", item.getAttribute("Target") ?? ""]))
}

const packagePath = (folder: string, target: string) => target.startsWith("/") ? target.slice(1) : `${folder}/${target}`

// --- Word --------------------------------------------------------------------------------------------------------

export async function readWord(bytes: Uint8Array): Promise<WordBlock[]> {
  const open = openPackage(bytes)
  const document = await readXml(open, "word/document.xml")
  if (!document) throw new Error("NOT_A_WORD_DOCUMENT")
  const links = relationships(await readXml(open, "word/_rels/document.xml.rels"))
  const headings = new Map<string, number>()
  for (const style of all(await readXml(open, "word/styles.xml"), "style")) {
    const name = attribute(child(style, "name"), "val")?.toLowerCase() ?? ""
    const level = name === "title" ? 1 : Number(/^heading (\d)$/.exec(name)?.[1])
    if (level) headings.set(attribute(style, "styleId") ?? "", level)
  }
  let imageBudget = MAX_IMAGE_BYTES

  async function picture(node: Element): Promise<string | undefined> {
    const target = links.get(attribute(all(node, "blip")[0], "embed") ?? "")
    const type = { png: "image/png", jpg: "image/jpeg", jpeg: "image/jpeg", gif: "image/gif" }[fileExtension(target ?? "") ?? ""]
    if (!target || !type || imageBudget <= 0) return undefined
    try {
      const content = await open(packagePath("word", target), imageBudget)
      if (!content) return undefined
      imageBudget -= content.length
      let binary = ""
      for (let at = 0; at < content.length; at += 0x8000) binary += String.fromCharCode(...content.subarray(at, at + 0x8000))
      return `data:${type};base64,${btoa(binary)}`
    } catch {
      return undefined
    }
  }

  async function runs(node: Element): Promise<WordRun[]> {
    const result: WordRun[] = []
    for (const item of children(node)) {
      if (["hyperlink", "ins", "smartTag", "sdt", "sdtContent", "fldSimple"].includes(item.localName)) {
        result.push(...await runs(item))
      }
      if (item.localName !== "r") continue
      const properties = child(item, "rPr")
      const on = (name: string) => {
        const property = child(properties, name)
        return property && !["0", "false", "none", "off"].includes(attribute(property, "val") ?? "") ? true : undefined
      }
      const style = { bold: on("b"), italic: on("i"), underline: on("u"), strike: on("strike") }
      let text = ""
      for (const part of children(item)) {
        if (part.localName === "t") text += part.textContent ?? ""
        else if (part.localName === "tab") text += "\t"
        else if (part.localName === "br" || part.localName === "cr") text += "\n"
        else if (part.localName === "noBreakHyphen") text += "-"
        else if (part.localName === "drawing") {
          const image = await picture(part)
          if (image) result.push({ image })
        }
      }
      if (text) result.push({ text, ...style })
    }
    return result
  }

  async function blocks(node: Element | undefined): Promise<WordBlock[]> {
    const result: WordBlock[] = []
    for (const item of children(node)) {
      if (item.localName === "p") {
        const properties = child(item, "pPr")
        const align = attribute(child(properties, "jc"), "val")
        const numbering = child(properties, "numPr")
        result.push({
          kind: "paragraph", runs: await runs(item),
          heading: headings.get(attribute(child(properties, "pStyle"), "val") ?? ""),
          list: numbering ? Number(attribute(child(numbering, "ilvl"), "val") ?? 0) : undefined,
          align: align === "center" ? "center" : align === "right" || align === "end" ? "right" : align === "both" ? "justify" : undefined,
        })
      } else if (item.localName === "tbl") {
        const rows: WordBlock[][][] = []
        for (const row of children(item, "tr")) {
          rows.push(await Promise.all(children(row, "tc").map((cell) => blocks(cell))))
        }
        result.push({ kind: "table", rows })
      } else if (item.localName === "sdt") result.push(...await blocks(child(item, "sdtContent")))
    }
    return result
  }

  return blocks(child(document.documentElement, "body"))
}

// --- Excel -------------------------------------------------------------------------------------------------------

type CellFormat = "date" | "time" | "datetime" | "percent" | undefined

function cellFormat(id: number, custom: Map<number, string>): CellFormat {
  if (id === 9 || id === 10) return "percent"
  if (id >= 14 && id <= 17) return "date"
  if ((id >= 18 && id <= 21) || (id >= 45 && id <= 47)) return "time"
  if (id === 22) return "datetime"
  const code = custom.get(id)?.replace(/"[^"]*"|\\.|\[[^\]]*\]/g, "").toLowerCase()
  if (!code) return undefined
  if (code.includes("%")) return "percent"
  const date = /[yd]/.test(code)
  const time = /[hs]/.test(code)
  return date && time ? "datetime" : date ? "date" : time ? "time" : undefined
}

function numberText(raw: string, format: CellFormat, since1904: boolean): string {
  const value = Number(raw)
  if (!raw || !Number.isFinite(value)) return raw
  if (format === "percent") return `${Number((value * 100).toFixed(2))}%`
  if (!format) return String(Number(value.toPrecision(15)))
  // Excel counts days from 1899-12-30 (1904-01-01 in old Mac files); the wall time has no time zone.
  const moment = new Date(Math.round(((value - 25569 + (since1904 ? 1462 : 0)) * 86_400)) * 1000)
  if (Number.isNaN(moment.getTime())) return raw
  const iso = moment.toISOString()
  const time = iso.slice(11, iso.slice(17, 19) === "00" ? 16 : 19)
  return format === "date" ? iso.slice(0, 10) : format === "time" ? time : `${iso.slice(0, 10)} ${time}`
}

function columnIndex(reference: string | undefined): number | undefined {
  const letters = /^[A-Z]+/.exec(reference ?? "")?.[0]
  return letters && [...letters].reduce((total, letter) => total * 26 + letter.charCodeAt(0) - 64, 0) - 1
    || (letters ? 0 : undefined)
}

export async function readWorkbook(bytes: Uint8Array): Promise<SheetPreview[]> {
  const open = openPackage(bytes)
  const workbook = await readXml(open, "xl/workbook.xml")
  if (!workbook) throw new Error("NOT_A_WORKBOOK")
  const links = relationships(await readXml(open, "xl/_rels/workbook.xml.rels"))
  const since1904 = ["1", "true"].includes(attribute(all(workbook, "workbookPr")[0], "date1904") ?? "")
  // Phonetic hints (rPh) are not part of the cell's text.
  const plain = (node: Element | undefined) => all(node, "t")
    .filter((item) => item.parentElement?.localName !== "rPh").map((item) => item.textContent ?? "").join("")
  const shared = all(await readXml(open, "xl/sharedStrings.xml"), "si").map(plain)
  const styles = await readXml(open, "xl/styles.xml")
  const custom = new Map(all(styles, "numFmt").map((item) =>
    [Number(attribute(item, "numFmtId")), attribute(item, "formatCode") ?? ""] as const))
  const formats = children(all(styles, "cellXfs")[0], "xf").map((item) => cellFormat(Number(attribute(item, "numFmtId")), custom))

  const result: SheetPreview[] = []
  for (const sheet of all(workbook, "sheet")) {
    if (["hidden", "veryHidden"].includes(attribute(sheet, "state") ?? "")) continue
    const target = links.get(sheet.getAttributeNS("http://schemas.openxmlformats.org/officeDocument/2006/relationships", "id")
      ?? sheet.getAttribute("r:id") ?? "")
    const content = target ? await readXml(open, packagePath("xl", target)) : undefined
    const rows: string[][] = []
    let truncated = false
    for (const row of all(content, "row")) {
      const at = Number(attribute(row, "r") ?? rows.length + 1) - 1
      if (at >= MAX_ROWS) { truncated = true; break }
      while (rows.length <= at) rows.push([])
      let next = 0
      for (const cell of children(row, "c")) {
        const column = columnIndex(attribute(cell, "r")) ?? next
        next = column + 1
        if (column >= MAX_COLUMNS) { truncated = true; continue }
        const type = attribute(cell, "t")
        const raw = child(cell, "v")?.textContent ?? ""
        const text = type === "s" ? shared[Number(raw)] ?? "" : type === "inlineStr" ? plain(child(cell, "is"))
          : type === "b" ? (raw === "1" ? "TRUE" : "FALSE") : type === "str" || type === "e" ? raw
          : type === "d" ? raw.replace("T", " ") : numberText(raw, formats[Number(attribute(cell, "s") ?? 0)], since1904)
        while (rows[at].length < column) rows[at].push("")
        rows[at][column] = text
      }
    }
    while (rows.length && rows.at(-1)!.every((cell) => !cell)) rows.pop()
    result.push({ name: attribute(sheet, "name") ?? "", rows, truncated })
  }
  return result
}
