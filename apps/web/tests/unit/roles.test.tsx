import { QueryClient, QueryClientProvider } from "@tanstack/react-query"
import { fireEvent, render, screen, waitFor, within } from "@testing-library/react"
import { beforeEach, describe, expect, it, vi } from "vitest"
import UsersRoute from "@/app/users/page"
import StatisticsRoute from "@/app/statistics/page"
import type { AdministrationRole, AdministrationUser } from "@/lib/domain/administration"
import { LanguageProvider } from "@/lib/i18n/provider"
import { managesSettings, visibleNavItems } from "@/lib/navigation"
import { serviceRegistry } from "@/lib/services/registry"

const person = (id: string, role: AdministrationRole, permissions: AdministrationUser["permissions"] = []): AdministrationUser => ({
  id, fullName: `Person ${id}`, email: `${id}@example.test`, role, active: true, presence: "offline", validFrom: "", activeAssignedCases: 0, permissions,
})
const wrap = (node: React.ReactNode) => render(
  <QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>
    <LanguageProvider initialLanguage="en">{node}</LanguageProvider>
  </QueryClientProvider>)

/** The list reacts to a whole pointer gesture, not to a bare click. */
const pick = (option: HTMLElement) => { fireEvent.mouseMove(option); fireEvent.pointerDown(option); fireEvent.mouseUp(option); fireEvent.click(option) }

/** DEC-ROLES-001 */
describe("four roles", () => {
  const signIn = (role: AdministrationRole) => {
    vi.spyOn(serviceRegistry.currentUser, "get").mockResolvedValue({ id: "me", fullName: "Me", email: "me@example.test", role: "admin", presence: "online", createdAt: "2026-12-01T00:00:00Z", effectivePermissions: ["manage_users"] })
    vi.spyOn(serviceRegistry.administrationUsers, "getCurrent").mockResolvedValue(person("me", role, ["manage_users"]))
    vi.spyOn(serviceRegistry.administrationUsers, "list").mockResolvedValue([person("me", role, ["manage_users"]), person("boss", "SUPERADMIN"), person("worker", "USER")])
    vi.spyOn(serviceRegistry.twoFactor, "status").mockResolvedValue({ enabled: true, required: true })
  }
  beforeEach(() => { vi.restoreAllMocks() })
  const editWorker = async () => {
    fireEvent.click(await screen.findByRole("button", { name: "Actions for Person worker" }))
    fireEvent.click(await screen.findByRole("menuitem", { name: "Edit" }))
    return screen.findByRole("dialog")
  }
  const choose = async (dialog: HTMLElement, role: string) => {
    fireEvent.click(within(dialog).getByRole("combobox", { name: "Role" }))
    pick(await screen.findByRole("option", { name: role }))
  }

  it("lets an administrator tick permissions only for a custom account and never touch a superadmin", async () => {
    signIn("ADMIN")
    const save = vi.spyOn(serviceRegistry.administrationUsers, "save").mockResolvedValue(person("worker", "CUSTOM"))
    wrap(<UsersRoute />)
    const dialog = await editWorker()
    expect(screen.queryByRole("button", { name: "Actions for Person boss" })).toBeNull()
    expect(within(dialog).queryByRole("checkbox")).toBeNull()
    fireEvent.click(within(dialog).getByRole("combobox", { name: "Role" }))
    expect((await screen.findAllByRole("option")).map((item) => item.textContent)).toEqual(["User", "Custom", "Administrator"])
    pick(screen.getByRole("option", { name: "Custom" }))
    fireEvent.click(await within(dialog).findByRole("checkbox", { name: "Global statistics" }))
    expect(within(dialog).getAllByRole("checkbox")).toHaveLength(8)
    fireEvent.click(within(dialog).getByRole("button", { name: "Save" }))
    await waitFor(() => expect(save).toHaveBeenCalledWith(expect.objectContaining({ role: "CUSTOM", permissions: ["view_global_statistics"] }), "worker"))
  })

  it("asks a superadmin for a code before giving that role", async () => {
    signIn("SUPERADMIN")
    const save = vi.spyOn(serviceRegistry.administrationUsers, "save").mockResolvedValue(person("worker", "SUPERADMIN"))
    wrap(<UsersRoute />)
    const dialog = await editWorker()
    await choose(dialog, "Superadmin")
    fireEvent.change(await within(dialog).findByLabelText("Your code from the app"), { target: { value: "123 456" } })
    fireEvent.click(within(dialog).getByRole("button", { name: "Save" }))
    await waitFor(() => expect(save).toHaveBeenCalledWith(expect.objectContaining({ role: "SUPERADMIN", permissions: [], twoFactorCode: "123456" }), "worker"))
  })

  it("shows an ordinary user only their own basic numbers", async () => {
    vi.spyOn(serviceRegistry.currentUser, "get").mockResolvedValue({ id: "me", fullName: "Me", email: "me@example.test", role: "agent", presence: "online", createdAt: "2026-12-01T00:00:00Z", effectivePermissions: [] })
    const kpis = { created: 9, resolved: 3, ignored: 0, claimed: 4, backlog: 2, averageFirstResponseMinutes: 12, averageResolutionMinutes: 90 }
    const calculate = vi.spyOn(serviceRegistry.analytics, "calculate").mockResolvedValue({ kpis } as unknown as Awaited<ReturnType<typeof serviceRegistry.analytics.calculate>>)
    wrap(<StatisticsRoute />)
    expect(await screen.findByRole("heading", { name: "My statistics" })).toBeInTheDocument()
    await waitFor(() => expect(document.querySelectorAll("[data-own-statistics] [data-metric]")).toHaveLength(4))
    expect(calculate).toHaveBeenCalledWith(expect.objectContaining({ userId: "me" }))
    expect(screen.queryByText("Customer")).toBeNull()
    expect(screen.queryByRole("button", { name: /Export/ })).toBeNull()
  })

  it("offers each role only the pages it may use", () => {
    const pages = (permissions: string[]) => visibleNavItems({ role: "agent", effectivePermissions: permissions }).map((item) => item.href)
    expect(pages([])).toEqual(["/cases", "/direct-messages", "/statistics", "/settings"])
    expect(managesSettings([])).toBe(false)
    expect(managesSettings(["view_global_statistics", "reassign_cases"])).toBe(false)
    expect(managesSettings(["manage_sla"])).toBe(true)
  })
})
