import type { EmailMailbox, EmailMailboxInput } from "@/lib/domain/email-mailbox"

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
}
