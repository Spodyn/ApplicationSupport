import { beforeEach, describe, expect, it, vi } from "vitest"
import { apiCurrentUserRepository } from "@/lib/services/api/auth-adapter"
import { AuthenticationRequiredError, TwoFactorRequiredError } from "@/lib/services/current-user"

const session = {
  id: "018f0000-0000-7000-8000-000000000064",
  email: "agent@example.com",
  displayName: "Agent Testowy",
  role: "USER",
  createdAt: "2026-08-29T00:00:00Z",
  effectivePermissions: [],
}

describe("auth API adapter", () => {
  beforeEach(() => {
    vi.restoreAllMocks()
    document.cookie = "XSRF-TOKEN=e2e-csrf; Path=/"
  })

  it("maps the canonical current session without browser credential storage", async () => {
    const storageWrite = vi.spyOn(Storage.prototype, "setItem")
    vi.stubGlobal(
      "fetch",
      vi.fn().mockResolvedValue(
        new Response(JSON.stringify(session), {
          status: 200,
          headers: { "content-type": "application/json" },
        }),
      ),
    )

    await expect(apiCurrentUserRepository.get()).resolves.toMatchObject({
      id: session.id,
      fullName: "Agent Testowy",
      email: "agent@example.com",
      role: "agent",
      presence: "online",
      effectivePermissions: [],
    })
    expect(storageWrite).not.toHaveBeenCalled()
  })

  it.each([["USER", "agent"], ["CUSTOM", "custom"], ["ADMIN", "admin"], ["SUPERADMIN", "superadmin"]])("maps the role %s to %s", async (role, expected) => {
    vi.stubGlobal("fetch", vi.fn().mockImplementation(async () => new Response(
      JSON.stringify({ ...session, role }),
      { status: 200, headers: { "content-type": "application/json" } },
    )))

    await expect(apiCurrentUserRepository.get()).resolves.toMatchObject({ role: expected })
  })

  it("opens a company with the one-time link", async () => {
    const fetchMock = vi.fn().mockImplementation(async () => new Response(
      JSON.stringify({ ...session, role: "SUPERADMIN" }), { status: 200, headers: { "content-type": "application/json" } }))
    vi.stubGlobal("fetch", fetchMock)

    await expect(apiCurrentUserRepository.enter("test-only-entry-value")).resolves.toMatchObject({ role: "superadmin" })
    expect(String(fetchMock.mock.calls.at(-1)![0])).toContain("/api/v1/auth/entry")
  })

  it("asks for the code when a new password is set and two-step sign-in is on", async () => {
    vi.stubGlobal("fetch", vi.fn().mockImplementation(async () => new Response(
      JSON.stringify({ code: "TWO_FACTOR_REQUIRED", title: "Two-factor code required", status: 401, detail: "Enter the code.", correlationId: "test-correlation" }),
      { status: 401, headers: { "content-type": "application/problem+json" } },
    )))

    await expect(apiCurrentUserRepository.completeCredential({ token: "test-only-token", password: "test-only-credential" })).rejects.toBeInstanceOf(TwoFactorRequiredError)
  })

  it("passes on any other refusal of a new password", async () => {
    vi.stubGlobal("fetch", vi.fn().mockImplementation(async (_url: string, init?: RequestInit) => init?.method === "POST"
      ? new Response(
        JSON.stringify({ code: "VALIDATION_FAILED", title: "Invalid link", status: 400, detail: "The link has expired.", correlationId: "test-correlation" }),
        { status: 400, headers: { "content-type": "application/problem+json" } },
      )
      : new Response(JSON.stringify(session), { status: 200, headers: { "content-type": "application/json" } })))

    await expect(apiCurrentUserRepository.completeCredential({ token: "test-only-token", password: "test-only-credential" })).rejects.toMatchObject({ status: 400 })
  })

  it("asks for the code when the password is right but two-step sign-in is on", async () => {
    vi.stubGlobal("fetch", vi.fn().mockImplementation(async () => new Response(
      JSON.stringify({ code: "TWO_FACTOR_REQUIRED", title: "Two-factor code required", status: 401, detail: "Enter the code.", correlationId: "test-correlation" }),
      { status: 401, headers: { "content-type": "application/problem+json" } },
    )))

    await expect(apiCurrentUserRepository.login({ email: "agent@example.com", password: "test-only-credential" })).rejects.toBeInstanceOf(TwoFactorRequiredError)
  })

  it("primes CSRF and sends the cookie token on login", async () => {
    const fetchMock = vi
      .fn()
      .mockResolvedValueOnce(
        new Response(
          JSON.stringify({
            code: "AUTHENTICATION_REQUIRED",
            title: "Authentication required",
            status: 401,
            detail: "Authentication is required to access this resource.",
            correlationId: "test-correlation",
          }),
          {
            status: 401,
            headers: { "content-type": "application/problem+json" },
          },
        ),
      )
      .mockResolvedValueOnce(
        new Response(JSON.stringify(session), {
          status: 200,
          headers: { "content-type": "application/json" },
        }),
      )
    vi.stubGlobal("fetch", fetchMock)

    await apiCurrentUserRepository.login({
      email: "agent@example.com",
      password: "test-only-credential",
    })

    expect(fetchMock).toHaveBeenCalledTimes(2)
    const loginInit = fetchMock.mock.calls[1]?.[1] as RequestInit
    expect(fetchMock.mock.calls[1]?.[0]).toBe("/api/v1/auth/login")
    expect(loginInit.method).toBe("POST")
    expect(loginInit.body).toBe(JSON.stringify({ email: "agent@example.com", password: "test-only-credential" }))
    expect(loginInit.cache).toBe("no-store")
    expect(loginInit.credentials).toBe("same-origin")
    expect(new Headers(loginInit.headers).get("X-XSRF-TOKEN")).toBe("e2e-csrf")
  })

  it("completes an invitation or reset through the single credential endpoint after priming CSRF", async () => {
    const fetchMock = vi
      .fn()
      .mockResolvedValueOnce(
        new Response(JSON.stringify({ code: "AUTHENTICATION_REQUIRED", title: "Authentication required", status: 401 }), {
          status: 401,
          headers: { "content-type": "application/problem+json" },
        }),
      )
      .mockResolvedValueOnce(new Response(null, { status: 204 }))
    vi.stubGlobal("fetch", fetchMock)

    await apiCurrentUserRepository.completeCredential({ token: "test-only-reset-link-0123456789", password: "test-only-credential" })

    expect(fetchMock).toHaveBeenCalledTimes(2)
    expect(fetchMock.mock.calls[0]?.[0]).toBe("/api/v1/auth/me")
    const init = fetchMock.mock.calls[1]?.[1] as RequestInit
    expect(fetchMock.mock.calls[1]?.[0]).toBe("/api/v1/auth/credentials/complete")
    expect(init.method).toBe("POST")
    expect(init.body).toBe(JSON.stringify({ token: "test-only-reset-link-0123456789", password: "test-only-credential" }))
    expect(new Headers(init.headers).get("X-XSRF-TOKEN")).toBe("e2e-csrf")
  })

  it("requests a password reset with a trimmed address after priming CSRF", async () => {
    const fetchMock = vi
      .fn()
      .mockResolvedValueOnce(
        new Response(JSON.stringify({ code: "AUTHENTICATION_REQUIRED", title: "Authentication required", status: 401 }), {
          status: 401,
          headers: { "content-type": "application/problem+json" },
        }),
      )
      .mockResolvedValueOnce(new Response(null, { status: 202 }))
    vi.stubGlobal("fetch", fetchMock)

    await apiCurrentUserRepository.requestPasswordReset("  agent@example.com ")

    expect(fetchMock).toHaveBeenCalledTimes(2)
    const init = fetchMock.mock.calls[1]?.[1] as RequestInit
    expect(fetchMock.mock.calls[1]?.[0]).toBe("/api/v1/auth/password-reset/request")
    expect(init.method).toBe("POST")
    expect(init.body).toBe(JSON.stringify({ email: "agent@example.com" }))
    expect(new Headers(init.headers).get("X-XSRF-TOKEN")).toBe("e2e-csrf")
  })

  it("maps a generic 401 to the service-level authentication error", async () => {
    vi.stubGlobal(
      "fetch",
      vi.fn().mockResolvedValue(
        new Response(
          JSON.stringify({
            code: "AUTHENTICATION_REQUIRED",
            title: "Authentication required",
            status: 401,
            detail: "Authentication is required to access this resource.",
            correlationId: "test-correlation",
          }),
          {
            status: 401,
            headers: { "content-type": "application/problem+json" },
          },
        ),
      ),
    )

    await expect(apiCurrentUserRepository.get()).rejects.toBeInstanceOf(
      AuthenticationRequiredError,
    )
  })
})
