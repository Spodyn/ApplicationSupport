"use client"

import { usePathname, useRouter } from "next/navigation"
import type { Channel } from "@/lib/domain/shared"
import { userError } from "@/lib/i18n/errors"
import { useT } from "@/lib/i18n/provider"
import { useEffect, useMemo, useRef, useState, useSyncExternalStore } from "react"
import { Check, ListChecks, PanelLeft, PanelRight, Search, SlidersHorizontal } from "lucide-react"
import type { InboxActivity, InboxWorkflowStatus } from "@/lib/domain/inbox"
import { inboxWorkflowStatusLabels } from "@/lib/domain/inbox"
import { useSlaClock } from "@/lib/domain/use-sla-clock"
import { MAX_BULK_SELECTION } from "@/lib/services/bulk-selection"
import type { InboxListQuery, InboxQuickView } from "@/lib/services/inbox"
import { useAiStatus, useCaseInsights, useSelectMatchingCases, useInboxPreferences, useInboxPlatformCounts, useCurrentUser, useInboxActivity, useInboxCase, useInboxCases, useInboxFilterOptions, useInboxMessages, useInboxWorkflow, useMarkAllResolvedRead, useMarkInboxCaseRead } from "@/lib/services/queries"
import { cn } from "@/lib/utils"
import { useShell } from "@/components/layout/shell-context"
import { NotificationBell } from "@/components/layout/notification-bell"
import { Button } from "@/components/ui/button"
import { Sheet, SheetContent, SheetTitle } from "@/components/ui/sheet"
import { ResizeGrip, usePanelWidth } from "@/components/design-system/panel-resize"
import { BulkCaseToolbar } from "./bulk-case-toolbar"
import { CaseListItem } from "./case-list-item"
import { CaseDetails } from "./case-details"
import { ConversationPanel, type ConversationShortcuts } from "./conversation-panel"
import { ShortcutCheatSheet } from "./shortcut-cheat-sheet"
import { isTypingTarget, shortcutAction } from "@/lib/domain/shortcuts"
import { providerLabel, toPresentation, type CasePresentation } from "./case-presentation"

const quickViews = [
  ["unassigned", "Nieprzypisane"], ["mine", "Moje"], ["sla", "SLA"], ["all", "Wszystkie"],
] as const

const wideInboxQuery = "(min-width: 1280px)"
function subscribeToWideInbox(update: () => void) {
  const media = window.matchMedia(wideInboxQuery)
  media.addEventListener("change", update)
  return () => media.removeEventListener("change", update)
}
function readWideInbox() {
  return window.matchMedia(wideInboxQuery).matches
}
type AdvancedFilter = "mine" | "unassigned" | "sla" | "unread" | "snoozed" | "active" | "terminal"

export function CasesPage({ onlyMine, initialCaseId, initialCustomerId }: { onlyMine?: boolean; initialCaseId?: string; initialCustomerId?: string }) {
  const t = useT()
  const router = useRouter()
  const pathname = usePathname()
  const user = useCurrentUser()
  const preference = useInboxPreferences(user.data?.id)
  const options = useInboxFilterOptions()
  const [platform, setPlatform] = useState<Channel>()
  const [requestedCaseId, setRequestedCaseId] = useState(initialCaseId)
  const navigation = useInboxCase(requestedCaseId)
  const separated = preference.data === "separate_by_platform"
  const providers = options.data?.providers ?? []
  const requestedProvider = requestedCaseId ? navigation.data?.platform : undefined
  const activeProvider = separated
    ? requestedProvider ?? (platform && providers.includes(platform) ? platform : providers[0])
    : undefined
  const changePlatform = (provider?: Channel) => {
    setRequestedCaseId(undefined)
    setPlatform(provider)
    router.replace(pathname, { scroll: false })
  }
  const openCase = (id: string) => {
    setRequestedCaseId(id)
    router.replace("?caseId=" + encodeURIComponent(id), { scroll: false })
  }
  if (preference.isPending || (separated && options.isPending)) {
    return <main className="flex-1 p-6 text-[13px] text-muted-foreground" role="status">{t("Wczytywanie…")}</main>
  }
  if (!preference.data || (separated && !options.data)) {
    return <main className="flex-1 space-y-3 p-6 text-[13px]" role="alert">
      <p>{t("Nie udało się wczytać preferencji skrzynki.")}</p>
      <Button variant="outline" onClick={() => { void preference.refetch(); void options.refetch() }}>{t("Spróbuj ponownie")}</Button>
    </main>
  }
  return <CaseWorkspace onlyMine={onlyMine} separated={separated} providers={providers} activeProvider={activeProvider}
    initialCaseId={!separated || requestedProvider ? requestedCaseId : undefined}
    initialCustomerId={initialCustomerId}
    onProviderChange={changePlatform} onOpenCase={openCase} />
}

function CaseWorkspace({
  onlyMine = false,
  initialCaseId, initialCustomerId, separated, providers, activeProvider, onProviderChange, onOpenCase,
}: {
  onlyMine?: boolean
  initialCaseId?: string
  initialCustomerId?: string
  separated: boolean
  providers: Channel[]
  activeProvider?: Channel
  onProviderChange: (provider?: Channel) => void
  onOpenCase: (caseId: string) => void
}) {
  const t = useT()
  const shell = useShell()
  const user = useCurrentUser()
  const [selectedCaseId, setSelectedCaseId] = useState<string | undefined>(initialCaseId)
  const [mobileConversationOpen, setMobileConversationOpen] = useState(Boolean(initialCaseId))
  const [desktopDetailsOpen, setDesktopDetailsOpen] = useState(true)
  const listPanel = usePanelWidth("usi-inbox-list-width", { min: 300, max: 480, initial: 352 })
  const detailsPanel = usePanelWidth("usi-inbox-details-width", { min: 260, max: 440, initial: 300 })
  const [drawerOpen, setDrawerOpen] = useState(false)
  const wideInbox = useSyncExternalStore(subscribeToWideInbox, readWideInbox, () => false)
  const detailsToggleRef = useRef<HTMLButtonElement>(null)
  const conversationTitleRef = useRef<HTMLHeadingElement>(null)
  const lastCardRef = useRef<HTMLButtonElement | null>(null)
  const searchRef = useRef<HTMLInputElement>(null)
  const detailsOpen = wideInbox ? desktopDetailsOpen : drawerOpen
  const [search, setSearch] = useState("")
  const [quickFilter, setQuickFilter] = useState<InboxQuickView>(onlyMine ? "mine" : "all")
  const [bulkMode, setBulkMode] = useState(false)
  const bulkModeVersion = useRef(0)
  const [filterMenuOpen, setFilterMenuOpen] = useState(false)
  const [advancedFilters, setAdvancedFilters] = useState<AdvancedFilter[]>([])
  const [serverSearch, setServerSearch] = useState("")
  const [statusFilter, setStatusFilter] = useState<InboxWorkflowStatus | "">("")
  const [providerFilter, setProviderFilter] = useState<Channel | "">("")
  const [ownerFilter, setOwnerFilter] = useState("")
  const [customerFilter, setCustomerFilter] = useState(initialCustomerId ?? "")
  const [channelFilter, setChannelFilter] = useState("")
  const [sortOrder, setSortOrder] = useState<"priority" | "sla_due">("priority")
  const filterMenuRef = useRef<HTMLDivElement>(null)
  const readAttempt = useRef<string | null>(null)
  const listQuery = useMemo<InboxListQuery>(() => ({
    view: advancedFilters.includes("snoozed") ? "snoozed" : "active",
    quickView: quickFilter,
    mine: advancedFilters.includes("mine"),
    unassigned: advancedFilters.includes("unassigned"),
    unread: advancedFilters.includes("unread"),
    slaAttention: advancedFilters.includes("sla"),
    statusScope: advancedFilters.includes("terminal") ? "terminal" : advancedFilters.includes("active") ? "active" : "all",
    workflowStatus: statusFilter || undefined,
    actionableQueue: true,
    provider: separated ? activeProvider : providerFilter || undefined,
    ownerId: ownerFilter || undefined,
    customerId: customerFilter || undefined,
    channelId: channelFilter || undefined,
    search: serverSearch || undefined,
    sort: sortOrder === "sla_due" ? "sla_due" : undefined,
  }), [sortOrder, advancedFilters, ownerFilter, customerFilter, channelFilter, providerFilter, quickFilter, serverSearch, statusFilter, separated, activeProvider])
  const scope = JSON.stringify(listQuery)
  const [selection, setSelection] = useState<{ scope: string; ids: string[] }>({ scope, ids: [] })
  if (selection.scope !== scope) setSelection({ scope, ids: [] })
  const selectionIds = selection.scope === scope ? selection.ids : []
  const matching = useSelectMatchingCases()
  const selectionScope = useRef(scope)
  useEffect(() => { selectionScope.current = scope }, [scope])
  const providerScope = separated ? `separate:${activeProvider ?? "empty"}` : `unified:${providerFilter}`
  const [conversationScope, setConversationScope] = useState({ providerScope, initialCaseId })
  if (conversationScope.providerScope !== providerScope || conversationScope.initialCaseId !== initialCaseId) {
    // Clear action targets in this render, before another platform can be acted on.
    setConversationScope({ providerScope, initialCaseId })
    setSelectedCaseId(initialCaseId)
    setMobileConversationOpen(Boolean(initialCaseId))
    setDrawerOpen(false)
  }
  const casesQuery = useInboxCases(listQuery, !separated || Boolean(activeProvider))
  const platformCounts = useInboxPlatformCounts(separated ? providers.filter((provider) => provider !== activeProvider) : [], listQuery)
  const filterOptions = useInboxFilterOptions()
  const markRead = useMarkInboxCaseRead()
  const markResolvedRead = useMarkAllResolvedRead()

  const records = useMemo(() => {
    const seen = new Set<string>()
    return (separated && !activeProvider ? [] : casesQuery.data?.pages.flatMap((page) => page.items) ?? []).filter((item) => {
      if (seen.has(item.id)) return false
      seen.add(item.id)
      return true
    })
  }, [casesQuery.data, separated, activeProvider])
  if (selectedCaseId === undefined && records[0]?.id) {
    setSelectedCaseId(records[0].id)
  }
  const selectedId = selectedCaseId ?? records[0]?.id
  const detailQuery = useInboxCase(selectedId)
  const messagesQuery = useInboxMessages(selectedId)
  const workflow = useInboxWorkflow(selectedId)
  const now = useSlaClock(Boolean(detailQuery.data?.sla.operational || records.some((record) => record.sla.operational)))
  const presentations = useMemo(() => records.map((record) => toPresentation(record, t, now)), [records, t, now])
  const aiStatus = useAiStatus()
  const insightsQuery = useCaseInsights(records.map((record) => record.id), Boolean(aiStatus.data?.aiAvailable || aiStatus.data?.caseTagsAvailable))
  const insights = useMemo(() => new Map((insightsQuery.data ?? []).map((insight) => [insight.caseId, insight])), [insightsQuery.data])
  const detail = detailQuery.data
  const listed = presentations.find((item) => item.id === selectedId)
  const detailIsCurrent = detail && (!listed || detailQuery.dataUpdatedAt >= casesQuery.dataUpdatedAt)
  const selectedPresentation = detailIsCurrent ? toPresentation(detail, t, now) : listed
  const messages = useMemo(() => {
    const seen = new Set<string>()
    return (messagesQuery.data?.pages.flatMap((page) => page.items) ?? [])
      .filter((message) => { if (seen.has(message.id)) return false; seen.add(message.id); return true }).reverse()
  }, [messagesQuery.data])
  const latestMessageId = messages.findLast((message) => message.kind !== "internal_note")?.id

  const counts = casesQuery.data?.pages[0]?.quickViewCounts
  // DEC-INBOX-HEADER-TOTAL-001: in separated mode the "Chats" header and the rail
  // show the total over every platform; quick tabs stay scoped to the active one.
  const totalCount = (key: InboxQuickView | "unread") => {
    const parts = [counts?.[key], ...(separated ? platformCounts.map((query) => query.data?.quickViewCounts?.[key]) : [])]
    return parts.some((part) => part === undefined) ? undefined : parts.reduce<number>((sum, part) => sum + (part ?? 0), 0)
  }
  const attentionRefresh = casesQuery.data?.pages[0]?.attentionRefreshInMs
  const { refetch: refreshQueue, dataUpdatedAt: queueUpdatedAt } = casesQuery
  useEffect(() => {
    if (attentionRefresh === undefined || attentionRefresh > 15_000) return
    const timer = window.setTimeout(() => void refreshQueue({ cancelRefetch: false }), Math.max(2_000, attentionRefresh))
    return () => window.clearTimeout(timer)
  }, [attentionRefresh, queueUpdatedAt, refreshQueue])
  const activity = useInboxActivity(selectedId)
  const activityItems: InboxActivity[] = activity.data?.pages.flatMap((page) => page.items) ?? []
  const contactName = messages.findLast((message) => message.kind === "customer")?.sender
  const currentUserId = user.data?.id

  // The rail badge shows the unfiltered queue; filtered counts are not reported.
  const unfiltered = !serverSearch && !advancedFilters.length && !statusFilter && !ownerFilter && !customerFilter && !channelFilter && (separated || !providerFilter)
  const reportUnread = shell?.reportUnreadCases
  const unreadTotal = unfiltered ? totalCount("unread") : undefined
  useEffect(() => {
    if (unreadTotal !== undefined) reportUnread?.(unreadTotal)
  }, [unreadTotal, reportUnread])
  useEffect(() => () => reportUnread?.(undefined), [reportUnread])

  useEffect(() => {
    const timer = window.setTimeout(() => setServerSearch(search.trim()), 250)
    return () => window.clearTimeout(timer)
  }, [search])

  useEffect(() => {
    const handlePointerDown = (event: PointerEvent) => {
      if (!filterMenuRef.current?.contains(event.target as Node)) setFilterMenuOpen(false)
    }
    document.addEventListener("pointerdown", handlePointerDown)
    return () => document.removeEventListener("pointerdown", handlePointerDown)
  }, [])

  useEffect(() => {
    const key = selectedId && latestMessageId ? `${selectedId}:${latestMessageId}` : null
    if ((mobileConversationOpen || window.matchMedia("(min-width: 768px)").matches) && selectedId && latestMessageId && key !== readAttempt.current) {
      readAttempt.current = key
      markRead.mutate({ caseId: selectedId, messageId: latestMessageId }, {
        onError: () => { readAttempt.current = null },
      })
    }
  }, [selectedId, latestMessageId, markRead, mobileConversationOpen])

  const toggleBulkMode = () => {
    bulkModeVersion.current++
    matching.reset()
    setSelection({ scope, ids: [] })
    setBulkMode(!bulkMode)
  }

  const selectAllMatching = () => {
    const version = bulkModeVersion.current
    matching.mutate(listQuery, {
      onSuccess: (ids) => {
        if (selectionScope.current === scope && bulkModeVersion.current === version) setSelection({ scope, ids })
      },
    })
  }

  const selectCase = (item: CasePresentation, trigger: HTMLButtonElement) => {
    lastCardRef.current = trigger
    setSelectedCaseId(item.id)
    onOpenCase(item.id)
    setMobileConversationOpen(true)
    if (!window.matchMedia("(min-width: 768px)").matches) {
      requestAnimationFrame(() => conversationTitleRef.current?.focus())
    }
  }

  const conversationShortcuts = useRef<ConversationShortcuts>(null)
  const [cheatSheetOpen, setCheatSheetOpen] = useState(false)
  const openListedCase = (id: string) => {
    setSelectedCaseId(id)
    onOpenCase(id)
    setMobileConversationOpen(true)
    requestAnimationFrame(() => document.querySelector(`[data-case-id="${CSS.escape(id)}"]`)?.scrollIntoView?.({ block: "nearest" }))
  }
  /** J/K: move through the Cases of the current view, keeping the list order the agent sees. */
  const moveSelection = (delta: 1 | -1) => {
    if (!presentations.length) return
    const index = presentations.findIndex((item) => item.id === selectedId)
    const target = presentations[index < 0 ? 0 : Math.min(Math.max(index + delta, 0), presentations.length - 1)]
    if (target && target.id !== selectedId) openListedCase(target.id)
  }
  /** Next-Case mode: after a resolution the following Case of the current view opens (the previous one at the end). */
  const openNextAfterResolve = (resolvedId: string) => {
    const index = presentations.findIndex((item) => item.id === resolvedId)
    const next = index < 0 ? undefined : presentations.slice(index + 1).find((item) => !item.terminal)
      ?? presentations.slice(0, index).reverse().find((item) => !item.terminal)
    if (next) openListedCase(next.id)
  }
  const shortcutHandler = useRef<(event: KeyboardEvent) => void>(() => {})
  useEffect(() => {
    shortcutHandler.current = (event: KeyboardEvent) => {
      if (event.defaultPrevented || isTypingTarget(event.target)) return
      const action = shortcutAction(event)
      if (!action) return
      // Open dialogs (including the cheat sheet) keep their own keyboard handling.
      if (document.querySelector('[role="dialog"], [role="alertdialog"]')) return
      event.preventDefault()
      if (action === "help") setCheatSheetOpen(true)
      else if (action === "next" || action === "previous") moveSelection(action === "next" ? 1 : -1)
      else conversationShortcuts.current?.[action]()
    }
  })
  useEffect(() => {
    const listener = (event: KeyboardEvent) => shortcutHandler.current(event)
    document.addEventListener("keydown", listener)
    return () => document.removeEventListener("keydown", listener)
  }, [])

  const returnToQueue = () => {
    setDrawerOpen(false)
    setMobileConversationOpen(false)
    requestAnimationFrame(() => (lastCardRef.current?.isConnected ? lastCardRef.current : searchRef.current)?.focus())
  }

  const toggleAdvancedFilter = (filter: AdvancedFilter) => {
    setAdvancedFilters((current) => {
      if (current.includes(filter)) return current.filter((item) => item !== filter)
      const withoutOppositeScope = filter === "active"
        ? current.filter((item) => item !== "terminal")
        : filter === "terminal"
          ? current.filter((item) => item !== "active")
          : current
      return [...withoutOppositeScope, filter]
    })
  }

  return (
    <main className="cases-workspace flex min-h-0 min-w-0 flex-1 overflow-hidden bg-background">
      <section
        className={cn(
          "min-h-0 min-w-0 flex-col border-r border-border bg-panel md:w-[290px] md:shrink-0 lg:w-[var(--usi-list-width)]",
          mobileConversationOpen ? "hidden md:flex" : "flex w-full",
        )}
        style={{ "--usi-list-width": `${listPanel.width}px` } as React.CSSProperties}
        aria-label={t("Lista spraw")}
      >
        <div className="flex shrink-0 flex-col gap-3 px-3.5 pb-3 pt-[18px]">
          <div className="flex min-h-8 flex-wrap items-center gap-[9px]">
            <Button variant="ghost" size="icon-sm" className="lg:hidden" onClick={() => shell?.openMobileNav()} aria-label={t("Przełącz panel boczny")}>
              <PanelLeft />
            </Button>
            <h1 className="usi-h1">{t("Sprawy")}</h1>
            <span aria-label={t("Liczba spraw")} className="h-[21px] rounded-[11px] border border-border bg-surface2 px-2 text-[11.5px] font-semibold leading-[19px] text-ink2 tabular-nums" data-header-count>{totalCount(quickFilter) ?? "-"}</span>
            <NotificationBell onSelect={onOpenCase} />
            <button
              type="button"
              aria-pressed={bulkMode}
              onClick={toggleBulkMode}
              className={cn("usi-btn usi-btn-sm ml-auto", bulkMode && "usi-btn-soft")}
            >
              <ListChecks className="size-[15px]" aria-hidden="true" />{t("Operacje zbiorcze")}
            </button>
          </div>

          {separated && <div role="group" aria-label={t("Platformy skrzynki")} className="flex flex-wrap gap-1.5">
            {providers.map((provider) => {
              const inactive = providers.filter((item) => item !== activeProvider).indexOf(provider)
              const total = provider === activeProvider ? counts?.[quickFilter] : platformCounts[inactive]?.data?.quickViewCounts?.[quickFilter]
              return <QuickFilterButton key={provider} active={provider === activeProvider} label={providerLabel(provider)}
                descriptionId={`inbox-platform-${provider}-count`}
                onClick={() => onProviderChange(provider)}>
                {providerLabel(provider)}<span data-count id={`inbox-platform-${provider}-count`} title={t("Liczba spraw")}>{total ?? "-"}</span>
              </QuickFilterButton>
            })}
            {!providers.length && <p className="text-[13px] text-muted-foreground">{t("Brak skonfigurowanych platform.")}</p>}
          </div>}
          <div className="flex gap-2">
            <label className="usi-inp h-[38px] min-w-0 flex-1">
              <Search className="size-4 shrink-0" strokeWidth={1.8} aria-hidden="true" />
              <input
                ref={searchRef}
                value={search}
                onChange={(event) => setSearch(event.target.value)}
                placeholder={t("Szukaj rozmów...")}
                aria-label={t("Szukaj rozmów")}
              />
            </label>
            <div className="relative" ref={filterMenuRef}>
              <button
                type="button"
                onClick={() => setFilterMenuOpen((open) => !open)}
                className={cn("usi-btn usi-btn-i size-[38px]", (filterMenuOpen || advancedFilters.length > 0 || statusFilter || providerFilter || ownerFilter) && "usi-btn-soft")}
                aria-label={t("Filtry")}
                aria-expanded={filterMenuOpen}
                onKeyDown={(event) => { if (event.key === "Escape") setFilterMenuOpen(false) }}
              >
                <SlidersHorizontal className="size-4" strokeWidth={1.7} aria-hidden="true" />
              </button>
              {filterMenuOpen && (
                <div className="usi-menu absolute right-0 top-[44px] z-30 w-[min(18rem,calc(100vw-2rem))]">
                  {/* Moje, Nieprzypisane and SLA are the quick-view tiles; the panel holds only the other filters. */}
                  {([
                    ["unread", t("Nieodczytane")],
                    ["snoozed", t("Odłożone")],
                    ["active", t("Aktywne")],
                    ["terminal", t("Archiwum")],
                  ] as const).map(([value, label]) => {
                    const active = advancedFilters.includes(value)
                    return (
                      <button
                        key={value}
                        type="button"
                        aria-pressed={active}
                        onClick={() => toggleAdvancedFilter(value)}
                        className="usi-mi"
                      >
                        <span aria-hidden="true" className={cn("grid size-4 shrink-0 place-items-center rounded border", active ? "border-primary bg-primary text-primary-foreground" : "border-line2")}>{active && <Check className="size-3" />}</span>
                        <span className={value === "unread" ? "font-semibold" : undefined}>{t(label)}</span>
                      </button>
                    )
                  })}
                  <div className="mt-1.5 grid gap-2 border-t border-border px-2 pt-2.5">
                    <label className="grid grid-cols-[88px_1fr] items-center gap-2 text-xs text-muted-foreground"><span>{t("Sortowanie")}</span><select aria-label={t("Sortowanie")} data-case-sort value={sortOrder} onChange={(event) => setSortOrder(event.target.value === "sla_due" ? "sla_due" : "priority")} className="h-8 min-w-0 rounded-md border border-line2 bg-[var(--usi-inp)] px-2 text-xs text-foreground"><option value="priority">{t("Priorytet")}</option><option value="sla_due">{t("Najbliższy termin SLA")}</option></select></label>
                    <FilterSelect label={t("Status")} value={statusFilter} onChange={(value) => setStatusFilter(value as InboxWorkflowStatus | "")} options={Object.entries(inboxWorkflowStatusLabels).map(([value, label]) => ({ value, label: t(label) }))} />
                    {!separated && <FilterSelect label={t("Dostawca")} value={providerFilter} onChange={(value) => {
                      setProviderFilter(value as typeof providerFilter)
                      onProviderChange(value ? value as Channel : undefined)
                    }} options={[{ value: "slack", label: "Slack" }, { value: "teams", label: "Teams" }, { value: "telegram", label: "Telegram" }, { value: "email", label: "E-mail" }, { value: "whatsapp", label: "WhatsApp" }, { value: "discord", label: "Discord" }, { value: "teams_personal", label: "Teams Free" }]} />}
                    <FilterSelect label={t("Właściciel")} value={ownerFilter} onChange={setOwnerFilter} options={(filterOptions.data?.owners ?? []).map((item) => ({ value: item.id, label: item.name }))} />
                    <FilterSelect label={t("Klient")} value={customerFilter} onChange={setCustomerFilter} options={(filterOptions.data?.customers ?? []).map((item) => ({ value: item.id, label: item.name }))} />
                    <FilterSelect label={t("Kanał")} value={channelFilter} onChange={setChannelFilter} options={(filterOptions.data?.channels ?? []).map((item) => ({ value: item.id, label: item.name }))} />
                  </div>
                  <button type="button" disabled={markResolvedRead.isPending || (separated && !activeProvider)} onClick={() => { if (window.confirm(listQuery.provider ? t("Potwierdź oznaczenie wszystkich rozwiązanych spraw z platformy {{platform}} jako przeczytane.", { platform: providerLabel(listQuery.provider) }) : t("Potwierdź oznaczenie wszystkich rozwiązanych spraw jako przeczytane."))) markResolvedRead.mutate(listQuery.provider) }} className="usi-mi mt-1.5 !text-link">{t("Oznacz rozwiązane jako przeczytane")}</button>
                </div>
              )}
            </div>
          </div>

          {separated && activeProvider && <p data-quick-view-platform={activeProvider} className="usi-lbl -mb-1.5">{t("Widoki platformy {{platform}}", { platform: providerLabel(activeProvider) })}</p>}
          <div className="grid grid-cols-2 gap-1.5" role="group" aria-label={separated && activeProvider ? t("Szybkie filtry · {{platform}}", { platform: providerLabel(activeProvider) }) : t("Szybkie filtry")}>
            {quickViews.map(([view, label]) => (
              <QuickFilterButton key={view} label={t(label)} descriptionId={"quick-view-count-" + view} active={quickFilter === view} onClick={() => setQuickFilter(view)}>
                {t(label)} <span data-count data-count-tone={view === "sla" && counts?.sla ? "bad" : undefined} id={"quick-view-count-" + view} data-quick-view-count={view}>{counts?.[view] ?? "-"}</span>
              </QuickFilterButton>
            ))}
          </div>
        </div>

        <BulkCaseToolbar key={providerScope} inboxScope={providerScope} active={bulkMode} selected={selectionIds} references={new Map(records.map((item) => [item.id, item.reference]))} clear={() => setSelection({ scope, ids: [] })}>
          <div className="flex flex-wrap items-center gap-1.5 text-xs">
            <Button type="button" size="sm" variant="ghost" className="!text-link" disabled={matching.isPending || records.length > MAX_BULK_SELECTION} aria-describedby="bulk-selection-limit" onClick={() => setSelection({ scope, ids: records.map((item) => item.id) })}>
              {t("Zaznacz widoczne (")}{records.length})
            </Button>
            <Button type="button" size="sm" variant="ghost" className="!text-link" disabled={matching.isPending} aria-busy={matching.isPending} onClick={selectAllMatching}>
              {matching.isPending ? t("Wczytywanie…") : t("Zaznacz wszystkie pasujące (do 1000)")}
            </Button>
            {(records.length > MAX_BULK_SELECTION || selectionIds.length >= MAX_BULK_SELECTION) && <p id="bulk-selection-limit" role="status" className="w-full text-ink2">{t("Limit zaznaczenia: 1000 spraw. Usuń zaznaczenie lub zawęź filtry.")}</p>}
            {matching.isError && <p role="alert" className="text-destructive">{userError(matching.error)}</p>}
          </div>
        </BulkCaseToolbar>
        <div className="usi-scroll flex min-h-0 flex-1 flex-col gap-[7px] overflow-y-auto px-3 pb-3 pt-0.5" role="group" aria-label={t("Rozmowy")}>
          {casesQuery.isLoading ? (
            <CaseListSkeleton />
          ) : casesQuery.isError ? (
            <div role="alert" className="mt-10 px-5 text-center text-[13px] text-muted-foreground">{t("Nie udało się wczytać rozmów.")}</div>
          ) : presentations.length ? (
            presentations.map((item) => (
              <div key={item.id} className={cn("relative shrink-0 rounded-[var(--usi-r)]", bulkMode && "pl-7", selectionIds.includes(item.id) && "bg-soft")}>
              {bulkMode && <input type="checkbox" aria-label={t("Zaznacz {{value0}}", { value0: item.reference })} checked={selectionIds.includes(item.id)} disabled={matching.isPending || (!selectionIds.includes(item.id) && selectionIds.length >= MAX_BULK_SELECTION)} aria-describedby="bulk-selection-limit" onChange={(event) => { if (event.target.checked && selectionIds.length >= MAX_BULK_SELECTION) return; setSelection({ scope, ids: event.target.checked ? [...new Set([...selectionIds, item.id])] : selectionIds.filter((id) => id !== item.id) }) }} className="absolute left-1.5 top-5 size-4 accent-[var(--usi-ac)]" />}
              <CaseListItem
                item={item}
                selected={item.id === selectedId}
                currentUserId={currentUserId}
                insight={insights.get(item.id)}
                onSelect={(trigger) => selectCase(item, trigger)}
              /></div>
            ))
          ) : (
            <div className="mt-10 px-5 text-center text-[13px] text-muted-foreground">{t("Brak rozmów pasujących do filtrów.")}</div>
          )}
          {casesQuery.hasNextPage && <button type="button" onClick={() => casesQuery.fetchNextPage()} disabled={casesQuery.isFetchingNextPage} className="usi-btn usi-btn-g usi-btn-sm shrink-0 self-center !text-link">{t("Wczytaj więcej")}</button>}
        </div>
      </section>
      <ResizeGrip label={t("Zmień szerokość listy spraw")} panel={listPanel} direction={1} className="max-lg:!hidden" />

      {selectedPresentation ? <ConversationPanel
        key={selectedId}
        item={selectedPresentation}
        record={detailQuery.data}
        detailError={detailQuery.isError}
        messages={messages}
        messagesLoading={messagesQuery.isLoading}
        messagesError={messagesQuery.isError}
        hasOlderMessages={Boolean(messagesQuery.hasNextPage)}
        loadOlderMessages={() => messagesQuery.fetchNextPage()}
        activity={activityItems}
        workflow={workflow}
        onBack={returnToQueue}
        onRedirect={(caseId) => {
          setSelectedCaseId(caseId)
          onOpenCase(caseId)
        }}
        detailsOpen={detailsOpen}
        onToggleDetails={() => wideInbox ? setDesktopDetailsOpen(!desktopDetailsOpen) : setDrawerOpen(!drawerOpen)}
        detailsToggleRef={detailsToggleRef}
        conversationTitleRef={conversationTitleRef}
        className={cn("flex-1", mobileConversationOpen ? "flex" : "hidden md:flex")}
        shortcutsRef={conversationShortcuts}
        onResolved={() => openNextAfterResolve(selectedPresentation.id)}
      /> : <section className="hidden min-h-0 flex-1 items-center justify-center bg-background text-[13px] text-muted-foreground md:flex">{casesQuery.isError ? t("Nie udało się wczytać rozmowy.") : t("Wybierz rozmowę")}</section>}
      {selectedPresentation && (wideInbox ? desktopDetailsOpen && (<>
        <ResizeGrip label={t("Zmień szerokość szczegółów sprawy")} panel={detailsPanel} direction={-1} />
        <aside id="case-details" aria-label={t("Szczegóły sprawy")} style={{ width: detailsPanel.width }} className="usi-scroll min-h-0 min-w-0 shrink-0 overflow-y-auto border-l border-border bg-panel">
          <div className="flex items-center justify-between gap-3 px-4 pt-4">
            <h2 className="text-[15px] font-semibold">{t("Szczegóły sprawy")}</h2>
            <button type="button" className="usi-btn usi-btn-g usi-btn-i size-7 !text-muted-foreground" aria-label={t("Zwiń szczegóły")} onClick={() => {
              setDesktopDetailsOpen(false)
              detailsToggleRef.current?.focus()
            }}><PanelRight className="size-4" aria-hidden="true" /></button>
          </div>
          <CaseDetails item={selectedPresentation} record={detailQuery.data} activity={activity} items={activityItems} contactName={contactName} currentUserId={currentUserId} insight={selectedPresentation ? insights.get(selectedPresentation.id) : undefined} />
        </aside>
      </>) : (
        <Sheet open={drawerOpen} onOpenChange={setDrawerOpen}>
          <SheetContent id="case-details" className="w-full max-w-[320px] gap-0 overflow-y-auto border-border bg-panel sm:max-w-[320px]" finalFocus={detailsToggleRef}>
            <SheetTitle className="px-4 pt-5 text-[15px] font-semibold">{t("Szczegóły sprawy")}</SheetTitle>
            <CaseDetails item={selectedPresentation} record={detailQuery.data} activity={activity} items={activityItems} contactName={contactName} currentUserId={currentUserId} insight={selectedPresentation ? insights.get(selectedPresentation.id) : undefined} />
          </SheetContent>
        </Sheet>
      ))}
      <ShortcutCheatSheet open={cheatSheetOpen} onOpenChange={setCheatSheetOpen} />
    </main>
  )
}

function QuickFilterButton({ active, label, descriptionId, onClick, children }: { active: boolean; label: string; descriptionId: string; onClick: () => void; children: React.ReactNode }) {
  return (
    <button
      type="button"
      onClick={onClick}
      aria-pressed={active}
      aria-label={label}
      aria-describedby={descriptionId}
      className="usi-qf"
    >
      {children}
    </button>
  )
}

function CaseListSkeleton() {
  return (
    <div className="flex flex-col gap-[7px]" aria-hidden="true">
      {Array.from({ length: 6 }, (_, index) => (
        <div key={index} className="usi-card h-[98px] animate-pulse bg-surface2" />
      ))}
    </div>
  )
}

function FilterSelect({ label, value, onChange, options }: { label: string; value: string; onChange: (value: string) => void; options: Array<{ value: string; label: string }> }) {
  const t = useT()
  return <label className="grid grid-cols-[88px_1fr] items-center gap-2 text-xs text-muted-foreground"><span>{t(label)}</span><select aria-label={label} value={value} onChange={(event) => onChange(event.target.value)} className="h-8 min-w-0 rounded-md border border-line2 bg-[var(--usi-inp)] px-2 text-xs text-foreground"><option value="">{t("Wszystkie")}</option>{options.map((option) => <option key={option.value} value={option.value}>{option.label}</option>)}</select></label>
}
