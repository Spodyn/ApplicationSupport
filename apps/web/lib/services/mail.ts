import type { MailDelivery, MailNotificationRule, MailSettings, MailSettingsInput, MailTestResult } from "@/lib/domain/mail"

export interface MailRepository {
  getSettings(): Promise<MailSettings>
  saveSettings(input: MailSettingsInput): Promise<MailSettings>
  sendTest(recipient?: string): Promise<MailTestResult>
  /** Mail of the owner's console, for a superadmin only (DEC-PLATFORM-MAIL-001). */
  getPlatformSettings(): Promise<MailSettings>
  savePlatformSettings(input: MailSettingsInput, twoFactorCode: string): Promise<MailSettings>
  sendPlatformTest(recipient?: string): Promise<MailTestResult>
  listRules(): Promise<MailNotificationRule[]>
  saveRules(rules: MailNotificationRule[]): Promise<MailNotificationRule[]>
  listDeliveries(): Promise<MailDelivery[]>
}
