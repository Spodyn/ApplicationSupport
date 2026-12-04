"use client"

import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from "@/components/ui/select"
import type { ManagedCustomer } from "@/lib/domain/administration"
import { userError } from "@/lib/i18n/errors"
import { useT } from "@/lib/i18n/provider"
import { Field } from "./settings-primitives"

/** Stable provider codes the server names in a problem detail (DEC-WHATSAPP-CHANNEL-001, DEC-DISCORD-CHANNEL-001). */
export const providerErrorLabels: Record<string, string> = {
  WHATSAPP_TOKEN_INVALID: "Meta odrzuciła token dostępu. Wygeneruj nowy token użytkownika systemowego.",
  WHATSAPP_NUMBER_NOT_ACCESSIBLE: "Token nie ma dostępu do tego Phone number ID. Sprawdź identyfikator i uprawnienia.",
  DISCORD_TOKEN_INVALID: "Discord odrzucił token bota. Zresetuj token w Developer Portal i wpisz go ponownie.",
  DISCORD_BOT_NOT_IN_SERVER: "Bot nie jest na tym serwerze. Najpierw dodaj go linkiem zaproszenia.",
  DISCORD_MESSAGE_CONTENT_INTENT_DISABLED: "Włącz Message Content Intent dla bota w Developer Portal (Bot → Privileged Gateway Intents).",
  DISCORD_GATEWAY_REFUSED: "Discord odrzucił połączenie bota. Sprawdź token i ustawienia aplikacji.",
  DISCORD_TOKEN_MISSING: "Brak zapisanego tokenu bota. Wpisz go ponownie.",
  PROVIDER_RATE_LIMITED: "Dostawca chwilowo ogranicza liczbę zapytań. Spróbuj za chwilę.",
  PROVIDER_UNAVAILABLE: "Dostawca jest chwilowo niedostępny. Spróbuj ponownie później.",
}

export function describeProviderError(error: unknown, t: ReturnType<typeof useT>) {
  const message = error instanceof Error ? error.message : ""
  const code = Object.keys(providerErrorLabels).find((candidate) => message.includes(candidate))
  return code ? t(providerErrorLabels[code]) : userError(error)
}

export function CustomerSelect({ label, customers, value, onChange }: {
  label: string
  customers: ManagedCustomer[]
  value: string
  onChange: (value: string) => void
}) {
  const t = useT()
  const options = customers.filter((customer) => customer.active || customer.id === value)
  return (
    <Field label={label}>
      <Select value={value} onValueChange={(next) => onChange(String(next))}>
        <SelectTrigger className="w-full" aria-label={label}>
          <SelectValue>{options.find((customer) => customer.id === value)?.name ?? t("Wybierz klienta")}</SelectValue>
        </SelectTrigger>
        <SelectContent>
          {options.map((customer) => <SelectItem key={customer.id} value={customer.id}>{customer.name}</SelectItem>)}
        </SelectContent>
      </Select>
    </Field>
  )
}

export function ReadOnlyValue({ value }: { value: string }) {
  return <p className="usi-mono-p flex h-9 items-center rounded-md border border-border bg-muted/40 px-3 text-[13px]">{value}</p>
}
