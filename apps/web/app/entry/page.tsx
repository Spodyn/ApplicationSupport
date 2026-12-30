"use client"

import { AuthScreen } from "@/components/auth/auth-screen"
import { CompanyEntry } from "@/components/auth/company-entry"

export default function EntryPage() {
  return (
    <AuthScreen>
      <CompanyEntry />
    </AuthScreen>
  )
}
