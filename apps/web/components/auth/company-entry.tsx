"use client"

import Link from "next/link"
import { useRouter } from "next/navigation"
import { useEffect, useRef, useState } from "react"
import { useT } from "@/lib/i18n/provider"
import { useEnterCompany } from "@/lib/services/auth-queries"

/** DEC-SUPERADMIN-COMPANY-ACCESS-001: the link from the console works once and for two minutes. */
export function CompanyEntry() {
  const t = useT()
  const router = useRouter()
  const { mutateAsync } = useEnterCompany()
  const started = useRef(false)
  const [failed, setFailed] = useState(false)

  // The token travels in the URL fragment, which browsers never send to a server; drop it from the history at once.
  useEffect(() => {
    if (started.current) return
    started.current = true
    const token = /^#token=([A-Za-z0-9_-]{16,256})$/.exec(window.location.hash)?.[1]
    window.history.replaceState(null, "", window.location.pathname)
    const open = async () => {
      if (!token) throw new Error("Missing entry token")
      await mutateAsync(token)
      router.replace("/cases")
    }
    open().catch(() => setFailed(true))
  }, [mutateAsync, router])

  return (
    <div className="usi-auth-card">
      <div>
        <h1>{t("Wejście do firmy")}</h1>
        {failed
          ? <p role="alert">{t("Link wygasł albo został już użyty. Wróć do zakładki Środowiska i wejdź jeszcze raz.")}</p>
          : <p role="status">{t("Otwieram firmę…")}</p>}
      </div>
      {failed && <Link className="text-[13px] font-medium text-link hover:underline" href="/login">{t("Przejdź do logowania")}</Link>}
    </div>
  )
}
