import { SettingsPage } from "@/components/settings/settings-page"

export default async function SettingsRoute({ searchParams }: { searchParams: Promise<{ tab?: string }> }) {
  const { tab } = await searchParams
  return <SettingsPage initialTab={typeof tab === "string" ? tab : undefined} />
}
