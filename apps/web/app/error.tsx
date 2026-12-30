"use client"

import { ErrorState } from "@/components/design-system/data-states"

/** Keeps the navigation usable when one screen fails to render. */
export default function ScreenError({ reset }: { error: Error; reset: () => void }) {
  return (
    <main className="grid flex-1 place-items-center">
      <ErrorState title="Nie udało się wyświetlić tej strony" onRetry={reset} />
    </main>
  )
}
