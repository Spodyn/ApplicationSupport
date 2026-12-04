/** Team-visible note about a customer (DEC-CUSTOMER-HISTORY-001). */
export interface CustomerNote {
  customerId: string
  note?: string
  updatedAt?: string
  updatedBy?: string
  version: number
}

export const customerNoteMaxLength = 2000
