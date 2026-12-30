/**
 * Formatted message text (DEC-RICH-TEXT-001). Reads the form the server stores: `**bold** _italic_ ++underline++
 * ~~strike~~ `code``, a ``` block, `> quote`, `[label](https://…)` and `[@name](mention:id)`; a backslash makes a marker
 * literal. The server reads the same form in RichText.java; both run the shared vectors in rich-text-vectors.json.
 */
export type RichStyle = "QUOTE" | "PRE" | "LINK" | "MENTION" | "BOLD" | "ITALIC" | "UNDERLINE" | "STRIKE" | "CODE"

/** A half-open range of UTF-16 units; the value is a link's address or the provider's id of a mention. */
export interface RichSpan { start: number; end: number; style: RichStyle; value?: string }
export interface RichText { text: string; spans: RichSpan[] }

export interface RichNode { style?: RichStyle; value?: string; text?: string; children?: RichNode[] }

const web = /https?:\/\/[^ \t\n\v\f\r<>\\`]+/iy
const address = /^(?:https?:\/\/|mailto:)[^ \t\n\v\f\r<>()]{1,2040}$/i
const mentionTarget = /^mention:([A-Za-z0-9%._~*-]{1,1000})$/
const bullet = /^([ \t]*)[-*][ \t]+/
const language = /^[A-Za-z0-9+#._-]{1,20}$/
const letterOrDigit = /[\p{L}\p{Nd}]/u
// Java's Character.isWhitespace: no-break spaces are not blank.
const blank = /[\t-\r\x1c-\x20\u1680\u2000-\u2006\u2008-\u200a\u2028\u2029\u205f\u3000]/
const special = "\\`*_~+[]>-"

type Marker = "BOLD" | "ITALIC" | "UNDERLINE" | "STRIKE"
const delimiters: Record<Marker, string> = { BOLD: "**", STRIKE: "~~", UNDERLINE: "++", ITALIC: "_" }

const wordChar = (value: string | undefined) => value !== undefined && letterOrDigit.test(value)

class Builder {
  text = ""
  spans: RichSpan[] = []
  add(start: number, style: RichStyle, value?: string) {
    if (this.text.length > start) this.spans.push(value === undefined ? { start, end: this.text.length, style } : { start, end: this.text.length, style, value })
  }
}

export function parseRichText(markdown: string): RichText {
  const out = new Builder()
  const lines = markdown.replaceAll("\r\n", "\n").split("\n")
  for (let index = 0; index < lines.length; index++) {
    const current = lines[index]
    if (index > 0) out.text += "\n"
    if (current.startsWith("```")) {
      const end = fenceEnd(lines, index)
      const code = end < 0 ? "" : fence(lines, index, end)
      if (code) {
        const start = out.text.length
        out.text += code
        out.add(start, "PRE")
        index = end
        continue
      }
    }
    if (current.startsWith(">")) {
      const start = out.text.length
      let more = false
      for (; index < lines.length && lines[index].startsWith(">"); index++) {
        if (more) out.text += "\n"
        more = true
        const inner = lines[index].slice(1)
        line(out, inner.startsWith(" ") ? inner.slice(1) : inner)
      }
      index--
      out.add(start, "QUOTE")
      continue
    }
    line(out, current)
  }
  return { text: out.text, spans: out.spans }
}

function fenceEnd(lines: string[], start: number): number {
  if (lines[start].length > 6 && lines[start].endsWith("```")) return start
  for (let index = start + 1; index < lines.length; index++) if (lines[index].trimEnd().endsWith("```")) return index
  return -1
}

function fence(lines: string[], start: number, end: number): string {
  if (start === end) return lines[start].slice(3, -3)
  const code: string[] = []
  const opening = lines[start].slice(3)
  if (opening.trim() && !language.test(opening.trim())) code.push(opening)
  code.push(...lines.slice(start + 1, end))
  const closing = lines[end].trimEnd().slice(0, -3)
  if (closing) code.push(closing)
  return code.join("\n")
}

function line(out: Builder, value: string) {
  const match = bullet.exec(value)
  if (match) out.text += `${match[1]}• `
  const rest = match ? value.slice(match[0].length) : value
  inline(out, rest, 0, rest.length, true)
}

function webAddress(s: string, at: number, to: number): string | undefined {
  web.lastIndex = at
  const match = web.exec(s)
  return match ? trimAddress(match[0].slice(0, to - at)) : undefined
}

function inline(out: Builder, s: string, from: number, to: number, links: boolean) {
  // A marker without a partner is searched for once per line, which keeps hostile input linear.
  const absent = new Set<Marker>()
  for (let i = from; i < to; i++) {
    const c = s[i]
    if (c === "\\" && i + 1 < to && special.includes(s[i + 1])) { out.text += s[++i]; continue }
    if (c === "`") {
      const end = s.indexOf("`", i + 1)
      if (end > i + 1 && end < to) {
        const start = out.text.length
        out.text += s.slice(i + 1, end)
        out.add(start, "CODE")
        i = end
        continue
      }
    }
    if (c === "[" && links) {
      const end = link(out, s, i, to)
      if (end > 0) { i = end; continue }
    }
    if (c === "h" || c === "H") {
      const found = webAddress(s, i, to)
      if (found) {
        const start = out.text.length
        out.text += found
        if (links) out.add(start, "LINK", found)
        i += found.length - 1
        continue
      }
    }
    const style = marker(s, i, to)
    if (style && !absent.has(style)) {
      const length = delimiters[style].length
      if (opens(s, i, to, style)) {
        const end = closing(s, i + length, to, style)
        if (end > 0) {
          const start = out.text.length
          inline(out, s, i + length, end, links)
          out.add(start, style)
          i = end + length - 1
          continue
        }
        absent.add(style)
      }
    }
    out.text += c
  }
}

function marker(s: string, i: number, to: number): Marker | undefined {
  const c = s[i]
  if (c === "_") return "ITALIC"
  if (i + 1 >= to || s[i + 1] !== c) return undefined
  return c === "*" ? "BOLD" : c === "~" ? "STRIKE" : c === "+" ? "UNDERLINE" : undefined
}

/** Italic and underline never start or end inside a word, so snake_case and C++ stay as written. */
const wordBound = (style: RichStyle) => style === "ITALIC" || style === "UNDERLINE"

function opens(s: string, i: number, to: number, style: Marker): boolean {
  const next = i + delimiters[style].length
  if (next >= to || blank.test(s[next])) return false
  return !wordBound(style) || i === 0 || !wordChar(s[i - 1])
}

function closing(s: string, from: number, to: number, style: Marker): number {
  const delimiter = delimiters[style]
  for (let j = from; j + delimiter.length <= to; j++) {
    const c = s[j]
    if (c === "\\") { j++; continue }
    if (c === "`") {
      const end = s.indexOf("`", j + 1)
      if (end > 0 && end < to) { j = end; continue }
    }
    if (c === "]" && j + 1 < to && s[j + 1] === "(") {
      const end = s.indexOf(")", j)
      if (end > 0 && end < to) { j = end; continue }
    }
    if (c === "h" || c === "H") {
      const found = webAddress(s, j, to)
      if (found) { j += found.length - 1; continue }
    }
    if (j === from || !s.startsWith(delimiter, j) || blank.test(s[j - 1])) continue
    if (wordBound(style) && wordChar(s[j + delimiter.length])) continue
    return j
  }
  return -1
}

/** Index of the closing parenthesis, or -1 when this is not a link the application may show. */
function link(out: Builder, s: string, open: number, to: number): number {
  let close = -1
  for (let j = open + 1; j < to; j++) {
    if (s[j] === "\\") { j++; continue }
    if (s[j] === "]") { close = j; break }
  }
  if (close <= open + 1 || close + 1 >= to || s[close + 1] !== "(") return -1
  const end = s.indexOf(")", close)
  if (end < 0 || end >= to) return -1
  const target = s.slice(close + 2, end)
  const mention = mentionTarget.exec(target)
  if (!mention && !address.test(target)) return -1
  const start = out.text.length
  inline(out, s, open + 1, close, false)
  out.add(start, mention ? "MENTION" : "LINK", mention ? decode(mention[1]) : target)
  return end
}

function decode(value: string): string {
  try { return decodeURIComponent(value) } catch { return value }
}

/** Punctuation after a pasted address belongs to the sentence. */
function trimAddress(value: string): string {
  let end = value.length
  while (end > 8 && ".,;:!?)]}'\"*_~`".includes(value[end - 1])) end--
  return value.slice(0, end)
}

/** The message as nested parts, ready to render; blocks come first in the hierarchy. */
export function richNodes(rich: RichText): RichNode[] {
  // An outer range is added after the ranges inside it, so for equal ranges the later one is the parent.
  const ordered = rich.spans.map((span, order) => ({ span, order }))
    .sort((a, b) => a.span.start - b.span.start || b.span.end - a.span.end || b.order - a.order).map(({ span }) => span)
  let next = 0
  const build = (from: number, to: number): RichNode[] => {
    const nodes: RichNode[] = []
    let at = from
    while (next < ordered.length && ordered[next].start < to) {
      const span = ordered[next++]
      if (span.start > at) nodes.push({ text: rich.text.slice(at, span.start) })
      nodes.push({ style: span.style, value: span.value, children: build(span.start, span.end) })
      at = span.end
    }
    if (to > at) nodes.push({ text: rich.text.slice(at, to) })
    return nodes
  }
  const nodes = build(0, rich.text.length)
  // The line break around a block is the block's own edge, not an empty line.
  const block = (node?: RichNode) => node?.style === "QUOTE" || node?.style === "PRE"
  return nodes.flatMap((node, index) => {
    if (node.text === undefined) return [node]
    let text = node.text
    if (block(nodes[index - 1]) && text.startsWith("\n")) text = text.slice(1)
    if (block(nodes[index + 1]) && text.endsWith("\n")) text = text.slice(0, -1)
    return text ? [{ text }] : []
  })
}

/** Words without markers, for previews, copying and quotes. */
export const richWords = (markdown: string) => parseRichText(markdown).text

/** Whether anything in the text is formatted; a written web address alone needs no formatting. */
export function hasRichFormatting(markdown: string): boolean {
  const { text, spans } = parseRichText(markdown)
  return spans.some((span) => span.style !== "LINK" || text.slice(span.start, span.end) !== span.value)
}

export interface MentionTarget { id: string; name: string; kind: "PERSON" | "GROUP" }

const escapeRegExp = (value: string) => value.replace(/[.*+?^${}()|[\]\\]/g, "\\$&")

/** Turns "@Name" of people picked from the list into the stored form; the same words typed by hand stay words. */
export function applyMentions(body: string, mentions: Record<string, string> | undefined): string {
  const names = Object.keys(mentions ?? {}).sort((a, b) => b.length - a.length)
  if (!names.length) return body
  const pattern = new RegExp(`(\`\`\`[\\s\\S]*?\`\`\`|\`[^\`\\n]+\`|\\[[^\\]\\n]+\\]\\([^)\\s]+\\))|@(${names.map(escapeRegExp).join("|")})(?![\\p{L}\\p{Nd}])`, "gu")
  return body.replace(pattern, (match, kept: string | undefined, name: string) => kept ? match
    : `[@${name.replace(/[\\`*_~+[\]>-]/g, "\\$&")}](mention:${encodeURIComponent(mentions![name]).replace(/[!'()]/g, (c) => `%${c.charCodeAt(0).toString(16).toUpperCase()}`)})`)
}

export type RichTool = "bold" | "italic" | "underline" | "strike" | "code" | "block" | "quote" | "list" | "link"

const wrappers: Partial<Record<RichTool, string>> = { bold: "**", italic: "_", underline: "++", strike: "~~", code: "`" }

/** Applies one toolbar button to the selection; pressing it again removes the formatting. */
export function applyRichTool(text: string, start: number, end: number, tool: RichTool): { text: string; start: number; end: number } {
  const wrap = wrappers[tool]
  if (wrap) {
    // Markers must touch the words, so blanks at the edges of the selection stay outside.
    while (start < end && blank.test(text[start])) start++
    while (end > start && blank.test(text[end - 1])) end--
    const length = wrap.length
    if (text.slice(start - length, start) === wrap && text.slice(end, end + length) === wrap && start >= length) {
      return { text: text.slice(0, start - length) + text.slice(start, end) + text.slice(end + length), start: start - length, end: end - length }
    }
    const selected = text.slice(start, end)
    if (selected.length > length * 2 && selected.startsWith(wrap) && selected.endsWith(wrap)) {
      return { text: text.slice(0, start) + selected.slice(length, -length) + text.slice(end), start, end: end - length * 2 }
    }
    // Formatting ends with its line, so every selected line gets its own markers.
    const wrapped = selected.split("\n").map((part) => part.trim() ? part.replace(/^(\s*)([\s\S]*?)(\s*)$/, `$1${wrap.replaceAll("$", "$$$$")}$2${wrap}$3`) : part).join("\n")
    if (!selected) return { text: text.slice(0, start) + wrap + wrap + text.slice(end), start: start + length, end: start + length }
    return selected.includes("\n")
      ? { text: text.slice(0, start) + wrapped + text.slice(end), start, end: start + wrapped.length }
      : { text: text.slice(0, start) + wrapped + text.slice(end), start: start + length, end: end + length }
  }
  if (tool === "link") {
    const selected = text.slice(start, end)
    const isAddress = /^https?:\/\/\S+$/i.test(selected)
    const label = isAddress || !selected ? "tekst" : selected
    const target = isAddress ? selected.replaceAll("(", "%28").replaceAll(")", "%29") : "https://"
    const inserted = `[${label}](${target})`
    const labelStart = start + 1
    const targetStart = start + label.length + 3
    return isAddress || !selected
      ? { text: text.slice(0, start) + inserted + text.slice(end), start: labelStart, end: labelStart + label.length }
      : { text: text.slice(0, start) + inserted + text.slice(end), start: targetStart, end: targetStart + target.length }
  }
  const lineStart = text.lastIndexOf("\n", start - 1) + 1
  const newline = text.indexOf("\n", Math.max(end, start))
  const lineEnd = newline < 0 ? text.length : newline
  const lines = text.slice(lineStart, lineEnd).split("\n")
  if (tool === "block") {
    const fenced = lines.length > 2 && lines[0].startsWith("```") && lines.at(-1) === "```"
    const body = fenced ? lines.slice(1, -1).join("\n") : `\`\`\`\n${lines.join("\n")}\n\`\`\``
    return { text: text.slice(0, lineStart) + body + text.slice(lineEnd), start: lineStart + (fenced ? 0 : 4), end: lineStart + body.length - (fenced ? 0 : 4) }
  }
  const prefix = tool === "quote" ? "> " : "- "
  const present = lines.every((value) => value.startsWith(prefix))
  const body = lines.map((value) => present ? value.slice(prefix.length) : prefix + value).join("\n")
  const caret = start === end
  const shift = body.length - (lineEnd - lineStart)
  return { text: text.slice(0, lineStart) + body + text.slice(lineEnd), start: caret ? Math.max(lineStart, start + shift) : lineStart, end: caret ? Math.max(lineStart, end + shift) : lineStart + body.length }
}
