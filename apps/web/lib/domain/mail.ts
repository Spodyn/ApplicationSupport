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
  /** The company has no server of its own and sends through the one HDInbox provides. */
  provided?: boolean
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

/** E-mail rules add the Monday summary (DEC-WEEKLY-REPORT-001) to the alert events chat destinations share. */
export type MailEventType = NotificationType | "weekly_report"

export interface MailNotificationRule {
  id?: string
  name: string
  enabled: boolean
  types: MailEventType[]
  recipients: MailRecipient[]
}

export interface MailDelivery {
  id: string
  category: "account" | "notification"
  template: "password_reset" | "invitation" | "notification" | "weekly_report"
  recipient: string
  status: "pending" | "sending" | "sent" | "failed" | "expired"
  attempts: number
  lastErrorCode?: string
  createdAt: string
  sentAt?: string
}

export interface MailPreset {
  id: "google" | "microsoft" | "ses" | "resend" | "custom"
  label: string
  host: string
  port: number
  security: MailSecurity
  /** Set when the provider gives every customer the same login. */
  username?: string
  hint: string
}

/** Connection presets only fill the connection (and a login shared by all customers); passwords always come from the administrator. */
export const mailPresets: MailPreset[] = [
  { id: "google", label: "Gmail / Google Workspace", host: "smtp.gmail.com", port: 587, security: "starttls",
    hint: "Użyj hasła aplikacji konta Google (wymaga weryfikacji dwuetapowej) albo przekaźnika SMTP Workspace." },
  { id: "microsoft", label: "Microsoft 365", host: "smtp.office365.com", port: 587, security: "starttls",
    hint: "Skrzynka musi mieć włączone uwierzytelnione SMTP (SMTP AUTH) w centrum administracyjnym Exchange." },
  { id: "ses", label: "Amazon SES", host: "email-smtp.eu-central-1.amazonaws.com", port: 587, security: "starttls",
    hint: "Użyj danych SMTP wygenerowanych w konsoli SES i zweryfikowanej domeny nadawcy. Zmień region w adresie serwera, jeśli trzeba." },
  { id: "resend", label: "Resend", host: "smtp.resend.com", port: 587, security: "starttls", username: "resend",
    hint: "Login to zawsze „resend”, a hasłem jest klucz API z panelu Resend. Domena nadawcy musi być tam zweryfikowana." },
  { id: "custom", label: "Inny serwer SMTP", host: "", port: 587, security: "starttls",
    hint: "Dowolny serwer SMTP z TLS. Połączenie bez szyfrowania jest dozwolone tylko bez logowania (np. wewnętrzny przekaźnik)." },
]

/**
 * DEC-WEEKLY-REPORT-001: the weekly summary belongs to no single Case, so "Case owner" selects nobody for it. True when
 * a rule asks for the report but would send it to no one.
 */
export function weeklyReportReachesNobody(rule: Pick<MailNotificationRule, "types" | "recipients">) {
  return rule.types.includes("weekly_report") && rule.recipients.length > 0 && rule.recipients.every((recipient) => recipient.type === "case_owner")
}
