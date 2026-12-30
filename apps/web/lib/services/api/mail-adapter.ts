import type {
  ApiMailSettingsServiceDeliveryView,
  ApiMailSettingsServiceRecipientInput,
  ApiMailSettingsServiceRuleView,
  ApiMailSettingsServiceSettingsInput,
  ApiMailSettingsServiceSettingsView,
  ApiMailSettingsServiceTestResult,
  ApiTransport,
} from "@usi/api-client/generated"
import { createApiClient } from "@usi/api-client/generated"
import type { MailDelivery, MailEventType, MailNotificationRule, MailRecipient, MailSecurity, MailSettings, MailSettingsInput, MailTestResult } from "@/lib/domain/mail"
import type { MailRepository } from "../mail"
import { browserApiTransport } from "./http-transport"

const securityToApi = { starttls: "STARTTLS", ssl_tls: "SSL_TLS", none: "NONE" } as const

function mapSettings(view: ApiMailSettingsServiceSettingsView): MailSettings {
  const { passwordConfigured } = view
  return {
    enabled: view.enabled,
    host: view.host ?? "",
    port: view.port,
    security: view.security.toLowerCase() as MailSecurity,
    username: view.username ?? "",
    passwordConfigured,
    fromAddress: view.fromAddress ?? "",
    fromName: view.fromName ?? "",
    replyTo: view.replyTo ?? "",
    lastTestAt: view.lastTestAt ?? undefined,
    lastTestOutcome: view.lastTestOutcome ? (view.lastTestOutcome.toLowerCase() as "sent" | "failed") : undefined,
    lastTestErrorCode: view.lastTestErrorCode ?? undefined,
    version: view.version,
    provided: view.provided ?? false,
  }
}

function mapRecipient(recipient: ApiMailSettingsServiceRecipientInput): MailRecipient {
  if (recipient.type === "ADDRESS") return { type: "address", value: recipient.value ?? "" }
  return { type: recipient.type === "ADMINS" ? "admins" : "case_owner" }
}

function recipientToApi(recipient: MailRecipient): ApiMailSettingsServiceRecipientInput {
  if (recipient.type === "address") return { type: "ADDRESS", value: recipient.value.trim() }
  return { type: recipient.type === "admins" ? "ADMINS" : "CASE_OWNER" }
}

function mapRule(view: ApiMailSettingsServiceRuleView): MailNotificationRule {
  return {
    id: view.id,
    name: view.name,
    enabled: view.enabled,
    types: view.eventTypes as MailEventType[],
    recipients: view.recipients.map(mapRecipient),
  }
}

function mapDelivery(view: ApiMailSettingsServiceDeliveryView): MailDelivery {
  return {
    id: view.id,
    category: view.category.toLowerCase() as MailDelivery["category"],
    template: view.template.toLowerCase() as MailDelivery["template"],
    recipient: view.recipient,
    status: view.status.toLowerCase() as MailDelivery["status"],
    attempts: view.attempts,
    lastErrorCode: view.lastErrorCode ?? undefined,
    createdAt: view.createdAt,
    sentAt: view.sentAt ?? undefined,
  }
}

const optional = (value: string) => (value.trim() ? value.trim() : null)

function settingsToApi(input: MailSettingsInput): ApiMailSettingsServiceSettingsInput {
  const { clearPassword } = input
  // An empty field keeps the stored password; it is never trimmed or echoed back.
  const password = presentOrNull(input.password)
  return {
    enabled: input.enabled,
    host: optional(input.host),
    port: input.port,
    security: securityToApi[input.security],
    username: optional(input.username),
    password,
    clearPassword,
    fromAddress: optional(input.fromAddress),
    fromName: optional(input.fromName),
    replyTo: optional(input.replyTo),
    version: input.version,
  }
}

function mapTest(result: ApiMailSettingsServiceTestResult): MailTestResult {
  return { outcome: result.outcome === "SENT" ? "sent" : "failed", errorCode: result.errorCode ?? undefined, testedAt: result.testedAt }
}

export function createMailRepository(transport: ApiTransport): MailRepository {
  const client = createApiClient(transport)
  return {
    async getSettings() {
      return mapSettings(await client.apiMailAdminControllerSettings())
    },
    async saveSettings(input) {
      return mapSettings(await client.apiMailAdminControllerUpdateSettings({ body: settingsToApi(input) }))
    },
    async sendTest(recipient) {
      return mapTest(await client.apiMailAdminControllerTest({ body: { recipient: optional(recipient ?? "") } }))
    },
    async getPlatformSettings() {
      return mapSettings(await client.apiPlatformMailControllerSettings())
    },
    async savePlatformSettings(input, twoFactorCode) {
      return mapSettings(await client.apiPlatformMailControllerUpdateSettings({ "X-Two-Factor-Code": twoFactorCode, body: settingsToApi(input) }))
    },
    async sendPlatformTest(recipient) {
      return mapTest(await client.apiPlatformMailControllerTest({ body: { recipient: optional(recipient ?? "") } }))
    },
    async listRules() {
      return (await client.apiMailAdminControllerRules()).map(mapRule)
    },
    async saveRules(rules) {
      return (await client.apiMailAdminControllerReplaceRules({
        body: rules.map((rule) => ({
          id: rule.id ?? null,
          name: rule.name.trim(),
          enabled: rule.enabled,
          eventTypes: rule.types,
          severityFilters: [],
          recipients: rule.recipients.map(recipientToApi),
        })),
      })).map(mapRule)
    },
    async listDeliveries() {
      return (await client.apiMailAdminControllerDeliveries()).map(mapDelivery)
    },
  }
}

export const apiMailRepository = createMailRepository(browserApiTransport)

function presentOrNull(value: string | undefined): string | null {
  return value ? value : null
}
