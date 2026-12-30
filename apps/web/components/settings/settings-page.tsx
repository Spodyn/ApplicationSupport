"use client"

import { useT } from "@/lib/i18n/provider"
import { useCurrentUser } from "@/lib/services/queries"
import { AdministrationSettingsPage } from "./administration-settings-page"
import { SettingsLayout } from "./settings-layout"

/**
 * Every account reaches Settings for its personal preferences. Administrative
 * sections are mounted, and their data requested, only for permissions the account has; the
 * API enforces the same boundary independently.
 */
export function SettingsPage({ initialTab }: { initialTab?: string }) {
  const t = useT()
  const user = useCurrentUser()
  if (!user.data) return null
  if (user.data.role === "admin") return <AdministrationSettingsPage initialTab={initialTab ?? "general"} permissions={user.data.effectivePermissions} />
  return <SettingsLayout initialTab={initialTab ?? "personalization"} subtitle={t("Twoje osobiste preferencje")} />
}
