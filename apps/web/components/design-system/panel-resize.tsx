"use client"

import { useCallback, useRef, useState, useSyncExternalStore, type KeyboardEvent, type PointerEvent } from "react"
import { cn } from "@/lib/utils"

interface Bounds { min: number; max: number; initial: number }

const subscribe = () => () => {}

function readWidth(key: string, bounds: Bounds): number {
  try {
    const stored = Number(window.localStorage.getItem(key))
    if (Number.isFinite(stored) && stored >= bounds.min && stored <= bounds.max) return stored
  } catch {
    // A blocked storage area only loses the remembered width.
  }
  return bounds.initial
}

/** A remembered, bounded panel width. Purely a per-browser convenience. */
export function usePanelWidth(key: string, bounds: Bounds) {
  const stored = useSyncExternalStore(subscribe, () => readWidth(key, bounds), () => bounds.initial)
  const [chosen, setChosen] = useState<number>()
  const width = chosen ?? stored
  const setWidth = useCallback((value: number) => {
    const next = Math.round(Math.min(bounds.max, Math.max(bounds.min, value)))
    setChosen(next)
    try {
      window.localStorage.setItem(key, String(next))
    } catch {
      // The width still applies for this visit.
    }
  }, [key, bounds.min, bounds.max])
  return { width, setWidth, ...bounds }
}

/**
 * Drag or use the arrow keys to resize a neighbouring panel. `direction` is +1
 * when dragging right widens the panel and -1 when it narrows it.
 */
export function ResizeGrip({ label, panel, direction, className }: {
  label: string
  panel: ReturnType<typeof usePanelWidth>
  direction: 1 | -1
  className?: string
}) {
  const origin = useRef<{ x: number; width: number }>(undefined)
  const [dragging, setDragging] = useState(false)
  const { width, setWidth, min, max, initial } = panel

  const start = (event: PointerEvent<HTMLDivElement>) => {
    origin.current = { x: event.clientX, width }
    event.currentTarget.setPointerCapture(event.pointerId)
    setDragging(true)
  }
  const move = (event: PointerEvent<HTMLDivElement>) => {
    if (origin.current) setWidth(origin.current.width + (event.clientX - origin.current.x) * direction)
  }
  const stop = () => {
    origin.current = undefined
    setDragging(false)
  }
  const onKeyDown = (event: KeyboardEvent<HTMLDivElement>) => {
    const step = event.shiftKey ? 48 : 16
    const next = event.key === "ArrowRight" ? width + step * direction
      : event.key === "ArrowLeft" ? width - step * direction
      : event.key === "Home" ? min : event.key === "End" ? max : undefined
    if (next === undefined) return
    event.preventDefault()
    setWidth(next)
  }

  return (
    <div role="separator" aria-orientation="vertical" aria-label={label} aria-valuemin={min} aria-valuemax={max} aria-valuenow={width}
      tabIndex={0} title={label} data-dragging={dragging || undefined} className={cn("usi-grip", className)}
      onPointerDown={start} onPointerMove={move} onPointerUp={stop} onPointerCancel={stop}
      onDoubleClick={() => setWidth(initial)} onKeyDown={onKeyDown}>
      <span aria-hidden="true" />
    </div>
  )
}
