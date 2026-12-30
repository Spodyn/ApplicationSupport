import { createApiClient } from "@usi/api-client/generated"
import type { CurrentSession, UserRole as ApiUserRole } from "@usi/api-client/generated"
import type {
  AuthenticatedUser,
  CredentialAction,
  LoginCredentials,
} from "@/lib/domain/auth"
import {
  AuthenticationRequiredError,
  TwoFactorRequiredError,
  type CurrentUserRepository,
} from "@/lib/services/current-user"
import { browserApiTransport, isUnauthorizedApiError } from "./http-transport"

const authClient = createApiClient(browserApiTransport)

function mapRole(role: ApiUserRole): AuthenticatedUser["role"] {
  switch (role) {
    case "USER":
      return "agent"
    case "CUSTOM":
      return "custom"
    case "ADMIN":
      return "admin"
    case "SUPERADMIN":
      return "superadmin"
  }
}

function mapCurrentSession(session: CurrentSession): AuthenticatedUser {
  return {
    id: session.id,
    fullName: session.displayName,
    email: session.email,
    avatarUrl: session.pictureUrl ?? undefined,
    role: mapRole(session.role),
    presence: "online",
    createdAt: session.createdAt,
    effectivePermissions: [...session.effectivePermissions],
    twoFactorSetupRequired: session.twoFactorSetupRequired,
  }
}

async function currentSession(): Promise<AuthenticatedUser> {
  try {
    return mapCurrentSession(await authClient.getCurrentSession())
  } catch (error) {
    if (isUnauthorizedApiError(error)) throw new AuthenticationRequiredError()
    throw error
  }
}

async function prepareCsrfCookie(): Promise<void> {
  try {
    await authClient.getCurrentSession()
  } catch (error) {
    if (!isUnauthorizedApiError(error)) throw error
  }
}

export const apiCurrentUserRepository: CurrentUserRepository = {
  get: currentSession,

  async login(credentials: LoginCredentials) {
    await prepareCsrfCookie()
    try {
      return mapCurrentSession(await authClient.login({ body: credentials }))
    } catch (error) {
      if (isUnauthorizedApiError(error) && error.problem?.code === "TWO_FACTOR_REQUIRED") throw new TwoFactorRequiredError()
      if (isUnauthorizedApiError(error)) throw new AuthenticationRequiredError()
      throw error
    }
  },

  async enter(token: string) {
    await prepareCsrfCookie()
    return mapCurrentSession(await authClient.enterCompany({ body: { token } }))
  },

  async logout() {
    try {
      await authClient.logout()
    } catch (error) {
      if (!isUnauthorizedApiError(error)) throw error
    }
  },

  async completeCredential(action: CredentialAction) {
    await prepareCsrfCookie()
    try {
      await authClient.completeCredentialToken({ body: action })
    } catch (error) {
      if (isUnauthorizedApiError(error) && error.problem?.code === "TWO_FACTOR_REQUIRED") throw new TwoFactorRequiredError()
      throw error
    }
  },

  async requestPasswordReset(email: string) {
    await prepareCsrfCookie()
    await authClient.apiUserAdministrationControllerRequestReset({ body: { email: email.trim() } })
  },
}
