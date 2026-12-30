import { fireEvent, render, screen } from "@testing-library/react"
import { beforeEach, describe, expect, it, vi } from "vitest"
import type { ApiTransport } from "@usi/api-client/generated"
import type { InboxMessage } from "@/lib/domain/inbox"
import { createApiInboxRepository } from "@/lib/services/api/inbox-adapter"
import { LanguageProvider } from "@/lib/i18n/provider"
import { MessageReactions, ReactionPicker } from "@/components/cases/message-reactions"

const change = vi.hoisted(() => ({ isPending: false, mutate: vi.fn() }))
vi.mock("@/lib/services/queries", () => ({ useMessageReaction: () => change }))

const message: InboxMessage = { id: "message", kind: "customer", body: "Hello", createdAt: "2026-12-25T10:00:00Z", canReact: true,
  reactions: [{ emoji: "👍", count: 2, own: true, authors: ["Kasia", "Wsparcie"] }, { emoji: "🍕", count: 1, own: false, authors: ["Kasia"] }] }
const show = (node: React.ReactNode) => render(<LanguageProvider initialLanguage="en">{node}</LanguageProvider>)

describe("message reactions (DEC-TEAMS-PERSONAL-001)", () => {
  beforeEach(() => change.mutate.mockClear())

  it("sends the whole intended state behind the service boundary", async () => {
    const request = vi.fn().mockResolvedValue(undefined)
    await createApiInboxRepository({ request } as ApiTransport).setReaction("message", "👍", false)
    expect(request).toHaveBeenCalledWith(expect.objectContaining({ method: "PUT", path: "/api/v1/messages/message/reactions", body: { emoji: "👍", active: false } }))
  })

  it("takes an own reaction back and only shows a reaction the server would not accept", () => {
    show(<MessageReactions message={message} caseId="case" />)
    const own = screen.getByRole("button", { name: "Remove reaction 👍, total 2" })
    expect(own).toHaveAttribute("aria-pressed", "true")
    expect(own).toHaveAttribute("title", "Kasia, Wsparcie")
    fireEvent.click(own)
    expect(change.mutate).toHaveBeenCalledWith({ emoji: "👍", active: false }, expect.anything())
    expect(screen.getAllByRole("button")).toHaveLength(1)
    expect(screen.getByText("🍕 1")).toBeVisible()
  })

  it("offers no action without the server's permission or in read-only history", () => {
    const view = show(<MessageReactions message={{ ...message, canReact: false }} caseId="case" />)
    expect(screen.queryByRole("button")).not.toBeInTheDocument()
    view.rerender(<LanguageProvider initialLanguage="en"><MessageReactions message={message} caseId="case" readOnly /></LanguageProvider>)
    expect(screen.queryByRole("button")).not.toBeInTheDocument()
    view.rerender(<LanguageProvider initialLanguage="en"><MessageReactions message={{ ...message, deleted: true }} caseId="case" /></LanguageProvider>)
    expect(screen.queryByText("🍕 1")).not.toBeInTheDocument()
  })

  it("adds a quick reaction from the picker", async () => {
    show(<ReactionPicker message={message} caseId="case" />)
    fireEvent.click(screen.getByRole("button", { name: "Add reaction" }))
    fireEvent.click(await screen.findByRole("menuitem", { name: "Heart" }))
    expect(change.mutate).toHaveBeenCalledWith({ emoji: "❤️", active: true }, expect.anything())
  })
})
