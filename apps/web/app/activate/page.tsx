"use client"

import { CredentialForm } from "@/components/auth/credential-form"
import { AuthScreen } from "@/components/auth/auth-screen"

export default function ActivatePage() {
  return (
    <AuthScreen>
      <CredentialForm />
    </AuthScreen>
  )
}
