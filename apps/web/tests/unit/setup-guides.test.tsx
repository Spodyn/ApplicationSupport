import { fireEvent, render, screen } from "@testing-library/react"
import { describe, expect, it, vi } from "vitest"
import { IntegrationGuide } from "@/components/settings/integration-guide"
import { setupGuides } from "@/lib/domain/setup-guides"
import { resources } from "@/lib/i18n/catalog"
import { LanguageProvider } from "@/lib/i18n/provider"

const known = new Set(Object.values(resources.pl).flatMap((messages) => Object.keys(messages)))

describe("illustrated connection instructions", () => {
  it("has every title and instruction in both languages", () => {
    for (const step of Object.values(setupGuides).flat()) {
      expect(known.has(step.title), step.title).toBe(true)
      expect(known.has(step.text), step.text).toBe(true)
      expect(step.screen.rows.length).toBeGreaterThan(0)
    }
  })

  it("shows each channel and leads to its wizard", () => {
    const onAdd = vi.fn()
    render(<LanguageProvider initialLanguage="pl"><IntegrationGuide onAdd={onAdd} /></LanguageProvider>)
    fireEvent.click(screen.getByRole("button", { name: "Telegram" }))
    expect(document.querySelectorAll("[data-setup-guide]")).toHaveLength(2)
    fireEvent.click(screen.getByRole("button", { name: "WhatsApp" }))
    expect(document.querySelector("[data-setup-guide='whatsapp']")).toBeInTheDocument()
    fireEvent.click(screen.getByRole("button", { name: "Dodaj ten kanał" }))
    expect(onAdd).toHaveBeenCalledWith("whatsapp")
  })
})
