import { describe, expect, it, vi } from "vitest"
import type { ApiTransport, ApiTransportRequest, CaseMessage, CaseDetail } from "@usi/api-client/generated"
import { ApiHttpError } from "@/lib/services/api/http-transport"
import { InboxConflictError } from "@/lib/services/inbox"
import { createApiInboxRepository, mapCaseMessage, mapCaseDetail } from "@/lib/services/api/inbox-adapter"

const caseId = "01a10d64-2d99-7627-813d-2bad1ab9ab55"
const messageId = "01a10d64-2da1-7555-a8cf-a27e56abbc35"
const attachmentId = "01a10d64-2da2-7555-a8cf-a27e56abbc36"
const listItem = {
  id: caseId, reference: "CASE-00000002", status: "NEW", customerId: "customer",
  customerName: "Slack Test Customer", channelId: "channel", channelName: "new-channel",
  externalChannelId: "C0C6N61M4HZ", provider: "SLACK", ownerUserId: null,
  ownerDisplayName: null, lastMessageId: messageId, lastMessagePreview: "Hello from Slack - USI test 1",
  unreadForCurrentUser: true, snoozedUntil: null, slaState: "ON_TRACK", slaDueAt: null,
  ignoreScore: 0, waitingUntil: null, createdAt: "2026-10-05T10:00:00Z",
  updatedAt: "2026-10-05T10:00:00Z", lastActivityAt: "2026-10-05T10:00:00Z",
}
const detail: CaseDetail = {
  id: caseId, reference: listItem.reference, status: "NEW",
  customer: { id: "customer", name: listItem.customerName, externalRef: "slack-test" },
  owner: { id: null, displayName: null },
  channel: { id: "channel", name: "new-channel", externalChannelId: "C0C6N61M4HZ", groupingStrategy: "SLACK_ROOT_THREAD" },
  integration: { id: "integration", provider: "SLACK", displayName: "TestApp", workspaceExternalId: "team", workspaceName: "TestApp" },
  relatedCase: { id: null, reference: null }, personalState: { lastReadMessageId: null, lastReadAt: null, snoozedUntil: null },
  sla: null, ignoreScore: 0, availableActions: ["CLAIM", "MARK_READ"],
  claimedAt: null, waitingUntil: null, resolvedAt: null, ignoredAt: null, resolutionCategory: null,
  createdAt: listItem.createdAt, updatedAt: listItem.updatedAt, lastActivityAt: listItem.lastActivityAt, version: 1,
}
const message: CaseMessage = {
  id: messageId, kind: "CUSTOMER", body: "Hello from Slack - USI test 1", bodyFormat: "PLAIN_TEXT",
  inbound: true, deliveryStatus: null, providerCreatedAt: listItem.createdAt,
  createdAt: listItem.createdAt, editedAt: null, deletedAt: null, authorName: "Customer", attachments: [],
}

describe("retained deleted messages", () => {
  it("keeps the accepted text, author and clean attachment access alongside the deletion marker", () => {
    const result = mapCaseMessage(caseId, { ...message, body: "Last accepted content", deletedAt: "2026-11-19T18:00:00Z",
      attachments: [{ id: attachmentId, fileName: "retained.png", sizeBytes: 142, contentType: "image/png",
        detectedContentType: "image/png", scanStatus: "CLEAN" }] })
    expect(result).toMatchObject({ body: "Last accepted content", sender: "Customer", deleted: true })
    expect(result.attachments?.[0]).toMatchObject({ downloadUrl: `/api/v1/cases/${caseId}/attachments/${attachmentId}`,
      previewUrl: `/api/v1/cases/${caseId}/attachments/${attachmentId}/preview` })
  })
})

function fixture() {
  const requests: ApiTransportRequest[] = []
  const request = vi.fn(async (input: ApiTransportRequest) => {
    requests.push(input)
    if (input.path === "/api/v1/cases") return { items: [listItem], nextCursor: "cursor-2" }
    if (input.path === `/api/v1/cases/${caseId}`) return detail
    if (input.path === `/api/v1/cases/${caseId}/messages` && input.method === "GET") return { items: [message], nextCursor: null }
    if (input.path === `/api/v1/cases/${caseId}/attachments` && input.method === "POST") {
      return {
        attachmentId,
        filename: "evidence.txt",
        contentType: "text/plain",
        sizeBytes: 4,
        scanStatus: "CLEAN",
        scanError: null,
      }
    }
    if (input.path === `/api/v1/cases/${caseId}/attachments/${attachmentId}` && input.method === "DELETE") return undefined
    if (input.path === `/api/v1/messages/${messageId}/retry` && input.method === "POST") return { messageId, deliveryStatus: "QUEUED" }
    if (input.path === `/api/v1/cases/${caseId}/messages` && input.method === "POST") return { messageId, deliveryStatus: "QUEUED" }
    return {}
  })
  const repository = createApiInboxRepository({ request } as ApiTransport)
  return { requests, repository }
}

describe("real inbox API adapter", () => {
  it("maps the server active Ignore vote without confusing lifetime restrictions and current voting", () => {
    const input = { ...detail, status: "PARTIALLY_IGNORED" as const, ignoreScore: 1, currentUserHasActiveIgnoreVote: true, availableActions: ["MARK_READ", "SNOOZE"] }
    expect(mapCaseDetail(input)).toMatchObject({ currentUserHasActiveIgnoreVote: true, availableActions: ["MARK_READ", "SNOOZE"] })
    expect(mapCaseDetail({ ...input, currentUserHasActiveIgnoreVote: false, availableActions: ["IGNORE"] }))
      .toMatchObject({ currentUserHasActiveIgnoreVote: false, availableActions: ["IGNORE"] })
    expect(mapCaseDetail(detail).currentUserHasActiveIgnoreVote).toBe(false)
  })
  it.each([
    ["SLACK", " support ", "#support"], ["SLACK", "#support", "#support"],
    ["TEAMS", "support-test", "support-test"], ["TELEGRAM", "Group / Topic", "Group / Topic"],
    ["SLACK", " ", ""], ["SLACK", null, ""], ["TEAMS", undefined, ""],
  ])("normalizes %s source %s without substituting the mapped customer", async (provider, channelName, expected) => {
    const repository = createApiInboxRepository({ request: vi.fn(async (input: ApiTransportRequest) =>
      input.path === "/api/v1/cases"
        ? { items: [{ ...listItem, provider, channelName }], nextCursor: null }
        : { ...detail, channel: { ...detail.channel, name: channelName }, integration: { ...detail.integration, provider } }
    ) } as ApiTransport)
    expect((await repository.list()).items[0].sourceChannel).toBe(expected)
    const mapped = await repository.getCase(caseId)
    expect(mapped.sourceChannel).toBe(expected)
    expect(mapped.customer.name).toBe(listItem.customerName)
  })

  it("uses server retry availability and fails closed for older responses", () => {
    const failed = { ...message, kind: "SUPPORT" as const, inbound: false, deliveryStatus: "FAILED" as const }
    expect(mapCaseMessage(caseId, failed).retryAllowed).toBe(false)
    expect(mapCaseMessage(caseId, { ...failed, retryAllowed: true }).retryAllowed).toBe(true)
    expect(mapCaseMessage(caseId, { ...failed, retryAllowed: false, deliveryErrorCode: "SLACK_IS_ARCHIVED" }))
      .toMatchObject({ retryAllowed: false, deliveryErrorCode: "SLACK_IS_ARCHIVED" })
  })
  it("shows unassigned Slack intake without inventing a real customer", async () => {
    const repository = createApiInboxRepository({ request: vi.fn(async (input: ApiTransportRequest) => {
      if (input.path === "/api/v1/cases") return { items: [{ ...listItem, customerId: "00000000-0000-0000-0000-000000000000", customerName: "Nie przypisano" }], nextCursor: null }
      return { ...detail, customer: { id: "00000000-0000-0000-0000-000000000000", name: "Nie przypisano", externalRef: null } }
    }) } as ApiTransport)
    expect((await repository.list()).items[0].customer).toMatchObject({ id: "unassigned", name: "Nie przypisano" })
    expect((await repository.getCase(caseId)).customer).toMatchObject({ id: "unassigned", name: "Nie przypisano" })
  })

  it("maps the persisted Slack Case, detail, and inbound message through the generated API", async () => {
    const { repository, requests } = fixture()
    const page = await repository.list()
    expect(page.items).toMatchObject([{ id: caseId, reference: "CASE-00000002", platform: "slack", sourceChannel: "#new-channel", unreadForCurrentUser: true }])
    expect(page.nextCursor).toBe("cursor-2")
    expect((await repository.getCase(caseId)).availableActions).toContain("CLAIM")
    expect((await repository.getMessages(caseId)).items).toMatchObject([{ id: messageId, kind: "customer", body: message.body }])
    expect(requests.map((item) => item.method)).toEqual(["GET", "GET", "GET"])
  })

  it("sends Claim and reply with unique idempotency keys and never creates a mock message", async () => {
    const { repository, requests } = fixture()
    await repository.claim(caseId)
    await repository.sendMessage(caseId, { body: "USI test reply", idempotencyKey: "fixed-retry-key" })
    const claim = requests.find((item) => item.path.endsWith("/claim"))
    const send = requests.find((item) => item.path.endsWith("/messages") && item.method === "POST")
    expect(claim?.headers?.["Idempotency-Key"]).toMatch(/^[0-9a-f-]{36}$/)
    expect(send?.headers?.["Idempotency-Key"]).toBe("fixed-retry-key")
    expect(send?.body).toEqual({ body: "USI test reply", bodyFormat: "PLAIN_TEXT", attachmentIds: [] })
  })

  it("sends a clean file without text and rejects an empty message", async () => {
    const { repository, requests } = fixture()
    await expect(repository.sendMessage(caseId, { body: "   " })).rejects.toThrow("The message cannot be empty.")
    const file = new File(["test"], "evidence.txt", { type: "text/plain" })
    await repository.sendMessage(caseId, { body: "", attachments: [file] })
    expect(requests.find((request) => request.path.endsWith("/messages") && request.method === "POST")?.body)
      .toEqual({ body: "", bodyFormat: "PLAIN_TEXT", attachmentIds: [attachmentId] })
  })

  it.each([
    ["PENDING", "File evidence.txt is being scanned. Try again shortly."],
    ["SCANNING", "File evidence.txt is being scanned. Try again shortly."],
    ["ERROR", "Could not scan file evidence.txt. Try again."],
    ["INFECTED", "A threat was detected in file evidence.txt."],
  ])("blocks %s attachments with their own message", async (scanStatus, message) => {
    const request = vi.fn().mockResolvedValue({
      attachmentId, filename: "evidence.txt", contentType: "text/plain", sizeBytes: 4, scanStatus,
    })
    const repository = createApiInboxRepository({ request } as ApiTransport)
    const file = new File(["test"], "evidence.txt", { type: "text/plain" })
    await expect(repository.sendMessage(caseId, { body: "", attachments: [file] })).rejects.toThrow(message)
    expect(request).toHaveBeenCalledTimes(1)
    expect(request.mock.calls[0][0].path).toMatch(/\/attachments$/)
  })

  it("retries a lost send response using the original key and attachment ids", async () => {
    const failure = new ApiHttpError(503)
    const request = vi.fn()
      .mockResolvedValueOnce({ attachmentId, filename: "evidence.txt", scanStatus: "CLEAN", sizeBytes: 4 })
      .mockRejectedValueOnce(failure)
      .mockResolvedValueOnce({ messageId })
      .mockResolvedValueOnce({ items: [message] })
    const repository = createApiInboxRepository({ request } as ApiTransport)
    const input = { body: "", attachments: [new File(["test"], "evidence.txt")], idempotencyKey: "same-key" }
    await expect(repository.sendMessage(caseId, input)).rejects.toBe(failure)
    await expect(repository.sendMessage(caseId, input)).resolves.toMatchObject({ id: messageId })
    const calls = request.mock.calls.map(([item]) => item)
    expect(calls.filter((item) => item.path.endsWith("/attachments"))).toHaveLength(1)
    const sends = calls.filter((item) => item.path.endsWith("/messages") && item.method === "POST")
    expect(sends[0]).toEqual(sends[1])
  })

  it("maps persisted support messages as agent messages and accepts an empty real history page", async () => {
    expect(mapCaseMessage(caseId, {
      ...message, kind: "SUPPORT", inbound: false, providerCreatedAt: null,
      deliveryStatus: "SENT", authorName: "Agent", body: "Support reply",
      attachments: [{
        id: attachmentId,
        fileName: "evidence.txt",
        sizeBytes: 4,
        contentType: "text/plain",
        detectedContentType: "text/plain",
        scanStatus: "CLEAN",
      }],
    })).toMatchObject({
      kind: "support",
      sender: "Agent",
      body: "Support reply",
      deliveryStatus: "sent",
      attachments: [{
        id: attachmentId,
        downloadUrl: `/api/v1/cases/${caseId}/attachments/${attachmentId}`,
      }],
    })
    const repository = createApiInboxRepository({
      request: vi.fn().mockResolvedValue({ items: [], nextCursor: null }),
    } as ApiTransport)
    await expect(repository.getMessages(caseId)).resolves.toEqual({ items: [], nextCursor: undefined })
  })

  it("uses the Case preview route only for verified clean rasters", () => {
    const image = {
      id: attachmentId, fileName: "sample.avif", sizeBytes: 40, contentType: "image/avif",
      detectedContentType: "image/avif", scanStatus: "CLEAN",
    }
    const read = (attachment: typeof image) =>
      mapCaseMessage(caseId, { ...message, attachments: [attachment] }).attachments?.[0]
    const url = "/api/v1/cases/" + caseId + "/attachments/" + attachmentId
    expect(read(image)).toMatchObject({ downloadUrl: url, previewUrl: url + "/preview" })
    expect(read({ ...image, detectedContentType: "image/tiff" })).toMatchObject({ downloadUrl: url, previewUrl: undefined })
    expect(read({ ...image, detectedContentType: "image/svg+xml" })?.previewUrl).toBeUndefined()
    expect(read({ ...image, scanStatus: "SCANNING" })).toMatchObject({ downloadUrl: undefined, previewUrl: undefined })
  })

  it("keeps failed attachments visible without a download link", () => {
    expect(mapCaseMessage(caseId, { ...message, attachments: [{
      id: attachmentId, fileName: "denied.txt", sizeBytes: 0, contentType: null,
      detectedContentType: null, scanStatus: "ERROR", failureStage: "DOWNLOAD",
    }] }).attachments).toEqual([expect.objectContaining({
      fileName: "denied.txt", scanStatus: "ERROR", failureStage: "DOWNLOAD", downloadUrl: undefined,
    })])
  })

  it("marks a rendered message read, snoozes through the API, and rejects invalid attachment objects", async () => {
    const { repository, requests } = fixture()
    await repository.markRead(caseId, messageId)
    expect(requests[0]).toMatchObject({ method: "PUT", body: { messageId } })
    await repository.snooze(caseId, "2026-10-06T00:00:00Z")
    expect(requests[1]).toMatchObject({ method: "POST", body: { until: "2026-10-06T00:00:00Z" } })
    await expect(repository.sendMessage(caseId, { body: "test", attachments: [{ fileName: "file", size: "1" }] })).rejects.toThrow("Unsupported attachment format.")
  })
  it("propagates API list errors without falling back to mock cases", async () => {
    const failure = new ApiHttpError(503)
    const repository = createApiInboxRepository({ request: vi.fn().mockRejectedValue(failure) } as ApiTransport)
    await expect(repository.list()).rejects.toBe(failure)
  })

  it("sends short Snooze presets as server-relative durations without a rounded client deadline", async () => {
    const { repository, requests } = fixture()
    await repository.snooze(caseId, { durationMinutes: 1 })
    expect(requests[0]).toMatchObject({ method: "POST", body: { durationMinutes: 1 } })
    expect(requests[0].body).not.toHaveProperty("until")
  })

  it("maps only the stable already-claimed conflict", async () => {
    const conflict = new ApiHttpError(409, { code: "CASE_ALREADY_CLAIMED", title: "Claimed", status: 409, detail: "Claimed", correlationId: "test" })
    const repository = createApiInboxRepository({ request: vi.fn().mockRejectedValue(conflict) } as ApiTransport)
    await expect(repository.claim(caseId)).rejects.toBeInstanceOf(InboxConflictError)
  })

})
