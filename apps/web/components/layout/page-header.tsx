"use client"

import { useT } from "@/lib/i18n/provider"
import type { ReactNode } from "react"
import { PanelLeftIcon } from "lucide-react"
import { Button } from "@/components/ui/button"
import { useShell } from "@/components/layout/shell-context"

interface PageHeaderProps {
  title: string
  description?: string
  actions?: ReactNode
}

export function PageHeader({ title, description, actions }: PageHeaderProps) {
  const t = useT()
  const shell = useShell()
  return (
    <header className="usi-page-header max-md:!px-3 max-md:!py-3">
      <Button
        variant="ghost"
        size="icon"
        className="lg:hidden"
        onClick={() => shell?.openMobileNav()}
        aria-label={t("Przełącz panel boczny")}
      >
        <PanelLeftIcon />
      </Button>

      <div className="min-w-0 flex-1">
        <h1 className="usi-h1 truncate">{title}</h1>
        {description ? <p className="usi-sub hidden truncate sm:block">{description}</p> : null}
      </div>

      {actions ? <div className="ml-auto flex min-w-0 flex-wrap items-center justify-end gap-2.5">{actions}</div> : null}
    </header>
  )
}
