import type { Channel } from "./shared"

/** DEC-WHATSAPP-CHANNEL-001: a connected WhatsApp Business number (Cloud API). Credentials never return. */
export interface WhatsAppNumber {
  integrationId: string
  displayName: string
  status: "configuring" | "enabled" | "disabled"
  phoneNumberId: string
  displayPhoneNumber: string
  defaultCustomerId: string
  accessTokenConfigured: boolean
  appSecretConfigured: boolean
  webhookUrl: string
  verifyToken?: string
  connectedAt: string
}

export interface WhatsAppNumberInput {
  displayName: string
  phoneNumberId: string
  defaultCustomerId: string
  /** Empty keeps the stored value when editing. */
  accessToken: string
  appSecret: string
}

/** DEC-DISCORD-CHANNEL-001: a connected Discord server with the organization's bot. */
export interface DiscordServer {
  integrationId: string
  displayName: string
  status: "configuring" | "enabled" | "disabled"
  applicationId: string
  guildId: string
  guildName?: string
  defaultCustomerId: string
  botTokenConfigured: boolean
  installUrl: string
  gatewayConnectedAt?: string
  lastErrorCode?: string
}

export interface DiscordServerInput {
  displayName: string
  applicationId: string
  guildId: string
  defaultCustomerId: string
  /** Empty keeps the stored token when editing. */
  botToken: string
}

/** VIEW_CHANNEL, SEND_MESSAGES, READ_MESSAGE_HISTORY and SEND_MESSAGES_IN_THREADS — nothing else. */
export const discordBotPermissions = "274877975552"

export const isPhoneNumberId = (value: string) => /^[0-9]{5,32}$/.test(value.trim())
export const isDiscordId = (value: string) => /^[0-9]{17,20}$/.test(value.trim())

/** The bot invitation link; built in the browser so it is available before the server is saved. */
export function discordInstallUrl(applicationId: string, guildId: string): string | undefined {
  if (!isDiscordId(applicationId)) return undefined
  const params = new URLSearchParams({ client_id: applicationId.trim(), scope: "bot", permissions: discordBotPermissions })
  if (isDiscordId(guildId)) {
    params.set("guild_id", guildId.trim())
    params.set("disable_guild_select", "true")
  }
  return `https://discord.com/oauth2/authorize?${params.toString()}`
}

/** Providers whose replies carry text only (DEC-WHATSAPP-CHANNEL-001, DEC-DISCORD-CHANNEL-001). */
export function acceptsAttachments(channel: Channel): boolean {
  return channel !== "whatsapp" && channel !== "discord"
}

/** The provider's maximum reply length, enforced again by the server. */
export function replyLengthLimit(channel: Channel): number | undefined {
  if (channel === "whatsapp") return 4096
  if (channel === "discord") return 2000
  return undefined
}

/**
 * WhatsApp accepts free-form replies only within 24 hours of the customer's last message; templates are out of
 * scope, so outside the window the agent waits for the customer to write again.
 */
export function whatsappWindowClosed(channel: Channel, closesAt: string | undefined, now: number = Date.now()): boolean {
  if (channel !== "whatsapp") return false
  if (!closesAt) return true
  return new Date(closesAt).getTime() <= now
}
