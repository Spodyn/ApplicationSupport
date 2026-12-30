import { fireEvent, render, screen, waitFor, within } from "@testing-library/react"
import { beforeEach, describe, expect, it, vi } from "vitest"
import { AdministrationSettingsPage } from "@/components/settings/administration-settings-page"
import { LanguageProvider } from "@/lib/i18n/provider"
import { allAdministrationPermissions } from "@/lib/domain/administration"
import type { AdministrationSettings, WorkScheduleSettings } from "@/lib/domain/administration"

const fixture = vi.hoisted(() => ({ data: null as AdministrationSettings | null, save: vi.fn() }))
vi.mock("@/lib/services/queries", () => ({
  useAdministrationSettings: () => ({ data: fixture.data, isLoading: false, isError: false, isFetching: false, refetch: vi.fn() }),
  useAdministrationSettingsActions: () => ({
    saveSection: { isPending: false, mutateAsync: fixture.save },
    setTeamsConversationMode: { isPending: false, mutateAsync: fixture.save },
    setTelegramMonitoring: { isPending: false, mutateAsync: fixture.save },
  }),
  useTelegramAccountAvailability: () => ({ data: { available: false, credentialsConfigured: false } }),
  useProviderSetup: () => ({data: []}),
  useMailNotificationRules: () => ({ data: [], isError: false, refetch: vi.fn() }),
  useMailActions: () => new Proxy({}, { get: () => ({ isPending: false, mutateAsync: vi.fn() }) }),
  useCustomerUsage: () => ({ data: [] }),
}))

function settings(): AdministrationSettings {
  return {
    general: {organizationName: "Fixture", interfaceLanguage: "pl", compactMode: false},
    sla: {firstResponseMinutes: 15, nextResponseMinutes: 30, customerWaitingMinutes: 1440,
      unclaimedReminderMinutes: 15, inProgressReminderMinutes: 30, warningBeforeDeadlineMinutes: 15,
      repeatedBreachMinutes: 120, businessHoursOnly: true, pauseWhileWaiting: true},
    schedule: {timezone: "UTC", days: [], exceptions: []},
    outOfOffice: {enabled: false, template: "Fixture", sendOncePerClosure: true},
    integrations: [{id: "real-teams-id", platform: "teams", displayName: "Configured Teams", workspace: "Sandbox",
      workspaceId: "team", status: "enabled", health: "healthy", hasSecretReference: true}],
    customers: [{id: "real-customer-id", name: "Customer display name", active: true}],
    channels: [
      {id: "mapped", platform: "teams", externalChannelId: "external", channelName: "mapped-channel",
        customerId: "real-customer-id", customer: "Customer display name", ignored: false, groupingStrategy: "TEAMS_ROOT_REPLIES", active: true},
      {id: "unmapped", platform: "slack", externalChannelId: "unmapped", channelName: "unmapped-channel",
        customer: "", ignored: false, groupingStrategy: "SLACK_ROOT_THREAD", active: true},
    ], notifications: [], rolePermissions: [], twoFactorPolicy: "OFF",
  }
}

function open(language: "en" | "pl" = "en") {
  document.documentElement.lang = language
  return render(<LanguageProvider initialLanguage={language}><AdministrationSettingsPage permissions={allAdministrationPermissions} /></LanguageProvider>)
}

describe("Settings follow the permissions of the account", () => {
  beforeEach(() => { fixture.data = settings(); fixture.save.mockReset().mockResolvedValue(undefined) })
  const page = (permissions: string[]) => render(<LanguageProvider initialLanguage="en"><AdministrationSettingsPage permissions={permissions} /></LanguageProvider>)

  it("hides every section the account may not use", () => {
    fixture.data = { ...settings(), schedule: undefined, outOfOffice: undefined, integrations: [], channels: [] }
    page(["manage_sla"])
    expect(screen.getByRole("tab", { name: "SLA" })).toBeInTheDocument()
    for (const name of ["General", "AI and translation", "Customers", "System mail", "Working hours", "Out of office", "Notifications", "Rules", "Integrations", "Channels", "Permissions", "Two-factor sign-in"]) {
      expect(screen.queryByRole("tab", { name }), name).toBeNull()
    }
    expect(document.querySelector("[data-setup-step=integrations]")).toBeNull()
    fireEvent.click(screen.getByRole("tab", { name: "SLA" }))
    expect(screen.getByText("SLA policy")).toBeInTheDocument()
    expect(screen.queryByRole("alert")).toBeNull()
  })

  it("keeps the second step of administrators switched on when the server requires it", () => {
    fixture.data = { ...settings(), twoFactorPolicy: "ADMINS", administratorTwoFactorRequired: true }
    page([...allAdministrationPermissions])
    fireEvent.click(screen.getByRole("tab", { name: "Two-factor sign-in" }))
    const administrators = screen.getByRole("switch", { name: "Required for administrators" })
    expect(administrators).toBeChecked()
    expect(administrators).toHaveAttribute("aria-disabled", "true")
  })

  it("requires two-factor sign-in from administrators or from everyone", async () => {
    const view = page([...allAdministrationPermissions])
    const show = () => fireEvent.click(screen.getByRole("tab", { name: "Two-factor sign-in" }))
    show()
    fireEvent.click(screen.getByRole("switch", { name: "Required for administrators" }))
    await waitFor(() => expect(fixture.save).toHaveBeenLastCalledWith({ key: "twoFactorPolicy", value: "ADMINS" }))
    fireEvent.click(screen.getByRole("switch", { name: "Required for everyone" }))
    await waitFor(() => expect(fixture.save).toHaveBeenLastCalledWith({ key: "twoFactorPolicy", value: "EVERYONE" }))
    view.unmount()
    fixture.data = { ...settings(), twoFactorPolicy: "EVERYONE" }
    page([...allAdministrationPermissions])
    show()
    expect(screen.getByRole("switch", { name: "Required for administrators" })).toBeChecked()
    fireEvent.click(screen.getByRole("switch", { name: "Required for everyone" }))
    await waitFor(() => expect(fixture.save).toHaveBeenLastCalledWith({ key: "twoFactorPolicy", value: "ADMINS" }))
  })
})

describe("Settings shows authoritative names and valid configuration choices", () => {
  beforeEach(() => { fixture.data = settings(); fixture.save.mockReset().mockResolvedValue(undefined) })

  it.each(["en", "pl"] as const)("offers Closed, Custom and All day and can configure all seven days in %s", async language => {
    fixture.data!.schedule!.days = ["mon", "tue", "wed", "thu", "fri", "sat", "sun"].map((key, index) => ({
      key: key as WorkScheduleSettings["days"][number]["key"],
      label: ["Poniedziałek", "Wtorek", "Środa", "Czwartek", "Piątek", "Sobota", "Niedziela"][index],
      enabled: index < 5, start: "09:00", end: "17:00", breakEnabled: false, breakStart: "12:00", breakEnd: "13:00",
    }))
    open(language)
    fireEvent.click(screen.getByRole("tab", {name: language === "en" ? "Business hours" : "Godziny pracy"}))
    const panel = await screen.findByRole("tabpanel", {name: language === "en" ? "Business hours" : "Godziny pracy"})
    const monday = within(panel).getByRole("combobox", {name: language === "en" ? "Monday: day mode" : "Poniedziałek: tryb dnia"})
    expect(monday).toHaveTextContent(language === "en" ? "Custom working hours" : "Własne godziny pracy")
    fireEvent.click(within(panel).getByRole("button", {name: language === "en" ? "Set all days to All day (24/7)" : "Ustaw wszystkie dni na Cały dzień (24/7)"}))
    expect(monday).toHaveTextContent(language === "en" ? "All day" : "Cały dzień")
    fireEvent.click(within(panel).getByRole("button", {name: language === "en" ? "Save changes" : "Zapisz zmiany"}))
    await waitFor(() => expect(fixture.save).toHaveBeenCalledWith({key: "schedule", value: expect.objectContaining({
      days: expect.arrayContaining([expect.objectContaining({key: "sun", enabled: true, start: "00:00", end: "24:00", breakEnabled: false})]),
    })}))
    expect(fixture.save.mock.calls[0][0].value.days).toHaveLength(7)
  })

  it.each(["en", "pl"] as const)("shows mapped and unmapped customer names before opening a selector in %s", async language => {
    open(language)
    fireEvent.click(screen.getByRole("tab", {name: language === "en" ? "Channels" : "Kanały"}))
    const panel = await screen.findByRole("tabpanel", {name: language === "en" ? "Channels" : "Kanały"})
    const mapped = within(panel).getByRole("row", {name: /Microsoft Teams/})
    expect(within(mapped).getByRole("combobox", {name: `${language === "en" ? "Customer" : "Klient"}: mapped-channel`})).toHaveTextContent("Customer display name")
    const unmapped = within(panel).getByRole("row", {name: /Slack/})
    expect(within(unmapped).getByRole("combobox")).toHaveTextContent(language === "en" ? "Unassigned" : "Nie przypisano")
    expect(panel).not.toHaveTextContent(/real-customer-id|__unmapped__/)
  })

  it("retains the name of an existing inactive customer without offering a new inactive assignment", async () => {
    fixture.data!.customers[0].active = false
    open()
    fireEvent.click(screen.getByRole("tab", {name: "Channels"}))
    const panel = await screen.findByRole("tabpanel", {name: "Channels"})
    expect(within(panel).getByRole("row", {name: /Microsoft Teams/})).toHaveTextContent("Customer display name")
    fireEvent.click(within(panel).getByRole("row", {name: /Microsoft Teams/}).querySelector("button")!)
    expect(screen.queryByRole("option", {name: "Customer display name"})).not.toBeInTheDocument()
  })

  it.each(["en", "pl"] as const)("uses the real configured Teams identity when creating a destination in %s", async language => {
    open(language)
    fireEvent.click(screen.getByRole("tab", {name: language === "en" ? "Notifications" : "Powiadomienia"}))
    fireEvent.click(await screen.findByRole("button", {name: language === "en" ? "Add destination" : "Dodaj cel"}))
    const dialog = await screen.findByRole("dialog")
    expect(within(dialog).getByRole("combobox")).toHaveTextContent("Microsoft Teams · Sandbox")
    fireEvent.change(within(dialog).getByRole("textbox", {name: language === "en" ? "Name" : "Nazwa"}), {target: {value: "Fixture alerts"}})
    fireEvent.change(within(dialog).getByRole("textbox", {name: language === "en" ? "Destination channel" : "Kanał docelowy"}), {target: {value: "sandbox-channel"}})
    fireEvent.click(within(dialog).getByRole("button", {name: language === "en" ? "Save" : "Zapisz"}))
    await waitFor(() => expect(fixture.save).toHaveBeenCalledWith({key: "notifications", value: [expect.objectContaining({integrationId: "real-teams-id", provider: "teams"})]}))
  })

  it("does not permit saving a destination without a configured integration", async () => {
    fixture.data!.integrations = []
    open()
    fireEvent.click(screen.getByRole("tab", {name: "Notifications"}))
    fireEvent.click(await screen.findByRole("button", {name: "Add destination"}))
    const dialog = await screen.findByRole("dialog")
    fireEvent.change(within(dialog).getByRole("textbox", {name: "Name"}), {target: {value: "Fixture alerts"}})
    fireEvent.change(within(dialog).getByRole("textbox", {name: "Destination channel"}), {target: {value: "sandbox-channel"}})
    expect(within(dialog).getByRole("button", {name: "Save"})).toBeDisabled()
    expect(fixture.save).not.toHaveBeenCalled()
    expect(dialog).not.toHaveTextContent("int-slack")
  })

  it("preserves a draft but blocks saving after its configured integration disappears", async () => {
    const view = open()
    fireEvent.click(screen.getByRole("tab", {name: "Notifications"}))
    fireEvent.click(await screen.findByRole("button", {name: "Add destination"}))
    const dialog = await screen.findByRole("dialog")
    fireEvent.change(within(dialog).getByRole("textbox", {name: "Name"}), {target: {value: "Unsent configuration"}})
    fireEvent.change(within(dialog).getByRole("textbox", {name: "Destination channel"}), {target: {value: "sandbox-channel"}})
    expect(within(dialog).getByRole("button", {name: "Save"})).toBeEnabled()
    fixture.data = {...fixture.data!, integrations: []}
    view.rerender(<LanguageProvider initialLanguage="en"><AdministrationSettingsPage permissions={allAdministrationPermissions} /></LanguageProvider>)
    expect(within(dialog).getByRole("textbox", {name: "Name"})).toHaveValue("Unsent configuration")
    expect(within(dialog).getByRole("button", {name: "Save"})).toBeDisabled()
    expect(fixture.save).not.toHaveBeenCalled()
  })

  it.each(["en", "pl"] as const)("localizes every timestamp in the SLA example in %s", async language => {
    open(language)
    fireEvent.click(screen.getByRole("tab", {name: "SLA"}))
    const panel = await screen.findByRole("tabpanel", {name: "SLA"})
    if (language === "en") {
      expect(panel).not.toHaveTextContent("pon.")
      expect(panel).toHaveTextContent(/Mon.*16:30/)
    } else expect(panel).toHaveTextContent(/pon.*16:30/)
  })
})
