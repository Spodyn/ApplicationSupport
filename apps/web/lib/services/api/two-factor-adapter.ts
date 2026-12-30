import type { ApiTransport } from "@usi/api-client/generated"
import { createApiClient } from "@usi/api-client/generated"
import type { TwoFactorRepository } from "../two-factor"
import { browserApiTransport } from "./http-transport"

export function createTwoFactorRepository(transport: ApiTransport): TwoFactorRepository {
  const api = createApiClient(transport)
  return {
    status: () => api.apiTwoFactorControllerStatus(),
    begin: () => api.apiTwoFactorControllerSetup(),
    async confirm(password, code) {
      await api.apiTwoFactorControllerConfirm({ body: { password, code } })
    },
    async disable(password, code) {
      await api.apiTwoFactorControllerDisable({ body: { password, code } })
    },
    async reset(userId) {
      await api.apiTwoFactorControllerReset({ userId })
    },
  }
}

export const apiTwoFactorRepository = createTwoFactorRepository(browserApiTransport)
