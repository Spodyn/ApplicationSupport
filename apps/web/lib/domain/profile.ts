/** What a person says about themselves (DEC-USER-PROFILE-001). */
export interface Profile {
  firstName: string
  lastName: string
  fullName: string
  email: string
  jobTitle?: string
  pictureUrl?: string
}

export type ProfileInput = Pick<Profile, "firstName" | "lastName"> & { jobTitle: string }

export interface ProfileRepository {
  get(): Promise<Profile>
  save(input: ProfileInput): Promise<Profile>
  savePicture(picture: Blob): Promise<Profile>
  removePicture(): Promise<Profile>
}

export const pictureSide = 256

/** The largest centred square of a picture. */
export function centredSquare(width: number, height: number) {
  const side = Math.min(width, height)
  return { x: (width - side) / 2, y: (height - side) / 2, side }
}
