import type {
  ApiDiscordServerServiceServerInput, ApiDiscordServerServiceServerView, ApiTransport, ApiWhatsAppNumberServiceNumberInput,
  ApiWhatsAppNumberServiceNumberView,
} from "@usi/api-client/generated"
import { createApiClient } from "@usi/api-client/generated"
import type { DiscordServer, DiscordServerInput, WhatsAppNumber, WhatsAppNumberInput } from "@/lib/domain/messaging-channels"
import type { MessagingChannelRepository } from "../messaging-channels"
import { browserApiTransport } from "./http-transport"

const text = (value: string) => (value.trim() ? value.trim() : null)

export function mapWhatsAppNumber(view: ApiWhatsAppNumberServiceNumberView): WhatsAppNumber {
  const { accessTokenConfigured, appSecretConfigured, verifyToken } = view
  return {
    integrationId: view.integrationId,
    displayName: view.displayName,
    status: view.status.toLowerCase() as WhatsAppNumber["status"],
    phoneNumberId: view.phoneNumberId,
    displayPhoneNumber: view.displayPhoneNumber,
    defaultCustomerId: view.defaultCustomerId,
    accessTokenConfigured,
    appSecretConfigured,
    webhookUrl: view.webhookUrl,
    ...(verifyToken ? { verifyToken } : {}),
    connectedAt: view.connectedAt,
  }
}

export function mapDiscordServer(view: ApiDiscordServerServiceServerView): DiscordServer {
  return {
    integrationId: view.integrationId,
    displayName: view.displayName,
    status: view.status.toLowerCase() as DiscordServer["status"],
    applicationId: view.applicationId,
    guildId: view.guildId,
    guildName: view.guildName ?? undefined,
    defaultCustomerId: view.defaultCustomerId,
    botTokenConfigured: view.botTokenConfigured,
    installUrl: view.installUrl,
    gatewayConnectedAt: view.gatewayConnectedAt ?? undefined,
    lastErrorCode: view.lastErrorCode ?? undefined,
  }
}

/** Secrets are sent only when typed; an empty field keeps the stored value and nothing is trimmed into the log. */
export function whatsAppBody(input: WhatsAppNumberInput): ApiWhatsAppNumberServiceNumberInput {
  return {
    displayName: text(input.displayName),
    phoneNumberId: text(input.phoneNumberId),
    defaultCustomerId: input.defaultCustomerId,
    accessToken: text(input.accessToken),
    appSecret: text(input.appSecret),
  }
}

export function discordBody(input: DiscordServerInput): ApiDiscordServerServiceServerInput {
  return {
    displayName: text(input.displayName),
    applicationId: input.applicationId.trim(),
    guildId: text(input.guildId),
    defaultCustomerId: input.defaultCustomerId,
    botToken: text(input.botToken),
  }
}

export function createMessagingChannelRepository(transport: ApiTransport): MessagingChannelRepository {
  const client = createApiClient(transport)
  return {
    async getWhatsAppNumber(integrationId) {
      return mapWhatsAppNumber(await client.apiWhatsAppNumberControllerGet({ integrationId }))
    },
    async createWhatsAppNumber(input) {
      return mapWhatsAppNumber(await client.apiWhatsAppNumberControllerCreate({ body: whatsAppBody(input) }))
    },
    async updateWhatsAppNumber(integrationId, input) {
      return mapWhatsAppNumber(await client.apiWhatsAppNumberControllerUpdate({ integrationId, body: whatsAppBody(input) }))
    },
    async getDiscordServer(integrationId) {
      return mapDiscordServer(await client.apiDiscordServerControllerGet({ integrationId }))
    },
    async createDiscordServer(input) {
      return mapDiscordServer(await client.apiDiscordServerControllerCreate({ body: discordBody(input) }))
    },
    async updateDiscordServer(integrationId, input) {
      return mapDiscordServer(await client.apiDiscordServerControllerUpdate({ integrationId, body: discordBody(input) }))
    },
    async refreshDiscordChannels(integrationId) {
      return (await client.apiDiscordServerControllerRefresh({ integrationId })).discoveredChannels
    },
  }
}

export const apiMessagingChannelRepository = createMessagingChannelRepository(browserApiTransport)
