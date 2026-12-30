import type { SenderModeProvider, SenderModeState, SenderModeValue } from "@/lib/domain/sender-mode"

/** Sender administration (ADMIN with manage_integrations). Every connection has its own sender and account. */
export interface SenderModeRepository {
  /** The sender the next connection of this provider starts with. */
  getNext(provider: SenderModeProvider): Promise<SenderModeValue>
  chooseNext(provider: SenderModeProvider, mode: SenderModeValue): Promise<SenderModeValue>
  get(integrationId: string): Promise<SenderModeState>
  change(integrationId: string, mode: SenderModeValue, version: number): Promise<SenderModeState>
  /** Chooses the sender before the shared account is connected; nothing changes until it is. */
  plan(integrationId: string, mode: SenderModeValue): Promise<SenderModeState>
  /** Returns the provider's consent page to open in the administrator's browser. */
  startConnect(integrationId: string): Promise<string>
  disconnect(integrationId: string): Promise<void>
}
