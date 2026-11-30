import { fireEvent, render, screen } from "@testing-library/react"
import { afterEach, describe, expect, it, vi } from "vitest"
import { SnoozeOptions } from "@/components/cases/snooze-options"
import { LanguageProvider } from "@/lib/i18n/provider"
import { localSnoozeDateTime, snoozeCalendarDeadline, validCustomSnooze } from "@/lib/domain/snooze"

afterEach(() => { vi.useRealTimers(); vi.unstubAllEnvs() })

describe("short personal Snooze choices", () => {
  it.each(["en", "pl"] as const)("offers every requested duration and an editable custom time in %s", language => {
    const onMinutes = vi.fn(), onCustom = vi.fn()
    const options = { minutes: 60, until: "2026-11-29T12:01:43", onMinutes, onCustom }
    const view = render(<LanguageProvider initialLanguage={language}><SnoozeOptions {...options} /></LanguageProvider>)
    const labels = language === "en" ? ["1 minute", "5 minutes", "15 minutes", "30 minutes", "1 hour"]
      : ["1 minuta", "5 minut", "15 minut", "30 minut", "1 godzina"]
    labels.forEach(label => fireEvent.click(screen.getByRole("button", {name: label})))
    expect(onMinutes.mock.calls.map(([minutes]) => minutes)).toEqual([1, 5, 15, 30, 60])
    expect(screen.getByRole("button", {name: labels[4]})).toHaveAttribute("aria-pressed", "true")
    expect(screen.queryByRole("textbox")).not.toBeInTheDocument()
    fireEvent.click(screen.getByRole("button", {name: language === "en" ? "Custom date and time" : "Własna data i godzina"}))
    expect(onCustom).toHaveBeenLastCalledWith(options.until)
    view.rerender(<LanguageProvider initialLanguage={language}><SnoozeOptions {...options} minutes={null} /></LanguageProvider>)
    const input = screen.getByLabelText(language === "en" ? "Snooze end date and time" : "Data i godzina zakończenia odłożenia")
    expect(new Date((input as HTMLInputElement).value).getTime()).toBe(new Date(options.until).getTime())
    expect(input).toHaveAttribute("step", "1")
    fireEvent.change(input, {target: {value: "2026-11-29T12:04:59"}})
    expect(new Date(onCustom.mock.lastCall![0]).getTime()).toBe(new Date("2026-11-29T12:04:59").getTime())
  })

  it("retains seconds and validates exact custom boundaries without minute truncation", () => {
    const now = new Date(2026, 10, 29, 12, 0, 43).getTime()
    expect(localSnoozeDateTime(new Date(now + 60_000))).toBe("2026-11-29T12:01:43")
    expect(validCustomSnooze("2026-11-29T12:01:43", now)).toBe(true)
    expect(validCustomSnooze("2026-11-29T12:01:42", now)).toBe(false)
    expect(validCustomSnooze("", now)).toBe(false)
    expect(validCustomSnooze("invalid", now)).toBe(false)
    expect(validCustomSnooze("2026-02-30T12:01:43", now)).toBe(false)
    expect(validCustomSnooze(localSnoozeDateTime(new Date(now + 30 * 86_400_000)), now)).toBe(true)
    expect(validCustomSnooze(localSnoozeDateTime(new Date(now + 30 * 86_400_000 + 1000)), now)).toBe(false)
  })

  it("preserves local clock time for tomorrow and next week at both DST changes", () => {
    for (const date of [new Date(2026, 2, 28, 12, 34, 56), new Date(2026, 9, 24, 12, 34, 56)]) {
      const tomorrow = new Date(snoozeCalendarDeadline(date, 1))
      const nextWeek = new Date(snoozeCalendarDeadline(date, 7))
      expect(tomorrow.getDate()).toBe(date.getDate() + 1)
      expect([tomorrow.getHours(), tomorrow.getMinutes(), tomorrow.getSeconds()]).toEqual([12, 34, 56])
      expect([nextWeek.getHours(), nextWeek.getMinutes(), nextWeek.getSeconds()]).toEqual([12, 34, 56])
      const expected = new Date(date); expected.setDate(expected.getDate() + 7)
      expect(nextWeek.getTime()).toBe(expected.getTime())
    }
  })
})
