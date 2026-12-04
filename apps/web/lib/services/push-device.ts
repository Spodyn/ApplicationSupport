import { pushSupport, subscriptionInput, vapidKeyBytes, type PushSupport } from "@/lib/domain/push"
import type { PushRepository } from "./push"

/** Browser side of DEC-WEB-PUSH-001: the Notification permission and this device's PushManager subscription. */

export function currentPushSupport(): PushSupport {
  if (typeof window === "undefined") return "unsupported"
  const standalone = window.matchMedia?.("(display-mode: standalone)").matches
    || (navigator as Navigator & { standalone?: boolean }).standalone === true
  return pushSupport({
    userAgent: navigator.userAgent,
    standalone,
    hasServiceWorker: "serviceWorker" in navigator,
    hasPushManager: "PushManager" in window,
    permission: typeof Notification === "undefined" ? undefined : Notification.permission,
  })
}

const activationTimeoutMs = 10_000

/** Registers the worker (idempotent) and waits, at most ten seconds, for it to become active. */
async function activeRegistration(): Promise<ServiceWorkerRegistration> {
  await navigator.serviceWorker.register("/sw.js", { scope: "/", updateViaCache: "none" })
  let timer: ReturnType<typeof setTimeout> | undefined
  const timeout = new Promise<never>((_, reject) => {
    timer = setTimeout(() => reject(new Error("The service worker did not become active")), activationTimeoutMs)
  })
  try {
    return await Promise.race([navigator.serviceWorker.ready, timeout])
  } finally {
    clearTimeout(timer)
  }
}

/** The endpoint this device is subscribed with, or null; reads the existing registration without waiting for one. */
export async function deviceEndpoint(): Promise<string | null> {
  if (currentPushSupport() !== "supported") return null
  const registration = await navigator.serviceWorker.getRegistration("/")
  const subscription = await registration?.pushManager.getSubscription()
  return subscription?.endpoint ?? null
}

export class PushPermissionDenied extends Error {
  constructor() { super("Notification permission was not granted") }
}

export async function enableDevicePush(repository: PushRepository, publicKey: string): Promise<string> {
  if (await Notification.requestPermission() !== "granted") throw new PushPermissionDenied()
  const manager = (await activeRegistration()).pushManager
  const existing = await manager.getSubscription()
  const subscription = existing ?? await manager.subscribe({ userVisibleOnly: true, applicationServerKey: vapidKeyBytes(publicKey) })
  const input = subscriptionInput(subscription.toJSON())
  if (!input) {
    await subscription.unsubscribe()
    throw new Error("The browser returned a push subscription without encryption keys")
  }
  await repository.subscribe(input)
  return input.endpoint
}

export async function disableDevicePush(repository: PushRepository): Promise<void> {
  const registration = await navigator.serviceWorker.getRegistration("/")
  const subscription = await registration?.pushManager.getSubscription()
  if (!subscription) return
  await repository.unsubscribe(subscription.endpoint)
  await subscription.unsubscribe()
}
