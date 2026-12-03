import type { NotificationType } from "./administration"

export type MailSecurity = "starttls" | "ssl_tls" | "none"

export interface MailSettings {
  enabled: boolean
  host: string
  port: number
  security: MailSecurity
  username: string
  /** The stored SMTP password is write-only; the UI only learns whether one exists. */
  passwordConfigured: boolean
  fromAddress: string
  fromName: string
  replyTo: string
  lastTestAt?: string
  lastTestOutcome?: "sent" | "failed"
  lastTestErrorCode?: string
  version: number
}

export interface MailSettingsInput {
  enabled: boolean
  host: string
  port: number
  security: MailSecurity
  username: string
  /** Empty keeps the stored password. */
  password: string
  clearPassword: boolean
  fromAddress: string
  fromName: string
  replyTo: string
  version: number
}

export interface MailTestResult {
  outcome: "sent" | "failed"
  errorCode?: string
  testedAt: string
}

export type MailRecipient =
  | { type: "admins" }
  | { type: "case_owner" }
  | { type: "address"; value: string }

export interface MailNotificationRule {
  id?: string
  name: string
  enabled: boolean
  types: NotificationType[]
  recipients: MailRecipient[]
}

export interface MailDelivery {
  id: string
  category: "account" | "notification"
  template: "password_reset" | "invitation" | "notification"
  recipient: string
  status: "pending" | "sending" | "sent" | "failed" | "expired"
  attempts: number
  lastErrorCode?: string
  createdAt: string
  sentAt?: string
}

export interface MailPreset {
  id: "google" | "microsoft" | "ses" | "custom"
  label: string
  host: string
  port: number
  security: MailSecurity
  hint: string
}

/** Connection presets only fill host/port/security; credentials always come from the administrator. */
export const mailPresets: MailPreset[] = [
  { id: "google", label: "Gmail / Google Workspace", host: "smtp.gmail.com", port: 587, security: "starttls",
    hint: "Użyj hasła aplikacji konta Google (wymaga weryfikacji dwuetapowej) albo przekaźnika SMTP Workspace." },
  { id: "microsoft", label: "Microsoft 365", host: "smtp.office365.com", port: 587, security: "starttls",
    hint: "Skrzynka musi mieć włączone uwierzytelnione SMTP (SMTP AUTH) w centrum administracyjnym Exchange." },
  { id: "ses", label: "Amazon SES", host: "email-smtp.eu-central-1.amazonaws.com", port: 587, security: "starttls",
    hint: "Użyj danych SMTP wygenerowanych w konsoli SES i zweryfikowanej domeny nadawcy. Zmień region w adresie serwera, jeśli trzeba." },
  { id: "custom", label: "Inny serwer SMTP", host: "", port: 587, security: "starttls",
    hint: "Dowolny serwer SMTP z TLS. Połączenie bez szyfrowania jest dozwolone tylko bez logowania (np. wewnętrzny przekaźnik)." },
]
