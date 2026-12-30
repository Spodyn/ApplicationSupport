import { translate as t } from "@/lib/i18n/catalog"
import type {
  AuthenticatedUser,
  CredentialAction,
  LoginCredentials,
} from "@/lib/domain/auth"

export const currentUserQueryKey = ["current-user"] as const

export class AuthenticationRequiredError extends Error {
  constructor() {
    super(t("Authentication required"))
    this.name = "AuthenticationRequiredError"
  }
}

/** The password was right; the account also needs a code. */
export class TwoFactorRequiredError extends Error {
  constructor() {
    super("Two-factor code required")
    this.name = "TwoFactorRequiredError"
  }
}

export interface CurrentUserRepository {
  get(): Promise<AuthenticatedUser>
  login(credentials: LoginCredentials): Promise<AuthenticatedUser>
  /** Opens a company with the one-time link from the superadmin console. */
  enter(token: string): Promise<AuthenticatedUser>
  logout(): Promise<void>
  /** Sets a password from an invitation or reset token; the server recognises the token type. */
  completeCredential(action: CredentialAction): Promise<void>
  /** Always resolves the same way whether or not the account exists. */
  requestPasswordReset(email: string): Promise<void>
}
