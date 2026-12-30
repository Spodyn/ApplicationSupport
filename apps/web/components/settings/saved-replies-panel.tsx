"use client"

import { RichMessage } from "@/components/cases/rich-message"
import { RichToolbar, useRichTool } from "@/components/cases/rich-toolbar"
import { acceptsFormatting } from "@/lib/domain/messaging-channels"
import { useRef, useState } from "react"
import { Archive, ArchiveRestore, Copy, Pencil, Plus } from "lucide-react"
import { Button } from "@/components/ui/button"
import { Dialog, DialogContent, DialogDescription, DialogFooter, DialogHeader, DialogTitle } from "@/components/ui/dialog"
import { Input } from "@/components/ui/input"
import { ErrorState } from "@/components/design-system/data-states"
import { notify } from "@/components/design-system/notify"
import type { Channel } from "@/lib/domain/shared"
import { channelLabels } from "@/lib/domain/labels"
import {
  fillVariables, formatForPlatform, replyVariableLabels, replyVariables, searchReplies,
  type SavedReply, type SavedReplyInput, type SavedReplyLanguage, type SavedReplyScope,
} from "@/lib/domain/saved-replies"
import { formatDateTime } from "@/lib/format"
import { userError } from "@/lib/i18n/errors"
import { useT } from "@/lib/i18n/provider"
import { useCurrentUser, useSavedReplies, useSavedReplyMutations } from "@/lib/services/queries"
import { cn } from "@/lib/utils"
import { Field } from "./settings-primitives"
import { SettingsSection } from "./settings-section"

type ScopeFilter = "all" | SavedReplyScope

type Draft = SavedReplyInput & { id?: string }

const previewContext = {
  klient: "Acme",
  osoba: "Anna",
  agent: "Marek",
  kanał: "Slack",
  numer_sprawy: "USI-1042",
  godziny_pracy: "pon.–pt. 08:00–16:00",
}

/** DEC-SAVED-REPLIES-001: personal templates for everyone, team templates edited by administrators. */
export function SavedRepliesPanel() {
  const t = useT()
  const user = useCurrentUser()
  const admin = user.data?.role === "admin" || user.data?.role === "superadmin"
  const [showArchived, setShowArchived] = useState(false)
  const [scope, setScope] = useState<ScopeFilter>("all")
  const [query, setQuery] = useState("")
  const [editing, setEditing] = useState<Draft | null>(null)
  const catalog = useSavedReplies({ includeArchived: true })
  const { archive } = useSavedReplyMutations()
  const replies = catalog.data?.replies ?? []
  const visible = replies.filter((reply) => (showArchived ? reply.archived : !reply.archived) && (scope === "all" || reply.scope === scope))
  const matching = query.trim() ? searchReplies(visible.map((reply) => ({ ...reply, archived: false })), query)
    .map((match) => visible.find((reply) => reply.id === match.id)!) : visible
  const categories = [...new Set(matching.map((reply) => reply.category ?? ""))]
    .sort((a, b) => (a ? 0 : 1) - (b ? 0 : 1) || a.localeCompare(b))

  const toggleArchive = (reply: SavedReply) => archive.mutate({ id: reply.id, archived: !reply.archived }, {
    onSuccess: () => notify.success(reply.archived ? t("Przywrócono szablon.") : t("Przeniesiono szablon do archiwum.")),
    onError: (error) => notify.error(userError(error)),
  })

  return (
    <SettingsSection title={t("Gotowe odpowiedzi")}
      description={t("Szablony wstawiane w edytorze odpowiedzi przez „/” lub przycisk Szablony. Zmienne, np. osoba lub numer_sprawy, uzupełniają się danymi sprawy.")}
      actions={<Button size="sm" onClick={() => setEditing({ name: "", body: "", language: "pl", scope: "personal" })}><Plus />{t("Nowy szablon")}</Button>}>
      <div className="grid min-w-0 gap-3">
        <div className="flex flex-wrap items-center gap-2">
          <Input value={query} onChange={(event) => setQuery(event.target.value)} placeholder={t("Szukaj szablonu…")} aria-label={t("Szukaj szablonu")} className="h-8 w-full sm:w-64" />
          <div role="group" aria-label={t("Zakres szablonów")} className="flex gap-1">
            {([["all", "Wszystkie"], ["team", "Zespołowe"], ["personal", "Moje"]] as const).map(([value, label]) => (
              <button key={value} type="button" className="usi-seg" aria-pressed={scope === value} onClick={() => setScope(value)}>{t(label)}</button>
            ))}
          </div>
          <label className="ml-auto inline-flex items-center gap-2 text-[13px] text-ink2">
            <input type="checkbox" className="size-4 accent-[var(--usi-ac)]" checked={showArchived} onChange={(event) => setShowArchived(event.target.checked)} />
            {t("Pokaż archiwum")}
          </label>
        </div>
        {catalog.isPending ? <div className="usi-card p-4"><p role="status">{t("Wczytywanie…")}</p></div>
          : catalog.isError ? <div className="usi-card"><ErrorState onRetry={() => void catalog.refetch()} /></div>
          : matching.length === 0 ? <div className="usi-card p-4 text-[13px] text-muted-foreground">{showArchived ? t("Archiwum jest puste.") : t("Brak szablonów pasujących do filtrów.")}</div>
          : categories.map((category) => (
            <section key={category || "none"} className="usi-card min-w-0 overflow-hidden" aria-label={category || t("Bez kategorii")}>
              <h3 className="border-b border-border px-4 py-2 text-[12.5px] font-semibold text-muted-foreground">{category || t("Bez kategorii")}</h3>
              <ul className="divide-y divide-border">
                {matching.filter((reply) => (reply.category ?? "") === category).map((reply) => (
                  <li key={reply.id} data-saved-reply={reply.shortcut ?? reply.id} className="flex flex-wrap items-start gap-3 px-4 py-3">
                    <div className="min-w-0 flex-1">
                      <p className="flex flex-wrap items-center gap-2 text-sm font-medium">
                        {reply.name}
                        {reply.shortcut && <span className="font-mono text-[12px] text-muted-foreground">/{reply.shortcut}</span>}
                        <span className={cn("rounded px-1.5 py-0.5 text-[11px]", reply.scope === "team" ? "bg-soft text-ink2" : "bg-[var(--usi-inp)] text-muted-foreground")}>
                          {reply.scope === "team" ? t("Zespołowy") : t("Mój")}
                        </span>
                        {reply.language === "en" && <span className="text-[11px] text-muted-foreground">EN</span>}
                      </p>
                      <p className="mt-0.5 line-clamp-2 whitespace-pre-line text-[12.5px] text-muted-foreground">{reply.body}</p>
                      <p className="mt-1 text-[11.5px] text-muted-foreground" data-saved-reply-usage>
                        {reply.usageCount === 0 ? t("Jeszcze nie użyty")
                          : t("Użyty {{count}} razy · ostatnio {{date}}", { count: reply.usageCount, date: reply.lastUsedAt ? formatDateTime(reply.lastUsedAt) : "—" })}
                      </p>
                    </div>
                    <div className="flex shrink-0 gap-1">
                      {reply.editable && !reply.archived && (
                        <Button variant="ghost" size="icon-sm" aria-label={t("Edytuj szablon {{name}}", { name: reply.name })} title={t("Edytuj")}
                          onClick={() => setEditing({ id: reply.id, scope: reply.scope, name: reply.name, shortcut: reply.shortcut, category: reply.category, language: reply.language, body: reply.body, version: reply.version })}>
                          <Pencil />
                        </Button>
                      )}
                      <Button variant="ghost" size="icon-sm" aria-label={t("Duplikuj szablon {{name}}", { name: reply.name })} title={t("Duplikuj")}
                        onClick={() => setEditing({ scope: admin ? reply.scope : "personal", name: t("{{name}} (kopia)", { name: reply.name }), category: reply.category, language: reply.language, body: reply.body })}>
                        <Copy />
                      </Button>
                      {reply.editable && (
                        <Button variant="ghost" size="icon-sm" disabled={archive.isPending}
                          aria-label={t(reply.archived ? "Przywróć szablon {{name}}" : "Archiwizuj szablon {{name}}", { name: reply.name })}
                          title={t(reply.archived ? "Przywróć" : "Archiwizuj")} onClick={() => toggleArchive(reply)}>
                          {reply.archived ? <ArchiveRestore /> : <Archive />}
                        </Button>
                      )}
                    </div>
                  </li>
                ))}
              </ul>
            </section>
          ))}
      </div>
      {editing && <SavedReplyDialog draft={editing} admin={admin} categories={[...new Set(replies.flatMap((reply) => reply.category ?? []))]} onClose={() => setEditing(null)} />}
    </SettingsSection>
  )
}

function SavedReplyDialog({ draft, admin, categories, onClose }: { draft: Draft; admin: boolean; categories: string[]; onClose: () => void }) {
  const t = useT()
  const [form, setForm] = useState<Draft>(draft)
  const [previewPlatform, setPreviewPlatform] = useState<Channel>("slack")
  const body = useRef<HTMLTextAreaElement>(null)
  const { save } = useSavedReplyMutations()
  const creating = !form.id
  const valid = form.name.trim() && form.body.trim()
  const insertVariable = (variable: string) => {
    const element = body.current
    const placeholder = `{{${variable}}}`
    const start = element?.selectionStart ?? form.body.length
    const end = element?.selectionEnd ?? form.body.length
    setForm({ ...form, body: form.body.slice(0, start) + placeholder + form.body.slice(end) })
    requestAnimationFrame(() => { element?.focus(); element?.setSelectionRange(start + placeholder.length, start + placeholder.length) })
  }
  const submit = () => save.mutate({ id: form.id, input: form }, {
    onSuccess: () => { notify.success(creating ? t("Dodano szablon.") : t("Zapisano szablon.")); onClose() },
  })
  const preview = formatForPlatform(fillVariables(form.body, { ...previewContext, kanał: channelLabels[previewPlatform] }).text, previewPlatform)
  const richTool = useRichTool(() => body.current, (value) => setForm((current) => ({ ...current, body: value })))
  return (
    <Dialog open onOpenChange={(open) => { if (!open && !save.isPending) onClose() }}>
      <DialogContent className="sm:max-w-2xl">
        <DialogHeader>
          <DialogTitle>{creating ? t("Nowy szablon") : t("Edytuj szablon")}</DialogTitle>
          <DialogDescription>{t("Zaznacz tekst i użyj przycisków formatowania. Każdy kanał dostaje je w swoim formacie, a tam, gdzie go nie ma, sam tekst.")}</DialogDescription>
        </DialogHeader>
        <form className="grid min-w-0 gap-3" onSubmit={(event) => { event.preventDefault(); if (valid) submit() }}>
          <div className="grid gap-3 sm:grid-cols-2">
            <Field label={t("Nazwa")}><Input required maxLength={120} value={form.name} onChange={(event) => setForm({ ...form, name: event.target.value })} /></Field>
            <Field label={t("Skrót")} hint={t("Wpisz w edytorze „/” i skrót, np. /powitanie.")}>
              <Input maxLength={41} value={form.shortcut ?? ""} placeholder="powitanie" onChange={(event) => setForm({ ...form, shortcut: event.target.value.toLowerCase().replace(/\s/g, "") })} />
            </Field>
            <Field label={t("Kategoria")}>
              <Input list="saved-reply-categories" maxLength={80} value={form.category ?? ""} onChange={(event) => setForm({ ...form, category: event.target.value })} />
              <datalist id="saved-reply-categories">{categories.map((category) => <option key={category} value={category} />)}</datalist>
            </Field>
            <Field label={t("Język")}>
              <select className="usi-textarea !h-9 !py-1.5" value={form.language} onChange={(event) => setForm({ ...form, language: event.target.value as SavedReplyLanguage })}>
                <option value="pl">{t("Polski")}</option>
                <option value="en">{t("Angielski")}</option>
              </select>
            </Field>
          </div>
          {creating && admin && (
            <fieldset className="flex flex-wrap gap-4 text-[13px]">
              <legend className="mb-1 font-medium">{t("Widoczność")}</legend>
              {([["personal", "Tylko dla mnie"], ["team", "Dla całego zespołu"]] as const).map(([value, label]) => (
                <label key={value} className="inline-flex items-center gap-2">
                  <input type="radio" name="saved-reply-scope" className="size-4 accent-[var(--usi-ac)]" checked={form.scope === value} onChange={() => setForm({ ...form, scope: value })} />
                  {t(label)}
                </label>
              ))}
            </fieldset>
          )}
          <Field label={t("Treść")}>
            <RichToolbar onTool={richTool.apply} disabled={save.isPending} />
            <textarea ref={body} onKeyDown={(event) => { richTool.onKey(event) }} required maxLength={10000} value={form.body} onChange={(event) => setForm({ ...form, body: event.target.value })} className="usi-textarea h-36" />
          </Field>
          <div className="flex flex-wrap items-center gap-1.5 text-[12px]">
            <span className="text-muted-foreground">{t("Wstaw zmienną:")}</span>
            {replyVariables.map((variable) => (
              <button key={variable} type="button" title={t(replyVariableLabels[variable])} onClick={() => insertVariable(variable)}
                className="rounded bg-soft px-1.5 py-0.5 font-mono text-[11.5px] text-ink2 hover:text-foreground">{`{{${variable}}}`}</button>
            ))}
          </div>
          <div className="grid gap-1.5">
            <div className="flex items-center gap-2 text-[12.5px]">
              <span className="font-medium">{t("Podgląd")}</span>
              <select aria-label={t("Kanał podglądu")} className="h-7 rounded-md border border-line2 bg-[var(--usi-inp)] px-2 text-[12.5px] text-foreground" value={previewPlatform} onChange={(event) => setPreviewPlatform(event.target.value as Channel)}>
                {(Object.keys(channelLabels) as Channel[]).map((channel) => <option key={channel} value={channel}>{channelLabels[channel]}</option>)}
              </select>
            </div>
            <div data-saved-reply-dialog-preview className="max-h-40 overflow-y-auto whitespace-pre-wrap rounded-[var(--usi-r)] border border-border bg-[var(--usi-inp)] p-2.5 text-[13px] text-ink2">{preview ? acceptsFormatting(previewPlatform) ? <div className="usi-body !mt-0"><RichMessage content={preview} /></div> : preview : "—"}</div>
          </div>
          {save.isError && <p role="alert" className="text-[13px] text-destructive">{userError(save.error)}</p>}
          <DialogFooter>
            <Button type="button" variant="outline" disabled={save.isPending} onClick={onClose}>{t("Anuluj")}</Button>
            <Button type="submit" disabled={!valid || save.isPending}>{save.isPending ? t("Zapisywanie…") : t("Zapisz")}</Button>
          </DialogFooter>
        </form>
      </DialogContent>
    </Dialog>
  )
}
