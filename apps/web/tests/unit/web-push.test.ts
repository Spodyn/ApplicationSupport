import { describe, expect, it, vi } from "vitest"
import { readFileSync } from "node:fs"
import { notificationTarget, pushSupport, subscriptionInput, vapidKeyBytes } from "@/lib/domain/push"
import { createPushRepository, mapPushStatus } from "@/lib/services/api/push-adapter"

const environment = { userAgent: "Mozilla/5.0 (Windows NT 10.0)", standalone: false, hasServiceWorker: true, hasPushManager: true, permission: "default" }

describe("Web Push (DEC-WEB-PUSH-001)", () => {
  it("decodes the base64url VAPID key into the raw P-256 point", () => {
    const bytes = vapidKeyBytes("BAEC_w")
    expect([...bytes]).toEqual([4, 1, 2, 255])
  })

  it("sends a subscription only when the browser supplied both encryption keys", () => {
    expect(subscriptionInput({ endpoint: "https://fcm.googleapis.com/x", keys: { p256dh: "p", auth: "a" } }))
      .toEqual({ endpoint: "https://fcm.googleapis.com/x", p256dh: "p", auth: "a" })
    expect(subscriptionInput({ endpoint: "https://fcm.googleapis.com/x", keys: { p256dh: "p" } })).toBeUndefined()
    expect(subscriptionInput({ endpoint: null })).toBeUndefined()
  })

  it("asks iPhone users to install the app first and reports blocked or missing support", () => {
    expect(pushSupport(environment)).toBe("supported")
    expect(pushSupport({ ...environment, userAgent: "Mozilla/5.0 (iPhone; CPU iPhone OS 18_0)" })).toBe("ios_install")
    expect(pushSupport({ ...environment, userAgent: "Mozilla/5.0 (iPhone; CPU iPhone OS 18_0)", standalone: true })).toBe("supported")
    expect(pushSupport({ ...environment, permission: "denied" })).toBe("denied")
    expect(pushSupport({ ...environment, hasPushManager: false })).toBe("unsupported")
    expect(pushSupport({ ...environment, permission: undefined })).toBe("unsupported")
  })

  it("opens only same-origin paths from a notification", () => {
    expect(notificationTarget("/cases?caseId=1")).toBe("/cases?caseId=1")
    expect(notificationTarget("//evil.example/x")).toBe("/cases")
    expect(notificationTarget("https://evil.example/x")).toBe("/cases")
    expect(notificationTarget("/\\evil.example")).toBe("/cases")
    expect(notificationTarget(undefined)).toBe("/cases")
  })

  it("treats a server without a public key as not configured", () => {
    const preferences = { newCase: true, assigned: false, customerReply: true, slaWarning: false }
    expect(mapPushStatus({ enabled: true, subscriptionCount: 0, preferences }).enabled).toBe(false)
    expect(mapPushStatus({ enabled: true, publicKey: "BAEC", subscriptionCount: 2, preferences }))
      .toEqual({ enabled: true, publicKey: "BAEC", subscriptionCount: 2, preferences })
    expect(mapPushStatus({ enabled: false, subscriptionCount: 0 }).preferences).toEqual({ newCase: true, assigned: true, customerReply: true, slaWarning: true })
  })

  it("posts the subscription keys in the contract shape", async () => {
    const request = vi.fn().mockResolvedValue(undefined)
    await createPushRepository({ request }).subscribe({ endpoint: "https://fcm.googleapis.com/x", p256dh: "p", auth: "a" })
    expect(request).toHaveBeenCalledWith({ method: "POST", path: "/api/v1/users/me/push/subscriptions",
      body: { endpoint: "https://fcm.googleapis.com/x", keys: { p256dh: "p", auth: "a" } } })
  })

  it("keeps the service worker network-only for the API while handling push clicks", () => {
    const worker = readFileSync("public/sw.js", "utf8")
    expect(worker).toContain('url.pathname.startsWith("/api/")')
    expect(worker).toContain('addEventListener("push"')
    expect(worker).toContain('addEventListener("notificationclick"')
    expect(worker).not.toMatch(/cache\.put/)
  })
})
