import type {
  ApiDiscordServerServiceServerInput, ApiDiscordServerServiceServerView, ApiTeamsPersonalServiceAccountView, ApiTransport, ApiWhatsAppNumberServiceNumberInput,
  ApiTelegramBotServiceBotInput, ApiTelegramBotServiceBotView, ApiWhatsAppNumberServiceNumberView,
} from "@usi/api-client/generated"
import { createApiClient } from "@usi/api-client/generated"
import type { DiscordServer, DiscordServerInput, TeamsPersonalAccount, TeamsPersonalInput, TelegramBot, TelegramBotInput, WhatsAppNumber, WhatsAppNumberInput } from "@/lib/domain/messaging-channels"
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
    ...(view.businessAccountId ? { businessAccountId: view.businessAccountId } : {}),
    webhookRegistered: view.webhookRegistered === true,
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

export function mapTeamsPersonalAccount(view: ApiTeamsPersonalServiceAccountView): TeamsPersonalAccount {
  return {
    integrationId: view.integrationId ?? "",
    displayName: view.displayName ?? "",
    status: (view.status ?? "").toLowerCase() as TeamsPersonalAccount["status"],
    defaultCustomerId: view.defaultCustomerId ?? "",
    available: view.available,
    state: view.state ?? "UNAVAILABLE",
    accountName: view.accountName ?? undefined,
    loginCode: view.loginCode ?? undefined,
    // The code is typed only on Microsoft's own page.
    loginUrl: /^https:\/\/(www\.|login\.)?(microsoft|microsoftonline|live)\.com\//.test(view.loginUrl ?? "") ? view.loginUrl ?? undefined : undefined,
    lastErrorCode: view.lastErrorCode ?? undefined,
  }
}

const teamsPersonalBody = (input: TeamsPersonalInput) => ({
  ...(input.displayName.trim() ? { displayName: input.displayName.trim() } : {}),
  defaultCustomerId: input.defaultCustomerId,
  ...(input.unofficialAcknowledged === undefined ? {} : { unofficialAcknowledged: input.unofficialAcknowledged }),
})

/** Secrets are sent only when typed; an empty field keeps the stored value and nothing is trimmed into the log. */
export function whatsAppBody(input: WhatsAppNumberInput): ApiWhatsAppNumberServiceNumberInput {
  return {
    displayName: text(input.displayName),
    phoneNumberId: text(input.phoneNumberId),
    defaultCustomerId: input.defaultCustomerId,
    accessToken: text(input.accessToken),
    appSecret: text(input.appSecret),
    businessAccountId: text(input.businessAccountId),
    registrationPin: text(input.registrationPin),
  }
}

export function mapTelegramBot(view: ApiTelegramBotServiceBotView): TelegramBot {
  return {
    integrationId: view.integrationId,
    displayName: view.displayName,
    status: view.status.toLowerCase() as TelegramBot["status"],
    username: view.username,
    readsAllGroupMessages: view.readsAllGroupMessages,
    defaultCustomerId: view.defaultCustomerId,
    botTokenConfigured: view.botTokenConfigured,
    connectedAt: view.connectedAt,
  }
}

export function telegramBotBody(input: TelegramBotInput): ApiTelegramBotServiceBotInput {
  return { displayName: text(input.displayName), defaultCustomerId: input.defaultCustomerId, botToken: text(input.botToken) }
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
    async getTelegramBot(integrationId) {
      return mapTelegramBot(await client.apiTelegramBotControllerGet({ integrationId }))
    },
    async createTelegramBot(input) {
      return mapTelegramBot(await client.apiTelegramBotControllerCreate({ body: telegramBotBody(input) }))
    },
    async updateTelegramBot(integrationId, input) {
      return mapTelegramBot(await client.apiTelegramBotControllerUpdate({ integrationId, body: telegramBotBody(input) }))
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
    async getTeamsPersonalAccount(integrationId) {
      return mapTeamsPersonalAccount(await client.apiTeamsPersonalControllerGet({ integrationId }))
    },
    async createTeamsPersonalAccount(input) {
      return mapTeamsPersonalAccount(await client.apiTeamsPersonalControllerCreate({ body: teamsPersonalBody(input) }))
    },
    async updateTeamsPersonalAccount(integrationId, input) {
      return mapTeamsPersonalAccount(await client.apiTeamsPersonalControllerUpdate({ integrationId, body: teamsPersonalBody(input) }))
    },
    async loginTeamsPersonal(integrationId) {
      return mapTeamsPersonalAccount(await client.apiTeamsPersonalControllerLogin({ integrationId }))
    },
    async logoutTeamsPersonal(integrationId) {
      return mapTeamsPersonalAccount(await client.apiTeamsPersonalControllerLogout({ integrationId }))
    },
    async refreshTeamsPersonalChats(integrationId) {
      return (await client.apiTeamsPersonalControllerRefresh({ integrationId })).discoveredChats
    },
  }
}

export const apiMessagingChannelRepository = createMessagingChannelRepository(browserApiTransport)
