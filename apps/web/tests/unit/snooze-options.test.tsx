import { fireEvent, render, screen } from "@testing-library/react"
import { afterEach, describe, expect, it, vi } from "vitest"
import { SnoozeOptions } from "@/components/cases/snooze-options"
import { LanguageProvider } from "@/lib/i18n/provider"
import { businessPresetDeadline, localSnoozeDateTime, validCustomSnooze } from "@/lib/domain/snooze"

afterEach(() => { vi.useRealTimers(); vi.unstubAllEnvs() })

describe("short personal Snooze choices", () => {
  it.each(["en", "pl"] as const)("offers every requested duration and an editable custom time in %s", language => {
    const onMinutes = vi.fn(), onCustom = vi.fn(), onPreset = vi.fn()
    const options = { minutes: 60, preset: null, until: "2026-11-29T12:01:43", onMinutes, onPreset, onCustom }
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

  it.each(["en", "pl"] as const)("keeps Tomorrow and Next week selected as business presets in %s", language => {
    const onMinutes = vi.fn(), onCustom = vi.fn(), onPreset = vi.fn()
    const options = { minutes: null, preset: null, until: "2026-11-29T12:01:43", onMinutes, onPreset, onCustom }
    const view = render(<LanguageProvider initialLanguage={language}><SnoozeOptions {...options} /></LanguageProvider>)
    const [tomorrow, nextWeek, custom] = language === "en" ? ["Tomorrow", "Next week", "Custom date and time"]
      : ["Jutro", "W przyszłym tygodniu", "Własna data i godzina"]
    fireEvent.click(screen.getByRole("button", {name: tomorrow}))
    fireEvent.click(screen.getByRole("button", {name: nextWeek}))
    expect(onPreset.mock.calls.map(([preset]) => preset)).toEqual(["TOMORROW", "NEXT_WEEK"])
    expect(onCustom).not.toHaveBeenCalled()
    view.rerender(<LanguageProvider initialLanguage={language}><SnoozeOptions {...options} preset="TOMORROW" /></LanguageProvider>)
    expect(screen.getByRole("button", {name: tomorrow})).toHaveAttribute("aria-pressed", "true")
    expect(screen.getByRole("button", {name: custom})).toHaveAttribute("aria-pressed", "false")
    expect(screen.queryByRole("textbox")).not.toBeInTheDocument()
    expect(document.querySelector("[data-snooze-preset-description]")).toHaveTextContent(language === "en"
      ? "Until business hours open on the next working day." : "Do początku godzin pracy następnego dnia roboczego.")
    view.rerender(<LanguageProvider initialLanguage={language}><SnoozeOptions {...options} preset="NEXT_WEEK" /></LanguageProvider>)
    expect(screen.getByRole("button", {name: nextWeek})).toHaveAttribute("aria-pressed", "true")
    expect(screen.getByRole("button", {name: tomorrow})).toHaveAttribute("aria-pressed", "false")
  })

  it("previews business presets over weekday openings in local civil time across DST", () => {
    // Wednesday evening -> Thursday 09:00; Friday -> Monday 09:00; Monday -> next Monday.
    expect(businessPresetDeadline(new Date(2026, 11, 2, 20, 15), "TOMORROW")).toEqual(new Date(2026, 11, 3, 9))
    expect(businessPresetDeadline(new Date(2026, 11, 4, 19), "TOMORROW")).toEqual(new Date(2026, 11, 7, 9))
    expect(businessPresetDeadline(new Date(2026, 11, 3, 6), "TOMORROW")).toEqual(new Date(2026, 11, 4, 9))
    expect(businessPresetDeadline(new Date(2026, 11, 2, 20, 15), "NEXT_WEEK")).toEqual(new Date(2026, 11, 7, 9))
    expect(businessPresetDeadline(new Date(2026, 11, 7, 11), "NEXT_WEEK")).toEqual(new Date(2026, 11, 14, 9))
    expect(businessPresetDeadline(new Date(2026, 2, 26, 12), "NEXT_WEEK")).toEqual(new Date(2026, 2, 30, 9))
    expect(businessPresetDeadline(new Date(2026, 9, 23, 12), "NEXT_WEEK")).toEqual(new Date(2026, 9, 26, 9))
  })
})
