"use client"

import { useState } from "react"
import { ArrowDown, ArrowUp, GripVertical, Pencil, Plus, Trash2 } from "lucide-react"
import { Button } from "@/components/ui/button"
import { Dialog, DialogContent, DialogDescription, DialogFooter, DialogHeader, DialogTitle } from "@/components/ui/dialog"
import { Input } from "@/components/ui/input"
import { Switch } from "@/components/ui/switch"
import { ErrorState } from "@/components/design-system/data-states"
import { notify } from "@/components/design-system/notify"
import type { ManagedChannel, ManagedCustomer } from "@/lib/domain/administration"
import { channelLabels } from "@/lib/domain/labels"
import {
  isAway, moveItem, nextRoundRobin, parsePhrases, validateRule,
  type RoutingPerson, type RoutingRule, type RoutingRuleInput, type RoutingTargetType,
} from "@/lib/domain/routing"
import { formatDateTime } from "@/lib/format"
import { userError } from "@/lib/i18n/errors"
import { useT } from "@/lib/i18n/provider"
import { useAiStatus, useRoutingRuleMutations, useRoutingRules } from "@/lib/services/queries"
import { cn } from "@/lib/utils"
import { Field } from "./settings-primitives"
import { SettingsSection } from "./settings-section"

type Draft = RoutingRuleInput & { id?: string }

const emptyDraft: Draft = { name: "", enabled: true, channelIds: [], customerIds: [], phrases: [], topics: [], targetType: "user", targetUserIds: [] }

/** DEC-ROUTING-RULES-001: ordered rules that give new Cases an owner; reordered by dragging or with the arrows. */
export function RoutingRulesPanel({ channels, customers }: { channels: ManagedChannel[]; customers: ManagedCustomer[] }) {
  const t = useT()
  const catalog = useRoutingRules()
  const { save, remove, reorder } = useRoutingRuleMutations()
  const [editing, setEditing] = useState<Draft | null>(null)
  const [deleting, setDeleting] = useState<RoutingRule | null>(null)
  const [dragged, setDragged] = useState<number | null>(null)
  const [over, setOver] = useState<number | null>(null)
  const rules = catalog.data?.rules ?? []
  const people = catalog.data?.people ?? []

  const move = (from: number, to: number) => {
    if (from === to || to < 0 || to >= rules.length) return
    reorder.mutate(moveItem(rules, from, to).map((rule) => rule.id), {
      onError: (error) => notify.error(t("Nie udało się zmienić kolejności reguł."), userError(error)),
    })
  }
  const toggle = (rule: RoutingRule, enabled: boolean) => save.mutate({ id: rule.id, input: { ...toInput(rule), enabled } }, {
    onError: (error) => notify.error(t("Nie udało się zapisać reguły."), userError(error)),
  })
  const confirmDelete = () => deleting && remove.mutate(deleting.id, {
    onSuccess: () => { notify.success(t("Usunięto regułę.")); setDeleting(null) },
    onError: (error) => notify.error(t("Nie udało się usunąć reguły."), userError(error)),
  })

  return (
    <SettingsSection title={t("Reguły przydziału")}
      description={t("Nowa sprawa trafia do osoby z pierwszej pasującej reguły. Reguły są sprawdzane od góry; reguła ustawia tylko właściciela sprawy.")}
      actions={<Button size="sm" onClick={() => setEditing(emptyDraft)}><Plus />{t("Nowa reguła")}</Button>}>
      {catalog.isPending ? <div className="usi-card p-4"><p role="status">{t("Wczytywanie…")}</p></div>
        : catalog.isError ? <div className="usi-card"><ErrorState onRetry={() => void catalog.refetch()} /></div>
        : rules.length === 0 ? <div className="usi-card p-4 text-[13px] text-muted-foreground">{t("Brak reguł. Nowe sprawy czekają na przejęcie przez zespół.")}</div>
        : <ol aria-label={t("Kolejność reguł")} className="usi-card min-w-0 divide-y divide-border overflow-hidden">
          {rules.map((rule, index) => (
            <li key={rule.id} data-routing-rule={rule.name} draggable
              onDragStart={(event) => { setDragged(index); event.dataTransfer.effectAllowed = "move" }}
              onDragOver={(event) => { if (dragged !== null) { event.preventDefault(); setOver(index) } }}
              onDragLeave={() => setOver((current) => current === index ? null : current)}
              onDrop={(event) => { event.preventDefault(); if (dragged !== null) move(dragged, index); setDragged(null); setOver(null) }}
              onDragEnd={() => { setDragged(null); setOver(null) }}
              className={cn("flex flex-wrap items-start gap-3 px-3 py-3", over === index && dragged !== index && "bg-soft", dragged === index && "opacity-60")}>
              <GripVertical aria-hidden="true" className="mt-0.5 size-4 shrink-0 cursor-grab text-muted-foreground" />
              <span className="mt-px w-5 shrink-0 text-right font-mono text-[12px] text-muted-foreground">{index + 1}.</span>
              <div className="min-w-0 flex-1">
                <p className={cn("text-sm font-medium", !rule.enabled && "text-muted-foreground")}>{rule.name}{!rule.enabled && <span className="ml-2 text-[11.5px] font-normal">{t("wyłączona")}</span>}</p>
                <p className="mt-0.5 text-[12.5px] text-muted-foreground">{conditionSummary(rule, channels, customers, t)}</p>
                <p className="mt-0.5 text-[12.5px] text-ink2">{targetSummary(rule, people, t)}</p>
              </div>
              <div className="flex shrink-0 items-center gap-1">
                <Switch aria-label={t("Reguła {{name}} włączona", { name: rule.name })} checked={rule.enabled} disabled={save.isPending} onCheckedChange={(checked) => toggle(rule, checked)} />
                <Button variant="ghost" size="icon-sm" aria-label={t("Przesuń wyżej: {{name}}", { name: rule.name })} title={t("Wyżej")} disabled={index === 0 || reorder.isPending} onClick={() => move(index, index - 1)}><ArrowUp /></Button>
                <Button variant="ghost" size="icon-sm" aria-label={t("Przesuń niżej: {{name}}", { name: rule.name })} title={t("Niżej")} disabled={index === rules.length - 1 || reorder.isPending} onClick={() => move(index, index + 1)}><ArrowDown /></Button>
                <Button variant="ghost" size="icon-sm" aria-label={t("Edytuj regułę {{name}}", { name: rule.name })} title={t("Edytuj")} onClick={() => setEditing({ ...toInput(rule), id: rule.id })}><Pencil /></Button>
                <Button variant="ghost" size="icon-sm" aria-label={t("Usuń regułę {{name}}", { name: rule.name })} title={t("Usuń")} onClick={() => setDeleting(rule)}><Trash2 /></Button>
              </div>
            </li>
          ))}
        </ol>}
      {editing && <RoutingRuleDialog draft={editing} channels={channels} customers={customers} people={people} onClose={() => setEditing(null)} />}
      {deleting && (
        <Dialog open onOpenChange={(open) => { if (!open && !remove.isPending) setDeleting(null) }}>
          <DialogContent>
            <DialogHeader>
              <DialogTitle>{t("Usunąć regułę?")}</DialogTitle>
              <DialogDescription>{t("Reguła „{{name}}” przestanie przydzielać nowe sprawy. Sprawy już przydzielone zostają bez zmian.", { name: deleting.name })}</DialogDescription>
            </DialogHeader>
            <DialogFooter>
              <Button variant="outline" onClick={() => setDeleting(null)} disabled={remove.isPending}>{t("Anuluj")}</Button>
              <Button variant="destructive" onClick={confirmDelete} disabled={remove.isPending}>{t("Usuń regułę")}</Button>
            </DialogFooter>
          </DialogContent>
        </Dialog>
      )}
    </SettingsSection>
  )
}

function toInput(rule: RoutingRule): RoutingRuleInput {
  return {
    name: rule.name, enabled: rule.enabled, channelIds: rule.channelIds, customerIds: rule.customerIds, phrases: rule.phrases, topics: rule.topics,
    targetType: rule.targetType, targetUserIds: rule.targetUserIds, version: rule.version,
  }
}

type Translate = ReturnType<typeof useT>

function conditionSummary(rule: RoutingRule, channels: ManagedChannel[], customers: ManagedCustomer[], t: Translate) {
  const parts = [
    ...rule.channelIds.map((id) => { const channel = channels.find((item) => item.id === id); return channel ? `#${channel.channelName}` : t("usunięty kanał") }),
    ...rule.customerIds.map((id) => customers.find((item) => item.id === id)?.name ?? t("usunięty klient")),
    ...rule.phrases.map((phrase) => `„${phrase}”`),
    ...rule.topics.map((topic) => t("temat: {{topic}}", { topic })),
  ]
  return parts.length ? t("Gdy: {{conditions}}", { conditions: parts.join(` ${t("lub")} `) }) : t("Gdy: każda nowa sprawa")
}

function personLabel(id: string, people: RoutingPerson[], t: Translate) {
  const person = people.find((item) => item.id === id)
  if (!person) return t("nieznana osoba")
  if (!person.assignable) return t("{{name}} (nieaktywna)", { name: person.displayName })
  if (isAway(person) && person.awayUntil) return t("{{name}} (poza biurem do {{date}})", { name: person.displayName, date: formatDateTime(person.awayUntil) })
  return person.displayName
}

function targetSummary(rule: RoutingRule, people: RoutingPerson[], t: Translate) {
  const names = rule.targetUserIds.map((id) => personLabel(id, people, t)).join(", ")
  if (rule.targetType === "user") return t("Przypisz: {{names}}", { names })
  const next = nextRoundRobin(rule, people)
  const nextName = next ? people.find((person) => person.id === next)?.displayName : undefined
  return nextName
    ? t("Po kolei: {{names}} · następna: {{next}}", { names, next: nextName })
    : t("Po kolei: {{names}} · nikt nie jest teraz dostępny", { names })
}

function RoutingRuleDialog({ draft, channels, customers, people, onClose }: {
  draft: Draft; channels: ManagedChannel[]; customers: ManagedCustomer[]; people: RoutingPerson[]; onClose: () => void
}) {
  const t = useT()
  const { save } = useRoutingRuleMutations()
  const [form, setForm] = useState<Draft>(draft)
  const [phrasesText, setPhrasesText] = useState(draft.phrases.join("\n"))
  const [channelQuery, setChannelQuery] = useState("")
  const aiStatus = useAiStatus()
  // Topics come from the AI settings; a topic removed there stays selectable here until the rule drops it.
  const topicOptions = [...new Set([...(aiStatus.data?.aiAvailable ? aiStatus.data.topics : []), ...form.topics])]
  const creating = !form.id
  const input: RoutingRuleInput = { ...form, phrases: parsePhrases(phrasesText) }
  const problem = validateRule(input)
  const visibleChannels = channels.filter((channel) => (channel.active && !channel.ignored) || form.channelIds.includes(channel.id))
    .filter((channel) => !channelQuery.trim() || `${channel.channelName} ${channel.customer}`.toLocaleLowerCase().includes(channelQuery.trim().toLocaleLowerCase()))
  const visibleCustomers = customers.filter((customer) => customer.active || form.customerIds.includes(customer.id))
  const selectablePeople = people.filter((person) => person.assignable || form.targetUserIds.includes(person.id))
  const toggleId = (list: string[], id: string, checked: boolean) => checked ? [...new Set([...list, id])] : list.filter((item) => item !== id)
  const setType = (targetType: RoutingTargetType) => setForm({ ...form, targetType, targetUserIds: targetType === "user" ? form.targetUserIds.slice(0, 1) : form.targetUserIds })
  const setPerson = (id: string, checked: boolean) => setForm({
    ...form,
    targetUserIds: form.targetType === "user" ? [id] : people.map((person) => person.id).filter((personId) => personId === id ? checked : form.targetUserIds.includes(personId)),
  })
  const submit = () => save.mutate({ id: form.id, input }, {
    onSuccess: () => { notify.success(creating ? t("Dodano regułę.") : t("Zapisano regułę.")); onClose() },
    onError: (error) => notify.error(t("Nie udało się zapisać reguły."), userError(error)),
  })
  return (
    <Dialog open onOpenChange={(open) => { if (!open && !save.isPending) onClose() }}>
      <DialogContent className="sm:max-w-2xl">
        <DialogHeader>
          <DialogTitle>{creating ? t("Nowa reguła") : t("Edytuj regułę")}</DialogTitle>
          <DialogDescription>{t("Reguła pasuje, gdy spełniony jest którykolwiek warunek. Reguła bez warunków obejmuje każdą nową sprawę.")}</DialogDescription>
        </DialogHeader>
        <form className="grid min-w-0 gap-4" onSubmit={(event) => { event.preventDefault(); if (!problem) submit() }}>
          <div className="grid gap-3 sm:grid-cols-[1fr_auto] sm:items-end">
            <Field label={t("Nazwa")}><Input required maxLength={120} value={form.name} onChange={(event) => setForm({ ...form, name: event.target.value })} /></Field>
            <label className="inline-flex h-9 items-center gap-2 text-[13px]">
              <input type="checkbox" className="size-4 accent-[var(--usi-ac)]" checked={form.enabled} onChange={(event) => setForm({ ...form, enabled: event.target.checked })} />
              {t("Włączona")}
            </label>
          </div>
          <fieldset className="grid gap-3">
            <legend className="mb-1 text-[13px] font-medium">{t("Warunki")}</legend>
            <div className="grid gap-3 sm:grid-cols-2">
              <div className="grid gap-1.5 text-[13px]">
                <span className="font-medium">{t("Kanał")}</span>
                <Input value={channelQuery} onChange={(event) => setChannelQuery(event.target.value)} placeholder={t("Szukaj kanału…")} aria-label={t("Szukaj kanału")} className="h-8" />
                <div role="group" aria-label={t("Kanały reguły")} className="usi-scroll grid max-h-40 gap-1 overflow-y-auto rounded-md border border-border p-2">
                  {visibleChannels.length === 0 ? <span className="text-muted-foreground">{t("Brak kanałów.")}</span> : visibleChannels.map((channel) => (
                    <label key={channel.id} className="inline-flex items-center gap-2">
                      <input type="checkbox" className="size-4 accent-[var(--usi-ac)]" checked={form.channelIds.includes(channel.id)}
                        onChange={(event) => setForm({ ...form, channelIds: toggleId(form.channelIds, channel.id, event.target.checked) })} />
                      <span className="min-w-0 truncate">#{channel.channelName} <span className="text-muted-foreground">· {channelLabels[channel.platform]}</span></span>
                    </label>
                  ))}
                </div>
              </div>
              <div className="grid content-start gap-1.5 text-[13px]">
                <span className="font-medium">{t("Klient")}</span>
                <div role="group" aria-label={t("Klienci reguły")} className="usi-scroll grid max-h-[12.5rem] gap-1 overflow-y-auto rounded-md border border-border p-2">
                  {visibleCustomers.length === 0 ? <span className="text-muted-foreground">{t("Brak klientów.")}</span> : visibleCustomers.map((customer) => (
                    <label key={customer.id} className="inline-flex items-center gap-2">
                      <input type="checkbox" className="size-4 accent-[var(--usi-ac)]" checked={form.customerIds.includes(customer.id)}
                        onChange={(event) => setForm({ ...form, customerIds: toggleId(form.customerIds, customer.id, event.target.checked) })} />
                      <span className="min-w-0 truncate">{customer.name}</span>
                    </label>
                  ))}
                </div>
              </div>
            </div>
            <Field label={t("Tekst zawiera frazę")} hint={t("Jedna fraza w wierszu lub po przecinku. Wielkość liter nie ma znaczenia; sprawdzana jest pierwsza wiadomość klienta.")}>
              <textarea value={phrasesText} onChange={(event) => setPhrasesText(event.target.value)} className="usi-textarea h-20" placeholder={t("np. faktura, awaria")} />
            </Field>
            {topicOptions.length > 0 && (
              <div className="grid gap-1.5 text-[13px]">
                <span className="font-medium">{t("Temat AI")}</span>
                <div role="group" aria-label={t("Tematy AI reguły")} className="flex flex-wrap gap-x-4 gap-y-1">
                  {topicOptions.map((topic) => (
                    <label key={topic} className="inline-flex items-center gap-2">
                      <input type="checkbox" className="size-4 accent-[var(--usi-ac)]" checked={form.topics.includes(topic)}
                        onChange={(event) => setForm({ ...form, topics: toggleId(form.topics, topic, event.target.checked) })} />
                      {topic}
                    </label>
                  ))}
                </div>
                <span className="text-xs text-muted-foreground">{t("Sprawdzany po nadaniu tematu przez AI, zwykle kilkanaście sekund po utworzeniu sprawy — jeśli nikt jej jeszcze nie przejął.")}</span>
              </div>
            )}
          </fieldset>
          <fieldset className="grid gap-2">
            <legend className="mb-1 text-[13px] font-medium">{t("Przypisz do")}</legend>
            <div className="flex flex-wrap gap-4 text-[13px]">
              {([["user", "Jednej osoby"], ["round_robin", "Grupy po kolei (round-robin)"]] as const).map(([value, label]) => (
                <label key={value} className="inline-flex items-center gap-2">
                  <input type="radio" name="routing-target-type" className="size-4 accent-[var(--usi-ac)]" checked={form.targetType === value} onChange={() => setType(value)} />
                  {t(label)}
                </label>
              ))}
            </div>
            {form.targetType === "round_robin" && <p className="text-[12px] text-muted-foreground">{t("Sprawy trafiają kolejno do zaznaczonych osób. Osoby poza biurem lub nieaktywne są pomijane.")}</p>}
            <div role="group" aria-label={t("Osoby reguły")} className="usi-scroll grid max-h-44 gap-1 overflow-y-auto rounded-md border border-border p-2 text-[13px]">
              {selectablePeople.map((person) => (
                <label key={person.id} className="inline-flex items-center gap-2">
                  <input type={form.targetType === "user" ? "radio" : "checkbox"} name="routing-person" className="size-4 accent-[var(--usi-ac)]"
                    checked={form.targetUserIds.includes(person.id)} onChange={(event) => setPerson(person.id, event.target.checked)} />
                  <span>{personLabel(person.id, people, t)}</span>
                </label>
              ))}
            </div>
          </fieldset>
          {problem && <p className="text-[12.5px] text-muted-foreground" data-routing-problem>{t(problem)}</p>}
          <DialogFooter>
            <Button type="button" variant="outline" onClick={onClose} disabled={save.isPending}>{t("Anuluj")}</Button>
            <Button type="submit" disabled={Boolean(problem) || save.isPending}>{creating ? t("Dodaj regułę") : t("Zapisz regułę")}</Button>
          </DialogFooter>
        </form>
      </DialogContent>
    </Dialog>
  )
}
