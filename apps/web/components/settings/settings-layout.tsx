"use client"

import { createContext, useContext, useState, type ReactNode } from "react"
import { Inbox, MessageSquareText, PanelLeft, Palette, ShieldCheck, UserRound, type LucideIcon } from "lucide-react"
import { Tabs as TabsPrimitive } from "@base-ui/react/tabs"
import { useShell } from "@/components/layout/shell-context"
import { Button } from "@/components/ui/button"
import { useT } from "@/lib/i18n/provider"
import { TwoFactorPanel } from "./two-factor-panel"
import { ProfilePanel } from "./profile-panel"
import { PersonalizationPanel } from "./personalization-panel"
import { InboxPreferencesPanel } from "./inbox-preferences-panel"
import { SavedRepliesPanel } from "./saved-replies-panel"

export interface SettingsEntry {
  value: string
  label: string
  icon: LucideIcon
  /** Draws a warning dot; the explanation is repeated inside the section. */
  attention?: string
  content: ReactNode
}

export interface SettingsGroup {
  label: string
  entries: SettingsEntry[]
}

const SettingsNavigation = createContext<(tab: string) => void>(() => {})

/** Opens another settings section, e.g. from the setup checklist. */
export function useSettingsNavigation() {
  return useContext(SettingsNavigation)
}

/** Personal sections every authenticated account owns. */
function personalGroup(): SettingsGroup {
  return {
    label: "Osobiste",
    entries: [
      { value: "profile", label: "Mój profil", icon: UserRound, content: <ProfilePanel /> },
      { value: "personalization", label: "Personalizacja", icon: Palette, content: <PersonalizationPanel /> },
      { value: "security", label: "Bezpieczeństwo konta", icon: ShieldCheck, content: <TwoFactorPanel /> },
      { value: "inbox", label: "Preferencje skrzynki", icon: Inbox, content: <InboxPreferencesPanel /> },
      { value: "replies", label: "Gotowe odpowiedzi", icon: MessageSquareText, content: <SavedRepliesPanel /> },
    ],
  }
}

export function SettingsLayout({ initialTab, subtitle, groups = [], headerAction }: {
  initialTab: string
  subtitle: string
  /** Restricted sections, supplied only for accounts allowed to see them. */
  groups?: SettingsGroup[]
  headerAction?: ReactNode
}) {
  const t = useT()
  const shell = useShell()
  const all = [...groups, personalGroup()]
  const entries = all.flatMap((group) => group.entries)
  const initial = entries.some((entry) => entry.value === initialTab) ? initialTab : entries[0].value
  const [tab, setTab] = useState(initial)
  const select = (value: string) => { if (entries.some((entry) => entry.value === value)) setTab(value) }
  return (
    <SettingsNavigation.Provider value={select}>
    <TabsPrimitive.Root value={tab} onValueChange={(value) => setTab(String(value))} orientation="vertical" className="flex min-h-0 min-w-0 flex-1 flex-col lg:flex-row">
      <aside className="flex shrink-0 flex-col border-b border-border bg-panel lg:w-60 lg:overflow-y-auto lg:border-b-0 lg:border-r lg:px-3 lg:py-[18px]">
        <div className="flex items-start gap-2 px-3 pt-3 lg:px-[11px] lg:pt-0">
          <Button variant="ghost" size="icon-sm" className="lg:hidden" onClick={() => shell?.openMobileNav()} aria-label={t("Przełącz panel boczny")}>
            <PanelLeft />
          </Button>
          <div className="min-w-0 flex-1">
            <h1 className="usi-h1">{t("Ustawienia")}</h1>
            <p className="mb-1 mt-0.5 text-[12.5px] leading-snug text-muted-foreground">{subtitle}</p>
          </div>
          {headerAction}
        </div>
        <TabsPrimitive.List aria-label={t("Sekcje ustawień")} className="usi-scroll flex gap-1 overflow-x-auto px-3 py-2 lg:flex-col lg:gap-0 lg:overflow-visible lg:p-0">
          {all.map((group) => (
            <div key={group.label} role="presentation" className="contents">
              <span role="presentation" className="usi-sg hidden lg:block">{t(group.label)}</span>
              {group.entries.map(({ value, label, icon: Icon, attention }) => (
                <TabsPrimitive.Tab key={value} value={value} className="usi-sn w-auto shrink-0 lg:w-full">
                  <Icon aria-hidden="true" className="size-4 shrink-0" strokeWidth={1.8} />
                  {t(label)}
                  {attention && <span aria-hidden="true" data-attention title={attention} className="ml-auto size-[7px] shrink-0 rounded-full bg-[var(--usi-rkl)]" />}
                </TabsPrimitive.Tab>
              ))}
            </div>
          ))}
        </TabsPrimitive.List>
      </aside>
      <main className="usi-scroll min-h-0 min-w-0 flex-1 overflow-y-auto bg-background">
        <div className="w-full px-3 py-5 md:px-7 md:pb-7">
          {entries.map((entry) => (
            <TabsPrimitive.Panel key={entry.value} value={entry.value} className="min-w-0 outline-none">
              {entry.content}
            </TabsPrimitive.Panel>
          ))}
        </div>
      </main>
    </TabsPrimitive.Root>
    </SettingsNavigation.Provider>
  )
}
