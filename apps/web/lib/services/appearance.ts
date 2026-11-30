import type { AccountAppearance, Appearance } from "@/lib/domain/appearance"

export interface AppearanceRepository {
  get(): Promise<AccountAppearance>
  save(appearance: Appearance): Promise<AccountAppearance>
}
