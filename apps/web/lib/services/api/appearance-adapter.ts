import { createApiClient, type AppearancePreferences, type ApiTransport } from "@usi/api-client/generated"
import type { AccountAppearance } from "@/lib/domain/appearance"
import type { AppearanceRepository } from "../appearance"
import { browserApiTransport } from "./http-transport"

function mapAppearance(value: AppearancePreferences): AccountAppearance {
  return {
    look: value.look === "PRECISION" ? "precision" : "violet",
    mode: value.mode === "LIGHT" ? "light" : "dark",
    saved: value.saved,
  }
}

export function createAppearanceRepository(transport: ApiTransport): AppearanceRepository {
  const client = createApiClient(transport)
  return {
    async get() {
      return mapAppearance(await client.getAppearancePreferences())
    },
    async save({ look, mode }) {
      return mapAppearance(await client.saveAppearancePreferences({
        body: { look: look === "precision" ? "PRECISION" : "VIOLET", mode: mode === "light" ? "LIGHT" : "DARK" },
      }))
    },
  }
}

export const apiAppearanceRepository = createAppearanceRepository(browserApiTransport)
