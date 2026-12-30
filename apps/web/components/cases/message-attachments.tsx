"use client"

import { useState } from "react"
import { Download, Eye } from "lucide-react"

import type { InboxAttachment } from "@/lib/domain/inbox"
import { useT } from "@/lib/i18n/provider"
import { fileDescription, FileTypeIcon } from "./file-type-icon"
import { FileViewer } from "./file-viewer"

export function MessageAttachments({ attachments, canManageIntegrations }: {
  attachments?: InboxAttachment[]
  canManageIntegrations: boolean
}) {
  const [openId, setOpenId] = useState<string | null>(null)
  if (!attachments?.length) return null
  return <>
    <ul className="mt-2.5 flex min-w-0 flex-wrap items-end gap-1.5">
      {attachments.map((attachment) => <MessageAttachment key={attachment.id} file={attachment} admin={canManageIntegrations}
        onOpen={() => setOpenId(attachment.id)} />)}
    </ul>
    <FileViewer files={attachments.filter((file) => file.downloadUrl)} openId={openId} onOpenChange={setOpenId} />
  </>
}

function MessageAttachment({ file, admin, onOpen }: { file: InboxAttachment; admin: boolean; onOpen: () => void }) {
  const t = useT()
  const [failedPreview, setFailedPreview] = useState(false)
  const status = file.errorCode === "POLICY_MIME_MISMATCH" ? "Typ pliku nie zgadza się z jego zawartością."
    : file.errorCode === "TEAMS_FILE_PERMISSION_REQUIRED" ? "Administrator musi nadać aplikacji Teams dostęp do magazynu plików."
    : file.errorCode === "TEAMS_FILE_STORAGE_CONFIGURATION_REQUIRED" ? "Administrator musi skonfigurować magazyn plików tego kanału Teams."
    : file.failureStage === "DOWNLOAD" ? "Nie udało się pobrać pliku od dostawcy."
    : file.scanStatus === "ERROR" ? "Nie udało się zeskanować pliku."
    : file.scanStatus === "INFECTED" ? "W pliku wykryto zagrożenie."
    : file.processingStage === "DOWNLOAD" ? "Pobieranie pliku od dostawcy…"
    : file.scanStatus === "PENDING" || file.scanStatus === "SCANNING" ? "Skanowanie pliku…"
    : undefined

  return <li data-case-attachment={file.id} className="min-w-0 max-w-full">
    {file.downloadUrl && file.previewUrl && !failedPreview && (
      <button type="button" onClick={onOpen} aria-label={t("Otwórz podgląd {{name}}", { name: file.fileName })}
        className="mb-1.5 block max-w-[300px] cursor-zoom-in overflow-hidden rounded-md border border-line2 bg-background text-left">
        {/* The session-protected same-origin URL must go directly to the browser rather than through the image optimizer. */}
        {/* eslint-disable-next-line @next/next/no-img-element */}
        <img src={file.previewUrl} alt={file.fileName} loading="lazy" onError={() => setFailedPreview(true)}
          className="max-h-64 max-w-full rounded-md object-contain" />
      </button>
    )}
    <div className={"usi-file" + (file.downloadUrl ? "" : " !text-ink2")}>
      <FileTypeIcon file={file} className="size-8" />
      {file.downloadUrl ? <>
        <span className="min-w-0 flex-1 text-foreground">
          <span className="block font-medium [overflow-wrap:anywhere]">{file.fileName}</span>
          <span className="block text-[11.5px] text-ink2">{fileDescription(file)}</span>
        </span>
        <span className="flex shrink-0 flex-wrap items-center gap-1">
          {file.viewer && <button type="button" className="usi-btn usi-btn-sm" onClick={onOpen}
            aria-label={t("Otwórz {{name}}", { name: file.fileName })}>
            <Eye className="size-3.5" aria-hidden="true" />{t("Otwórz")}
          </button>}
          <a className="usi-btn usi-btn-sm" href={file.downloadUrl} download
            aria-label={t("Pobierz {{name}}", { name: file.fileName })}>
            <Download className="size-3.5" aria-hidden="true" />{t("Pobierz")}
          </a>
        </span>
      </> : <span className="min-w-0 [overflow-wrap:anywhere]">{file.fileName} · {status ? t(status) : fileDescription(file)}</span>}
    </div>
    {admin && file.requiredSlackScope && (
      <p className="mt-1 text-xs text-[var(--usi-rkt)]">{t("Brakujące uprawnienie Slacka: {{scope}}", { scope: file.requiredSlackScope })}</p>
    )}
  </li>
}
