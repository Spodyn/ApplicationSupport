"use client"

import { useState } from "react"
import { Languages, Sparkles, X } from "lucide-react"
import { Dialog, DialogContent, DialogDescription, DialogTitle } from "@/components/ui/dialog"
import { languageName, maxTranslatedCharacters, type MessageTranslation } from "@/lib/domain/ai"
import { aiError } from "@/lib/i18n/errors"
import { useLanguagePreference, useT } from "@/lib/i18n/provider"
import { useTranslationPreview } from "@/lib/services/queries"

/** DEC-AI-GEMINI-001: the summary of the conversation, shown above the messages until dismissed. */
export function ConversationSummary({ text, pending, error, onClose }: { text?: string; pending: boolean; error: Error | null; onClose: () => void }) {
  const t = useT()
  if (!pending && !text && !error) return null
  return (
    <section data-ai-summary aria-label={t("Podsumowanie AI")} aria-busy={pending}
      className="flex items-start gap-2 border-b border-border bg-soft px-3 py-2.5 text-[13px] sm:px-6">
      <Sparkles aria-hidden="true" className="mt-0.5 size-4 shrink-0 text-primary" />
      <div className="min-w-0 flex-1">
        <p className="text-xs font-medium text-ink2">{t("Podsumowanie AI")}</p>
        {pending ? <p role="status" className="text-muted-foreground">{t("Tworzenie podsumowania…")}</p>
          : error ? <p role="alert" className="text-destructive">{aiError(error, "ai")}</p>
          : <p className="whitespace-pre-wrap [overflow-wrap:anywhere]">{text}</p>}
        {!pending && text && <p className="mt-1 text-[11.5px] text-muted-foreground">{t("Wygenerowane automatycznie — sprawdź przed użyciem.")}</p>}
      </div>
      {!pending && <button type="button" className="usi-btn usi-btn-g usi-btn-i size-7 shrink-0" aria-label={t("Zamknij podsumowanie")} onClick={onClose}>
        <X aria-hidden="true" className="size-4" />
      </button>}
    </section>
  )
}

/**
 * DEC-TRANSLATION-001: under a customer message in another language, "angielski · Przetłumacz"; once translated, the
 * translation under the original. Under a reply that was sent translated, the agent's original text.
 */
export function MessageTranslationLine({ translation, available, pending, onTranslate }: {
  translation?: MessageTranslation
  available: boolean
  pending: boolean
  onTranslate: () => void
}) {
  const t = useT()
  const interfaceLanguage = useLanguagePreference().selectedLanguage
  if (!translation) return null
  if (translation.direction === "outbound") {
    return (
      <details data-translation-origin className="mt-1.5 text-xs text-ink2">
        <summary className="cursor-pointer select-none">{t("Wysłano po przetłumaczeniu na: {{language}} · pokaż oryginał", { language: languageName(translation.targetLanguage, interfaceLanguage) })}</summary>
        <p className="mt-1 whitespace-pre-wrap [overflow-wrap:anywhere]">{translation.text}</p>
      </details>
    )
  }
  const source = languageName(translation.sourceLanguage, interfaceLanguage)
  if (translation.text) {
    return (
      <div data-message-translation className="mt-1.5 border-l-2 border-line2 pl-2 text-[13px]">
        <p className="text-[11.5px] text-muted-foreground">{t("Przetłumaczono z: {{language}}", { language: source })}</p>
        <p className="whitespace-pre-wrap [overflow-wrap:anywhere]">{translation.text}</p>
      </div>
    )
  }
  return (
    <p data-message-language={translation.sourceLanguage} className="mt-1 flex flex-wrap items-center gap-1 text-[11.5px] text-muted-foreground">
      <Languages aria-hidden="true" className="size-3.5" />
      <span>{source}</span>
      {available && <>
        <span aria-hidden="true">·</span>
        <button type="button" className="rounded !text-link hover:underline disabled:opacity-60" disabled={pending} aria-busy={pending} onClick={onTranslate}>
          {pending ? t("Tłumaczenie…") : t("Przetłumacz")}
        </button>
      </>}
    </p>
  )
}

/**
 * DEC-TRANSLATION-001: "Wyślij po angielsku" — the reply is translated for review, can be edited, and only the
 * translated text is sent; the original is kept in history. Mounted only while open.
 */
export function SendTranslatedDialog({ draft, language, submitting, sendError, onClose, onSend }: {
  draft: string
  language: string
  submitting: boolean
  sendError: string | null
  onClose: () => void
  onSend: (translated: string) => void
}) {
  const t = useT()
  const interfaceLanguage = useLanguagePreference().selectedLanguage
  const [edited, setEdited] = useState<string | null>(null)
  const name = languageName(language, interfaceLanguage)
  const tooLong = draft.length > maxTranslatedCharacters
  const preview = useTranslationPreview(draft, language, !tooLong)
  const text = edited ?? preview.data ?? ""
  return (
    <Dialog open onOpenChange={(next) => { if (!next && !submitting) onClose() }}>
      <DialogContent data-send-translated className="conversation-panel sm:max-w-xl">
        <DialogTitle>{t("Wyślij po: {{language}}", { language: name })}</DialogTitle>
        <DialogDescription>{t("Sprawdź tłumaczenie i popraw je w razie potrzeby. Klient dostanie tylko przetłumaczony tekst; oryginał zostanie w historii sprawy.")}</DialogDescription>
        <div className="grid min-w-0 gap-3 text-[13px]">
          <div>
            <p className="mb-1 text-xs font-medium text-ink2">{t("Twoja odpowiedź")}</p>
            <p className="max-h-32 overflow-y-auto whitespace-pre-wrap rounded-md bg-soft px-3 py-2 [overflow-wrap:anywhere]">{draft}</p>
          </div>
          <label className="grid gap-1">
            <span className="text-xs font-medium text-ink2">{t("Tłumaczenie ({{language}})", { language: name })}</span>
            {tooLong ? <p role="alert" className="text-destructive">{t("Odpowiedź jest za długa do tłumaczenia (najwyżej {{max}} znaków).", { max: maxTranslatedCharacters })}</p>
              : preview.isPending ? <p role="status" className="text-muted-foreground">{t("Tłumaczenie…")}</p>
              : preview.isError ? <p role="alert" className="text-destructive">{aiError(preview.error, "translation")}</p>
              : <textarea data-translated-text value={text} onChange={(event) => setEdited(event.target.value)} className="usi-textarea h-36" disabled={submitting} />}
          </label>
          {sendError && <p role="alert" className="text-destructive">{sendError}</p>}
        </div>
        <div className="flex flex-wrap justify-end gap-2">
          <button type="button" className="usi-btn" onClick={onClose} disabled={submitting}>{t("Anuluj")}</button>
          <button type="button" className="usi-btn usi-btn-p" aria-busy={submitting} disabled={submitting || !text.trim() || preview.isPending || preview.isError || tooLong}
            onClick={() => onSend(text)}>{submitting ? t("Wysyłanie…") : t("Wyślij tłumaczenie")}</button>
        </div>
      </DialogContent>
    </Dialog>
  )
}
