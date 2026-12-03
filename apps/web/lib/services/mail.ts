import type { MailDelivery, MailNotificationRule, MailSettings, MailSettingsInput, MailTestResult } from "@/lib/domain/mail"

export interface MailRepository {
  getSettings(): Promise<MailSettings>
  saveSettings(input: MailSettingsInput): Promise<MailSettings>
  sendTest(recipient?: string): Promise<MailTestResult>
  listRules(): Promise<MailNotificationRule[]>
  saveRules(rules: MailNotificationRule[]): Promise<MailNotificationRule[]>
  listDeliveries(): Promise<MailDelivery[]>
}
