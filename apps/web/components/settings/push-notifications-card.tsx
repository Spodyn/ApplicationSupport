"use client"

import { useState, useSyncExternalStore } from "react"
import { Button } from "@/components/ui/button"
import { notify } from "@/components/design-system/notify"
import { pushKinds, type PushKind, type PushPreferences } from "@/lib/domain/push"
import { userError } from "@/lib/i18n/errors"
import { useT } from "@/lib/i18n/provider"
import { currentPushSupport, PushPermissionDenied } from "@/lib/services/push-device"
import { useCurrentUser, usePushDevice, usePushDeviceToggle, usePushStatus, useSavePushPreferences } from "@/lib/services/queries"

const ignoreChanges = () => () => {}

/** DEC-WEB-PUSH-001: turn push notifications on for this device and choose which kinds arrive. */
export function PushNotificationsCard() {
  const t = useT()
  const user = useCurrentUser()
  const accountId = user.data?.id
  const status = usePushStatus(accountId)
  const device = usePushDevice(accountId)
  const toggle = usePushDeviceToggle(accountId ?? "")
  const savePreferences = useSavePushPreferences(accountId ?? "")
  // The choice shows at once; it gives way to the saved value, or back to the previous one if saving fails.
  const [draft, setDraft] = useState<PushPreferences>()
  const preferences = draft ?? status.data?.preferences
  // Read from the browser on every render (the permission can change after a prompt); unknown while server-rendering.
  const support = useSyncExternalStore(ignoreChanges, currentPushSupport, () => undefined)

  const subscribed = Boolean(device.data)
  const enable = () => {
    if (!status.data?.publicKey) return
    toggle.mutate({ enable: true, publicKey: status.data.publicKey }, {
      onSuccess: () => notify.success(t("Powiadomienia push są włączone na tym urządzeniu.")),
      onError: (error) => {
        if (error instanceof PushPermissionDenied) notify.error(t("Przeglądarka nie zezwoliła na powiadomienia."))
        else notify.error(t("Nie udało się włączyć powiadomień push."), userError(error))
      },
    })
  }
  const disable = () => toggle.mutate({ enable: false }, {
    onSuccess: () => notify.success(t("Wyłączono powiadomienia push na tym urządzeniu.")),
    onError: (error) => notify.error(t("Nie udało się wyłączyć powiadomień push."), userError(error)),
  })
  const change = (kind: PushKind, value: boolean) => {
    if (!preferences) return
    const next = { ...preferences, [kind]: value }
    setDraft(next)
    savePreferences.mutate(next, {
      onSettled: () => setDraft(undefined),
      onError: (error) => notify.error(t("Nie udało się zapisać rodzajów powiadomień."), userError(error)),
    })
  }

  return (
    <section data-push-notifications aria-labelledby="push-notifications-title" className="usi-card mt-3 grid max-w-2xl gap-2.5 p-4">
      <p id="push-notifications-title" className="font-medium">{t("Powiadomienia push")}</p>
      <p className="text-[12.5px] text-muted-foreground">{t("Powiadomienie pokazuje tylko numer sprawy, kanał i nadawcę — bez treści wiadomości. Kliknięcie otwiera sprawę.")}</p>
      {status.isPending && accountId ? <p role="status" className="text-[13px]">{t("Wczytywanie…")}</p> : status.isError ? (
        <div role="alert" className="grid justify-items-start gap-2 text-[13px]">
          <p>{t("Nie udało się wczytać ustawień powiadomień push.")}</p>
          <Button variant="outline" size="sm" onClick={() => void status.refetch()}>{t("Spróbuj ponownie")}</Button>
        </div>
      ) : !status.data?.enabled ? (
        <p role="status" className="text-[13px]">{t("Powiadomienia push nie są skonfigurowane na serwerze. Administrator musi ustawić klucze VAPID.")}</p>
      ) : (
        <>
          {support === "ios_install" ? (
            <p role="status" className="text-[13px]">{t("Na iPhonie i iPadzie dodaj aplikację do ekranu początkowego (Udostępnij → Do ekranu początkowego), otwórz ją stamtąd i włącz powiadomienia.")}</p>
          ) : support === "unsupported" ? (
            <p role="status" className="text-[13px]">{t("Ta przeglądarka nie obsługuje powiadomień push.")}</p>
          ) : support === "denied" ? (
            <p role="status" className="text-[13px]">{t("Powiadomienia są zablokowane w ustawieniach przeglądarki. Zezwól na nie dla tej strony i odśwież.")}</p>
          ) : (
            <div className="flex flex-wrap items-center gap-2">
              <p role="status" className="text-[13px]">{subscribed ? t("Włączone na tym urządzeniu.") : t("Wyłączone na tym urządzeniu.")}</p>
              {subscribed
                ? <Button size="sm" variant="outline" disabled={toggle.isPending} onClick={disable}>{t("Wyłącz na tym urządzeniu")}</Button>
                : <Button size="sm" disabled={toggle.isPending || device.isPending || !support} onClick={enable}>{t("Włącz na tym urządzeniu")}</Button>}
            </div>
          )}
          <fieldset disabled={savePreferences.isPending} className="grid gap-2">
            <legend className="mb-1 text-[13px] font-medium">{t("Powiadamiaj mnie o")}</legend>
            {pushKinds.map(({ kind, label, description }) => (
              <label key={kind} className="flex cursor-pointer items-start gap-3 text-[13px]">
                <input type="checkbox" name={`push-${kind}`} checked={preferences?.[kind] ?? false}
                  className="mt-0.5 size-4 accent-[var(--usi-ac)]" onChange={(event) => change(kind, event.target.checked)} />
                <span><span className="block font-medium">{t(label)}</span><span className="text-[12.5px] text-muted-foreground">{t(description)}</span></span>
              </label>
            ))}
          </fieldset>
          {status.data.subscriptionCount > 0 && <p className="text-[12.5px] text-muted-foreground">{t("Zarejestrowane urządzenia: {{count}}.", { count: status.data.subscriptionCount })}</p>}
        </>
      )}
    </section>
  )
}
