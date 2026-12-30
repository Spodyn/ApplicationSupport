"use client"

import { ArrowLeft, PanelLeft, Plus, Search, Send } from "lucide-react"
import { Fragment, useEffect, useRef, useState } from "react"
import { Button } from "@/components/ui/button"
import { Dialog, DialogContent, DialogDescription, DialogHeader, DialogTitle } from "@/components/ui/dialog"
import { Input } from "@/components/ui/input"
import { useShell } from "@/components/layout/shell-context"
import { InitialsAvatar } from "@/components/design-system/initials-avatar"
import { formatDateTime } from "@/lib/format"
import { locale } from "@/lib/i18n/catalog"
import { userError } from "@/lib/i18n/errors"
import { useT } from "@/lib/i18n/provider"
import type { DirectConversation } from "@/lib/services/direct-messages"
import {
  useCurrentUser, useDirectConversation, useDirectConversations, useDirectHistory,
  useDirectMessageActions, useDirectRecipients,
} from "@/lib/services/queries"
import { cn } from "@/lib/utils"

function startOfDay(value: Date) {
  return new Date(value.getFullYear(), value.getMonth(), value.getDate()).getTime()
}

/** Whole days between a message and now in the viewer's calendar. */
function daysAgo(value: string, now = new Date()) {
  return Math.round((startOfDay(now) - startOfDay(new Date(value))) / 86_400_000)
}

function dayLabel(value: string, t: ReturnType<typeof useT>) {
  const days = daysAgo(value)
  if (days === 0) return t("Dziś")
  if (days === 1) return t("Wczoraj")
  return new Intl.DateTimeFormat(locale(), { day: "numeric", month: "long", year: "numeric" }).format(new Date(value))
}

function clockLabel(value: string) {
  return new Intl.DateTimeFormat(locale(), { hour: "2-digit", minute: "2-digit" }).format(new Date(value))
}

function listTimeLabel(value: string, t: ReturnType<typeof useT>) {
  const days = daysAgo(value)
  if (days <= 0) return clockLabel(value)
  if (days === 1) return t("Wczoraj")
  return new Intl.DateTimeFormat(locale(), days < 7 ? { weekday: "short" } : { day: "2-digit", month: "2-digit" }).format(new Date(value))
}

function useSearch(value: string) {
  const [search, setSearch] = useState("")
  useEffect(() => {
    const timer = window.setTimeout(() => setSearch(value.trim()), 250)
    return () => window.clearTimeout(timer)
  }, [value])
  return search
}

export function DirectMessagesPage({ initialConversation }: { initialConversation: string }) {
  const { data: user } = useCurrentUser()
  if (!user) return null
  return <Workspace key={user.id} accountId={user.id} initialConversation={initialConversation} />
}

function Workspace({ accountId, initialConversation }: { accountId: string; initialConversation: string }) {
  const t = useT()
  const shell = useShell()
  const [selected, setSelected] = useState(initialConversation)
  const [searchInput, setSearchInput] = useState("")
  const [newMessage, setNewMessage] = useState(false)
  const conversations = useDirectConversations(accountId, useSearch(searchInput))
  const conversation = useDirectConversation(accountId, selected)
  const rows = new Map(conversations.data?.pages.flatMap((page) => page.items.map((item) => [item.id, item] as const)))

  function select(id: string) {
    setSelected(id)
    const url = new URL(window.location.href)
    if (id) url.searchParams.set("conversation", id)
    else url.searchParams.delete("conversation")
    window.history.replaceState(null, "", url)
  }

  return (
    <>
      <main className="flex min-h-0 min-w-0 flex-1 overflow-hidden bg-background">
        <section aria-label={t("Rozmowy prywatne")} className={cn(
          "min-h-0 min-w-0 flex-col border-r border-border bg-panel lg:w-[403px] lg:shrink-0",
          selected ? "hidden lg:flex" : "flex w-full",
        )}>
          <div className="flex shrink-0 flex-col gap-3 px-3.5 pb-3 pt-[18px]">
            <div className="flex items-start gap-2.5">
              <Button variant="ghost" size="icon-sm" className="lg:hidden" onClick={() => shell?.openMobileNav()} aria-label={t("Przełącz panel boczny")}>
                <PanelLeft />
              </Button>
              <div className="min-w-0 flex-1">
                <h1 className="usi-h1">{t("Wiadomości prywatne")}</h1>
                <p className="mt-0.5 text-[12.5px] text-muted-foreground">{t("Prywatne rozmowy z członkami zespołu")}</p>
              </div>
              <Button size="sm" onClick={() => setNewMessage(true)}>
                <Plus aria-hidden="true" />{t("Nowa wiadomość")}
              </Button>
            </div>
            <label className="usi-inp h-[38px]">
              <Search aria-hidden="true" className="size-4 shrink-0" strokeWidth={1.8} />
              <input aria-label={t("Szukaj rozmów")} placeholder={t("Szukaj rozmów...")} maxLength={100}
                value={searchInput} onChange={(event) => setSearchInput(event.target.value)} />
            </label>
          </div>
          <h2 className="usi-lbl px-[18px] pb-2 pt-1">{t("Rozmowy prywatne")}</h2>
          <div className="usi-scroll flex min-h-0 flex-1 flex-col gap-0.5 overflow-y-auto px-2 pb-3">
            {conversations.isPending && <p role="status" className="px-2.5 text-[13px] text-muted-foreground">{t("Wczytywanie…")}</p>}
            {conversations.isError && <p className="px-2.5 text-[13px] text-destructive" role="alert">{userError(conversations.error)}</p>}
            {conversations.isSuccess && rows.size === 0 && <p className="px-2.5 text-[13px] text-muted-foreground">{t("Brak rozmów prywatnych.")}</p>}
            {[...rows.values()].map((item) => {
              const latest = item.lastMessage
              return (
                <button key={item.id} type="button" aria-pressed={selected === item.id} onClick={() => select(item.id)} className="usi-ci shrink-0">
                  <InitialsAvatar name={item.recipient.displayName} src={item.recipient.pictureUrl} seed={item.recipient.id} tone="color" size={36} />
                  <span className="min-w-0 flex-1">
                    <span className="flex justify-between gap-2">
                      <span className="truncate text-[13.5px] font-semibold">{item.recipient.displayName}</span>
                      {latest && <time dateTime={latest.createdAt} title={formatDateTime(latest.createdAt)} className="usi-tm shrink-0 text-[11.5px] text-muted-foreground">{listTimeLabel(latest.createdAt, t)}</time>}
                    </span>
                    <span className="flex min-h-[19px] items-center gap-2">
                      <span className={cn("min-w-0 flex-1 truncate text-[12.5px]", item.unreadCount > 0 ? "font-semibold text-foreground" : "text-muted-foreground")}>
                        {latest ? (latest.senderId === accountId ? t("Ty: {{message}}", { message: latest.body }) : latest.body) : ""}
                      </span>
                      {item.unreadCount > 0 && (
                        <span className="h-[19px] min-w-[19px] shrink-0 rounded-[10px] bg-primary px-[5px] text-center text-[10.5px] font-semibold leading-[19px] text-primary-foreground" aria-label={t("Nieprzeczytane: {{count}}", { count: item.unreadCount })}>
                          {item.unreadCount}
                        </span>
                      )}
                    </span>
                  </span>
                </button>
              )
            })}
            {conversations.hasNextPage && (
              <Button size="sm" variant="ghost" className="self-center !text-link" disabled={conversations.isFetchingNextPage} onClick={() => void conversations.fetchNextPage()}>
                {t("Wczytaj więcej")}
              </Button>
            )}
          </div>
        </section>
        {selected && conversation.data ? (
          <ConversationPane key={selected} accountId={accountId} conversation={conversation.data} back={() => select("")} />
        ) : (
          <div className={cn("min-w-0 flex-1 place-content-center gap-3 p-4 text-center text-[13px] text-muted-foreground",
            selected ? "grid" : "hidden lg:grid")}>
            {selected && <Button variant="outline" className="mx-auto lg:hidden" onClick={() => select("")}><ArrowLeft />{t("Wróć do listy")}</Button>}
            {selected && conversation.isError ? <p role="alert">{userError(conversation.error)}</p>
              : <p>{selected ? t("Wczytywanie…") : t("Wybierz lub rozpocznij rozmowę prywatną.")}</p>}
          </div>
        )}
      </main>
      {newMessage && <RecipientDialog accountId={accountId} onClose={() => setNewMessage(false)}
        onStart={(id) => { select(id); setNewMessage(false) }} />}
    </>
  )
}

function RecipientDialog({ accountId, onClose, onStart }: { accountId: string; onClose: () => void; onStart: (id: string) => void }) {
  const t = useT()
  const [input, setInput] = useState("")
  const recipients = useDirectRecipients(accountId, useSearch(input), true)
  const { start } = useDirectMessageActions(accountId)
  const rows = recipients.data?.pages.flatMap((page) => page.items) ?? []

  return (
    <Dialog open onOpenChange={(open) => { if (!open && !start.isPending) onClose() }}>
      <DialogContent>
        <DialogHeader>
          <DialogTitle>{t("Nowa wiadomość")}</DialogTitle>
          <DialogDescription>{t("Wybierz osobę, z którą chcesz porozmawiać.")}</DialogDescription>
        </DialogHeader>
        <Input aria-label={t("Szukaj osób")} placeholder={t("Szukaj osób")} maxLength={100}
          value={input} onChange={(event) => setInput(event.target.value)} />
        <div className="max-h-[40dvh] overflow-y-auto">
          {recipients.isPending && <p className="text-sm text-muted-foreground">{t("Wczytywanie…")}</p>}
          {recipients.isSuccess && !rows.length && <p className="text-sm text-muted-foreground">{t("Nie znaleziono osób.")}</p>}
          {(recipients.isError || start.isError) && <p role="alert" className="text-sm text-destructive">{userError(start.error ?? recipients.error)}</p>}
          {rows.map((recipient) => (
            <Button key={recipient.id} variant="ghost" disabled={start.isPending} className="h-auto w-full justify-start gap-3 px-2 py-2"
              onClick={() => start.mutate(recipient.id, { onSuccess: (conversation) => onStart(conversation.id) })}>
              <InitialsAvatar name={recipient.displayName} src={recipient.pictureUrl} seed={recipient.id} tone="color" size={32} />
              <span className="grid min-w-0 text-left"><span className="truncate">{recipient.displayName}</span>
                {recipient.jobTitle && <span className="truncate text-xs font-normal text-muted-foreground">{recipient.jobTitle}</span>}</span>
            </Button>
          ))}
          {recipients.hasNextPage && (
            <Button size="sm" variant="outline" disabled={recipients.isFetchingNextPage} onClick={() => void recipients.fetchNextPage()}>{t("Wczytaj więcej")}</Button>
          )}
        </div>
      </DialogContent>
    </Dialog>
  )
}

function ConversationPane({ accountId, conversation, back }: { accountId: string; conversation: DirectConversation; back: () => void }) {
  const t = useT()
  const { id, recipient, recipientActive } = conversation
  const history = useDirectHistory(accountId, id)
  const { send, markRead } = useDirectMessageActions(accountId)
  const [draft, setDraft] = useState("")
  const sending = useRef(false)
  const composing = useRef(false)
  const key = useRef<string | null>(null)
  const seen = useRef<string | null>(null)
  const scroll = useRef<HTMLDivElement>(null)
  const newest = history.data?.pages[0]?.items[0]?.id
  const rows = new Map(history.data?.pages.flatMap((page) => page.items.map((item) => [item.id, item] as const)))
  const markReadMutation = markRead.mutate

  useEffect(() => {
    function readVisible() {
      if (!newest || document.hidden || seen.current === newest) return
      seen.current = newest
      markReadMutation({ id, messageId: newest }, { onError: () => { seen.current = null } })
    }
    readVisible()
    document.addEventListener("visibilitychange", readVisible)
    return () => document.removeEventListener("visibilitychange", readVisible)
  }, [id, newest, markReadMutation, history.dataUpdatedAt])

  useEffect(() => {
    if (scroll.current) scroll.current.scrollTop = scroll.current.scrollHeight
  }, [newest])

  async function submit() {
    if (!recipientActive || !draft.trim() || sending.current) return
    sending.current = true
    key.current ??= crypto.randomUUID()
    try {
      await send.mutateAsync({ conversationId: id, body: draft, idempotencyKey: key.current })
      setDraft("")
      key.current = null
    } catch {
      // The draft and key remain available for a safe retry.
    } finally {
      sending.current = false
    }
  }

  const ordered = [...rows.values()].reverse()

  return (
    <section aria-label={t("Rozmowa {{value0}}", { value0: recipient.displayName })} className="flex min-h-0 min-w-0 flex-1 flex-col">
      <header className="flex min-h-[68px] min-w-0 shrink-0 items-center gap-3 border-b border-border px-4 sm:px-6">
        <Button aria-label={t("Wróć do listy")} variant="ghost" size="icon-sm" className="lg:hidden" onClick={back}><ArrowLeft /></Button>
        <InitialsAvatar name={recipient.displayName} src={recipient.pictureUrl} seed={recipient.id} tone="color" size={38} />
        <div className="min-w-0 flex-1">
          <h2 className="truncate text-[15.5px] font-semibold">{recipient.displayName}</h2>
          <p className="truncate text-[12.5px] text-muted-foreground">{recipientActive ? recipient.jobTitle ?? t("Aktywne konto") : t("Ten użytkownik jest obecnie niedostępny.")}</p>
        </div>
      </header>
      <div ref={scroll} className="usi-scroll min-h-0 min-w-0 flex-1 overflow-y-auto">
        <div className="mx-auto flex w-full max-w-[980px] flex-col gap-[9px] px-4 py-5 sm:px-8">
          {history.isPending && <p role="status" className="text-[13px] text-muted-foreground">{t("Wczytywanie wiadomości…")}</p>}
          {history.isError && <p className="text-[13px] text-destructive" role="alert">{userError(history.error)}</p>}
          {history.isSuccess && rows.size === 0 && <p className="text-center text-[13px] text-muted-foreground">{t("Brak wiadomości.")}</p>}
          {history.hasNextPage && (
            <Button size="sm" variant="ghost" className="self-center !text-link" disabled={history.isFetchingNextPage} onClick={() => void history.fetchNextPage()}>
              {t("Wczytaj starsze wiadomości")}
            </Button>
          )}
          {ordered.map((message, index) => {
            const newDay = index === 0 || daysAgo(ordered[index - 1].createdAt) !== daysAgo(message.createdAt)
            return (
              <Fragment key={message.id}>
                {newDay && (
                  <div className="my-1 flex items-center gap-2.5 text-xs text-muted-foreground">
                    <span aria-hidden="true" className="h-px flex-1 bg-border" />{dayLabel(message.createdAt, t)}<span aria-hidden="true" className="h-px flex-1 bg-border" />
                  </div>
                )}
                <div data-direct-message data-side={message.senderId === accountId ? "out" : "in"} className="usi-dm">
                  <p className="whitespace-pre-wrap">{message.body}</p>
                  <time dateTime={message.createdAt} title={formatDateTime(message.createdAt)}>{clockLabel(message.createdAt)}</time>
                </div>
              </Fragment>
            )
          })}
        </div>
      </div>
      <form onSubmit={(event) => { event.preventDefault(); void submit() }} className="mx-auto grid w-full min-w-0 max-w-[980px] shrink-0 gap-1.5 px-4 pb-5 sm:px-8">
        {send.isError && <p className="text-[13px] text-destructive" role="alert">{userError(send.error)}</p>}
        <div className="flex min-w-0 items-end gap-2 rounded-[calc(var(--usi-r)+2px)] border border-line2 bg-[var(--usi-inp)] py-2 pl-3.5 pr-2 focus-within:border-primary">
          <textarea aria-label={t("Treść wiadomości prywatnej")} placeholder={t("Napisz wiadomość…")} value={draft}
            maxLength={4000} rows={1} readOnly={send.isPending} disabled={!recipientActive}
            className="field-sizing-content max-h-40 min-h-[38px] min-w-0 flex-1 resize-none bg-transparent py-[9px] text-sm leading-snug text-foreground !outline-none placeholder:text-muted-foreground disabled:opacity-50"
            onChange={(event) => { if (!sending.current) { setDraft(event.target.value); key.current = null } }}
            onCompositionStart={() => { composing.current = true }} onCompositionEnd={() => { composing.current = false }}
            onKeyDown={(event) => {
              if (event.key !== "Enter" || event.shiftKey || composing.current || event.nativeEvent.isComposing || event.keyCode === 229) return
              event.preventDefault()
              if (!event.repeat) void submit()
            }} />
          <Button type="submit" className="h-[38px]" disabled={!recipientActive || send.isPending || !draft.trim()}>
            {!send.isPending && <Send aria-hidden="true" className="size-3.5" />}
            {send.isPending ? t("Wysyłanie…") : t("Wyślij")}
          </Button>
        </div>
        <p className="text-[11.5px] text-muted-foreground">{t("Enter wysyła · Shift+Enter dodaje nowy wiersz")}</p>
      </form>
    </section>
  )
}
