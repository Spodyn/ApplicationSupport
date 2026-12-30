"use client"

import { useState, type FormEvent, type ReactNode } from "react"
import { Button } from "@/components/ui/button"
import { Dialog, DialogContent, DialogDescription, DialogFooter, DialogHeader, DialogTitle } from "@/components/ui/dialog"
import { Input } from "@/components/ui/input"
import { useT } from "@/lib/i18n/provider"

/** Confirms a sensitive operation with a six-digit code. The code leaves only through onConfirm. */
export function CodeDialog({ title, description, codeLabel, codeRequired = true, confirmLabel, confirmVariant = "destructive", pending, ready = true, children, footer, onClose, onConfirm }: {
  title: string
  description: string
  codeLabel: string
  codeRequired?: boolean
  confirmLabel: string
  confirmVariant?: "default" | "destructive"
  pending: boolean
  /** False keeps the confirmation closed, for example until the company name is typed. */
  ready?: boolean
  children?: ReactNode
  footer?: ReactNode
  onClose: () => void
  onConfirm: (code: string) => void
}) {
  const t = useT()
  const [code, setCode] = useState("")
  const digits = code.replace(/\s/g, "")
  const complete = /^\d{6}$/.test(digits) || (!codeRequired && digits === "")
  const submit = (event: FormEvent) => {
    event.preventDefault()
    if (complete && ready && !pending) onConfirm(digits)
  }
  return (
    <Dialog open onOpenChange={(open) => !open && onClose()}>
      <DialogContent>
        <form className="grid gap-4" onSubmit={submit}>
          <DialogHeader><DialogTitle>{title}</DialogTitle><DialogDescription>{description}</DialogDescription></DialogHeader>
          {children}
          {codeRequired && <CodeInput label={codeLabel} value={code} onChange={setCode} />}
          <DialogFooter>
            {footer}
            <Button type="button" variant="outline" onClick={onClose}>{t("Anuluj")}</Button>
            <Button type="submit" variant={confirmVariant} disabled={!complete || !ready || pending}>{confirmLabel}</Button>
          </DialogFooter>
        </form>
      </DialogContent>
    </Dialog>
  )
}

export function CodeInput({ label, value, onChange }: { label: string; value: string; onChange: (value: string) => void }) {
  return (
    <label className="grid gap-1.5 text-[13px]"><span className="font-medium">{label}</span>
      <Input value={value} onChange={(event) => onChange(event.target.value)} inputMode="numeric" autoComplete="one-time-code" maxLength={7}
        placeholder="000000" className="usi-mono-p w-36 tracking-[0.2em]" /></label>
  )
}
