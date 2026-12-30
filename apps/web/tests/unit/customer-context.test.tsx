import { fireEvent, render, screen, within } from "@testing-library/react"
import { beforeEach, describe, expect, it, vi } from "vitest"
import { CustomerContext } from "@/components/cases/customer-context"
import { LanguageProvider } from "@/lib/i18n/provider"
import type { InboxCase } from "@/lib/domain/inbox"

const state = vi.hoisted(() => ({
  note: undefined as undefined | { customerId: string; note?: string; updatedAt?: string; updatedBy?: string; version: number },
  history: [] as Array<Partial<InboxCase>>,
  save: vi.fn(),
}))

vi.mock("next/link", () => ({ default: ({ href, children, ...props }: { href: string; children: React.ReactNode }) => <a href={href} {...props}>{children}</a> }))

vi.mock("@/lib/services/queries", () => ({
  useCustomerNote: () => ({ data: state.note, isPending: false, isError: false }),
  useSaveCustomerNote: () => ({ mutate: state.save, reset: vi.fn(), isPending: false, isError: false }),
  useCustomerHistory: () => ({ data: state.history, isPending: false, isError: false }),
}))

const caseItem = (overrides: Partial<InboxCase>): Partial<InboxCase> => ({
  id: "c", reference: "USI-1", platform: "slack", status: "resolved", createdAt: "2026-12-03T09:00:00Z", lastMessagePreview: "", ...overrides,
})

function renderContext() {
  render(<LanguageProvider initialLanguage="pl"><CustomerContext customerId="cust-1" customerName="Acme" currentCaseId="current" /></LanguageProvider>)
}

describe("customer context in the Case panel", () => {
  beforeEach(() => {
    document.documentElement.lang = "pl"
    state.save.mockReset()
    state.note = { customerId: "cust-1", version: 0 }
    state.history = []
  })

  it("lists the customer's other Cases from every channel without the open one", () => {
    state.history = [
      caseItem({ id: "current", reference: "USI-9", platform: "telegram" }),
      caseItem({ id: "a", reference: "USI-8", platform: "teams", status: "waiting_for_customer", lastMessagePreview: "\nFaktura za listopad\ndruga linia" }),
      caseItem({ id: "b", reference: "USI-7", platform: "email", status: "resolved", lastMessagePreview: "Nie działa logowanie" }),
    ]
    renderContext()
    const section = screen.getByRole("region", { name: "Poprzednie zgłoszenia tego klienta" })
    const links = within(section).getAllByRole("link")
    expect(links.map((link) => link.getAttribute("href"))).toEqual(["/cases?caseId=a", "/cases?caseId=b"])
    expect(links[0]).toHaveTextContent("Microsoft Teams")
    expect(links[0]).toHaveTextContent("Faktura za listopad")
    expect(links[0]).not.toHaveTextContent("druga linia")
    expect(links[1]).toHaveTextContent("E-mail")
    expect(section).not.toHaveTextContent("USI-9")
  })

  it("names a deleted last message and a file in the interface language", () => {
    state.history = [
      caseItem({ id: "a", lastMessagePreview: "Message deleted", lastMessageDeleted: true }),
      caseItem({ id: "b", lastMessagePreview: "", lastMessageFile: "faktura.pdf" }),
    ]
    renderContext()
    expect(screen.getByText("Wiadomość została usunięta.")).toBeInTheDocument()
    expect(screen.getByText("Plik: faktura.pdf")).toBeInTheDocument()
    expect(screen.queryByText("Message deleted")).not.toBeInTheDocument()
  })

  it("says when this is the customer's first Case", () => {
    state.history = [caseItem({ id: "current" })]
    renderContext()
    expect(screen.getByText("To pierwsze zgłoszenie tego klienta.")).toBeInTheDocument()
  })

  it("shows the team note with its author and saves edits with the current version", () => {
    state.note = { customerId: "cust-1", note: "klient premium, eskalować do Ani", updatedBy: "Anna Agent", updatedAt: "2026-12-03T10:00:00Z", version: 4 }
    renderContext()
    const section = screen.getByRole("region", { name: "Notatka o kliencie Acme" })
    expect(section).toHaveTextContent("klient premium, eskalować do Ani")
    expect(section).toHaveTextContent("Anna Agent")
    fireEvent.click(within(section).getByRole("button", { name: "Edytuj" }))
    fireEvent.change(within(section).getByRole("textbox", { name: "Notatka o kliencie" }), { target: { value: "klient VIP" } })
    fireEvent.click(within(section).getByRole("button", { name: "Zapisz" }))
    expect(state.save).toHaveBeenCalledWith({ note: "klient VIP", version: 4 }, expect.anything())
  })

  it("invites adding a note when there is none and Escape cancels editing", () => {
    renderContext()
    const section = screen.getByRole("region", { name: "Notatka o kliencie Acme" })
    expect(section).toHaveTextContent("Brak notatki.")
    fireEvent.click(within(section).getByRole("button", { name: "Dodaj" }))
    const editor = within(section).getByRole("textbox", { name: "Notatka o kliencie" })
    fireEvent.keyDown(editor, { key: "Escape" })
    expect(within(section).queryByRole("textbox")).not.toBeInTheDocument()
    expect(state.save).not.toHaveBeenCalled()
  })
})
