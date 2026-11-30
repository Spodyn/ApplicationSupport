"use client"

import { useT } from "@/lib/i18n/provider"
import Link from "next/link"
import { usePathname } from "next/navigation"
import { visibleNavItems } from "@/lib/navigation"
import { useCurrentUser, useRailCounts } from "@/lib/services/queries"
import { UserMenu } from "@/components/layout/user-menu"
import { BrandMark } from "@/components/layout/brand-mark"

/**
 * Wąska, główna listwa nawigacyjna aplikacji (po lewej stronie).
 * Widoczność (desktop vs. arkusz mobilny) kontroluje komponent nadrzędny.
 */
export function AppRail({
  onNavigate,
  unassignedCases,
}: {
  onNavigate?: () => void
  /** Count reported by the inbox when it is on screen; otherwise it is fetched. */
  unassignedCases?: number
}) {
  const t = useT()
  const pathname = usePathname()
  const currentUser = useCurrentUser()
  const onInbox = pathname === "/cases" || pathname.startsWith("/cases/")
  const counts = useRailCounts(currentUser.data?.id, { cases: !onInbox })
  const badges: Record<string, { count: number | undefined; label: string; muted?: boolean }> = {
    "/cases": { count: onInbox ? unassignedCases : counts.unassignedCases, label: "Nieprzypisane sprawy: {{count}}" },
    "/direct-messages": { count: counts.unreadDirectMessages, label: "Nieprzeczytane: {{count}}", muted: true },
  }

  return (
    <nav aria-label={t("Nawigacja główna")} className="usi-rail-nav">
      <Link href="/cases" onClick={onNavigate} className="mb-3.5 flex" aria-label="Unified Support Inbox">
        <BrandMark />
      </Link>

      <ul className="flex min-h-0 w-full flex-col items-center gap-2 overflow-y-auto">
        {visibleNavItems(currentUser.data).map((item) => {
          const active = pathname === item.href || pathname.startsWith(`${item.href}/`)
          const badge = badges[item.href]
          return (
            <li key={item.href} className="flex">
              <Link
                href={item.href}
                onClick={onNavigate}
                aria-current={active ? "page" : undefined}
                aria-describedby={badge?.count ? `rail-badge-${item.href.slice(1)}` : undefined}
                className="usi-rail"
                title={t(item.label)}
              >
                <item.icon className="size-[22px] shrink-0" strokeWidth={1.65} aria-hidden="true" />
                <span className="sr-only">{t(item.label)}</span>
                {Boolean(badge?.count) && (
                  <span aria-hidden="true" data-rail-badge={item.href} className={badge.muted ? "usi-bdg usi-bdg-mu" : "usi-bdg"}>
                    {badge.count! > 99 ? "99+" : badge.count}
                  </span>
                )}
              </Link>
              {Boolean(badge?.count) && (
                <span id={`rail-badge-${item.href.slice(1)}`} hidden>{t(badge.label, { count: badge.count })}</span>
              )}
            </li>
          )
        })}
      </ul>

      <div className="mt-auto flex pt-2">
        <UserMenu variant="rail" onNavigate={onNavigate} />
      </div>
    </nav>
  )
}
