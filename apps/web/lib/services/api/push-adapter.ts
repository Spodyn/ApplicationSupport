import type { ApiPushSubscriptionControllerPreferences, ApiPushSubscriptionControllerPushStatus, ApiTransport } from "@usi/api-client/generated"
import { createApiClient } from "@usi/api-client/generated"
import { defaultPushPreferences, type PushPreferences, type PushStatus } from "@/lib/domain/push"
import type { PushRepository } from "../push"
import { browserApiTransport } from "./http-transport"

export function mapPushPreferences(view?: ApiPushSubscriptionControllerPreferences): PushPreferences {
  return view ? { newCase: view.newCase, assigned: view.assigned, customerReply: view.customerReply, slaWarning: view.slaWarning } : { ...defaultPushPreferences }
}

export function mapPushStatus(view: ApiPushSubscriptionControllerPushStatus): PushStatus {
  return {
    enabled: view.enabled && Boolean(view.publicKey),
    publicKey: view.publicKey ?? undefined,
    subscriptionCount: view.subscriptionCount,
    preferences: mapPushPreferences(view.preferences),
  }
}

export function createPushRepository(transport: ApiTransport): PushRepository {
  const client = createApiClient(transport)
  return {
    async status() {
      return mapPushStatus(await client.apiPushSubscriptionControllerStatus())
    },
    async savePreferences(preferences) {
      return mapPushPreferences(await client.apiPushSubscriptionControllerSavePreferences({ body: preferences }))
    },
    async subscribe(subscription) {
      await client.apiPushSubscriptionControllerSubscribe({
        body: { endpoint: subscription.endpoint, keys: { p256dh: subscription.p256dh, auth: subscription.auth } },
      })
    },
    async unsubscribe(endpoint) {
      await client.apiPushSubscriptionControllerUnsubscribe({ body: { endpoint } })
    },
  }
}

export const apiPushRepository = createPushRepository(browserApiTransport)
