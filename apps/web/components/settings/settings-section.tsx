import type { ReactNode } from "react"
import { cn } from "@/lib/utils"

/** A settings page body: heading, optional actions and content. */
export function SettingsSection({ title, description, actions, children, className }: {
  title: string
  description: string
  actions?: ReactNode
  children: ReactNode
  className?: string
}) {
  return (
    <section className={cn("flex min-w-0 flex-col gap-3.5", className)}>
      <header className="flex flex-wrap items-end gap-2.5">
        <div className="min-w-0 flex-1 basis-60">
          <h2 className="usi-h2">{title}</h2>
          <p className="mt-0.5 text-[13px] text-muted-foreground">{description}</p>
        </div>
        {actions}
      </header>
      {children}
    </section>
  )
}
