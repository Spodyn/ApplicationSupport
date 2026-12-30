"use client"

import type { ReactNode } from "react"
import { ChevronRight, QrCode } from "lucide-react"
import { setupGuides, type ScreenRow, type SetupGuideKey, type SetupStep } from "@/lib/domain/setup-guides"
import { useT } from "@/lib/i18n/provider"
import { cn } from "@/lib/utils"

/** Numbered instructions; every step shows a small drawing of the screen with the place to click highlighted. */
export function SetupSteps({ guide, extras = {}, skip = [] }: {
  guide: SetupGuideKey
  /** Buttons and addresses that belong to a step, by its id. */
  extras?: Record<string, ReactNode>
  skip?: string[]
}) {
  const t = useT()
  return (
    <div className="@container">
    <ol className="grid gap-3 @4xl:grid-cols-2 @6xl:grid-cols-3" data-setup-guide={guide}>
      {setupGuides[guide].filter((step) => !skip.includes(step.id)).map((step, index) => (
        <li key={step.id} data-setup-step={step.id} className="grid gap-3 rounded-lg border border-border p-3 @xl:grid-cols-[minmax(0,1fr)_250px] @4xl:grid-cols-1 @4xl:content-start">
          <div className="flex min-w-0 gap-3 @4xl:order-2">
            <span aria-hidden="true" className="flex size-6 shrink-0 items-center justify-center rounded-full bg-primary text-xs font-bold text-primary-foreground">{index + 1}</span>
            <div className="grid min-w-0 flex-1 content-start gap-1.5 text-[13px]">
              <h4 className="font-semibold">{t(step.title)}</h4>
              <p className="break-words text-muted-foreground">{t(step.text)}</p>
              {extras[step.id]}
            </div>
          </div>
          <SetupScreen step={step} />
        </li>
      ))}
    </ol>
    </div>
  )
}

/** A drawing, not a screenshot: it follows both looks and both color schemes. */
function SetupScreen({ step }: { step: SetupStep }) {
  const t = useT()
  return (
    <div role="img" aria-label={t("Podgląd ekranu: {{value0}}", { value0: t(step.title) })}
      className="flex items-center justify-center self-start rounded-lg bg-soft p-3 @4xl:min-h-60">
      <div className="w-full max-w-72 overflow-hidden rounded-lg border border-border bg-surface shadow-md">
      <div aria-hidden="true" className="flex items-center gap-1 border-b border-border bg-muted/60 px-2.5 py-2">
        <span className="size-1.5 rounded-full bg-[#ff5f57]" /><span className="size-1.5 rounded-full bg-[#febc2e]" /><span className="size-1.5 rounded-full bg-[#28c840]" />
        <span className="ml-1 truncate text-[11px] text-muted-foreground">{t(step.screen.title)}</span>
      </div>
      <div aria-hidden="true" className="grid gap-2 p-3 text-xs">
        {step.screen.rows.map((row, index) => <Row key={index} row={row} />)}
      </div>
      </div>
    </div>
  )
}

const focusRing = "ring-2 ring-primary ring-offset-1 ring-offset-[var(--background)]"

function Row({ row }: { row: ScreenRow }) {
  const t = useT()
  const ring = row.focus ? focusRing : ""
  switch (row.kind) {
    case "button":
      return <span className={cn("justify-self-start rounded-md px-2 py-1 font-semibold", row.focus ? "bg-primary text-primary-foreground" : "border border-border", ring)}>{t(row.label)}</span>
    case "field":
      return <span className="grid gap-0.5"><span className="text-muted-foreground">{t(row.label)}</span>
        <span className={cn("usi-mono truncate rounded border border-border bg-muted/40 px-1.5 py-0.5", ring)}>{row.value}</span></span>
    case "toggle":
      return <span className={cn("flex items-center justify-between gap-2 rounded px-1 py-0.5", ring)}><span className="truncate">{t(row.label)}</span>
        <span className={cn("flex h-3 w-5 shrink-0 items-center rounded-full p-0.5", row.value === "on" ? "justify-end bg-primary" : "bg-muted-foreground/40")}><span className="size-2 rounded-full bg-white" /></span></span>
    case "radio":
      return <span className={cn("flex items-center gap-1.5 rounded border px-1.5 py-1", row.value === "on" ? "border-primary bg-soft" : "border-border")}>
        <span className={cn("size-2.5 shrink-0 rounded-full border-2", row.value === "on" ? "border-primary bg-primary" : "border-muted-foreground")} /><span className="truncate">{t(row.label)}</span></span>
    case "message":
      return <span className={cn("max-w-full justify-self-start truncate rounded-lg bg-muted px-2 py-1", ring)}>{row.label}</span>
    case "code":
      return <span className={cn("usi-mono justify-self-start rounded border border-border bg-muted/40 px-2 py-1 font-semibold tracking-wider", ring)}>{row.label}</span>
    case "qr":
      return <span className={cn("justify-self-center rounded-md bg-white p-1.5 text-black", ring)}><QrCode className="size-14" strokeWidth={1.5} /></span>
    default:
      return <span className={cn("flex items-center justify-between gap-1 rounded border border-border px-1.5 py-1", ring)}><span className="min-w-0 break-words">{t(row.label)}</span><ChevronRight className="size-3 shrink-0 text-muted-foreground" /></span>
  }
}
