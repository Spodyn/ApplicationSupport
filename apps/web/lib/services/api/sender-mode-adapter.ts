import type { ApiSenderModeView, ApiTransport } from "@usi/api-client/generated"
import { createApiClient } from "@usi/api-client/generated"
import type { SenderModeState, SenderModeValue } from "@/lib/domain/sender-mode"
import type { SenderModeRepository } from "../sender-mode"
import { browserApiTransport } from "./http-transport"

const mode = (value?: string): SenderModeValue => value === "SUPPORT_ACCOUNT" ? "SUPPORT_ACCOUNT" : "BOT"

function map(view: ApiSenderModeView): SenderModeState {
  return {
    mode: mode(view.mode),
    plannedMode: mode(view.plannedMode ?? view.mode),
    version: view.version,
    supportAccountReady: view.supportAccountReady,
    accountName: view.accountName ?? undefined,
  }
}

export function createSenderModeRepository(transport: ApiTransport): SenderModeRepository {
  const api = createApiClient(transport)
  return {
    async getNext(provider) {
      return mode((await api.apiIntegrationAdminControllerNextConnectionSender({ provider })).mode)
    },
    async chooseNext(provider, next) {
      return mode((await api.apiIntegrationAdminControllerChooseNextConnectionSender({ provider, body: { mode: next } })).mode)
    },
    async get(integrationId) {
      return map(await api.apiIntegrationAdminControllerSenderMode({ integrationId }))
    },
    async change(integrationId, next, version) {
      return map(await api.apiIntegrationAdminControllerChangeSenderMode({ integrationId, body: { mode: next, version } }))
    },
    async plan(integrationId, next) {
      return map(await api.apiIntegrationAdminControllerPlanSenderMode({ integrationId, body: { mode: next } }))
    },
    async startConnect(integrationId) {
      const { authorizeUrl } = await api.apiIntegrationAdminControllerStartSupportAccount({ integrationId })
      if (!authorizeUrl?.startsWith("https://")) throw new Error("Nie udało się rozpocząć autoryzacji konta.")
      return authorizeUrl
    },
    async disconnect(integrationId) {
      await api.apiIntegrationAdminControllerDisconnectSupportAccount({ integrationId })
    },
  }
}

export const apiSenderModeRepository = createSenderModeRepository(browserApiTransport)
