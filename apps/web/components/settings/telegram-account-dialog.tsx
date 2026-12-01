"use client"

import { useEffect, useRef, useState } from "react"
import { Button } from "@/components/ui/button"
import { Dialog, DialogContent, DialogDescription, DialogHeader, DialogTitle } from "@/components/ui/dialog"
import { Input } from "@/components/ui/input"
import { Label } from "@/components/ui/label"
import { Switch } from "@/components/ui/switch"
import { ConfirmDialog } from "@/components/design-system/confirm-dialog"
import { notify } from "@/components/design-system/notify"
import { useTelegramAccount } from "@/lib/services/queries"
import { useT } from "@/lib/i18n/provider"
import type { TelegramAuthorizationAction } from "@/lib/domain/administration"
import { formatDateTime } from "@/lib/format"

const inputs: Record<string, { action: TelegramAuthorizationAction; label: string; type: string }> = {
  WAIT_CODE: { action: "code", label: "Kod logowania Telegrama", type: "text" },
  WAIT_PASSWORD: { action: "password", label: "Hasło weryfikacji dwuetapowej", type: "password" },
  WAIT_EMAIL: { action: "email", label: "Adres e-mail do weryfikacji Telegrama", type: "email" },
  WAIT_EMAIL_CODE: { action: "email-code", label: "Kod z wiadomości e-mail", type: "text" },
}
const statusLabels: Record<string, string> = {
  WAIT_LOGIN: "Oczekuje na autoryzację",
  WAIT_QR: "Oczekuje na zeskanowanie kodu QR",
  WAIT_CODE: "Oczekuje na kod logowania",
  ["WAIT_PASSWORD"]: "Wymagana weryfikacja dwuetapowa",
  WAIT_EMAIL: "Wymagana weryfikacja e-mail",
  WAIT_EMAIL_CODE: "Oczekuje na kod z e-maila",
  READY: "Konto zalogowane",
  DISCONNECTING: "Trwa odłączanie konta",
  ACCOUNT_MISMATCH: "To połączenie jest przypisane do innego konta Telegram.",
  CONFIGURATION_ERROR: "Sprawdź poświadczenia aplikacji Telegram na serwerze.",
  UNAVAILABLE: "Integracja Telegrama jest niedostępna.",
  STARTING: "Uruchamianie sesji Telegrama",
}

function TelegramQr({ url }: { url: string }) {
  const canvas = useRef<HTMLCanvasElement>(null)
  const t = useT()
  const [unavailable, setUnavailable] = useState(false)
  useEffect(() => {
    let cancelled = false
    const render = async () => {
      try {
        const { toCanvas } = await import("qrcode")
        if (!cancelled && canvas.current) await toCanvas(canvas.current, url, { width: 224, margin: 3 })
      } catch {
        if (!cancelled) setUnavailable(true)
      }
    }
    void render()
    return () => { cancelled = true }
  }, [url])
  if (unavailable) return <p role="alert">{t("Kod QR jest niedostępny.")}</p>
  return <canvas ref={canvas} role="img" aria-label={t("Kod QR logowania Telegrama")} className="rounded border border-border" />
}

export function TelegramAccountDialog({ integrationId, close, editCredentials }: {
  integrationId?: string
  close: () => void
  editCredentials: () => void
}) {
  const t = useT()
  const { state, authorize, discover, disconnect, automatic } = useTelegramAccount(integrationId)
  const [credential, setCredential] = useState("")
  const [confirmDisconnect, setConfirmDisconnect] = useState(false)
  const account = state.data
  const phase = account?.state ?? "STARTING"
  const field = phase === "WAIT_LOGIN"
    ? { action: "phone" as const, label: "Numer telefonu w formacie międzynarodowym", type: "tel" }
    : inputs[phase]
  const busy = authorize.isPending || discover.isPending || disconnect.isPending

  const submit = async (action: TelegramAuthorizationAction, value?: string) => {
    setCredential("")
    try {
      await authorize.mutateAsync({ action, value })
    } catch {
      notify.error(t("Nie udało się potwierdzić autoryzacji Telegrama."))
    } finally {
      authorize.reset()
    }
  }

  return (
    <Dialog open={Boolean(integrationId)} onOpenChange={(open) => { if (!open) close() }}>
      <DialogContent>
        <DialogHeader>
          <DialogTitle>{t("Konto Telegram")}</DialogTitle>
          <DialogDescription>{t("Telegram udziela dostępu do konta. USI zapisuje metadane rozmów, a do Cases przyjmuje wiadomości wyłącznie po ręcznym włączeniu monitoringu.")}</DialogDescription>
        </DialogHeader>
        <p role="status">{t(state.isError ? "Integracja Telegrama jest niedostępna." : statusLabels[phase] ?? "Integracja Telegrama jest niedostępna.")}</p>
        {phase === "WAIT_LOGIN" && (
          <Button type="button" disabled={busy} onClick={() => void submit("qr")}>{t("Połącz kodem QR")}</Button>
        )}
        {!state.isError && (phase === "WAIT_LOGIN" || phase === "CONFIGURATION_ERROR") && (
          <Button type="button" variant="outline" disabled={busy} onClick={editCredentials}>
            {t("Zmień dane aplikacji Telegram")}
          </Button>
        )}
        {phase === "WAIT_QR" && account?.qrUrl && (
          <div className="space-y-2">
            <TelegramQr key={account.qrUrl} url={account.qrUrl} />
            <p className="text-sm text-muted-foreground">{t("Zeskanuj kod w Telegramie w Ustawienia → Urządzenia → Połącz urządzenie.")}</p>
          </div>
        )}
        {field && (
          <form className="space-y-2" onSubmit={(event) => {
            event.preventDefault()
            void submit(field.action, credential)
          }}>
            <Label htmlFor="telegram-login-value">{t(field.label)}</Label>
            <Input id="telegram-login-value" type={field.type} value={credential} autoComplete="off"
              onChange={(event) => setCredential(event.target.value)} />
            <Button type="submit" disabled={!credential || busy}>{t("Potwierdź")}</Button>
          </form>
        )}
        {phase === "READY" && (
          <div className="space-y-2">
            <p>{t(account?.connected ? "Połączenie sprawne" : "Ponowne łączenie z Telegramem")}</p>
            <div className="flex items-center gap-2">
              <Switch id="telegram-automatic-discovery" checked={Boolean(account?.automaticDiscovery)}
                disabled={automatic.isPending} onCheckedChange={(enabled) => {
                  void automatic.mutateAsync(enabled).catch(() => notify.error(t("Nie udało się zapisać wykrywania kanałów.")))
                }} />
              <Label htmlFor="telegram-automatic-discovery">{t("Automatyczne wykrywanie kanałów")}</Label>
            </div>
            {account?.discovering && <p role="status">{t("Trwa wykrywanie rozmów Telegrama")}</p>}
            {account?.discoveredAt && <p className="text-sm text-muted-foreground">
              {t("Ostatnie wykrywanie: {{date}}", { date: formatDateTime(account.discoveredAt) })}
            </p>}
            <div className="flex flex-wrap gap-2">
              <Button variant="outline" type="button" disabled={!account?.connected || account.discovering || busy}
                onClick={() => void discover.mutateAsync().catch(() => notify.error(t("Nie udało się pobrać kanałów")))}>
                {t("Pobierz kanały")}
              </Button>
              <Button variant="destructive" type="button" disabled={busy} onClick={() => setConfirmDisconnect(true)}>
                {t("Odłącz konto Telegram")}
              </Button>
            </div>
          </div>
        )}
        <ConfirmDialog
          open={confirmDisconnect}
          onOpenChange={setConfirmDisconnect}
          title={t("Odłączyć konto Telegram?")}
          description={t("Sesja serwera zostanie unieważniona. Historia spraw zostanie zachowana.")}
          destructive
          onConfirm={() => {
            setConfirmDisconnect(false)
            void disconnect.mutateAsync().catch(() => notify.error(t("Nie udało się odłączyć konta Telegram.")))
          }}
        />
      </DialogContent>
    </Dialog>
  )
}
