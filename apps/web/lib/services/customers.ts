import type { CustomerNote } from "@/lib/domain/customer-note"

export interface CustomerNoteRepository {
  get(customerId: string): Promise<CustomerNote>
  /** An empty note clears it. `version` guards against overwriting a colleague's edit. */
  update(customerId: string, note: string, version: number): Promise<CustomerNote>
}
