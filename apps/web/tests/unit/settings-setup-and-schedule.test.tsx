import { fireEvent, render, screen, waitFor, within } from "@testing-library/react"
import { beforeEach, describe, expect, it, vi } from "vitest"
import { AdministrationSettingsPage, addBusinessMinutes } from "@/components/settings/administration-settings-page"
import { LanguageProvider } from "@/lib/i18n/provider"
import { allAdministrationPermissions } from "@/lib/domain/administration"
import type { AdministrationSettings, WorkScheduleSettings } from "@/lib/domain/administration"

const fixture = vi.hoisted(() => ({ data: null as AdministrationSettings | null, save: vi.fn() }))
vi.mock("@/lib/services/queries", () => ({
  useAdministrationSettings: () => ({ data: fixture.data, isLoading: false, isError: false, isFetching: false, refetch: vi.fn() }),
  useAdministrationSettingsActions: () => new Proxy({}, { get: () => ({ isPending: false, mutateAsync: fixture.save, reset: vi.fn() }) }),
  useIntegrationResync: () => ({ data: undefined, isLoading: false }),
  useIntegrationResyncActions: () => new Proxy({}, { get: () => ({ isPending: false, mutateAsync: fixture.save }) }),
  useTelegramAccountAvailability: () => ({ data: { available: false, credentialsConfigured: false } }),
  useProviderSetup: () => ({ data: [] }),
  useSenderMode: () => ({ data: undefined }),
  useSenderModeActions: () => new Proxy({}, { get: () => ({ isPending: false, error: null, mutate: vi.fn(), reset: vi.fn() }) }),
  useMailNotificationRules: () => ({ data: [], isError: false, refetch: vi.fn() }),
  useMailActions: () => new Proxy({}, { get: () => ({ isPending: false, mutateAsync: vi.fn() }) }),
  useCustomerUsage: () => ({ data: [] }),
}))

const weekdays = (start: string, end: string, extra: Partial<WorkScheduleSettings["days"][number]> = {}): WorkScheduleSettings["days"] =>
  (["mon", "tue", "wed", "thu", "fri", "sat", "sun"] as const).map((key, index) => ({
    key, label: ["Poniedziałek", "Wtorek", "Środa", "Czwartek", "Piątek", "Sobota", "Niedziela"][index],
    enabled: index < 5, start, end, breakEnabled: false, breakStart: "12:00", breakEnd: "13:00", ...extra,
  }))

function settings(): AdministrationSettings {
  return {
    general: { organizationName: "Fixture", interfaceLanguage: "pl", compactMode: false },
    sla: { firstResponseMinutes: 60, nextResponseMinutes: 30, customerWaitingMinutes: 1440, unclaimedReminderMinutes: 15,
      inProgressReminderMinutes: 30, warningBeforeDeadlineMinutes: 15, repeatedBreachMinutes: 120, businessHoursOnly: true, pauseWhileWaiting: true },
    schedule: { timezone: "Europe/Warsaw", days: weekdays("08:00", "16:00"), exceptions: [] },
    outOfOffice: { enabled: false, template: "Fixture", sendOncePerClosure: true },
    integrations: [{ id: "slack-1", platform: "slack", displayName: "Slack", workspace: "Acme", workspaceId: "T1",
      status: "configuring", health: "unknown", hasSecretReference: true }],
    customers: [{ id: "customer-1", name: "Acme", active: true }],
    channels: [{ id: "c1", platform: "teams", externalChannelId: "x", channelName: "teams-support", customerId: "customer-1",
      customer: "Acme", ignored: false, groupingStrategy: "TEAMS_ROOT_REPLIES", active: true }],
    notifications: [], rolePermissions: [], twoFactorPolicy: "OFF",
  }
}

function open(language: "en" | "pl" = "pl") {
  document.documentElement.lang = language
  return render(<LanguageProvider initialLanguage={language}><AdministrationSettingsPage permissions={allAdministrationPermissions} /></LanguageProvider>)
}

describe("SLA example and business-minute arithmetic follow the saved schedule", () => {
  const monday1630 = new Date(2026, 7, 3, 16, 30)

  it("starts the clock at the next opening when the message arrives after closing", () => {
    expect(addBusinessMinutes(monday1630, 60, settings().schedule!)).toEqual(new Date(2026, 7, 4, 9, 0))
  })

  it("skips the lunch break and closed exception days", () => {
    const schedule: WorkScheduleSettings = { timezone: "UTC", days: weekdays("08:00", "17:00", { breakEnabled: true }),
      exceptions: [{ id: "x", date: "2026-08-04", name: "Holiday", closed: true }] }
    // Monday 16:30 → 30 minutes until 17:00; Tuesday closed; Wednesday 08:00–12:00 gives 240, the last 30 after the break.
    expect(addBusinessMinutes(monday1630, 300, schedule)).toEqual(new Date(2026, 7, 5, 13, 30))
  })

  it("returns null instead of looping when no day is open", () => {
    const schedule: WorkScheduleSettings = { timezone: "UTC", days: weekdays("08:00", "16:00", { enabled: false }), exceptions: [] }
    expect(addBusinessMinutes(monday1630, 15, schedule)).toBeNull()
  })
})

describe("Settings P1 presentation", () => {
  beforeEach(() => { fixture.data = settings(); fixture.save.mockReset().mockResolvedValue(undefined) })

  it("shows a setup checklist with progress and opens the section of a missing step", async () => {
    open("en")
    expect(await screen.findByText("Set up HDInbox")).toBeInTheDocument()
    expect(screen.getByText("3 of 5 steps completed.")).toBeInTheDocument()
    expect(screen.getByRole("progressbar", { name: "Setup progress" })).toHaveAttribute("aria-valuenow", "3")
    const step = document.querySelector('[data-setup-step="integrations"]') as HTMLElement
    fireEvent.click(within(step).getByRole("button", { name: "Go" }))
    expect(await screen.findByRole("tabpanel", { name: "Integrations" })).toBeInTheDocument()
  })

  it("saves a new schedule exception immediately without the weekly Save button", async () => {
    open("en")
    fireEvent.click(screen.getByRole("tab", { name: "Business hours" }))
    const panel = await screen.findByRole("tabpanel", { name: "Business hours" })
    fireEvent.click(within(panel).getByRole("button", { name: "Add" }))
    const dialog = await screen.findByRole("dialog")
    fireEvent.change(within(dialog).getByLabelText("Name"), { target: { value: "Christmas" } })
    fireEvent.change(within(dialog).getByLabelText("Date"), { target: { value: "2026-12-25" } })
    fireEvent.click(within(dialog).getByRole("button", { name: "Add exception" }))
    await waitFor(() => expect(fixture.save).toHaveBeenCalledWith({ key: "schedule", value: expect.objectContaining({
      exceptions: [expect.objectContaining({ name: "Christmas", date: "2026-12-25", closed: true })],
    }) }))
  })

  it("names grouping rules in plain words and puts the repair hint on the integration card", async () => {
    open("en")
    fireEvent.click(screen.getByRole("tab", { name: "Channels" }))
    const channels = await screen.findByRole("tabpanel", { name: "Channels" })
    expect(channels).toHaveTextContent("Post with its replies")
    expect(channels).not.toHaveTextContent("TEAMS_ROOT_REPLIES")
    fireEvent.click(screen.getByRole("tab", { name: "Integrations" }))
    const integrations = await screen.findByRole("tabpanel", { name: "Integrations" })
    const card = integrations.querySelector('[data-integration="slack"]') as HTMLElement
    expect(card.querySelector("[data-integration-repair]")).toHaveTextContent("Finish the setup and enable the integration")
    expect(card).toHaveTextContent("Slack workspace")
    expect(integrations).not.toHaveTextContent(/Workspace \/ tenant|Health check/)
  })
})
