export interface TwoFactorStatus {
  enabled: boolean
  /** The organization requires it, so it cannot be switched off. */
  required: boolean
}

export interface TwoFactorSetup {
  secret: string
  uri: string
}

/** Who must use two-factor sign-in (DEC-MANDATORY-TWO-FACTOR-001). */
export type TwoFactorPolicy = "OFF" | "ADMINS" | "EVERYONE"

/** Accepts what people type or paste, e.g. "123 456". */
export function codeDigits(value: string): string {
  return value.replace(/\D/g, "").slice(0, 6)
}
