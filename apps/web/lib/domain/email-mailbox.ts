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
  id: "gmail" | "icloud" | "yahoo" | "onet" | "wp" | "interia" | "o2" | "zoho" | "custom"
  label: string
  imapHost: string
  imapPort: number
  imapSecurity: EmailSecurity
  smtpHost: string
  smtpPort: number
  smtpSecurity: EmailSecurity
  /** Polish source text explaining how to get a password the provider accepts over IMAP/SMTP. */
  signInGuide?: string
  signInGuideUrl?: string
}

/** Server-side detection result: a preset id, "microsoft" (needs OAuth, not available yet) or "custom". */
export type EmailProviderDetection = EmailMailboxPreset["id"] | "microsoft"

/** Password-based IMAP presets. Microsoft 365 and Outlook.com need OAuth sign-in, which is a later phase. */
export const emailMailboxPresets: EmailMailboxPreset[] = [
  { id: "gmail", label: "Gmail / Google Workspace", imapHost: "imap.gmail.com", imapPort: 993, imapSecurity: "ssl_tls", smtpHost: "smtp.gmail.com", smtpPort: 465, smtpSecurity: "ssl_tls",
    signInGuide: "Włącz weryfikację dwuetapową na koncie Google, utwórz hasło aplikacji i wklej je w pole Hasło.", signInGuideUrl: "https://myaccount.google.com/apppasswords" },
  { id: "icloud", label: "iCloud Mail", imapHost: "imap.mail.me.com", imapPort: 993, imapSecurity: "ssl_tls", smtpHost: "smtp.mail.me.com", smtpPort: 587, smtpSecurity: "starttls",
    signInGuide: "Na koncie Apple wybierz Logowanie i bezpieczeństwo → Hasła do aplikacji i utwórz nowe hasło.", signInGuideUrl: "https://account.apple.com/account/manage" },
  { id: "yahoo", label: "Yahoo Mail", imapHost: "imap.mail.yahoo.com", imapPort: 993, imapSecurity: "ssl_tls", smtpHost: "smtp.mail.yahoo.com", smtpPort: 465, smtpSecurity: "ssl_tls",
    signInGuide: "W ustawieniach bezpieczeństwa konta Yahoo wygeneruj hasło aplikacji.", signInGuideUrl: "https://login.yahoo.com/account/security" },
  { id: "onet", label: "Onet Poczta", imapHost: "imap.poczta.onet.pl", imapPort: 993, imapSecurity: "ssl_tls", smtpHost: "smtp.poczta.onet.pl", smtpPort: 465, smtpSecurity: "ssl_tls",
    signInGuide: "W ustawieniach poczty Onet włącz dostęp z programów pocztowych (IMAP/SMTP) i użyj hasła do skrzynki." },
  { id: "wp", label: "Poczta WP", imapHost: "imap.wp.pl", imapPort: 993, imapSecurity: "ssl_tls", smtpHost: "smtp.wp.pl", smtpPort: 465, smtpSecurity: "ssl_tls",
    signInGuide: "W ustawieniach Poczty WP włącz dostęp przez IMAP i SMTP, a następnie użyj hasła do skrzynki." },
  { id: "interia", label: "Poczta Interia", imapHost: "poczta.interia.pl", imapPort: 993, imapSecurity: "ssl_tls", smtpHost: "poczta.interia.pl", smtpPort: 465, smtpSecurity: "ssl_tls",
    signInGuide: "W ustawieniach Poczty Interia włącz obsługę programów pocztowych, a następnie użyj hasła do skrzynki." },
  { id: "o2", label: "Poczta o2", imapHost: "poczta.o2.pl", imapPort: 993, imapSecurity: "ssl_tls", smtpHost: "poczta.o2.pl", smtpPort: 465, smtpSecurity: "ssl_tls",
    signInGuide: "W ustawieniach Poczty o2 włącz dostęp przez IMAP i SMTP, a następnie użyj hasła do skrzynki." },
  { id: "zoho", label: "Zoho Mail", imapHost: "imap.zoho.eu", imapPort: 993, imapSecurity: "ssl_tls", smtpHost: "smtp.zoho.eu", smtpPort: 465, smtpSecurity: "ssl_tls",
    signInGuide: "Przy włączonej weryfikacji dwuetapowej utwórz w Zoho hasło aplikacji (Bezpieczeństwo → Hasła aplikacji).", signInGuideUrl: "https://accounts.zoho.eu/home#security/app_password" },
  { id: "custom", label: "Inny serwer IMAP/SMTP", imapHost: "", imapPort: 993, imapSecurity: "ssl_tls", smtpHost: "", smtpPort: 587, smtpSecurity: "starttls",
    signInGuide: "Dane serwera znajdziesz w panelu hostingu poczty lub u administratora domeny." },
]
