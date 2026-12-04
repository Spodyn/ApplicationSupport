import type { DiscordServer, DiscordServerInput, WhatsAppNumber, WhatsAppNumberInput } from "@/lib/domain/messaging-channels"

/** Administration of WhatsApp numbers and Discord servers (ADMIN with manage_integrations). */
export interface MessagingChannelRepository {
  getWhatsAppNumber(integrationId: string): Promise<WhatsAppNumber>
  createWhatsAppNumber(input: WhatsAppNumberInput): Promise<WhatsAppNumber>
  updateWhatsAppNumber(integrationId: string, input: WhatsAppNumberInput): Promise<WhatsAppNumber>
  getDiscordServer(integrationId: string): Promise<DiscordServer>
  createDiscordServer(input: DiscordServerInput): Promise<DiscordServer>
  updateDiscordServer(integrationId: string, input: DiscordServerInput): Promise<DiscordServer>
  /** Re-reads the server's text channels; new channels arrive switched off. Returns how many were found. */
  refreshDiscordChannels(integrationId: string): Promise<number>
}
