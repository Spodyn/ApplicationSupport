"use client"

import { useRef, useState, type MouseEvent, type ReactNode } from "react"
import { ContextMenu } from "@base-ui/react/context-menu"
import { Check, Copy, MoreHorizontal, Pencil, Reply, Trash2 } from "lucide-react"
import type { InboxMessage } from "@/lib/domain/inbox"
import { hasRichFormatting, richWords } from "@/lib/domain/rich-text"
import { useInboxMessageMutations } from "@/lib/services/queries"
import { useT } from "@/lib/i18n/provider"
import { userError } from "@/lib/i18n/errors"
import { Button } from "@/components/ui/button"
import { RichToolbar, useRichTool } from "./rich-toolbar"
import { ReactionPicker } from "./message-reactions"
import { DropdownMenu, DropdownMenuContent, DropdownMenuItem, DropdownMenuTrigger } from "@/components/ui/dropdown-menu"
import { Dialog, DialogContent, DialogDescription, DialogHeader, DialogTitle } from "@/components/ui/dialog"

export function MessageMutationControls({ message, caseId, children, footer, onReply }: {
  message: InboxMessage
  caseId: string
  children?: ReactNode
  footer?: ReactNode
  onReply?: () => void
}) {
  const t = useT()
  const actions = useInboxMessageMutations(caseId)
  const [editor, setEditor] = useState<{ body: string; revision: number; operation?: string } | null>(null)
  const [confirmDelete, setConfirmDelete] = useState(false)
  const [error, setError] = useState<Error | null>(null)
  const [copied, setCopied] = useState(false)
  const submission = useRef<{ key: string; body?: string; action: "edit" | "delete" } | null>(null)
  const locked = useRef(false)
  const replying = useRef(false)
  const editing = useRef(false)
  const editField = useRef<HTMLTextAreaElement>(null)
  const setBody = (body: string) => { setEditor((current) => current ? { ...current, body } : current); submission.current = null }
  const richTool = useRichTool(() => editField.current, setBody)
  const view = message.mutation
  const active = Boolean(view?.state && ["queued", "running", "retry", "uncertain"].includes(view.state))
  const pending = actions.mutate.isPending || actions.retry.isPending
  if (editor?.operation && view?.operationId === editor.operation && view.state === "confirmed") {
    setEditor(null)
  }
  const reason = (code?: string) => {
    switch (code) {
      case "MULTIPLE_PROVIDER_RESOURCES": return t("Wiadomość zawiera osobne zasoby dostawcy. Pełne usunięcie jest niedostępne.")
      case "IMAGE_REPLY_NOT_EDITABLE": return t("Odpowiedzi ze zdjęciem nie można edytować. Możesz ją usunąć.")
      case "SENDER_ACCOUNT_EDIT_UNSUPPORTED": return t("Wiadomości wspólnego konta Teams nie można edytować. Możesz ją usunąć i wysłać nową.")
      case "SENDER_ACCOUNT_DELETE_NOT_AUTHORIZED": return t("Wspólne konto Teams nie ma zgody na usuwanie. Administrator musi połączyć je ponownie w ustawieniach.")
      case "NO_TEXT_RESOURCE": return t("Ta wiadomość nie ma edytowalnego zasobu tekstowego.")
      case "PROVIDER_TARGET_UNAVAILABLE": return t("Dostawca nie udostępnił bezpiecznego identyfikatora tej wiadomości.")
      case "PROVIDER_UNSUPPORTED": return t("Ta platforma nie obsługuje zmiany wiadomości.")
      case "INTEGRATION_DISABLED": return t("Integracja jest wyłączona.")
      case "ATTACHMENT_NOT_CLEAN": return t("Załącznik nie jest gotowy do bezpiecznej zmiany wiadomości.")
      case "DELIVERY_NOT_CONFIRMED": return t("Poczekaj na potwierdzenie wysłania wiadomości.")
      case "MUTATION_PENDING": return t("Oczekiwanie na potwierdzenie dostawcy…")
      default: return t("Ta operacja jest niedostępna dla tej wiadomości.")
    }
  }
  const failureReason = (code?: string) => {
    if (code?.includes("PERMISSION") || code?.includes("AUTH") || code?.includes("CREDENTIAL")) return t("Sprawdź uprawnienia i konfigurację integracji.")
    if (code?.includes("NOT_FOUND") || code?.includes("PROVIDER_MESSAGE_DELETED")) return t("Dostawca nie znalazł tej wiadomości.")
    if (code?.includes("RATE_LIMITED") || code?.includes("UNAVAILABLE")) return t("Dostawca jest chwilowo niedostępny. Możesz ponowić bezpieczną próbę.")
    return t("Dostawca nie potwierdził zmiany wiadomości.")
  }
  const send = async (action: "edit" | "delete") => {
    if (!view || locked.current || pending || active || (action === "edit" ? !view.canEdit : !view.canDelete)) return
    locked.current = true
    const body = action === "edit" ? editor?.body : undefined
    if (!submission.current || submission.current.action !== action || submission.current.body !== body) {
      submission.current = { key: crypto.randomUUID(), action, body }
    }
    setError(null)
    try {
      const result = await actions.mutate.mutateAsync({ messageId: message.id, input: {
        action, body, bodyFormat: body === undefined ? undefined : message.format === "markdown" || hasRichFormatting(body) ? "markdown" : "plain", expectedRevision: action === "edit" ? editor!.revision : view.revision, idempotencyKey: submission.current.key,
      } })
      if (action === "edit") setEditor((current) => current ? { ...current, operation: result.operationId } : current)
      setConfirmDelete(false)
      submission.current = null
    } catch (failure) { setError(failure instanceof Error ? failure : new Error(t("Nie udało się zmienić wiadomości."))) }
    finally { locked.current = false }
  }
  const copy = async () => {
    try { await navigator.clipboard.writeText(message.format === "markdown" ? richWords(message.body) : message.body); setCopied(true); setError(null) }
    catch { setError(new Error(t("Nie udało się skopiować tekstu. Zaznacz go i skopiuj ręcznie."))) }
  }
  const restoreFocus = () => {
    if (editing.current) {
      editing.current = false
      // The menu closes before the editor is mounted, so focus it in the next frame.
      requestAnimationFrame(() => editField.current?.focus())
      return false
    }
    if (!replying.current) return true
    replying.current = false
    onReply?.()
    return false
  }
  // Only working actions are offered; a restricted provider operation is explained instead.
  const own = Boolean(view?.isAuthor) && !message.deleted
  const explain = own && !active && Boolean(view && (!view.canEdit || !view.canDelete))
  const canReact = Boolean(message.canReact) && !message.deleted
  const hasActions = Boolean(canReact || onReply || message.body || explain || (own && (view?.canEdit || view?.canDelete)))
  /** Links, images and editors keep the browser's own context menu. */
  const keepBrowserMenu = (event: MouseEvent) => {
    if (event.target instanceof Element && event.target.closest("a, img, textarea, input")) event.stopPropagation()
  }
  const menuItems = (Item: typeof ContextMenu.Item | typeof DropdownMenuItem) => <>
    {onReply && <Item onClick={() => { replying.current = true }}><Reply />{t("Odpowiedz na wiadomość")}</Item>}
    {message.body && <Item onClick={() => void copy()}><Copy />{t("Kopiuj tekst")}</Item>}
    {own && view?.canEdit && <Item disabled={pending} onClick={() => {
      editing.current = true
      setEditor({ body: message.body, revision: view.revision }); setError(null); submission.current = null
    }}><Pencil />{t("Edytuj wiadomość")}</Item>}
    {own && view?.canDelete && <Item disabled={pending} onClick={() => {
      setConfirmDelete(true); setError(null); submission.current = null
    }}><Trash2 />{t("Usuń wiadomość")}</Item>}
    {explain && view && (
      <div className="max-w-64 space-y-1 px-2 py-1 text-xs text-muted-foreground" data-mutation-unavailable>
        {!view.canEdit && <p>{t("Edytuj wiadomość")}: {reason(view.editUnavailable)}</p>}
        {!view.canDelete && <p>{t("Usuń wiadomość")}: {reason(view.deleteUnavailable)}</p>}
      </div>
    )}
  </>
  return <>
    <ContextMenu.Root disabled={!hasActions}>
      <ContextMenu.Portal>
        <ContextMenu.Positioner className="z-50">
          <ContextMenu.Popup aria-label={t("Akcje wiadomości")} finalFocus={restoreFocus}
            className="min-w-44 rounded-lg border border-line2 bg-popover p-1 text-popover-foreground shadow-[var(--usi-shadow)] outline-none [&_[role=menuitem]]:flex [&_[role=menuitem]]:items-center [&_[role=menuitem]]:gap-2 [&_[role=menuitem]]:rounded-md [&_[role=menuitem]]:px-2 [&_[role=menuitem]]:py-1.5 [&_[role=menuitem]]:text-sm [&_[role=menuitem]]:outline-none [&_[role=menuitem]:focus]:bg-accent [&_[aria-disabled=true]]:opacity-50 [&_svg]:size-4">
            {menuItems(ContextMenu.Item)}
          </ContextMenu.Popup>
        </ContextMenu.Positioner>
      </ContextMenu.Portal>
      <ContextMenu.Trigger className="usi-bub group/message">
        <div className="contents" onContextMenu={keepBrowserMenu}>
        {children}
    {hasActions && <div className="usi-mact">
      {canReact && <ReactionPicker message={message} caseId={caseId} />}
      {message.body && <button type="button" onClick={() => void copy()} aria-label={t("Skopiuj tekst wiadomości")} title={t("Kopiuj tekst")}>
        {copied ? <Check aria-hidden="true" className="size-3.5" /> : <Copy aria-hidden="true" className="size-3.5" />}
      </button>}
      <DropdownMenu>
        <DropdownMenuTrigger render={<button type="button" aria-label={t("Akcje wiadomości")} />}><MoreHorizontal aria-hidden="true" className="size-[15px]" /></DropdownMenuTrigger>
        <DropdownMenuContent align="end" finalFocus={restoreFocus}>
          {menuItems(DropdownMenuItem)}
        </DropdownMenuContent>
      </DropdownMenu>
    </div>}
    {editor && !message.deleted && <div className="mt-2 space-y-2 rounded-md border border-softbd p-2" data-message-editor>
      <RichToolbar onTool={richTool.apply} disabled={active || pending} />
      <textarea ref={editField} aria-label={t("Nowa treść wiadomości")} value={editor.body} maxLength={40000} disabled={active || pending}
        onKeyDown={(event) => { richTool.onKey(event) }} onChange={(event) => setBody(event.target.value)}
        className="usi-textarea min-h-24 min-w-[min(28rem,60vw)] resize-y" />
      <div className="flex gap-2">
        <Button size="sm" disabled={!editor.body.trim() || active || pending || !view?.canEdit} onClick={() => void send("edit")}>{t("Zapisz zmiany")}</Button>
        <Button size="sm" variant="ghost" disabled={active || pending} onClick={() => { setEditor(null); submission.current = null; setError(null) }}>{t("Anuluj")}</Button>
      </div>
    </div>}
    {(active || pending || editor?.operation) && !message.deleted && view?.state !== "failed" && <p role="status" className="mt-1 text-xs text-muted-foreground">{view?.state === "uncertain"
      ? t("Wynik u dostawcy jest nieznany. Dalsze zmiany są zablokowane do potwierdzenia.") : t("Oczekiwanie na potwierdzenie dostawcy…")}</p>}
    {view?.state === "failed" && !message.deleted && <div role="alert" className="mt-1 text-xs text-destructive">
      <p>{failureReason(view.errorCode)}</p>
      {view.isAuthor && view.canRetry && view.operationId && <Button size="sm" variant="destructive" disabled={pending} onClick={() => {
        setError(null)
        actions.retry.mutate({ messageId: message.id, operationId: view.operationId!, key: crypto.randomUUID() }, {
          onError: (failure) => setError(failure),
          onSuccess: (result) => setEditor((current) => current ? { ...current, operation: result.operationId } : current),
        })
      }}>{t("Ponów zmianę wiadomości")}</Button>}
    </div>}
    {error && <p role="alert" className="mt-1 text-xs text-destructive">{userError(error)}</p>}
    {copied && <span role="status" className="sr-only">{t("Tekst skopiowany")}</span>}
        {footer}
        </div>
      </ContextMenu.Trigger>
    </ContextMenu.Root>
    <Dialog open={confirmDelete} onOpenChange={(open) => { if (!pending) setConfirmDelete(open) }}>
      <DialogContent>
        <DialogHeader><DialogTitle>{t("Usunąć wiadomość?")}</DialogTitle>
          <DialogDescription>{t("Wiadomość zostanie usunięta z rozmowy u dostawcy. Zachowana historia w ApplicationSupport podlega dotychczasowej retencji.")}</DialogDescription>
        </DialogHeader>
        {error && <p role="alert" className="text-sm text-destructive">{userError(error)}</p>}
        <div className="flex justify-end gap-2"><Button variant="outline" disabled={pending} onClick={() => setConfirmDelete(false)}>{t("Anuluj")}</Button>
          <Button variant="destructive" disabled={pending || active || !view?.canDelete} onClick={() => void send("delete")}>{t("Usuń wiadomość")}</Button></div>
      </DialogContent>
    </Dialog>
  </>
}
