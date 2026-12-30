import type { EnvironmentCommand, EnvironmentInput, PlatformOverview } from "@/lib/domain/platform"

/** The owner's console; the API accepts only the platform operator. */
export interface PlatformRepository {
  overview(): Promise<PlatformOverview>
  create(input: EnvironmentInput): Promise<void>
  command(id: string, command: EnvironmentCommand): Promise<void>
  inviteAdmin(id: string, admin: { email: string; fullName: string }): Promise<void>
  /** Returns the activation link once; the server forgets it afterwards. */
  takeLink(id: string, email: string): Promise<string>
  archive(id: string): Promise<void>
}
