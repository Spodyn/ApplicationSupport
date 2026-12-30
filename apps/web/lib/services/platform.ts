import type { EnvironmentCommand, EnvironmentInput, PlatformOverview } from "@/lib/domain/platform"

/** The owner's console; the API accepts only the platform operator. */
export interface PlatformRepository {
  overview(): Promise<PlatformOverview>
  create(input: EnvironmentInput): Promise<void>
  command(id: string, command: EnvironmentCommand): Promise<void>
  inviteAdmin(id: string, admin: { email: string; fullName: string }): Promise<void>
  /** Returns the activation link once; the server forgets it afterwards. */
  takeLink(id: string, email: string): Promise<string>
  /** Stops the company and schedules its data for deletion; `code` is the superadmin's own two-factor code. */
  archive(id: string, name: string, code: string): Promise<void>
  restore(id: string): Promise<void>
  extend(id: string, months: number): Promise<void>
  aiLimit(id: string, limitCents: number): Promise<void>
  sharedMail(id: string, enabled: boolean): Promise<void>
  /** Asks the server to open the company for the signed-in superadmin; `code` is their own two-factor code. */
  enter(id: string, code: string): Promise<void>
  /** The one-time entry link, or undefined while the server is still preparing it. */
  takeEntry(id: string): Promise<string | undefined>
  /** E-mails the deletion code; returns when it expires. */
  sendDeletionCode(id: string): Promise<string>
  deleteNow(id: string, code: string): Promise<void>
}
