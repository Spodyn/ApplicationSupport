"use client"

import { Dialog, DialogContent, DialogDescription, DialogHeader, DialogTitle } from "@/components/ui/dialog"
import { caseShortcuts } from "@/lib/domain/shortcuts"
import { useT } from "@/lib/i18n/provider"

export function ShortcutCheatSheet({ open, onOpenChange }: { open: boolean; onOpenChange: (open: boolean) => void }) {
  const t = useT()
  return (
    <Dialog open={open} onOpenChange={onOpenChange}>
      <DialogContent className="sm:max-w-sm">
        <DialogHeader>
          <DialogTitle>{t("Skróty klawiaturowe")}</DialogTitle>
          <DialogDescription>{t("Działają, gdy kursor nie jest w polu tekstowym. Niedostępna akcja nic nie robi.")}</DialogDescription>
        </DialogHeader>
        <dl data-shortcut-cheat-sheet className="grid gap-1.5 text-[13px]">
          {caseShortcuts.map((shortcut) => (
            <div key={shortcut.key} className="flex items-center justify-between gap-3">
              <dt>{t(shortcut.label)}</dt>
              <dd><kbd className="usi-kbd">{shortcut.key}</kbd></dd>
            </div>
          ))}
          <div className="flex items-center justify-between gap-3 border-t border-border pt-1.5 text-muted-foreground">
            <dt>{t("Po rozwiązaniu otwiera się następna sprawa z bieżącego widoku")}</dt>
          </div>
        </dl>
      </DialogContent>
    </Dialog>
  )
}
