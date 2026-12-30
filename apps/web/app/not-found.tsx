"use client"

import Link from "next/link"
import { FileQuestion } from "lucide-react"
import { EmptyState } from "@/components/design-system/data-states"
import { useT } from "@/lib/i18n/provider"

export default function NotFound() {
  const t = useT()
  return (
    <main className="grid flex-1 place-items-center">
      <EmptyState icon={FileQuestion} title="Nie ma takiej strony" description="Adres jest nieprawidłowy albo strona została przeniesiona."
        action={<Link href="/cases" className="usi-btn">{t("Wróć do spraw")}</Link>} />
    </main>
  )
}
