import { fireEvent, render, screen, waitFor } from "@testing-library/react"
import { useState } from "react"
import { beforeEach, describe, expect, it, vi } from "vitest"
import { Composer } from "@/components/cases/composer"
import { LanguageProvider } from "@/lib/i18n/provider"
import { mapSavedReplyCatalog } from "@/lib/services/api/saved-replies-adapter"
import {
  fillVariables, formatBusinessHours, formatForPlatform, searchReplies, unresolvedVariables, type SavedReply,
} from "@/lib/domain/saved-replies"
import type { Channel } from "@/lib/domain/shared"

const reply = (overrides: Partial<SavedReply>): SavedReply => ({
  id: overrides.shortcut ?? "id", scope: "team", mine: false, name: "Szablon", language: "pl", body: "Treść", archived: false,
  usageCount: 0, version: 0, editable: false, ...overrides,
})

const catalog = vi.hoisted(() => ({ replies: [] as SavedReply[], recordUse: vi.fn() }))

vi.mock("@/lib/services/queries", () => ({
  useSavedReplies: ({ enabled }: { enabled?: boolean }) => ({
    data: enabled ? { replies: catalog.replies, businessHours: { timezone: "Europe/Warsaw", intervals: [1, 2, 3, 4, 5].map((day) => ({ dayOfWeek: day, start: "08:00", end: "16:00" })) } } : undefined,
    isPending: false, isError: false,
  }),
  useRecordSavedReplyUse: () => ({ mutate: catalog.recordUse }),
}))

describe("saved reply helpers", () => {
  it("fills known variables and keeps missing ones visible instead of sending them empty", () => {
    const result = fillVariables("Dzień dobry {{osoba}}, sprawa {{numer_sprawy}} · {{agent}} · {{nieznana}}", { osoba: "Anna", numer_sprawy: "USI-7", agent: " " })
    expect(result.text).toBe("Dzień dobry Anna, sprawa USI-7 · {{agent}} · {{nieznana}}")
    expect(result.missing).toEqual(["agent"])
    expect(unresolvedVariables(result.text)).toEqual(["agent"])
  })

  it("translates one canonical format into what each channel renders", () => {
    const body = "**Uwaga**\n- krok 1\n- [instrukcja](https://example.test/a)"
    const formats: Record<Channel, { text: string; markdown: boolean }> = {
      slack: { text: "*Uwaga*\n• krok 1\n• <https://example.test/a|instrukcja>", markdown: true },
      teams: { text: body, markdown: true },
      telegram: { text: "Uwaga\n• krok 1\n• instrukcja (https://example.test/a)", markdown: false },
      email: { text: "Uwaga\n• krok 1\n• instrukcja (https://example.test/a)", markdown: false },
      whatsapp: { text: "Uwaga\n• krok 1\n• instrukcja (https://example.test/a)", markdown: false },
      discord: { text: "Uwaga\n• krok 1\n• instrukcja (https://example.test/a)", markdown: false },
    }
    for (const [platform, expected] of Object.entries(formats)) expect(formatForPlatform(body, platform as Channel)).toEqual(expected)
    expect(formatForPlatform("Zwykły tekst", "slack").markdown).toBe(false)
  })

  it("summarises business hours by grouping consecutive days", () => {
    expect(formatBusinessHours({ timezone: "Europe/Warsaw", intervals: [
      ...[1, 2, 3, 4, 5].map((day) => ({ dayOfWeek: day, start: "08:00:00", end: "16:00:00" })),
      { dayOfWeek: 6, start: "09:00", end: "12:00" },
    ] }, "pl")).toBe("pon.–pt. 08:00–16:00, sob. 09:00–12:00")
    expect(formatBusinessHours(undefined, "pl")).toBeUndefined()
  })

  it("searches without diacritics and ranks shortcut prefixes first, skipping archived replies", () => {
    const replies = [
      reply({ shortcut: "zamkniecie", name: "Zamknięcie sprawy" }),
      reply({ shortcut: "potwierdz", name: "Prośba o potwierdzenie", body: "Czy zamknąć?" }),
      reply({ shortcut: "stara", name: "Zamknięcie (stare)", archived: true }),
    ]
    expect(searchReplies(replies, "/zamk").map((item) => item.shortcut)).toEqual(["zamkniecie", "potwierdz"])
    expect(searchReplies(replies, "PROSBA").map((item) => item.shortcut)).toEqual(["potwierdz"])
  })

  it("maps the transport catalog defensively", () => {
    const mapped = mapSavedReplyCatalog({ replies: [{ id: "1", scope: "PERSONAL", mine: true, name: "A", body: "B", language: "en", archived: false, usageCount: 2, version: 3, editable: true }],
      businessHours: { timezone: "Europe/Warsaw", intervals: [{ dayOfWeek: 1, start: "08:00", end: "16:00" }, { dayOfWeek: 2 }] } })
    expect(mapped.replies[0]).toMatchObject({ scope: "personal", language: "en", usageCount: 2 })
    expect(mapped.businessHours?.intervals).toHaveLength(1)
  })
})

function Harness({ platform = "slack", onSend = vi.fn(), onInsert = vi.fn() }: { platform?: Channel; onSend?: () => void; onInsert?: (body: string, markdown: boolean) => void }) {
  const [draft, setDraft] = useState("")
  return (
    <LanguageProvider initialLanguage="pl">
      <Composer noteMode={false} draft={draft} noteDraft="" files={[]} canReply canNote submitting={false} hasContent={Boolean(draft.trim())}
        error={null} replyTarget="Slack" onModeChange={vi.fn()} onDraftChange={setDraft} onNoteChange={vi.fn()} onAddFiles={vi.fn()}
        onRemoveFile={vi.fn()} onSend={onSend}
        savedReplies={{ platform, context: { agent: "Marek", numer_sprawy: "USI-1" }, onInsert: (body, markdown) => { setDraft(body); onInsert(body, markdown) } }} />
    </LanguageProvider>
  )
}

describe("composer saved replies", () => {
  beforeEach(() => {
    document.documentElement.lang = "pl"
    catalog.recordUse.mockReset()
    catalog.replies = [
      reply({ id: "r1", shortcut: "powitanie", name: "Powitanie", body: "Dzień dobry {{osoba}}, tu {{agent}}. **Sprawa** {{numer_sprawy}}." }),
      reply({ id: "r2", shortcut: "pozagodzinami", name: "Poza godzinami", body: "Pracujemy {{godziny_pracy}}." }),
    ]
  })

  it("opens from a slash, inserts the filled and formatted reply and counts its use", async () => {
    const onInsert = vi.fn()
    render(<Harness onInsert={onInsert} />)
    const editor = screen.getByRole("textbox", { name: "Treść odpowiedzi" })
    fireEvent.change(editor, { target: { value: "/poza" } })
    expect(screen.getByRole("listbox", { name: "Gotowe odpowiedzi" })).toBeInTheDocument()
    expect(screen.getAllByRole("option")).toHaveLength(1)
    fireEvent.keyDown(editor, { key: "Enter" })
    expect(onInsert).toHaveBeenCalledWith("Pracujemy pon.–pt. 08:00–16:00.", false)
    expect(catalog.recordUse).toHaveBeenCalledWith("r2")
    expect(screen.queryByRole("listbox")).not.toBeInTheDocument()
  })

  it("blocks sending until every placeholder is filled in", async () => {
    const onSend = vi.fn()
    const onInsert = vi.fn()
    render(<Harness onSend={onSend} onInsert={onInsert} />)
    const editor = screen.getByRole("textbox", { name: "Treść odpowiedzi" }) as HTMLTextAreaElement
    fireEvent.change(editor, { target: { value: "/pow" } })
    fireEvent.keyDown(editor, { key: "Enter" })
    expect(onInsert).toHaveBeenCalledWith("Dzień dobry {{osoba}}, tu Marek. *Sprawa* USI-1.", true)
    expect(screen.getByRole("alert")).toHaveTextContent("Uzupełnij pola przed wysłaniem:")
    expect(screen.getByRole("button", { name: "Wyślij" })).toBeDisabled()
    fireEvent.keyDown(editor, { key: "Enter" })
    expect(onSend).not.toHaveBeenCalled()
    await waitFor(() => expect(editor.value.slice(editor.selectionStart, editor.selectionEnd)).toBe("{{osoba}}"))
    fireEvent.change(editor, { target: { value: "Dzień dobry Anno, tu Marek." } })
    expect(screen.getByRole("button", { name: "Wyślij" })).toBeEnabled()
    fireEvent.keyDown(editor, { key: "Enter" })
    expect(onSend).toHaveBeenCalledTimes(1)
  })

  it("searches from the templates button and Escape closes without inserting", () => {
    const onInsert = vi.fn()
    render(<Harness platform="telegram" onInsert={onInsert} />)
    fireEvent.click(screen.getByRole("button", { name: "Szablony" }))
    const search = screen.getByRole("combobox", { name: "Szukaj gotowej odpowiedzi" })
    fireEvent.change(search, { target: { value: "powit" } })
    expect(screen.getByText("Dzień dobry {{osoba}}, tu Marek. Sprawa USI-1.")).toBeInTheDocument()
    fireEvent.keyDown(search, { key: "Escape" })
    expect(screen.queryByRole("listbox")).not.toBeInTheDocument()
    expect(onInsert).not.toHaveBeenCalled()
  })
})
