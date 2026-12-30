/**
 * DEC-SCREEN-REVIEW-P2-001 (#42, #43): the administrator edits the out-of-office message with Polish variable names
 * and an optional English version. The backend keeps one canonical template: the Polish part, then — when an
 * English part exists - a separator line and the English part, so customers receive one bilingual message.
 */

export type OooLanguage = "pl" | "en"

export const oooSeparator = "\n\n---\n\n"

export const oooVariables = [
  { name: "klient", label: "Imię klienta", canonical: { pl: "customer_name", en: "customer_name" } },
  { name: "data_otwarcia", label: "Data otwarcia", canonical: { pl: "next_opening_date", en: "next_opening_date_en" } },
  { name: "godzina_otwarcia", label: "Godzina otwarcia", canonical: { pl: "next_opening_time", en: "next_opening_time" } },
  { name: "strefa_czasowa", label: "Strefa czasowa", canonical: { pl: "timezone", en: "timezone" } },
] as const

function escape(value: string) {
  return value.replace(/[.*+?^${}()|[\]\\]/g, "\\$&")
}

/** Canonical template → editable Polish/English parts with Polish variable names. */
export function splitOooTemplate(template: string): Record<OooLanguage, string> {
  const at = template.indexOf(oooSeparator)
  const pl = at < 0 ? template : template.slice(0, at)
  const en = at < 0 ? "" : template.slice(at + oooSeparator.length)
  return { pl: toDisplay(pl, "pl"), en: toDisplay(en, "en") }
}

/** Editable parts → the one template the backend stores and renders. */
export function composeOooTemplate(parts: Record<OooLanguage, string>): string {
  const pl = toCanonical(parts.pl, "pl")
  const en = toCanonical(parts.en, "en")
  return en.trim() ? `${pl.trimEnd()}${oooSeparator}${en.trim()}` : pl
}

function toDisplay(text: string, language: OooLanguage) {
  return oooVariables.reduce((value, variable) =>
    value.replace(new RegExp(`\\{\\{${escape(variable.canonical[language])}\\}\\}`, "g"), `{{${variable.name}}}`), text)
}

function toCanonical(text: string, language: OooLanguage) {
  return oooVariables.reduce((value, variable) =>
    value.replace(new RegExp(`\\{\\{${escape(variable.name)}\\}\\}`, "g"), `{{${variable.canonical[language]}}}`), text)
}

/** Inserts text in place of the selection and returns where the caret lands. */
export function insertAtCursor(text: string, start: number, end: number, insert: string) {
  const from = Math.max(0, Math.min(start, text.length))
  const to = Math.max(from, Math.min(end, text.length))
  return { text: text.slice(0, from) + insert + text.slice(to), caret: from + insert.length }
}

/** Variables the backend would reject, shown before saving. */
export function unknownOooVariables(text: string): string[] {
  const known = new Set<string>(oooVariables.map((variable) => variable.name))
  return [...new Set([...text.matchAll(/\{\{\s*([^}]*?)\s*\}\}/g)].map((match) => match[1]).filter((name) => !known.has(name)))]
}
