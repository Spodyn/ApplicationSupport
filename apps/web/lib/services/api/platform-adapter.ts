import type { ApiPlatformServiceEnvironmentView, ApiTransport } from "@usi/api-client/generated"
import { createApiClient } from "@usi/api-client/generated"
import type { PlatformEnvironment } from "@/lib/domain/platform"
import type { PlatformRepository } from "../platform"
import { browserApiTransport } from "./http-transport"

function map(view: ApiPlatformServiceEnvironmentView): PlatformEnvironment {
  return {
    id: view.id,
    slug: view.slug,
    name: view.name,
    url: view.url,
    state: view.state,
    healthy: view.healthy ?? undefined,
    release: view.release ?? undefined,
    previousRelease: view.previousRelease ?? undefined,
    activeUsers: view.activeUsers ?? undefined,
    connectedProviders: view.connectedProviders ?? undefined,
    lastBackupAt: view.lastBackupAt ?? undefined,
    createdAt: view.createdAt,
    job: view.job
      ? { kind: view.job.kind, status: view.job.status, step: view.job.step ?? undefined, errorCode: view.job.errorCode ?? undefined }
      : undefined,
    archivedAt: view.archivedAt ?? undefined,
    deleteAt: view.deleteAt ?? undefined,
    deletionNeedsEmailCode: view.deletionNeedsEmailCode,
    aiLimitCents: view.aiLimitCents,
    sharedMail: view.sharedMail,
    aiCostMicroUsd: view.aiCostMicroUsd ?? undefined,
    admins: view.admins.map((admin) => ({ ...admin, invitedAt: admin.invitedAt ?? undefined })),
  }
}

export function createPlatformRepository(transport: ApiTransport): PlatformRepository {
  const api = createApiClient(transport)
  return {
    async overview() {
      const view = await api.apiPlatformControllerEnvironments()
      return { agentOnline: view.agentOnline, releases: [...view.releases], environments: view.environments.map(map), deletionCodeAvailable: view.deletionCodeAvailable ?? false }
    },
    async create(input) {
      await api.apiPlatformControllerCreate({ body: input })
    },
    async command(environmentId, command) {
      await api.apiPlatformControllerCommand({ environmentId, body: { command } })
    },
    async inviteAdmin(environmentId, admin) {
      await api.apiPlatformControllerInviteAdmin({ environmentId, body: admin })
    },
    async takeLink(environmentId, email) {
      return (await api.apiPlatformControllerTakeLink({ environmentId, body: { email } })).url
    },
    async archive(environmentId, name, code) {
      await api.apiPlatformControllerArchive({ environmentId, body: { name, twoFactorCode: code } })
    },
    async restore(environmentId) {
      await api.apiPlatformControllerRestore({ environmentId })
    },
    async extend(environmentId, months) {
      await api.apiPlatformControllerExtend({ environmentId, body: { months } })
    },
    async aiLimit(environmentId, limitCents) {
      await api.apiPlatformControllerAiLimit({ environmentId, body: { limitCents } })
    },
    async sharedMail(environmentId, enabled) {
      await api.apiPlatformControllerSharedMail({ environmentId, body: { enabled } })
    },
    async enter(environmentId, code) {
      await api.apiPlatformControllerEnter({ environmentId, body: { twoFactorCode: code } })
    },
    async takeEntry(environmentId) {
      return (await api.apiPlatformControllerTakeEntry({ environmentId }))?.url
    },
    async sendDeletionCode(environmentId) {
      return (await api.apiPlatformControllerDeletionCode({ environmentId })).expiresAt
    },
    async deleteNow(environmentId, code) {
      await api.apiPlatformControllerDelete({ environmentId, body: { code } })
    },
  }
}

export const apiPlatformRepository = createPlatformRepository(browserApiTransport)
