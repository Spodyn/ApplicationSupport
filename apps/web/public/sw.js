const STATIC_CACHE_PREFIX = "unified-support-static-"
const STATIC_CACHE = STATIC_CACHE_PREFIX + "v3"
const STATIC_ASSETS = [
  "/manifest.webmanifest",
  "/pwa/manifest/pl",
  "/pwa/manifest/en",
  "/pwa/icon-192",
  "/pwa/icon-512",
  "/pwa/icon-maskable",
]

self.addEventListener("install", (event) => {
  event.waitUntil(caches.open(STATIC_CACHE).then((cache) => cache.addAll(STATIC_ASSETS)))
  self.skipWaiting()
})

self.addEventListener("activate", (event) => {
  event.waitUntil(
    caches.keys().then((keys) => Promise.all(keys.filter((key) => key.startsWith(STATIC_CACHE_PREFIX) && key !== STATIC_CACHE).map((key) => caches.delete(key)))),
  )
  self.clients.claim()
})

self.addEventListener("fetch", (event) => {
  const request = event.request
  const url = new URL(request.url)

  // Zapytania API, żądania uwierzytelnione i mutacje zawsze korzystają wyłącznie z sieci.
  if (
    request.method !== "GET" ||
    request.headers.has("authorization") ||
    url.pathname.startsWith("/api/")
  ) {
    event.respondWith(fetch(request))
    return
  }

  if (url.origin === self.location.origin && STATIC_ASSETS.includes(url.pathname)) {
    event.respondWith(caches.match(request).then((cached) => cached || fetch(request)))
  }
})

// DEC-WEB-PUSH-001: the server sends metadata-only notifications; nothing here reads or caches API responses.
function notificationTarget(url) {
  return typeof url === "string" && url.startsWith("/") && !url.startsWith("//") && !url.includes("\\") ? url : "/cases"
}

self.addEventListener("push", (event) => {
  let payload = {}
  try {
    payload = event.data ? event.data.json() : {}
  } catch {
    payload = {}
  }
  const title = typeof payload.title === "string" && payload.title ? payload.title : "Unified Support Inbox"
  event.waitUntil(self.registration.showNotification(title, {
    body: typeof payload.body === "string" ? payload.body : "",
    tag: typeof payload.tag === "string" ? payload.tag : undefined,
    icon: "/pwa/icon-192",
    badge: "/pwa/icon-192",
    data: { url: notificationTarget(payload.url) },
  }))
})

self.addEventListener("notificationclick", (event) => {
  event.notification.close()
  const target = new URL(notificationTarget(event.notification.data && event.notification.data.url), self.location.origin).href
  event.waitUntil(self.clients.matchAll({ type: "window", includeUncontrolled: true }).then((windows) => {
    const open = windows.find((client) => new URL(client.url).origin === self.location.origin)
    if (open) return open.navigate(target).then((client) => (client || open).focus())
    return self.clients.openWindow(target)
  }))
})
