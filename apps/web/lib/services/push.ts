import type { PushPreferences, PushStatus, PushSubscriptionInput } from "@/lib/domain/push"

/** DEC-WEB-PUSH-001: the signed-in person's Web Push subscriptions and the kinds of notification they want. */
export interface PushRepository {
  status(): Promise<PushStatus>
  savePreferences(preferences: PushPreferences): Promise<PushPreferences>
  subscribe(subscription: PushSubscriptionInput): Promise<void>
  unsubscribe(endpoint: string): Promise<void>
}
