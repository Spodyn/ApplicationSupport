import { useState } from "react"
import { QueryClient, QueryClientProvider } from "@tanstack/react-query"
import { fireEvent, render, screen, waitFor } from "@testing-library/react"
import userEvent from "@testing-library/user-event"
import { afterEach, describe, expect, test, vi } from "vitest"
import { Composer } from "@/components/cases/composer"
import { RichMessage } from "@/components/cases/rich-message"
import { LanguageProvider } from "@/lib/i18n/provider"
import { serviceRegistry } from "@/lib/services/registry"

describe("formatted messages", () => {
  test("shows formatting as on the provider and never as markup", () => {
    const { container } = render(<RichMessage slack content={"**b** _i_ ++u++ ~~s~~ `:eyes:` :eyes:\n> q\n```\n<b>x</b>\n```\n[@here](mention:%21here) [a](https://example.test/) [x](javascript:alert) <img src=x>"} />)
    expect(["strong", "em", "u", "s", "code", "blockquote", "pre"].map((tag) => container.querySelector(tag)?.textContent)).toEqual(["b", "i", "u", "s", ":eyes:", "q", "<b>x</b>"])
    expect(container.textContent).toContain("👀")
    expect(container.querySelector("[data-mention=group]")?.textContent).toBe("@here")
    expect(container.querySelectorAll("a")).toHaveLength(1)
    expect(container.querySelector("img")).toBeNull()
  })
})

function Harness({ onSend = vi.fn() }: { onSend?: () => void }) {
  const [draft, setDraft] = useState("")
  const [mentions, setMentions] = useState<Record<string, string>>({})
  return <QueryClientProvider client={new QueryClient()}><LanguageProvider initialLanguage="pl">
    <Composer noteMode={false} draft={draft} noteDraft="" files={[]} canReply canNote submitting={false} hasContent={Boolean(draft)} error={null} replyTarget="Slack"
      onModeChange={vi.fn()} onDraftChange={setDraft} onNoteChange={vi.fn()} onAddFiles={vi.fn()} onRemoveFile={vi.fn()} onSend={onSend}
      formatting={{ slack: true, mentionCaseId: "case", mentions, onMention: (target) => setMentions({ ...mentions, [target.name]: target.id }) }} />
  </LanguageProvider></QueryClientProvider>
}

describe("formatting a reply", () => {
  afterEach(() => vi.restoreAllMocks())

  test("toolbar and shortcut format the selection and the preview shows the result", async () => {
    const { container } = render(<Harness />)
    const field = screen.getByLabelText<HTMLTextAreaElement>("Treść odpowiedzi")
    await userEvent.type(field, "bardzo ważne")
    field.setSelectionRange(7, 12)
    fireEvent.click(screen.getByRole("button", { name: "Pogrubienie" }))
    expect(field.value).toBe("bardzo **ważne**")
    expect(container.querySelector("[data-reply-preview] strong")?.textContent).toBe("ważne")
    await waitFor(() => expect(field.selectionStart).toBe(9))
    fireEvent.keyDown(field, { key: "b", ctrlKey: true })
    expect(field.value).toBe("bardzo ważne")
    expect(container.querySelector("[data-reply-preview]")).toBeNull()
  })

  test("picks a person after @ with the keyboard without sending", async () => {
    vi.spyOn(serviceRegistry.inbox, "getMentionTargets").mockResolvedValue([
      { id: "U1", name: "Ada Nowak", kind: "PERSON" }, { id: "U2", name: "Łukasz Kot", kind: "PERSON" }, { id: "!here", name: "here", kind: "GROUP" },
    ])
    const onSend = vi.fn()
    const { container } = render(<Harness onSend={onSend} />)
    const field = screen.getByLabelText<HTMLTextAreaElement>("Treść odpowiedzi")
    await userEvent.type(field, "Hej @luk")
    expect(await screen.findByRole("option", { name: /Łukasz Kot/ })).toBeVisible()
    await userEvent.keyboard("{Enter}")
    expect(field.value).toBe("Hej @Łukasz Kot ")
    expect(onSend).not.toHaveBeenCalled()
    expect(container.querySelector("[data-reply-preview] .usi-mention")?.textContent).toBe("@Łukasz Kot")
  })
})
