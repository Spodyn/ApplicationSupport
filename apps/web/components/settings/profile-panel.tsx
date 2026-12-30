"use client"

import { useRef, useState, type ChangeEvent, type FormEvent } from "react"
import { ImagePlus, Trash2 } from "lucide-react"
import { InitialsAvatar } from "@/components/design-system/initials-avatar"
import { notify } from "@/components/design-system/notify"
import { Button } from "@/components/ui/button"
import { Input } from "@/components/ui/input"
import { centredSquare, pictureSide, type Profile } from "@/lib/domain/profile"
import { userError } from "@/lib/i18n/errors"
import { useT } from "@/lib/i18n/provider"
import { useProfile, useProfileActions } from "@/lib/services/queries"
import { Field, SettingsCard } from "./settings-primitives"

/** Crops to a square and shrinks in the browser, so a phone photo of any size works. */
async function squarePicture(file: File): Promise<Blob> {
  const bitmap = await createImageBitmap(file)
  try {
    const { x, y, side } = centredSquare(bitmap.width, bitmap.height)
    const canvas = document.createElement("canvas")
    canvas.width = canvas.height = pictureSide * 2
    const context = canvas.getContext("2d")
    if (!context) throw new Error("Canvas is unavailable")
    context.fillStyle = "#fff"
    context.fillRect(0, 0, canvas.width, canvas.height)
    context.drawImage(bitmap, x, y, side, side, 0, 0, canvas.width, canvas.height)
    return await new Promise((resolve, reject) =>
      canvas.toBlob((blob) => blob ? resolve(blob) : reject(new Error("Picture was not encoded")), "image/jpeg", 0.9))
  } finally {
    bitmap.close()
  }
}

/** Every person edits their own profile; e-mail and role belong to administrators. */
export function ProfilePanel() {
  const t = useT()
  const profile = useProfile()
  return (
    <SettingsCard title={t("Mój profil")}
      description={t("Zdjęcie i stanowisko widzą tylko osoby z Twojej firmy: w wiadomościach prywatnych i na liście użytkowników. Klienci ich nie widzą.")}>
      {profile.isPending ? <p role="status" className="text-[13px]">{t("Wczytywanie…")}</p> : profile.isError ? (
        <div role="alert" className="grid justify-items-start gap-2 text-[13px]">
          <p>{t("Nie udało się wczytać danych. Spróbuj ponownie.")}</p>
          <Button variant="outline" size="sm" onClick={() => void profile.refetch()}>{t("Spróbuj ponownie")}</Button>
        </div>
      ) : <>
        <ProfilePictureForm profile={profile.data} />
        <ProfileForm key={`${profile.data.fullName}|${profile.data.jobTitle ?? ""}`} profile={profile.data} />
      </>}
    </SettingsCard>
  )
}

function ProfilePictureForm({ profile }: { profile: Profile }) {
  const t = useT()
  const input = useRef<HTMLInputElement>(null)
  const { savePicture, removePicture } = useProfileActions()
  const busy = savePicture.isPending || removePicture.isPending

  const choose = async (event: ChangeEvent<HTMLInputElement>) => {
    const file = event.target.files?.[0]
    event.target.value = ""
    if (!file) return
    let picture: Blob
    try {
      picture = await squarePicture(file)
    } catch {
      notify.error(t("Nie można odczytać tego pliku"), t("Wybierz zdjęcie PNG, JPG albo WebP."))
      return
    }
    savePicture.mutate(picture, {
      onSuccess: () => notify.success(t("Zapisano zdjęcie")),
      onError: (error) => notify.error(t("Nie udało się zapisać zdjęcia"), userError(error)),
    })
  }

  return (
    <div className="flex flex-wrap items-center gap-4">
      <InitialsAvatar name={profile.fullName} src={profile.pictureUrl} tone="me" size={88} />
      <div className="grid gap-2">
        <div className="flex flex-wrap gap-2">
          <Button type="button" variant="outline" size="sm" disabled={busy} onClick={() => input.current?.click()}>
            <ImagePlus /> {savePicture.isPending ? t("Zapisywanie…") : profile.pictureUrl ? t("Zmień zdjęcie") : t("Dodaj zdjęcie")}
          </Button>
          {profile.pictureUrl && (
            <Button type="button" variant="ghost" size="sm" disabled={busy}
              onClick={() => removePicture.mutate(undefined, { onError: (error) => notify.error(t("Nie udało się usunąć zdjęcia"), userError(error)) })}>
              <Trash2 /> {t("Usuń zdjęcie")}
            </Button>
          )}
        </div>
        <p className="text-xs text-muted-foreground">{t("PNG, JPG albo WebP. Zdjęcie przytniemy do kwadratu.")}</p>
        <input ref={input} type="file" accept="image/png,image/jpeg,image/webp" className="hidden" aria-label={t("Zdjęcie profilowe")} onChange={(event) => void choose(event)} />
      </div>
    </div>
  )
}

function ProfileForm({ profile }: { profile: Profile }) {
  const t = useT()
  const { save } = useProfileActions()
  const [firstName, setFirstName] = useState(profile.firstName)
  const [lastName, setLastName] = useState(profile.lastName)
  const [jobTitle, setJobTitle] = useState(profile.jobTitle ?? "")
  const changed = firstName !== profile.firstName || lastName !== profile.lastName || jobTitle !== (profile.jobTitle ?? "")

  const submit = (event: FormEvent) => {
    event.preventDefault()
    save.mutate({ firstName, lastName, jobTitle }, {
      onSuccess: () => notify.success(t("Zapisano profil")),
      onError: (error) => notify.error(t("Nie udało się zapisać profilu"), userError(error)),
    })
  }

  return (
    <form className="grid max-w-xl gap-4 border-t border-border pt-4" onSubmit={submit}>
      <div className="grid gap-4 sm:grid-cols-2">
        <Field label={t("Imię")}><Input autoComplete="given-name" required maxLength={100} value={firstName} onChange={(event) => setFirstName(event.target.value)} /></Field>
        <Field label={t("Nazwisko")}><Input autoComplete="family-name" maxLength={99} value={lastName} onChange={(event) => setLastName(event.target.value)} /></Field>
      </div>
      <Field label={t("Stanowisko")}><Input autoComplete="organization-title" maxLength={80} placeholder={t("Na przykład: Wsparcie techniczne")} value={jobTitle} onChange={(event) => setJobTitle(event.target.value)} /></Field>
      <Field label={t("E-mail")} hint={t("Adres e-mail może zmienić tylko administrator.")}><Input type="email" readOnly disabled value={profile.email} /></Field>
      <Button type="submit" className="justify-self-start" disabled={save.isPending || !changed || !firstName.trim()}>{save.isPending ? t("Zapisywanie…") : t("Zapisz zmiany")}</Button>
    </form>
  )
}
