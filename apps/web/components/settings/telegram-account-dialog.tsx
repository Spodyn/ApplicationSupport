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
  RESTARTING_LOGIN: "Rozpoczynanie logowania od nowa…",
  AUTHORIZATION_UNAVAILABLE: "Telegram wymaga kroku, którego HDInbox nie obsługuje. Rozpocznij od nowa lub użyj kodu QR.",
  ACCOUNT_NOT_REGISTERED: "Telegram nie znalazł istniejącego konta w tym środowisku. Rozpocznij od nowa z kontem zarejestrowanym w tym środowisku.",
  ACCOUNT_MISMATCH: "To połączenie jest przypisane do innego konta Telegram.",
  ACCOUNT_IN_USE: "To konto Telegram jest już połączone w innym połączeniu.",
  CONFIGURATION_ERROR: "Sprawdź poświadczenia aplikacji Telegram na serwerze.",
  UNAVAILABLE: "Integracja Telegrama jest niedostępna.",
  STARTING: "Uruchamianie sesji Telegrama",
  VERIFYING_ACCOUNT: "Sprawdzanie tożsamości konta Telegram…",
}
const authorizationIssues: Record<string, string> = {
  INVALID_CODE: "Telegram odrzucił kod. Sprawdź najnowszy kod i spróbuj ponownie.",
  EXPIRED_CODE: "Kod wygasł. Poproś o nowy kod lub rozpocznij logowanie od nowa.",
  INVALID_PHONE: "Telegram odrzucił numer telefonu. Sprawdź numer z kodem kraju.",
  ["INVALID_PASSWORD"]: "Telegram odrzucił hasło weryfikacji dwuetapowej.",
  ["INVALID_API_CREDENTIALS"]: "Telegram odrzucił dane aplikacji. Sprawdź api_id i api_hash.",
  RATE_LIMITED: "Telegram ograniczył liczbę prób. Odczekaj przed ponowieniem.",
  TIMEOUT: "Telegram nie odpowiedział na czas. Sprawdź stan logowania przed ponowieniem.",
  REJECTED: "Telegram odrzucił żądanie. Spróbuj ponownie lub rozpocznij logowanie od nowa.",
}
const deliveryLabels: Record<string, string> = {
  TELEGRAM: "Sprawdź wiadomość od Telegrama na urządzeniu, na którym jesteś już zalogowany.",
  SMS: "Sprawdź SMS z kodem logowania.",
  CALL: "Telegram przekaże kod przez połączenie telefoniczne.",
  EMAIL: "Sprawdź skrzynkę e-mail, w tym spam.",
}
const restartablePhases = new Set(["WAIT_QR", "WAIT_CODE", "WAIT_EMAIL", "WAIT_EMAIL_CODE", "WAIT_PASSWORD",
  "ACCOUNT_NOT_REGISTERED", "ACCOUNT_IN_USE", "AUTHORIZATION_UNAVAILABLE"])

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
  const authorizing = authorize.isPending || Boolean(account?.authorizing)
  const busy = authorizing || discover.isPending || disconnect.isPending
  const checkingCode = phase === "WAIT_CODE" || phase === "WAIT_EMAIL_CODE"
  const retryIn = account?.resendInSeconds
  const issue = account?.authorizationIssue ? authorizationIssues[account.authorizationIssue] : null
  const delivery = account?.codeDelivery ? deliveryLabels[account.codeDelivery] : null

  const submit = async (action: TelegramAuthorizationAction, value?: string) => {
    if (busy) return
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
          <DialogDescription>{t("Telegram udziela dostępu do konta. HDInbox zapisuje metadane rozmów, a do Cases przyjmuje wiadomości wyłącznie po ręcznym włączeniu monitoringu.")}</DialogDescription>
        </DialogHeader>
        <p role="status">{t(state.isError && !account ? "Integracja Telegrama jest niedostępna." : statusLabels[phase] ?? "Integracja Telegrama jest niedostępna.")}</p>
        {phase === "READY" && account?.accountName && <p className="text-sm font-medium">{t("Zalogowane konto: {{name}}", { name: account.accountName })}</p>}
        {authorizing && <p role="status">{t("Czekamy na odpowiedź Telegrama…")}</p>}
        {!authorizing && issue && phase !== "READY" && <p role="alert" className="text-sm text-destructive">{t(issue)}</p>}
        {checkingCode && delivery && <p className="text-sm text-muted-foreground">{t(delivery)}</p>}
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
            <Input id="telegram-login-value" type={field.type} value={credential}
              autoComplete={checkingCode ? "one-time-code" : "off"}
              onChange={(event) => setCredential(event.target.value)} />
            <Button type="submit" disabled={!credential.trim() || busy}>{t(phase === "WAIT_LOGIN" ? "Wyślij kod" : "Potwierdź")}</Button>
          </form>
        )}
        {restartablePhases.has(phase) && (
          <div className="flex flex-wrap gap-2">
            {checkingCode && (
              <Button type="button" variant="outline" disabled={busy || retryIn == null || retryIn > 0}
                onClick={() => void submit("resend")}>
                {retryIn && retryIn > 0
                  ? t("Wyślij kod ponownie za {{seconds}} s", { seconds: retryIn })
                  : t("Wyślij kod ponownie")}
              </Button>
            )}
            <Button type="button" variant="ghost" disabled={busy} onClick={() => void submit("restart")}>
              {t("Zacznij logowanie od nowa")}
            </Button>
            {checkingCode && retryIn == null && (
              <p className="w-full text-sm text-muted-foreground">{t("Telegram nie udostępnia teraz ponownego wysłania kodu.")}</p>
            )}
          </div>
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
