import type { EmailMailbox, EmailMailboxInput, EmailProviderDetection } from "@/lib/domain/email-mailbox"

export interface EmailMailboxTestResult {
  imapOk: boolean
  smtpOk: boolean
  errorCode?: string
}

export interface EmailMailboxRepository {
  get(integrationId: string): Promise<EmailMailbox>
  create(input: EmailMailboxInput): Promise<EmailMailbox>
  update(integrationId: string, input: EmailMailboxInput): Promise<EmailMailbox>
  test(integrationId: string): Promise<EmailMailboxTestResult>
  /** Suggests a preset from the address domain (well-known domains, otherwise public MX records). */
  detectProvider(address: string): Promise<EmailProviderDetection>
}
