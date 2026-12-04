import type { ApiCustomerNoteServiceCustomerNoteView, ApiTransport } from "@usi/api-client/generated"
import { createApiClient } from "@usi/api-client/generated"
import type { CustomerNote } from "@/lib/domain/customer-note"
import type { CustomerNoteRepository } from "../customers"
import { browserApiTransport } from "./http-transport"

export function mapCustomerNote(view: ApiCustomerNoteServiceCustomerNoteView, customerId: string): CustomerNote {
  return {
    customerId: view.customerId ?? customerId,
    note: view.note ?? undefined,
    updatedAt: view.updatedAt ?? undefined,
    updatedBy: view.updatedBy ?? undefined,
    version: view.version,
  }
}

export function createCustomerNoteRepository(transport: ApiTransport): CustomerNoteRepository {
  const client = createApiClient(transport)
  return {
    async get(customerId) {
      return mapCustomerNote(await client.apiCustomerNoteControllerGet({ customerId }), customerId)
    },
    async update(customerId, note, version) {
      return mapCustomerNote(await client.apiCustomerNoteControllerUpdate({ customerId, body: { note, version } }), customerId)
    },
  }
}

export const apiCustomerNoteRepository = createCustomerNoteRepository(browserApiTransport)
