import type { User } from "@/lib/domain/shared"

export interface AuthenticatedUser extends User {
  effectivePermissions: string[]
  /** Nothing else works until the person sets up two-factor sign-in. */
  twoFactorSetupRequired?: boolean
}

export interface LoginCredentials {
  email: string
  password: string
  /** Authenticator code, once the server asks for it. */
  code?: string
}

export interface CredentialAction {
  token: string
  password: string
  /** Authenticator code, once the server asks for it. */
  twoFactorCode?: string
}
