/**
 * DEC-WEB-PUSH-001: Web Push notifications. The server holds the VAPID keys and decides what to send; the browser
 * only subscribes this device and chooses which kinds it wants. Notification text carries metadata, never message
 * bodies, and clicking it opens the Case inside this application.
 */

export type PushKind = "newCase" | "assigned" | "customerReply" | "slaWarning"

export type PushPreferences = Record<PushKind, boolean>

export interface PushStatus {
  /** False when the server has no VAPID keys configured; the card then explains that push is off. */
  enabled: boolean
  publicKey?: string
  subscriptionCount: number
  preferences: PushPreferences
}

export interface PushSubscriptionInput {
  endpoint: string
  p256dh: string
  auth: string
}

export const pushKinds: readonly { kind: PushKind; label: string; description: string }[] = [
  { kind: "newCase", label: "Nowa sprawa", description: "Gdy przychodzi sprawa, której nikt jeszcze nie przejął." },
  { kind: "assigned", label: "Przypisanie do mnie", description: "Gdy ktoś inny przekaże Ci sprawę." },
  { kind: "customerReply", label: "Odpowiedź klienta", description: "Gdy klient odpisze w Twojej sprawie." },
  { kind: "slaWarning", label: "Zbliża się termin SLA", description: "Gdy do terminu odpowiedzi zostaje niewiele czasu." },
]

export const defaultPushPreferences: PushPreferences = { newCase: true, assigned: true, customerReply: true, slaWarning: true }

/** VAPID public key (base64url, uncompressed P-256 point) → the bytes `pushManager.subscribe` expects. */
export function vapidKeyBytes(key: string): Uint8Array<ArrayBuffer> {
  const base64 = key.replace(/-/g, "+").replace(/_/g, "/").padEnd(Math.ceil(key.length / 4) * 4, "=")
  const raw = atob(base64)
  const bytes = new Uint8Array(new ArrayBuffer(raw.length))
  for (let index = 0; index < raw.length; index += 1) bytes[index] = raw.charCodeAt(index)
  return bytes
}

/** A browser subscription → what the server stores; undefined when the browser gave no encryption keys. */
export function subscriptionInput(json: { endpoint?: string | null; keys?: Record<string, string> }): PushSubscriptionInput | undefined {
  const endpoint = json.endpoint ?? ""
  const p256dh = json.keys?.p256dh ?? ""
  const auth = json.keys?.auth ?? ""
  return endpoint && p256dh && auth ? { endpoint, p256dh, auth } : undefined
}

export type PushSupport = "supported" | "unsupported" | "ios_install" | "denied"

/**
 * What this device can do. iPhone and iPad Safari deliver Web Push only to an app added to the home screen, so
 * there the card asks for that first instead of showing a button that cannot work.
 */
export function pushSupport(environment: {
  userAgent: string
  standalone: boolean
  hasServiceWorker: boolean
  hasPushManager: boolean
  permission?: string
}): PushSupport {
  const ios = /iPhone|iPad|iPod/.test(environment.userAgent)
  if (ios && !environment.standalone) return "ios_install"
  if (!environment.hasServiceWorker || !environment.hasPushManager || environment.permission === undefined) return "unsupported"
  if (environment.permission === "denied") return "denied"
  return "supported"
}

/** Only same-origin paths may be opened from a notification; anything else falls back to the inbox. */
export function notificationTarget(url: unknown): string {
  return typeof url === "string" && url.startsWith("/") && !url.startsWith("//") && !url.includes("\\") ? url : "/cases"
}
