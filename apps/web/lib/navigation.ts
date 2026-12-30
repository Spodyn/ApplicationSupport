import { PLATFORM_OPERATOR, PLATFORM_OPERATOR_SETUP } from "@/lib/domain/platform"
import {
  Building2,
  ChartColumn,
  MessagesSquare,
  MessageCircleMore,
  Settings,
  Users,
  type LucideIcon,
} from "lucide-react"

export interface NavItem {
  label: string
  href: string
  icon: LucideIcon
  description: string
  requiredPermission?: string | string[]
}

/** Główna nawigacja aplikacji (lewa listwa). */
export const navItems: NavItem[] = [
  {
    label: "Sprawy",
    href: "/cases",
    icon: MessageCircleMore,
    description: "Wszystkie rozmowy ze wszystkich kanałów",
  },
  {
    label: "Wiadomości prywatne",
    href: "/direct-messages",
    icon: MessagesSquare,
    description: "Prywatne rozmowy z członkami zespołu",
  },
  {
    label: "Statystyki",
    href: "/statistics",
    icon: ChartColumn,
    description: "Wskaźniki i trendy zespołu wsparcia",
    requiredPermission: "view_global_statistics",
  },
  {
    label: "Użytkownicy",
    href: "/users",
    icon: Users,
    description: "Agenci i klienci w systemie",
    requiredPermission: "manage_users",
  },
  {
    label: "Środowiska",
    href: "/environments",
    icon: Building2,
    description: "Osobny HDInbox dla każdej firmy",
    requiredPermission: [PLATFORM_OPERATOR, PLATFORM_OPERATOR_SETUP],
  },
  {
    label: "Ustawienia",
    href: "/settings",
    icon: Settings,
    // Every account owns its Personalization; administrative sections stay restricted.
    description: "Ustawienia aplikacji",
  },
]

export function visibleNavItems(user: { role: string; effectivePermissions: string[] } | undefined) {
  return navItems.filter((item) => !item.requiredPermission
    || [item.requiredPermission].flat().some((permission) => user?.effectivePermissions.includes(permission)))
}
