import { apiCurrentUserRepository } from "./api/auth-adapter"
import { apiAdministrationSettingsRepository } from "./api/administration-settings-adapter"
import { apiAdministrationUserRepository } from "./api/administration-users-adapter"
import { apiInboxRepository } from "./api/inbox-adapter"
import { apiDirectMessagesRepository } from "./api/direct-messages-adapter"
import { apiAnalyticsRepository } from "./api/analytics-adapter"
import { apiInboxPreferencesRepository } from "./api/inbox-preferences-adapter"
import { apiProfileRepository } from "./api/profile-adapter"
import { apiAppearanceRepository } from "./api/appearance-adapter"
import { apiMailRepository } from "./api/mail-adapter"
import { apiLogRepository } from "./api/logs-adapter"
import { apiEmailMailboxRepository } from "./api/email-mailbox-adapter"
import { apiSavedReplyRepository } from "./api/saved-replies-adapter"
import { apiCustomerNoteRepository } from "./api/customer-note-adapter"
import { apiRoutingRepository } from "./api/routing-adapter"
import { apiPushRepository } from "./api/push-adapter"
import { apiAiRepository } from "./api/ai-adapter"
import { apiMessagingChannelRepository } from "./api/messaging-channels-adapter"
import { apiSenderModeRepository } from "./api/sender-mode-adapter"
import { apiPlatformRepository } from "./api/platform-adapter"
import { apiTwoFactorRepository } from "./api/two-factor-adapter"

/**
 * Jedyny punkt wiążący interfejsy usług z implementacją danych.
 * Przy podłączaniu klienta wygenerowanego z OpenAPI należy podmienić wyłącznie
 * implementacje w tym rejestrze; komponenty i hooki zapytań pozostają bez zmian.
 */
export const serviceRegistry = {
  currentUser: apiCurrentUserRepository,
  inboxPreferences: apiInboxPreferencesRepository,
  profile: apiProfileRepository,
  appearance: apiAppearanceRepository,
  inbox: apiInboxRepository,
  directMessages: apiDirectMessagesRepository,
  administrationUsers: apiAdministrationUserRepository,
  administrationSettings: apiAdministrationSettingsRepository,
  analytics: apiAnalyticsRepository,
  mail: apiMailRepository,
  logs: apiLogRepository,
  emailMailboxes: apiEmailMailboxRepository,
  savedReplies: apiSavedReplyRepository,
  customerNotes: apiCustomerNoteRepository,
  routing: apiRoutingRepository,
  push: apiPushRepository,
  ai: apiAiRepository,
  messagingChannels: apiMessagingChannelRepository,
  senderModes: apiSenderModeRepository,
  platform: apiPlatformRepository,
  twoFactor: apiTwoFactorRepository,
}
