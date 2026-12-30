import type { Page, Route } from "@playwright/test"

/**
 * Deterministic API data mirroring the design handoff, so screenshots can be
 * compared with the reference screens. Nothing here ships in the application.
 */
export const origin = "http://127.0.0.1:3100"
export const now = new Date("2026-11-29T14:47:00+01:00")
const at = (time: string, day = 29) => `2026-11-${String(day).padStart(2, "0")}T${time}:00+01:00`
const id = (value: number) => `018f0000-0000-7000-8000-${String(value).padStart(12, "0")}`

export const admin = {
  id: id(1), email: "test@test.com", displayName: "Test User", role: "ADMIN", createdAt: at("09:00", 1),
  effectivePermissions: ["manage_users", "manage_integrations", "manage_sla", "manage_schedule", "manage_notifications",
    "view_global_statistics", "reassign_cases", "force_resolve", "view_audit"],
}
export const agent = {
  id: id(2), email: "anna.kowalska@firma.pl", displayName: "Anna Kowalska", role: "USER", createdAt: at("09:00", 1),
  effectivePermissions: [] as string[],
}

export type Session = typeof admin

export type AppearanceSelection = { look: "VIOLET" | "PRECISION"; mode: "LIGHT" | "DARK" }
export type AppearanceStore = Map<string, AppearanceSelection>

function deadline(kind: "FRT" | "NRT", seconds: number, elapsedShare: number) {
  const overdue = seconds < 0
  const total = overdue ? 1_800 : Math.round(seconds / (1 - elapsedShare))
  const due = now.getTime() + seconds * 1_000
  const iso = (value: number) => new Date(value).toISOString()
  return {
    id: id(900 + Math.abs(seconds)), kind, state: overdue ? "BREACHED" : elapsedShare > 0.75 ? "WARNING" : "ON_TRACK",
    startedAt: iso(due - total * 1_000), targetMillis: total * 1_000, warningAt: iso(due - total * 250), dueAt: iso(due), observedAt: now.toISOString(),
    clockValidUntil: iso(now.getTime() + 86_400_000), remainingMillis: seconds * 1_000,
    businessIntervals: overdue ? [] : [{ start: iso(now.getTime() - 3_600_000), end: iso(now.getTime() + 86_400_000) }],
  }
}

type CaseSeed = {
  n: number; provider: "SLACK" | "TEAMS" | "TELEGRAM"; channel: string; author: string; preview: string; time: string
  unread?: boolean; owner?: { id: string; name: string }; sla?: ReturnType<typeof deadline>; paused?: boolean
}

const caseSeeds: CaseSeed[] = [
  { n: 2048, provider: "SLACK", channel: "rozliczenia-premium", author: "Joanna Borkowska", preview: "Any update? Our finance team needs confirmation before the month-end close.", time: "14:47", unread: true, owner: { id: admin.id, name: admin.displayName }, sla: deadline("NRT", -18 * 60, 1) },
  { n: 2051, provider: "TEAMS", channel: "IT Helpdesk", author: "Marek Woźniak", preview: "After the Entra ID redirect we land on a blank page.", time: "14:43", unread: true, sla: deadline("FRT", 6 * 60, 0.86) },
  { n: 2053, provider: "SLACK", channel: "support-enterprise", author: "Natalia Kurek", preview: "The panel shows 184 seats, our contract says 200.", time: "14:36", unread: true, sla: deadline("FRT", 118 * 60, 0.18) },
  { n: 2044, provider: "TELEGRAM", channel: "@nordbyte_ops", author: "Aleksander Lis", preview: "Sending the request ID and the gateway response.", time: "14:31", paused: true },
  { n: 2050, provider: "TELEGRAM", channel: "@aurora_mobile", author: "Tomasz Zieliński", preview: "Push notifications should be back — please confirm.", time: "14:12", owner: { id: id(3), name: "Tomasz Zieliński" }, sla: deadline("NRT", 65 * 60, 0.3) },
  { n: 2046, provider: "SLACK", channel: "incident-critical", author: "Magdalena Wiśniewska", preview: "Hotfix deployed, monitoring the sync queue.", time: "13:54", owner: { id: id(4), name: "Magdalena Wiśniewska" }, sla: deadline("NRT", 130 * 60, 0.12) },
  { n: 2038, provider: "TEAMS", channel: "Obsługa danych", author: "Karolina Mróz", preview: "CSV export cuts Polish characters in customer names.", time: "13:20", sla: deadline("FRT", 42 * 60, 0.44) },
]

export const selectedCaseId = id(2048)

const listItem = (seed: CaseSeed) => ({
  id: id(seed.n), reference: `CASE-0000${seed.n}`, status: seed.owner ? "VERIFICATION" : "NEW",
  customerId: id(500 + seed.n), customerName: "Northstar Retail", channelId: id(700 + seed.n), channelName: seed.channel,
  externalChannelId: "C07RZL2K9QF", provider: seed.provider, ownerUserId: seed.owner?.id ?? null,
  ownerDisplayName: seed.owner?.name ?? null, lastMessageId: id(3000 + seed.n), lastMessagePreview: seed.preview,
  lastMessageAt: at(seed.time), lastMessageAuthor: seed.author, lastMessageKind: "CUSTOMER", lastMessageFile: null,
  unreadForCurrentUser: Boolean(seed.unread), snoozedUntil: null, slaState: seed.paused ? "PAUSED" : null, slaDueAt: null,
  ignoreScore: 0, waitingUntil: null, createdAt: at("13:58"), updatedAt: at(seed.time), lastActivityAt: at(seed.time),
  operationalDeadline: seed.sla ?? null,
})

const caseDetail = {
  id: selectedCaseId, reference: "CASE-00002048", status: "VERIFICATION",
  customer: { id: id(2548), name: "Northstar Retail", externalRef: null },
  owner: { id: admin.id, displayName: admin.displayName },
  channel: { id: id(2748), name: "rozliczenia-premium", externalChannelId: "C07RZL2K9QF", groupingStrategy: "SLACK_ROOT_THREAD" },
  integration: { id: id(8001), provider: "SLACK", displayName: "Slack Support", workspaceExternalId: "T01", workspaceName: "Firma" },
  relatedCase: { id: id(1982), reference: "CASE-00001982" },
  personalState: { lastReadMessageId: null, lastReadAt: null, snoozedUntil: null, snoozedAt: null },
  sla: null, ignoreScore: 0, currentUserHasActiveIgnoreVote: false,
  availableActions: ["REPLY", "SNOOZE", "IGNORE", "RESOLVE", "REASSIGN", "UNASSIGN", "MARK_READ"],
  responseSla: { kind: "NRT", state: "BREACHED", dueAt: at("14:29"), historicallyBreached: true, remainingBusinessSeconds: -1080 },
  claimedAt: at("14:06"), waitingUntil: null, resolvedAt: null, ignoredAt: null, resolutionCategory: null,
  createdAt: at("13:58"), updatedAt: at("14:29"), lastActivityAt: at("14:29"), version: 4,
  operationalDeadline: caseSeeds[0].sla,
}

const message = (n: number, kind: string, time: string, authorName: string, body: string, extra: Record<string, unknown> = {}) => ({
  id: id(n), kind, body, bodyFormat: "PLAIN_TEXT", inbound: kind === "CUSTOMER", deliveryStatus: null, providerCreatedAt: at(time),
  createdAt: at(time), editedAt: null, deletedAt: null, authorName, attachments: [], ...extra,
})

// Newest first, as the API returns history.
const caseMessages = [
  message(3000 + 2048, "CUSTOMER", "14:29", "Joanna Borkowska", "Any update? Our finance team needs confirmation before the month-end close."),
  message(4004, "INTERNAL_NOTE", "14:12", "Test User", "Same pattern as CASE-00001982. Asked billing in #payments-escalation, waiting for the capture log."),
  message(4003, "SUPPORT", "14:09", "Test User", "Thanks Joanna — I can see both authorizations on our side. I’m checking with payments whether the second one was captured or only held.", {
    deliveryStatus: "DELIVERED", editedAt: at("14:10"),
    mutation: { isAuthor: true, canEdit: true, canDelete: true, canRetry: false, revision: 1, editUnavailable: null, deleteUnavailable: null, operationId: null, action: null, state: null, errorCode: null },
  }),
  message(4002, "CUSTOMER", "14:02", "Joanna Borkowska", "Hi, after the subscription renewal on 28 Nov the card was charged twice — 2 × 4 920,00 PLN for the same billing period. Screenshot from the billing panel attached.", {
    attachments: [
      { id: id(5001), fileName: "billing-panel.png", sizeBytes: 862_208, contentType: "image/png", detectedContentType: "application/octet-stream", scanStatus: "CLEAN" },
      { id: id(5002), fileName: "request-details.txt", sizeBytes: 12_288, contentType: "text/plain", detectedContentType: "text/plain", scanStatus: "CLEAN" },
    ],
  }),
  message(4001, "SYSTEM", "13:58", "System", "Conversation imported from #rozliczenia-premium"),
]

const activity = [
  { id: id(6004), actionDescription: "Customer replied", occurredAt: at("14:29"), actorLabel: "Customer", action: "CASE_CUSTOMER_REPLY" },
  { id: id(6003), actionDescription: "Support reply sent", occurredAt: at("14:09"), actorLabel: "Test User", action: "CASE_REPLY" },
  { id: id(6002), actionDescription: "Case claimed", occurredAt: at("14:06"), actorLabel: "Test User", action: "CASE_CLAIM" },
  { id: id(6001), actionDescription: "Case assigned", occurredAt: at("13:58"), actorLabel: "System", action: "CASE_CREATED" },
]

const people = [
  { n: 4, name: "Magdalena Wiśniewska", unread: 2, preview: "Can you take #rozliczenia-premium after 15:00?", when: at("14:41"), mine: false },
  { n: 2, name: "Anna Kowalska", unread: 0, preview: "Thanks, I’ll handle the Teams one.", when: at("14:12"), mine: true },
  { n: 3, name: "Tomasz Zieliński", unread: 0, preview: "Aurora confirmed the fix on Android 15.", when: at("13:47"), mine: false },
  { n: 5, name: "Piotr Nowak", unread: 0, preview: "Shift handover notes are in the channel.", when: at("17:20", 28), mine: true },
  { n: 6, name: "Katarzyna Lewandowska", unread: 0, preview: "Teams integration needs a token renewal.", when: at("11:05", 28), mine: false },
  { n: 8, name: "Rafał Wójcik", unread: 0, preview: "See you on Monday.", when: at("16:00", 26), mine: false },
]
export const selectedConversationId = id(7004)
const conversations = people.map((person) => ({
  id: id(7000 + person.n), recipient: { id: id(person.n), displayName: person.name }, recipientActive: true,
  updatedAt: person.when, unreadCount: person.unread,
  lastMessage: { id: id(7100 + person.n), senderId: person.mine ? admin.id : id(person.n), body: person.preview, createdAt: person.when },
}))
const directMessages = [
  { id: id(7104), senderId: id(4), body: "Can you take #rozliczenia-premium after 15:00?", createdAt: at("14:41") },
  { id: id(7203), senderId: id(4), body: "Great. I’m in a call 15:00-16:00.", createdAt: at("14:40") },
  { id: id(7202), senderId: admin.id, body: "I’ve got it — waiting for the capture log from billing.", createdAt: at("13:53") },
  { id: id(7201), senderId: id(4), body: "Morning! Northstar is asking about the double charge again.", createdAt: at("13:51") },
]

const user = (n: number, fullName: string, email: string, role: "USER" | "ADMIN", presence: "online" | "offline", validFrom: string | null, validUntil: string | null, cases: number, lastLoginAt: string | null, active = true) =>
  ({ id: id(n), fullName, email, role, active, validFrom, validUntil, lastLoginAt, presence, activeAssignedCases: cases, permissions: [] })
const users = [
  user(1, "Test User", "test@test.com", "ADMIN", "online", null, null, 7, at("00:41")),
  user(6, "Katarzyna Lewandowska", "katarzyna.lewandowska@firma.pl", "ADMIN", "online", "2026-10-01T00:00:00Z", null, 2, at("18:02", 28)),
  user(4, "Magdalena Wiśniewska", "magdalena.wisniewska@firma.pl", "USER", "online", "2026-10-01T00:00:00Z", null, 4, at("17:55", 28)),
  user(2, "Anna Kowalska", "anna.kowalska@firma.pl", "USER", "online", "2026-10-12T00:00:00Z", null, 5, at("17:31", 28)),
  user(5, "Piotr Nowak", "piotr.nowak@firma.pl", "USER", "offline", "2026-10-12T00:00:00Z", "2027-03-31T00:00:00Z", 3, at("16:48", 28)),
  user(3, "Tomasz Zieliński", "tomasz.zielinski@firma.pl", "USER", "offline", "2026-11-03T00:00:00Z", null, 2, at("15:10", 28)),
  user(7, "Damian Górski", "dgorski@test.com", "ADMIN", "offline", "2026-11-09T00:00:00Z", null, 0, at("08:17", 18)),
  user(8, "Rafał Wójcik", "rafal.wojcik@firma.pl", "USER", "offline", "2026-09-01T00:00:00Z", "2026-11-15T00:00:00Z", 0, null, false),
]

/** A repeatable spread of Cases over the reference week and the week before it. */
function statisticsFacts() {
  const customers = ["Northstar Retail", "Orbit Labs", "Vistula Energy", "Nordbyte", "Meridian Logistics"]
  const owners = [[2, "Anna Kowalska"], [4, "Magdalena Wiśniewska"], [1, "Test User"], [5, "Piotr Nowak"], [3, "Tomasz Zieliński"]] as const
  const volumes = [14, 16, 15, 18, 20, 9, 8, 18, 24, 21, 27, 31, 9, 6]
  const providers = ["slack", "slack", "teams", "slack", "teams", "telegram"] as const
  let n = 0
  return volumes.flatMap((count, dayOffset) => Array.from({ length: count }, (_, index) => {
    n += 1
    const day = 15 + dayOffset
    const date = `2026-11-${day}`
    const hour = [6, 9, 9, 12, 12, 15, 10, 13, 18, 8][(n + index) % 10]
    const created = Date.parse(`${date}T${String(hour).padStart(2, "0")}:10:00Z`)
    const customer = (n * 7 + index) % 11 % customers.length
    const owner = owners[(n * 3) % owners.length]
    const open = day >= 27 && n % 3 === 0
    const ignored = !open && n % 23 === 0
    const breached = n % 12 === 0
    const response = 6 + (n * 5) % 34
    return {
      id: id(10_000 + n), reference: `CASE-${String(1800 + n).padStart(8, "0")}`, createdAt: new Date(created).toISOString(),
      createdDate: date, claimedDate: date, resolvedDate: open ? null : date, createdDayIndex: (new Date(created).getUTCDay() + 6) % 7, createdHour: hour,
      claimedAt: new Date(created + (3 + n % 8) * 60_000).toISOString(), firstResponseAt: new Date(created + response * 60_000).toISOString(),
      resolvedAt: open ? null : new Date(created + (120 + (n * 17) % 480) * 60_000).toISOString(),
      userId: id(owner[0]), userName: owner[1], customerId: id(600 + customer), customerName: customers[customer],
      platform: providers[n % providers.length], sourceChannel: `channel-${customer}`,
      status: open ? "verification" : ignored ? "ignored" : "resolved", statusLabel: open ? "W weryfikacji" : ignored ? "Zignorowane" : "Rozwiązane",
      workflowStatus: open ? "OPEN" : "RESOLVED", priority: "medium", tags: [], resolutionReason: open ? null : ignored ? "spam" : "resolved",
      slaState: breached ? "breached" : "met", slaDeadlineAt: new Date(created + 30 * 60_000).toISOString(),
      historicalSupportBreach: breached, historicalNextResponseBreach: n % 29 === 0,
      operationalDeadlineKind: open ? "NRT" : null, operationalDeadlineState: open ? (n % 2 ? "BREACHED" : "ON_TRACK") : null,
      firstResponderId: id(owner[0]), firstResponderName: owner[1], firstResponseOutcome: breached ? "breached" : "met",
      resolutionWallSeconds: open ? null : (120 + (n * 17) % 480) * 60, resolutionWorkingSeconds: open ? null : (60 + (n * 7) % 180) * 60,
    }
  }))
}

const integrations = [
  { id: id(8001), provider: "SLACK", displayName: "Slack Support", status: "ENABLED", health: "HEALTHY", workspaceName: "Firma", workspaceExternalId: "T012ABCDEF", secretConfigured: true, lastEventAt: at("00:39") },
  { id: id(8002), provider: "TEAMS", displayName: "Microsoft Teams", status: "CONFIGURING", health: "DEGRADED", workspaceName: "firma.onmicrosoft.com", workspaceExternalId: "tenant", secretConfigured: true, lastEventAt: at("22:14", 28) },
  { id: id(8003), provider: "TELEGRAM", displayName: "Telegram", status: "DISABLED", health: "UNAVAILABLE", workspaceName: "@firma_support_bot", workspaceExternalId: "bot", secretConfigured: true, lastEventAt: at("11:02", 27) },
]

export type Options = {
  session?: Session
  authenticated?: boolean
  /** Server-side appearance per account id; a missing entry means "not saved". */
  appearance?: AppearanceStore
  language?: "en" | "pl"
  failAppearanceSave?: boolean
}

/** Serves every API call the screens make and records appearance writes. */
export async function prepareDesign(page: Page, options: Options = {}) {
  const state = {
    session: options.session ?? admin,
    authenticated: options.authenticated ?? true,
    appearance: options.appearance ?? new Map<string, AppearanceSelection>(),
    appearanceWrites: [] as { accountId: string; selection: AppearanceSelection }[],
    requests: [] as string[],
    logQueries: [] as string[],
    unexpected: [] as string[],
  }
  await page.clock.setFixedTime(now)
  await page.context().addCookies([{ name: "XSRF-TOKEN", value: "design-csrf", url: origin }])
  if (options.language === "pl") {
    await page.addInitScript((accounts) => {
      for (const account of accounts) localStorage.setItem("usi-language:" + account, "pl")
    }, [admin.id, agent.id])
  }
  const profile = { firstName: "Test", lastName: "User", fullName: "Test User", email: "test@example.invalid", role: "ADMIN", jobTitle: null as string | null, pictureUrl: null as string | null }
  await page.route("**/*", async (route: Route) => {
    const request = route.request()
    const url = new URL(request.url())
    if (url.origin !== origin) return route.abort("blockedbyclient")
    if (!url.pathname.startsWith("/api/")) return route.continue()
    const path = url.pathname.replace("/api/v1", "")
    const method = request.method()
    state.requests.push(`${method} ${path}`)
    const json = (body: unknown, status = 200) => route.fulfill({ status, json: body })
    const unauthorized = () => json({ code: "AUTHENTICATION_REQUIRED", title: "Authentication required", status: 401, detail: "Authentication is required.", correlationId: "design" }, 401)
    const forbidden = () => json({ code: "ACCESS_DENIED", title: "Access denied", status: 403, detail: "Access denied.", correlationId: "design" }, 403)

    if (path === "/auth/me") return state.authenticated ? json(state.session) : unauthorized()
    if (path === "/auth/login") { state.authenticated = true; return json(state.session) }
    if (path === "/auth/logout") { state.authenticated = false; return route.fulfill({ status: 204 }) }
    if (!state.authenticated) return unauthorized()
    if (path === "/users/me/appearance-preferences") {
      if (method === "PUT") {
        if (options.failAppearanceSave) return json({ code: "APPLICATION_FAILURE", title: "Failure", status: 500, detail: "Failed.", correlationId: "design" }, 500)
        const selection = request.postDataJSON() as AppearanceSelection
        state.appearance.set(state.session.id, selection)
        state.appearanceWrites.push({ accountId: state.session.id, selection })
        return json({ ...selection, saved: true })
      }
      const saved = state.appearance.get(state.session.id)
      return json(saved ? { ...saved, saved: true } : { look: "VIOLET", mode: "DARK", saved: false })
    }
    if (path === "/users/me/two-factor") return json({ enabled: false })
    if (path === "/users/me/profile" || path === "/users/me/profile/picture") {
      if (request.method() === "PUT" && path.endsWith("/picture")) profile.pictureUrl = "/e2e-picture.svg"
      else if (request.method() === "PUT") {
        const input = request.postDataJSON() as { firstName: string; lastName: string; jobTitle: string | null }
        Object.assign(profile, input, { fullName: `${input.firstName} ${input.lastName}`.trim() })
      } else if (request.method() === "DELETE") profile.pictureUrl = null
      return json(profile)
    }
    if (path === "/users/me/inbox-preferences") return json({ mode: "UNIFIED" })
    // Roadmap 2026-12: AI stays off in the reference screens and the customer has no team note yet.
    if (path === "/ai/status") return json({ aiAvailable: false, aiQuotaExhausted: false, translationAvailable: false, translationLimitReached: false, targetLanguage: "en", topics: [] })
    const customerNote = path.match(/^\/customers\/([^/]+)\/note$/)
    if (customerNote && method === "GET") return json({ customerId: customerNote[1], version: 0 })
    if (path.startsWith("/admin/") && state.session.role !== "ADMIN") return forbidden()

    if (path === "/cases") return json({ items: caseSeeds.map(listItem), nextCursor: null, quickViewCounts: { unassigned: 7, mine: 3, sla: 2, all: 20 } })
    if (path === "/cases/filter-options") return json({ customers: [], channels: [], owners: [{ id: admin.id, name: admin.displayName }], providers: ["SLACK", "TEAMS", "TELEGRAM"] })
    if (path === `/cases/${selectedCaseId}`) return json(caseDetail)
    if (path === `/cases/${selectedCaseId}/messages`) return json({ items: caseMessages, nextCursor: "older" })
    if (path === `/cases/${selectedCaseId}/activity`) {
      return json({ items: activity.map((item) => ({ ...item, snoozedAt: null, snoozedUntil: null, historicalSlaBreach: false })), nextCursor: null })
    }
    if (path === `/cases/${selectedCaseId}/read-position`) return json({ caseId: selectedCaseId, messageId: id(5048), readAt: now.toISOString() })
    if (path === "/notifications/sla-reminders") {
      return json({ unreadCount: 1, items: [{ id: id(9001), caseId: selectedCaseId, reference: "CASE-00002048", kind: "NRT", provider: "SLACK", remindedAt: at("14:29"), unread: true }] })
    }
    if (path === "/direct-messages/conversations") return json({ items: conversations, nextCursor: null })
    if (path === `/direct-messages/conversations/${selectedConversationId}`) return json(conversations[0])
    if (path === `/direct-messages/conversations/${selectedConversationId}/messages`) return json({ items: directMessages, nextCursor: "older" })
    if (path === `/direct-messages/conversations/${selectedConversationId}/read-position`) return route.fulfill({ status: 204 })
    if (path === "/statistics/records") {
      return json({ generatedAt: now.toISOString(), global: state.session.role === "ADMIN", reportingTimezone: "Europe/Warsaw", records: statisticsFacts(),
        users: users.map(({ id, fullName }) => ({ id, fullName })) })
    }
    if (path === "/admin/users") return json({ items: users, nextCursor: null })
    if (path === "/admin/logs/options") return json({ actions: ["GENERAL_SETTINGS_UPDATED", "REQUEST_FAILED"], people: [admin.email, agent.email] })
    if (path === "/admin/logs") {
      state.logQueries.push(url.searchParams.toString())
      const entry = { actorType: "ADMIN", actorEmail: admin.email, actorName: admin.displayName, failed: false, correlationId: "design", metadataJson: "{}" }
      if (url.searchParams.get("kind") === "AUDIT") return json({ items: [{ ...entry, id: id(9101), occurredAt: "2026-11-29T13:00:05Z", action: "GENERAL_SETTINGS_UPDATED",
        metadataJson: JSON.stringify({ changes: [{ field: "general.organizationName", before: "Test", after: "HDInbox" }, { field: "password", hidden: true }] }) }], nextCursor: null })
      const older = url.searchParams.has("cursor")
      return json({ nextCursor: older ? null : "older", items: [older
        ? { ...entry, id: id(9103), occurredAt: "2026-11-28T09:00:00Z", action: "CASE_CLAIM", actorType: "USER", actorEmail: agent.email, caseId: selectedCaseId, caseReference: "CASE-00002048", subject: "CASE-00002048" }
        : { ...entry, id: id(9102), occurredAt: "2026-11-29T12:00:00Z", action: "REQUEST_FAILED", actorType: "USER", actorEmail: agent.email, failed: true, httpStatus: 409, errorCode: "CONFLICT",
          metadataJson: JSON.stringify({ method: "POST", route: "/api/v1/cases/{caseId}/claim" }) }] })
    }
    if (path === "/admin/integrations") return json(integrations)
    if (method === "GET" && /^\/admin\/integrations\/(sender-mode\/(SLACK|TEAMS)|[^/]+\/sender-mode)$/.test(path)) return json({ mode: "BOT", version: 0, supportAccountReady: false })
    if (path === "/admin/integrations/telegram/availability") return json({ available: false, credentialsConfigured: false })
    if (path === "/admin/integrations/setup") return json([
      { provider: "SLACK", callbackUrl: "https://usi.firma.pl/api/integrations/slack/events", botConfigured: true },
      { provider: "TEAMS", callbackUrl: "https://usi.firma.pl/api/integrations/teams/messages", botConfigured: true },
    ])
    const onboarding = path.match(/^\/admin\/integrations\/([^/]+)\/onboarding$/)
    if (onboarding) {
      const slack = onboarding[1] === integrations[0].id
      return json({ integrationId: onboarding[1], automaticDiscovery: true, botConfigured: true, state: slack ? "READY" : "INSTALLATION_REQUIRED",
        callbackUrl: slack ? "https://usi.firma.pl/api/integrations/slack/events" : "https://usi.firma.pl/api/integrations/teams/messages",
        teamId: slack ? null : id(11), defaultCustomerId: null, lastDiscoveredAt: slack ? at("23:50", 28) : null, errorCode: null, discoveredChannels: slack ? 14 : 0 })
    }
    if (/^\/admin\/integrations\/[^/]+\/resync$/.test(path)) {
      return json({ settings: { enabled: path.includes(integrations[0].id), automatic: path.includes(integrations[0].id), intervalMinutes: 15, lookbackMinutes: 120, lastRunAt: at("00:30"), nextRunAt: at("00:45") }, runs: [] })
    }
    if (path === "/admin/teams-conversation-settings") return json([{ integrationId: integrations[1].id, defaultMode: "THREAD_BASED", revision: 0, channels: [] }])
    if (path === "/admin/customers") return json([{ id: id(600), name: "Northstar Retail", externalRef: "NSR", active: true }, { id: id(601), name: "Orbit Labs", externalRef: null, active: true }])
    if (path === "/admin/channels") return json([{ id: id(8101), integrationId: integrations[0].id, provider: "SLACK", externalChannelId: "C07RZL2K9QF", name: "rozliczenia-premium", customerId: id(600), customerName: "Northstar Retail", ignored: false, groupingStrategy: "SLACK_ROOT_THREAD", active: true, lastMessageAt: at("14:29") }])
    if (path === "/admin/settings") return json({ general: { organizationName: "Firma", interfaceLanguage: "en", compactMode: false },
      rolePermissions: [{ role: "ADMIN", permissions: admin.effectivePermissions }, { role: "USER", permissions: [] }], warningBeforeDeadlineMinutes: 15, businessHoursOnly: true, twoFactorPolicy: "OFF" })
    if (path === "/admin/business-hours") return json({ id: id(8201), timezone: "Europe/Warsaw", active: true,
      intervals: [1, 2, 3, 4, 5].map((dayOfWeek) => ({ dayOfWeek, start: "09:00", end: "17:00" })), exceptions: [], updatedBy: admin.id, updatedAt: at("09:00", 1) })
    if (path === "/admin/out-of-office") return json({ enabled: false, template: "We are away.", sendOncePerClosure: true, version: 1, updatedAt: at("09:00", 1), updatedBy: admin.id })
    if (path === "/admin/out-of-office/preview") return json({ message: "We are away.", timezone: "Europe/Warsaw" })
    if (path === "/admin/sla-policy") return json({ id: id(8301), name: "Default", firstResponseMinutes: 30, nextResponseMinutes: 60, customerWaitingMinutes: 1440,
      unclaimedWarningMinutes: 10, unclaimedBreachMinutes: 30, inProgressWarningMinutes: 60, inProgressBreachMinutes: 120, pauseWaiting: true, version: 1, updatedAt: at("09:00", 1) })
    if (["/admin/notifications/destinations", "/admin/notifications/rules", "/admin/notifications/deliveries"].includes(path)) return json([])
    state.unexpected.push(`${method} ${path}`)
    return json({ code: "RESOURCE_NOT_FOUND", title: "Not found", status: 404, detail: "Not found.", correlationId: "design" }, 404)
  })
  return state
}
