import { createApiClient, type UserProfile } from "@usi/api-client/generated"
import type { Profile, ProfileRepository } from "@/lib/domain/profile"
import { browserApiTransport } from "./http-transport"

const api = createApiClient(browserApiTransport)

const profile = ({ firstName, lastName, fullName, email, jobTitle, pictureUrl }: UserProfile): Profile => ({
  firstName, lastName, fullName, email, jobTitle: jobTitle ?? undefined, pictureUrl: pictureUrl ?? undefined,
})

export const apiProfileRepository: ProfileRepository = {
  async get() {
    return profile(await api.getUserProfile())
  },
  async save({ firstName, lastName, jobTitle }) {
    return profile(await api.saveUserProfile({ body: { firstName, lastName, jobTitle: jobTitle.trim() || null } }))
  },
  async savePicture(picture) {
    const body = new FormData()
    body.append("file", picture, "picture.jpg")
    return profile(await browserApiTransport.request<UserProfile>({ method: "PUT", path: "/api/v1/users/me/profile/picture", body }))
  },
  async removePicture() {
    return profile(await api.removeUserPicture())
  },
}
