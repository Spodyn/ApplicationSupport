export type SenderModeProvider = "SLACK" | "TEAMS"
export type SenderModeValue = "BOT" | "SUPPORT_ACCOUNT"

/** DEC-SENDER-MODE-001, DEC-MANY-CONNECTIONS-001: one choice per connection, never per channel. */
export interface SenderModeState {
  mode: SenderModeValue
  /** What the administrator picked; it differs from mode until the shared account is connected. */
  plannedMode: SenderModeValue
  version: number
  supportAccountReady: boolean
  /** The account signed in for this connection. */
  accountName?: string
}
