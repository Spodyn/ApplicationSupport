import { readFileSync } from "node:fs"
import { join } from "node:path"
import { describe, expect, test } from "vitest"
import { applyMentions, applyRichTool, hasRichFormatting, parseRichText, richNodes } from "../../lib/domain/rich-text"

type Vector = { name: string; markdown: string; text: string; spans: Array<[number, number, string, string?]> }
// The server runs the same file, so both readers agree on the stored form.
const vectors = JSON.parse(readFileSync(join(process.cwd(), "../api/src/test/resources/rich-text-vectors.json"), "utf8")) as Vector[]

describe("formatted message text", () => {
  test.each(vectors)("reads $name like the server", ({ markdown, text, spans }) => {
    const parsed = parseRichText(markdown)
    const key = (span: unknown[]) => JSON.stringify(span)
    expect(parsed.text).toBe(text)
    expect(parsed.spans.map(({ start, end, style, value }) => key(value === undefined ? [start, end, style] : [start, end, style, value])).sort())
      .toEqual(spans.map(key).sort())
  })

  test("nests parts and drops the line breaks at block edges", () => {
    expect(richNodes(parseRichText("a\n> **_q_**\nb"))).toEqual([
      { text: "a" },
      { style: "QUOTE", value: undefined, children: [{ style: "BOLD", value: undefined, children: [{ style: "ITALIC", value: undefined, children: [{ text: "q" }] }] }] },
      { text: "b" },
    ])
  })

  test("treats only real formatting as formatted", () => {
    expect(["plain", "https://example.test/a", "snake_case C++", "- item"].map(hasRichFormatting)).toEqual([false, false, false, false])
    expect(["**a**", "[a](https://example.test)", "> q"].map(hasRichFormatting)).toEqual([true, true, true])
  })

  test("sends only picked names as mentions", () => {
    const people = { Ada: "U1", "Ada Nowak": "U2", here: "!here" }
    expect(applyMentions("@Ada Nowak, @Ada @Adam `@Ada` @here", people))
      .toBe("[@Ada Nowak](mention:U2), [@Ada](mention:U1) @Adam `@Ada` [@here](mention:%21here)")
    expect(parseRichText(applyMentions("@here", people)).spans).toEqual([{ start: 0, end: 5, style: "MENTION", value: "!here" }])
    expect(applyMentions("@Ada", undefined)).toBe("@Ada")
  })

  test("toolbar adds and removes formatting around the selection", () => {
    const bold = applyRichTool("say hello now", 4, 10, "bold")
    expect(bold).toEqual({ text: "say **hello** now", start: 6, end: 11 })
    expect(applyRichTool(bold.text, bold.start, bold.end, "bold")).toEqual({ text: "say hello now", start: 4, end: 9 })
    expect(applyRichTool("a\nb", 0, 3, "strike").text).toBe("~~a~~\n~~b~~")
    expect(applyRichTool("", 0, 0, "italic")).toEqual({ text: "__", start: 1, end: 1 })
    expect(applyRichTool("a\nb", 0, 3, "quote").text).toBe("> a\n> b")
    expect(applyRichTool("> a\n> b", 0, 7, "quote").text).toBe("a\nb")
    expect(applyRichTool("x = 1", 0, 5, "block").text).toBe("```\nx = 1\n```")
    expect(applyRichTool("docs", 0, 4, "link")).toEqual({ text: "[docs](https://)", start: 7, end: 15 })
  })
})
