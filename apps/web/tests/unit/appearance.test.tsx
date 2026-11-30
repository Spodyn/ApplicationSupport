import { render, screen, waitFor, fireEvent, act } from "@testing-library/react"
import { QueryClient, QueryClientProvider } from "@tanstack/react-query"
import { ThemeProvider } from "next-themes"
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest"
import type { ApiTransport } from "@usi/api-client/generated"
import { resolveAccountAppearance, parseLook, DEFAULT_APPEARANCE, MODE_STORAGE_KEY, OWNER_STORAGE_KEY, type AccountAppearance } from "@/lib/domain/appearance"
import { createAppearanceRepository } from "@/lib/services/api/appearance-adapter"
import { AppearanceProvider } from "@/components/appearance/appearance-provider"
import { AccountAppearanceProvider, useAccountAppearance } from "@/components/appearance/account-appearance"

const service = vi.hoisted(() => ({ get: vi.fn(), save: vi.fn() }))
vi.mock("@/lib/services/registry", () => ({ serviceRegistry: { appearance: service } }))

const unsaved: AccountAppearance = { look: "violet", mode: "dark", saved: false }

describe("account appearance resolution", () => {
  const base = { accountId: "me", server: unsaved, localLook: "violet" as const, localMode: null, localOwner: null }

  it("prefers the stored account choice over anything in the browser", () => {
    expect(resolveAccountAppearance({ ...base, server: { look: "precision", mode: "light", saved: true }, localMode: "dark", localOwner: "me" }))
      .toEqual({ appearance: { look: "precision", mode: "light" }, persist: false })
  })

  it("uses Violet Aura dark when neither the account nor the browser chose", () => {
    expect(resolveAccountAppearance(base)).toEqual({ appearance: DEFAULT_APPEARANCE, persist: false })
  })

  it.each(["light", "dark"])("adopts and stores an unowned explicit %s choice once", (mode) => {
    expect(resolveAccountAppearance({ ...base, localMode: mode })).toEqual({ appearance: { look: "violet", mode }, persist: true })
  })

  it("never inherits another account's local choice", () => {
    expect(resolveAccountAppearance({ ...base, localLook: "precision", localMode: "light", localOwner: "someone-else" }))
      .toEqual({ appearance: DEFAULT_APPEARANCE, persist: false })
  })

  it("keeps and retries this account's own unsaved choice", () => {
    expect(resolveAccountAppearance({ ...base, localLook: "precision", localMode: "light", localOwner: "me" }))
      .toEqual({ appearance: { look: "precision", mode: "light" }, persist: true })
  })

  it("ignores unknown stored values", () => {
    expect(resolveAccountAppearance({ ...base, localMode: "system" })).toEqual({ appearance: DEFAULT_APPEARANCE, persist: false })
    expect(parseLook("<script>")).toBe("violet")
    expect(parseLook(undefined)).toBe("violet")
    expect(parseLook("precision")).toBe("precision")
  })
})

describe("appearance API adapter", () => {
  it("maps the account preference without sending any account identifier", async () => {
    const request = vi.fn().mockResolvedValue({ look: "PRECISION", mode: "LIGHT", saved: true })
    const repository = createAppearanceRepository({ request } as ApiTransport)
    expect(await repository.get()).toEqual({ look: "precision", mode: "light", saved: true })
    await repository.save({ look: "violet", mode: "dark" })
    expect(request).toHaveBeenLastCalledWith(expect.objectContaining({
      method: "PUT", path: "/api/v1/users/me/appearance-preferences", body: { look: "VIOLET", mode: "DARK" },
    }))
    request.mockRejectedValue(new Error("offline"))
    await expect(repository.get()).rejects.toThrow("offline")
  })
})

describe("signed-in appearance", () => {
  beforeEach(() => {
    service.get.mockReset()
    service.save.mockReset().mockImplementation(async (value) => ({ ...value, saved: true }))
    localStorage.clear()
    document.documentElement.className = ""
    window.matchMedia ??= vi.fn().mockReturnValue({ matches: false, addEventListener: vi.fn(), removeEventListener: vi.fn(), addListener: vi.fn(), removeListener: vi.fn() })
  })
  afterEach(() => { document.cookie = "usi-look=; Max-Age=0; Path=/" })

  function Probe() {
    const account = useAccountAppearance()!
    return <>
      <output>{`${account.appearance.look} ${account.appearance.mode} ${account.saveFailed ? "failed" : "ok"}`}</output>
      <button type="button" onClick={() => account.select({ look: "precision" })}>precision</button>
      <button type="button" onClick={() => account.select({ mode: "light" })}>light</button>
    </>
  }

  function open(accountId = "account-a", client = new QueryClient()) {
    return render(
      <ThemeProvider attribute="class" defaultTheme="dark" enableSystem={false} storageKey={MODE_STORAGE_KEY}>
        <AppearanceProvider initialLook="violet">
          <QueryClientProvider client={client}>
            <AccountAppearanceProvider key={accountId} accountId={accountId} fallback={<p>loading</p>}><Probe /></AccountAppearanceProvider>
          </QueryClientProvider>
        </AppearanceProvider>
      </ThemeProvider>,
    )
  }

  it("holds the workspace back until the account theme is on the document", async () => {
    let release: (value: AccountAppearance) => void = () => {}
    service.get.mockReturnValue(new Promise<AccountAppearance>((resolve) => { release = resolve }))
    open()
    expect(screen.getByText("loading")).toBeInTheDocument()
    await act(async () => release({ look: "precision", mode: "light", saved: true }))
    await screen.findByRole("status")
    expect(document.documentElement.dataset.look).toBe("precision")
    expect(document.documentElement.classList.contains("light")).toBe(true)
    expect(document.cookie).toContain("usi-look=precision")
    expect(localStorage.getItem(OWNER_STORAGE_KEY)).toBe("account-a")
    expect(service.save).not.toHaveBeenCalled()
  })

  it("applies each selection immediately and saves look and mode together", async () => {
    // The stub behaves like the server: reads return the last stored choice.
    let stored: AccountAppearance = { look: "violet", mode: "dark", saved: true }
    service.get.mockImplementation(async () => stored)
    service.save.mockImplementation(async (value) => (stored = { ...value, saved: true }))
    open()
    await screen.findByRole("button", { name: "precision" })
    // Record every look painted on the document: a choice must never flash back.
    const painted: string[] = []
    const observer = new MutationObserver(() => painted.push(document.documentElement.dataset.look!))
    observer.observe(document.documentElement, { attributes: true, attributeFilter: ["data-look"] })
    fireEvent.click(screen.getByRole("button", { name: "precision" }))
    expect(document.documentElement.dataset.look).toBe("precision")
    await waitFor(() => expect(service.save).toHaveBeenLastCalledWith({ look: "precision", mode: "dark" }))
    await waitFor(() => expect(screen.getByRole("status")).toHaveTextContent("precision dark ok"))
    fireEvent.click(screen.getByRole("button", { name: "light" }))
    expect(document.documentElement.classList.contains("light")).toBe(true)
    await waitFor(() => expect(service.save).toHaveBeenLastCalledWith({ look: "precision", mode: "light" }))
    await waitFor(() => expect(screen.getByRole("status")).toHaveTextContent("precision light ok"))
    observer.disconnect()
    expect(painted.filter((look) => look !== "precision")).toEqual([])
  })

  it("returns to the stored choice and reports it when a save fails", async () => {
    service.get.mockResolvedValue({ look: "violet", mode: "dark", saved: true })
    service.save.mockRejectedValue(new Error("offline"))
    open()
    fireEvent.click(await screen.findByRole("button", { name: "precision" }))
    await waitFor(() => expect(screen.getByRole("status")).toHaveTextContent("violet dark failed"))
    expect(document.documentElement.dataset.look).toBe("violet")
  })

  it("opens the workspace with the local appearance when the preference cannot be read", async () => {
    service.get.mockRejectedValue(new Error("offline"))
    open()
    expect(await screen.findByRole("status")).toHaveTextContent("violet dark ok")
    expect(service.save).not.toHaveBeenCalled()
  })

  it("keeps the workspace open while an unreadable preference is requested again", async () => {
    const client = new QueryClient({ defaultOptions: { queries: { retry: false } } })
    service.get.mockRejectedValue(new Error("offline"))
    open("account-a", client)
    const workspace = await screen.findByRole("status")
    service.get.mockReturnValue(new Promise<AccountAppearance>(() => {}))
    await act(async () => {
      void client.refetchQueries()
      await new Promise((resolve) => setTimeout(resolve, 20))
    })
    expect(service.get.mock.calls.length).toBeGreaterThan(1)
    expect(screen.queryByText("loading")).not.toBeInTheDocument()
    // The same mounted workspace stays, so drafts and open panels are not lost.
    expect(screen.getByRole("status")).toBe(workspace)
  })

  it("gives a second account the default instead of the first account's choice", async () => {
    localStorage.setItem(MODE_STORAGE_KEY, "light")
    localStorage.setItem(OWNER_STORAGE_KEY, "account-a")
    service.get.mockResolvedValue(unsaved)
    open("account-b")
    await screen.findByRole("status")
    expect(document.documentElement.classList.contains("dark")).toBe(true)
    expect(service.save).not.toHaveBeenCalled()
  })
})
