import { describe, expect, it } from "vitest"
import { composeOooTemplate, insertAtCursor, oooSeparator, splitOooTemplate, unknownOooVariables } from "@/lib/domain/out-of-office"

describe("out-of-office template editing (DEC-SCREEN-REVIEW-P2-001)", () => {
  it("shows Polish variable names and stores the canonical backend variables", () => {
    const stored = "Dzień dobry {{customer_name}}, wracamy {{next_opening_date}} o {{next_opening_time}} ({{timezone}})."
    const parts = splitOooTemplate(stored)
    expect(parts).toEqual({ pl: "Dzień dobry {{klient}}, wracamy {{data_otwarcia}} o {{godzina_otwarcia}} ({{strefa_czasowa}}).", en: "" })
    expect(composeOooTemplate(parts)).toBe(stored)
  })

  it("adds the English version after a separator with the English opening date", () => {
    const template = composeOooTemplate({ pl: "Wracamy {{data_otwarcia}}.\n", en: "  We are back on {{data_otwarcia}}. " })
    expect(template).toBe(`Wracamy {{next_opening_date}}.${oooSeparator}We are back on {{next_opening_date_en}}.`)
    expect(splitOooTemplate(template)).toEqual({ pl: "Wracamy {{data_otwarcia}}.", en: "We are back on {{data_otwarcia}}." })
    expect(composeOooTemplate({ pl: "Tylko PL", en: "   " })).toBe("Tylko PL")
  })

  it("inserts a variable at the caret, replacing a selection", () => {
    expect(insertAtCursor("Dzień dobry !", 12, 12, "{{klient}}")).toEqual({ text: "Dzień dobry {{klient}}!", caret: 22 })
    expect(insertAtCursor("abcdef", 2, 4, "X")).toEqual({ text: "abXef", caret: 3 })
    expect(insertAtCursor("abc", 99, 99, "!")).toEqual({ text: "abc!", caret: 4 })
  })

  it("flags variables the backend would reject", () => {
    expect(unknownOooVariables("{{klient}} {{imie}} {{ data }} {{klient}}")).toEqual(["imie", "data"])
  })
})
