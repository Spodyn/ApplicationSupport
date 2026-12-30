import type { TwoFactorSetup, TwoFactorStatus } from "@/lib/domain/two-factor"

export interface TwoFactorRepository {
  status(): Promise<TwoFactorStatus>
  begin(): Promise<TwoFactorSetup>
  confirm(password: string, code: string): Promise<void>
  disable(password: string, code: string): Promise<void>
  /** An administrator helps someone who lost their phone. */
  reset(userId: string, code?: string): Promise<void>
}
