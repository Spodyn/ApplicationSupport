import type { ApiEmailMailboxServiceMailboxInput, ApiEmailMailboxServiceMailboxView, ApiTransport } from "@usi/api-client/generated"
import { createApiClient } from "@usi/api-client/generated"
import { emailMailboxPresets, type EmailMailbox, type EmailMailboxInput, type EmailProviderDetection, type EmailSecurity } from "@/lib/domain/email-mailbox"

const detections: EmailProviderDetection[] = [...emailMailboxPresets.map((preset) => preset.id), "microsoft"]
import type { EmailMailboxRepository } from "../email-mailbox"
import { browserApiTransport } from "./http-transport"

const securityToApi = { ssl_tls: "SSL_TLS", starttls: "STARTTLS" } as const

function mapMailbox(view: ApiEmailMailboxServiceMailboxView): EmailMailbox {
  const { passwordConfigured } = view
  return {
    integrationId: view.integrationId,
    displayName: view.displayName ?? view.address,
    status: view.status.toLowerCase() as EmailMailbox["status"],
    address: view.address,
    imapHost: view.imapHost,
    imapPort: view.imapPort,
    imapSecurity: view.imapSecurity.toLowerCase() as EmailSecurity,
    smtpHost: view.smtpHost,
    smtpPort: view.smtpPort,
    smtpSecurity: view.smtpSecurity.toLowerCase() as EmailSecurity,
    username: view.username,
    passwordConfigured,
    folder: view.folder,
    defaultCustomerId: view.defaultCustomerId,
    monitoringSince: view.monitoringSince,
    lastPollAt: view.lastPollAt ?? undefined,
    lastErrorCode: view.lastErrorCode ?? undefined,
    version: view.version,
  }
}

function toBody(input: EmailMailboxInput): ApiEmailMailboxServiceMailboxInput {
  // An empty password keeps the stored one; it is never trimmed or echoed back.
  const password = presentOrNull(input.password)
  return {
    displayName: input.displayName.trim() ? input.displayName.trim() : null,
    address: input.address.trim(),
    imapHost: input.imapHost.trim(),
    imapPort: input.imapPort,
    imapSecurity: securityToApi[input.imapSecurity],
    smtpHost: input.smtpHost.trim(),
    smtpPort: input.smtpPort,
    smtpSecurity: securityToApi[input.smtpSecurity],
    username: input.username.trim() ? input.username.trim() : null,
    password,
    folder: input.folder.trim() ? input.folder.trim() : null,
    defaultCustomerId: input.defaultCustomerId,
    version: input.version ?? null,
  }
}

export function createEmailMailboxRepository(transport: ApiTransport): EmailMailboxRepository {
  const client = createApiClient(transport)
  return {
    async get(integrationId) {
      return mapMailbox(await client.apiEmailMailboxControllerGet({ integrationId }))
    },
    async create(input) {
      return mapMailbox(await client.apiEmailMailboxControllerCreate({ body: toBody(input) }))
    },
    async update(integrationId, input) {
      return mapMailbox(await client.apiEmailMailboxControllerUpdate({ integrationId, body: toBody(input) }))
    },
    async test(integrationId) {
      const result = await client.apiEmailMailboxControllerTest({ integrationId })
      return { imapOk: result.imapOk, smtpOk: result.smtpOk, errorCode: result.errorCode ?? undefined }
    },
    async detectProvider(address) {
      const result = await client.apiEmailProviderDetectorDetect({ address })
      return detections.includes(result.preset as EmailProviderDetection) ? result.preset as EmailProviderDetection : "custom"
    },
  }
}

function presentOrNull(value: string | undefined): string | null {
  return value ? value : null
}

export const apiEmailMailboxRepository = createEmailMailboxRepository(browserApiTransport)
