import { readFile } from "node:fs/promises"
import { resolve } from "node:path"
import { crc32, deflateRawSync } from "node:zlib"
import { describe, expect, it } from "vitest"
import { fileViewer, MAX_ROWS, openPackage, readCsv, readText, readWord, readWorkbook } from "@/lib/files/file-preview"

const encode = (text: string) => new TextEncoder().encode(text)

/** A minimal valid ZIP, compressed the way Office writes it. */
function zip(files: Record<string, string | Uint8Array>): Uint8Array {
  const parts: Buffer[] = []
  const directory: Buffer[] = []
  let offset = 0
  for (const [name, content] of Object.entries(files)) {
    const raw = Buffer.from(content)
    const packed = deflateRawSync(raw)
    const local = Buffer.alloc(30)
    local.writeUInt32LE(0x04034b50, 0); local.writeUInt16LE(8, 8); local.writeUInt32LE(crc32(raw), 14)
    local.writeUInt32LE(packed.length, 18); local.writeUInt32LE(raw.length, 22); local.writeUInt16LE(name.length, 26)
    const central = Buffer.alloc(46)
    central.writeUInt32LE(0x02014b50, 0); central.writeUInt16LE(8, 10); central.writeUInt32LE(packed.length, 20)
    central.writeUInt32LE(raw.length, 24); central.writeUInt16LE(name.length, 28); central.writeUInt32LE(offset, 42)
    parts.push(local, Buffer.from(name), packed)
    directory.push(central, Buffer.from(name))
    offset += 30 + name.length + packed.length
  }
  const end = Buffer.alloc(22)
  end.writeUInt32LE(0x06054b50, 0); end.writeUInt16LE(directory.length / 2, 10); end.writeUInt32LE(offset, 16)
  return new Uint8Array(Buffer.concat([...parts, ...directory, end]))
}

const w = 'xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"'
const r = 'xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"'
const s = 'xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"'
const relations = (items: string) => `<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">${items}</Relationships>`

describe("attachment viewer", () => {
  it("chooses the viewer from the detected content, never from the name alone", () => {
    expect(fileViewer("application/pdf", "umowa.pdf")).toBe("pdf")
    expect(fileViewer("image/png", "zdjęcie")).toBe("image")
    expect(fileViewer("text/plain", "dane.CSV")).toBe("table")
    expect(fileViewer("text/plain", "strona.html")).toBe("text")
    expect(fileViewer("application/vnd.openxmlformats-officedocument.wordprocessingml.document", "a.docx")).toBe("word")
    expect(fileViewer("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", "a.xlsx")).toBe("sheet")
    for (const type of ["image/tiff", "image/heic", "text/html", "image/svg+xml", undefined, null]) {
      expect(fileViewer(type, "plik.pdf")).toBeUndefined()
    }
  })

  it("reads CSV with quotes, separators and line breaks inside a cell", () => {
    expect(readCsv(encode('﻿nazwa;kwota\r\n"Żółta; ""A""\nB";12,50\r\n;')).rows)
      .toEqual([["nazwa", "kwota"], ['Żółta; "A"\nB', "12,50"], ["", ""]])
    expect(readCsv(encode("a,b\n1,2")).rows).toEqual([["a", "b"], ["1", "2"]])
    const long = readCsv(encode("x\n".repeat(MAX_ROWS + 5)))
    expect([long.rows.length, long.truncated]).toEqual([MAX_ROWS, true])
    expect(readCsv(encode("x\n".repeat(MAX_ROWS))).truncated).toBe(false)
  })

  it("shows markup as plain text and says when a file is cut", () => {
    expect(readText(encode("<b>Zażółć</b>"))).toEqual({ text: "<b>Zażółć</b>", truncated: false })
    expect(readText(encode("a".repeat(600_000))).truncated).toBe(true)
  })

  it("reads Word headings, formatting, lists, tables, links and pictures", async () => {
    const blocks = await readWord(zip({
      "word/document.xml": `<w:document ${w} ${r} xmlns:a="a"><w:body>
        <w:p><w:pPr><w:pStyle w:val="Nagwek1"/><w:jc w:val="center"/></w:pPr><w:r><w:t>Umowa</w:t></w:r></w:p>
        <w:p><w:r><w:rPr><w:b/><w:i w:val="0"/><w:u w:val="single"/></w:rPr><w:t xml:space="preserve">Ważne </w:t></w:r><w:hyperlink r:id="x"><w:r><w:t>link</w:t></w:r></w:hyperlink><w:del><w:r><w:delText>usunięte</w:delText></w:r></w:del></w:p>
        <w:p><w:pPr><w:numPr><w:ilvl w:val="1"/><w:numId w:val="1"/></w:numPr></w:pPr><w:r><w:t>punkt</w:t></w:r></w:p>
        <w:tbl><w:tr><w:tc><w:p><w:r><w:t>komórka</w:t></w:r></w:p></w:tc></w:tr></w:tbl>
        <w:p><w:r><w:drawing><a:blip r:embed="img"/></w:drawing></w:r><w:r><w:drawing><a:blip r:embed="web"/></w:drawing></w:r></w:p>
      </w:body></w:document>`,
      "word/styles.xml": `<w:styles ${w}><w:style w:styleId="Nagwek1"><w:name w:val="heading 1"/></w:style></w:styles>`,
      "word/_rels/document.xml.rels": relations('<Relationship Id="img" Target="media/a.png"/><Relationship Id="web" Target="https://example.test/b.png" TargetMode="External"/>'),
      "word/media/a.png": new Uint8Array([1, 2, 3]),
    }))
    expect(blocks[0]).toMatchObject({ heading: 1, align: "center", runs: [{ text: "Umowa" }] })
    expect(blocks[1]).toMatchObject({ runs: [{ text: "Ważne ", bold: true, italic: undefined, underline: true }, { text: "link" }] })
    expect(blocks[1]).toHaveProperty("runs.length", 2)
    expect(blocks[2]).toMatchObject({ list: 1 })
    expect(blocks[3]).toMatchObject({ kind: "table", rows: [[[{ runs: [{ text: "komórka" }] }]]] })
    // A picture linked from the internet is never fetched.
    expect(blocks[4]).toMatchObject({ runs: [{ image: "data:image/png;base64,AQID" }] })
    expect(blocks[4]).toHaveProperty("runs.length", 1)
  })

  it("reads Excel sheets with dates, percents, gaps and hidden sheets left out", async () => {
    const sheets = await readWorkbook(zip({
      "xl/workbook.xml": `<workbook ${s} ${r}><sheets><sheet name="Dane" r:id="a"/><sheet name="Ukryty" state="hidden" r:id="b"/></sheets></workbook>`,
      "xl/_rels/workbook.xml.rels": relations('<Relationship Id="a" Target="worksheets/sheet1.xml"/><Relationship Id="b" Target="/xl/worksheets/sheet1.xml"/>'),
      "xl/sharedStrings.xml": `<sst ${s}><si><t>Zażółć</t></si><si><r><t>dwa </t></r><r><t>kawałki</t></r><rPh><t>x</t></rPh></si></sst>`,
      "xl/styles.xml": `<styleSheet ${s}><numFmts><numFmt numFmtId="164" formatCode="yyyy\\-mm\\-dd hh:mm"/><numFmt numFmtId="165" formatCode="0.00&quot; days&quot;"/></numFmts>
        <cellStyleXfs><xf numFmtId="9"/></cellStyleXfs><cellXfs><xf numFmtId="0"/><xf numFmtId="14"/><xf numFmtId="164"/><xf numFmtId="10"/><xf numFmtId="165"/></cellXfs></styleSheet>`,
      "xl/worksheets/sheet1.xml": `<worksheet ${s}><sheetData>
        <row r="1"><c r="A1" t="s"><v>0</v></c><c r="C1" t="s"><v>1</v></c></row>
        <row r="3"><c r="A3" s="1"><v>46385</v></c><c r="B3" s="2"><v>46385.5</v></c><c r="C3" s="3"><v>0.125</v></c><c r="D3" s="4"><v>0.30000000000000004</v></c><c r="E3" t="b"><v>1</v></c><c r="AA3" t="inlineStr"><is><t>daleko</t></is></c></row>
      </sheetData></worksheet>`,
    }))
    expect(sheets.map((sheet) => sheet.name)).toEqual(["Dane"])
    expect(sheets[0].rows[0]).toEqual(["Zażółć", "", "dwa kawałki"])
    expect(sheets[0].rows[1]).toEqual([])
    expect(sheets[0].rows[2].slice(0, 5)).toEqual(["2026-12-29", "2026-12-29 12:00", "12.5%", "0.3", "TRUE"])
    expect(sheets[0].rows[2][26]).toBe("daleko")
  })

  it("opens the real Office samples used by the server tests", async () => {
    const sample = async (name: string) => new Uint8Array(await readFile(
      resolve(__dirname, "../../../api/src/test/resources/attachments/preview-fixtures", name)))
    expect((await readWord(await sample("sample.docx"))).length).toBeGreaterThan(0)
    expect((await readWorkbook(await sample("sample.xlsx"))).length).toBeGreaterThan(0)
  })

  it("refuses broken packages and stops unpacking at the limit", async () => {
    expect(() => openPackage(encode("not a zip"))).toThrow("NOT_A_PACKAGE")
    const bomb = zip({ "word/document.xml": "a".repeat(3_000_000) })
    await expect(openPackage(bomb)("word/document.xml", 1_000_000)).rejects.toThrow("PREVIEW_TOO_LARGE")
    await expect(readWord(zip({ "word/document.xml": "<w:document" }))).rejects.toThrow()
    await expect(readWord(zip({ "other.xml": "<a/>" }))).rejects.toThrow("NOT_A_WORD_DOCUMENT")
  })
})
