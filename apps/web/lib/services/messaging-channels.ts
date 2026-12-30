import type { DiscordServer, DiscordServerInput, TeamsPersonalAccount, TeamsPersonalInput, TelegramBot, TelegramBotInput, WhatsAppNumber, WhatsAppNumberInput } from "@/lib/domain/messaging-channels"

/** Administration of WhatsApp numbers and Discord servers (ADMIN with manage_integrations). */
export interface MessagingChannelRepository {
  getWhatsAppNumber(integrationId: string): Promise<WhatsAppNumber>
  createWhatsAppNumber(input: WhatsAppNumberInput): Promise<WhatsAppNumber>
  updateWhatsAppNumber(integrationId: string, input: WhatsAppNumberInput): Promise<WhatsAppNumber>
  getTelegramBot(integrationId: string): Promise<TelegramBot>
  createTelegramBot(input: TelegramBotInput): Promise<TelegramBot>
  updateTelegramBot(integrationId: string, input: TelegramBotInput): Promise<TelegramBot>
  getDiscordServer(integrationId: string): Promise<DiscordServer>
  createDiscordServer(input: DiscordServerInput): Promise<DiscordServer>
  updateDiscordServer(integrationId: string, input: DiscordServerInput): Promise<DiscordServer>
  /** Re-reads the server's text channels; new channels arrive switched off. Returns how many were found. */
  refreshDiscordChannels(integrationId: string): Promise<number>
  getTeamsPersonalAccount(integrationId: string): Promise<TeamsPersonalAccount>
  createTeamsPersonalAccount(input: TeamsPersonalInput): Promise<TeamsPersonalAccount>
  updateTeamsPersonalAccount(integrationId: string, input: TeamsPersonalInput): Promise<TeamsPersonalAccount>
  loginTeamsPersonal(integrationId: string): Promise<TeamsPersonalAccount>
  logoutTeamsPersonal(integrationId: string): Promise<TeamsPersonalAccount>
  refreshTeamsPersonalChats(integrationId: string): Promise<number>
}
