"use client"

import { useState } from "react"
import { Info } from "lucide-react"
import { Button } from "@/components/ui/button"
import { Dialog, DialogContent, DialogDescription, DialogFooter, DialogHeader, DialogTitle } from "@/components/ui/dialog"
import { Input } from "@/components/ui/input"
import { ErrorState } from "@/components/design-system/data-states"
import { notify } from "@/components/design-system/notify"
import type { ManagedCustomer } from "@/lib/domain/administration"
import { isTelegramBotToken, type TelegramBot, type TelegramBotInput } from "@/lib/domain/messaging-channels"
import { userError } from "@/lib/i18n/errors"
import { useT } from "@/lib/i18n/provider"
import { useTelegramBot, useTelegramBotActions } from "@/lib/services/queries"
import { CustomerSelect, describeProviderError, ReadOnlyValue } from "./messaging-channel-fields"
import { Field, Notice } from "./settings-primitives"

/** DEC-PROVIDER-TELEGRAM-001: connects or edits a Telegram bot; the server registers the webhook itself. */
export function TelegramBotDialog({ integrationId, customers, close }: {
  integrationId?: string
  customers: ManagedCustomer[]
  close: () => void
}) {
  const t = useT()
  const bot = useTelegramBot(integrationId)
  if (integrationId && bot.isError) {
    return (
      <Dialog open onOpenChange={(open) => !open && close()}>
        <DialogContent>
          <DialogHeader><DialogTitle>{t("Bot Telegram")}</DialogTitle></DialogHeader>
          <ErrorState title={t("Nie udało się wczytać bota")} description={userError(bot.error)} />
        </DialogContent>
      </Dialog>
    )
  }
  if (integrationId && !bot.data) return null
  return <BotForm key={bot.data?.integrationId ?? "new"} bot={bot.data} customers={customers} close={close} />
}

function BotForm({ bot, customers, close }: { bot?: TelegramBot; customers: ManagedCustomer[]; close: () => void }) {
  const t = useT()
  const actions = useTelegramBotActions()
  const [form, setForm] = useState<TelegramBotInput>(() => ({
    displayName: bot?.displayName ?? "",
    defaultCustomerId: bot?.defaultCustomerId ?? customers.find((customer) => customer.active)?.id ?? "",
    botToken: "",
  }))
  const pending = actions.create.isPending || actions.update.isPending
  const token = form.botToken.trim()
  const valid = form.defaultCustomerId !== "" && (token === "" ? Boolean(bot) : isTelegramBotToken(token))

  const save = async () => {
    try {
      if (bot) {
        await actions.update.mutateAsync({ integrationId: bot.integrationId, input: form })
        notify.success(t("Zapisano ustawienia bota Telegram"))
      } else {
        const created = await actions.create.mutateAsync(form)
        notify.success(t("Bot Telegram podłączony"), t("Napisz do @{{username}} w Telegramie, aby sprawdzić połączenie.", { username: created.username }))
      }
      close()
    } catch (error) {
      notify.error(t("Nie udało się zapisać bota Telegram"), describeProviderError(error, t))
    } finally {
      setForm((current) => ({ ...current, botToken: "" }))
    }
  }

  return (
    <Dialog open onOpenChange={(open) => !open && !pending && close()}>
      <DialogContent className="max-h-[90vh] overflow-y-auto sm:max-w-xl" data-telegram-bot-dialog>
        <DialogHeader>
          <DialogTitle>{bot ? t("Konfiguruj bota Telegram") : t("Dodaj bota Telegram")}</DialogTitle>
          <DialogDescription>{t("Klienci piszą do bota albo w grupie, do której go dodasz. Odpowiedzi wychodzą jako bot.")}</DialogDescription>
        </DialogHeader>
        <form className="grid gap-4" onSubmit={(event) => { event.preventDefault(); void save() }}>
          {bot && <Field label={t("Nazwa bota")}><ReadOnlyValue value={`@${bot.username}`} /></Field>}
          {bot && !bot.readsAllGroupMessages && (
            <Notice tone="warn" icon={Info} title={t("Bot nie widzi wszystkich wiadomości w grupach")}>
              {t("W grupach widzi tylko polecenia i odpowiedzi na swoje wiadomości. W BotFather wyślij /setprivacy, wybierz bota i Disable, a potem usuń bota z grupy i dodaj ponownie. Czaty prywatne działają bez tej zmiany.")}
            </Notice>
          )}
          <Field label={t("Token bota")} hint={bot?.botTokenConfigured
            ? t("Token jest zapisany i zaszyfrowany. Wpisz nowy, aby go zmienić.")
            : t("Token otrzymany od BotFather, np. 123456:ABC… Traktuj go jak hasło.")}>
            <Input type="password" autoComplete="new-password" value={form.botToken} placeholder={bot?.botTokenConfigured ? "••••••••••" : ""}
              aria-invalid={token !== "" && !isTelegramBotToken(token)} onChange={({ target: box }) => setForm({ ...form, botToken: box.value })} />
          </Field>
          <Field label={t("Nazwa")} hint={t("Widoczna na liście integracji.")}>
            <Input value={form.displayName} placeholder={t("Bot wsparcia")} onChange={(event) => setForm({ ...form, displayName: event.target.value })} />
          </Field>
          <CustomerSelect label={t("Klient domyślny dla nowych czatów")} customers={customers} value={form.defaultCustomerId}
            onChange={(value) => setForm({ ...form, defaultCustomerId: value })} />
          <p className="text-xs text-muted-foreground">{t("Każdy czat jest osobnym kanałem. W zakładce Kanały możesz przypisać go do właściwego klienta albo wyłączyć.")}</p>
          <DialogFooter>
            <Button type="button" variant="outline" disabled={pending} onClick={close}>{t("Anuluj")}</Button>
            <Button type="submit" disabled={!valid || pending}>{pending ? t("Sprawdzanie połączenia…") : bot ? t("Zapisz") : t("Połącz bota")}</Button>
          </DialogFooter>
        </form>
      </DialogContent>
    </Dialog>
  )
}
