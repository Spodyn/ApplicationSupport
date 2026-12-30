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
    admins: view.admins.map((admin) => ({ ...admin, invitedAt: admin.invitedAt ?? undefined })),
  }
}

export function createPlatformRepository(transport: ApiTransport): PlatformRepository {
  const api = createApiClient(transport)
  return {
    async overview() {
      const view = await api.apiPlatformControllerEnvironments()
      return { agentOnline: view.agentOnline, releases: [...view.releases], environments: view.environments.map(map) }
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
    async archive(environmentId) {
      await api.apiPlatformControllerArchive({ environmentId })
    },
  }
}

export const apiPlatformRepository = createPlatformRepository(browserApiTransport)
