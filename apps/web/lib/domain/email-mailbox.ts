export type EmailSecurity = "ssl_tls" | "starttls"

export interface EmailMailbox {
  integrationId: string
  displayName: string
  status: "configuring" | "enabled" | "disabled"
  address: string
  imapHost: string
  imapPort: number
  imapSecurity: EmailSecurity
  smtpHost: string
  smtpPort: number
  smtpSecurity: EmailSecurity
  username: string
  passwordConfigured: boolean
  folder: string
  defaultCustomerId: string
  monitoringSince: string
  lastPollAt?: string
  lastErrorCode?: string
  version: number
}

export interface EmailMailboxInput {
  displayName: string
  address: string
  imapHost: string
  imapPort: number
  imapSecurity: EmailSecurity
  smtpHost: string
  smtpPort: number
  smtpSecurity: EmailSecurity
  username: string
  /** Write-only. Empty keeps the stored password when editing. */
  password: string
  folder: string
  defaultCustomerId: string
  version?: number
}

export interface EmailMailboxPreset {
  id: "gmail" | "zoho" | "custom"
  label: string
  imapHost: string
  imapPort: number
  imapSecurity: EmailSecurity
  smtpHost: string
  smtpPort: number
  smtpSecurity: EmailSecurity
}

/** Password-based IMAP presets. Microsoft 365 needs OAuth sign-in, which is a later phase. */
export const emailMailboxPresets: EmailMailboxPreset[] = [
  { id: "gmail", label: "Gmail / Google Workspace", imapHost: "imap.gmail.com", imapPort: 993, imapSecurity: "ssl_tls", smtpHost: "smtp.gmail.com", smtpPort: 465, smtpSecurity: "ssl_tls" },
  { id: "zoho", label: "Zoho Mail", imapHost: "imap.zoho.eu", imapPort: 993, imapSecurity: "ssl_tls", smtpHost: "smtp.zoho.eu", smtpPort: 465, smtpSecurity: "ssl_tls" },
  { id: "custom", label: "Inny serwer IMAP/SMTP", imapHost: "", imapPort: 993, imapSecurity: "ssl_tls", smtpHost: "", smtpPort: 587, smtpSecurity: "starttls" },
]
