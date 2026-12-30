"use client"

import { useEffect, useState, type FormEvent } from "react"
import Link from "next/link"
import { ArrowUpCircle, Building2, Check, Copy, ExternalLink, Loader2, MoreHorizontal, Plus, RefreshCw, RotateCcw, ShieldCheck, Trash2, TriangleAlert } from "lucide-react"
import { CodeDialog } from "@/components/design-system/code-dialog"
import { ConfirmDialog } from "@/components/design-system/confirm-dialog"
import { EmptyState, ErrorState } from "@/components/design-system/data-states"
import { notify } from "@/components/design-system/notify"
import { PageHeader } from "@/components/layout/page-header"
import { Button, buttonVariants } from "@/components/ui/button"
import { Dialog, DialogContent, DialogDescription, DialogFooter, DialogHeader, DialogTitle } from "@/components/ui/dialog"
import { DropdownMenu, DropdownMenuContent, DropdownMenuItem, DropdownMenuSeparator, DropdownMenuTrigger } from "@/components/ui/dropdown-menu"
import { Input } from "@/components/ui/input"
import {
  daysLeft, jobActive, jobErrorText, jobLabels, PLATFORM_OPERATOR, PLATFORM_OPERATOR_SETUP, stepLabels, suggestSlug, updateAvailable,
  type EnvironmentCommand, type EnvironmentInput, type EnvironmentJob, type PlatformEnvironment,
} from "@/lib/domain/platform"
import { formatUsd, usdToCents } from "@/lib/domain/ai"
import { locale } from "@/lib/i18n/catalog"
import { AiCost, AiLimitInput } from "@/components/settings/ai-limit"
import { formatDateTime } from "@/lib/format"
import { userError } from "@/lib/i18n/errors"
import { useLanguagePreference, useT } from "@/lib/i18n/provider"
import { useCompanyEntry, useCurrentUser, usePlatform, usePlatformActions } from "@/lib/services/queries"

type Action = EnvironmentCommand

const confirmations: Record<Action, { title: string; description: string; confirm: string; destructive?: boolean }> = {
  UPDATE: { title: "Zaktualizować {{name}}?", confirm: "Aktualizuj",
    description: "Najpierw powstanie kopia zapasowa. Nowa wersja uruchomi się w tle, a ruch przełączy się dopiero, gdy przejdzie sprawdzenie. Użytkownicy mogą cały czas pracować." },
  ROLLBACK: { title: "Wrócić do poprzedniej wersji w {{name}}?", confirm: "Wróć",
    description: "Wrócą poprzednie pliki aplikacji. Rozmowy i ustawienia zostaną takie, jakie są teraz. Użytkownicy mogą cały czas pracować." },
  STOP: { title: "Zatrzymać {{name}}?", confirm: "Zatrzymaj", destructive: true,
    description: "Użytkownicy tej firmy stracą dostęp do czasu ponownego uruchomienia. Dane zostają." },
  START: { title: "Uruchomić {{name}}?", confirm: "Uruchom", description: "Środowisko będzie dostępne za chwilę." },
  BACKUP: { title: "Zrobić kopię {{name}}?", confirm: "Zrób kopię", description: "Kopia zostanie zaszyfrowana i od razu próbnie odtworzona." },
}
const needsConfirmation = new Set<Action>(["UPDATE", "ROLLBACK", "STOP"])

/** DEC-PLATFORM-001: only the platform operator opens this page; the API enforces the same rule. */
export function EnvironmentsPage() {
  const t = useT()
  const permissions = useCurrentUser().data?.effectivePermissions ?? []
  if (permissions.includes(PLATFORM_OPERATOR)) return <Console />
  const setup = permissions.includes(PLATFORM_OPERATOR_SETUP)
  return (
    <>
      <PageHeader title={t("Środowiska")} />
      <main className="min-h-0 flex-1 overflow-y-auto bg-background p-3 md:p-7">
        <EmptyState icon={ShieldCheck}
          title={setup ? "Najpierw włącz logowanie dwuetapowe" : "Brak dostępu"}
          description={setup
            ? "To konto zarządza wszystkimi firmami, dlatego samo hasło nie wystarczy. Po włączeniu wróć tutaj."
            : "Tę stronę otwiera tylko właściciel usługi."}
          action={setup ? <Link href="/settings?tab=security" className={buttonVariants()}>{t("Włącz logowanie dwuetapowe")}</Link> : undefined} />
      </main>
    </>
  )
}

function Console() {
  const t = useT()
  const platform = usePlatform()
  const actions = usePlatformActions()
  const [creating, setCreating] = useState(false)
  const [asked, setAsked] = useState<{ action: Action; environment: PlatformEnvironment }>()
  const [sensitive, setSensitive] = useState<{ kind: "ARCHIVE" | "DELETE" | "ENTER"; environment: PlatformEnvironment }>()
  const [inviting, setInviting] = useState<PlatformEnvironment>()
  const [limiting, setLimiting] = useState<PlatformEnvironment>()
  const [opening, setOpening] = useState<PlatformEnvironment>()
  const [link, setLink] = useState<{ email: string; url: string }>()
  const [copied, setCopied] = useState(false)
  const overview = platform.data

  const run = async (action: Action, environment: PlatformEnvironment) => {
    try {
      await actions.command.mutateAsync({ id: environment.id, command: action })
      setAsked(undefined)
    } catch (error) {
      notify.error(t("Nie udało się zlecić operacji"), userError(error))
    }
  }
  const request = (action: Action, environment: PlatformEnvironment) => {
    if (needsConfirmation.has(action)) setAsked({ action, environment })
    else void run(action, environment)
  }
  const attempt = async (operation: Promise<unknown>, failure: string) => {
    try {
      await operation
      setSensitive(undefined)
      return true
    } catch (error) {
      notify.error(t(failure), userError(error))
      return false
    }
  }
  const showLink = async (environment: PlatformEnvironment, email: string) => {
    try {
      const url = await actions.takeLink.mutateAsync({ id: environment.id, email })
      setCopied(false)
      setLink({ email, url })
    } catch (error) {
      notify.error(t("Nie udało się pokazać linku"), userError(error))
    }
  }
  const copyLink = async () => {
    try {
      await navigator.clipboard.writeText(link?.url ?? "")
      setCopied(true)
    } catch {
      notify.error(t("Nie udało się skopiować. Zaznacz link i skopiuj go ręcznie."))
    }
  }

  return (
    <>
      <PageHeader title={t("Środowiska")} description={t("Osobny HDInbox dla każdej firmy: własna baza, własne konta, własna wersja")}
        actions={<div className="flex items-center gap-2">
          <Button variant="outline" size="sm" onClick={() => void platform.refetch()} disabled={platform.isFetching}>
            <RefreshCw className={platform.isFetching ? "animate-spin" : undefined} /><span className="hidden sm:inline">{t("Odśwież")}</span>
          </Button>
          <Button size="sm" onClick={() => setCreating(true)} disabled={!overview?.releases.length}><Plus /> {t("Dodaj środowisko")}</Button>
        </div>} />
      <main className="usi-scroll min-h-0 flex-1 overflow-y-auto bg-background">
        <div className="flex w-full flex-col gap-4 p-3 md:px-7 md:py-5">
          {platform.isPending ? <p role="status" className="text-[13px]">{t("Wczytywanie…")}</p>
            : platform.isError || !overview ? <ErrorState onRetry={() => void platform.refetch()} /> : (
              <>
                {!overview.agentOnline && (
                  <div role="alert" className="usi-alert usi-a-warn"><TriangleAlert aria-hidden="true" className="size-4" />
                    <div><b>{t("Program na serwerze nie odpowiada")}</b> {t("Środowiska działają dalej, ale zlecone operacje ruszą dopiero, gdy program wróci.")}</div></div>
                )}
                {overview.environments.length === 0
                  ? <EmptyState icon={Building2} title="Nie ma jeszcze żadnego środowiska" description="Dodaj pierwszą firmę. Instalacja trwa kilka minut." />
                  : <ul className="grid gap-3 xl:grid-cols-2">{overview.environments.map((environment) => environment.archivedAt
                    ? <ArchivedCard key={environment.id} environment={environment} busy={actions.pending}
                      onRestore={() => void attempt(actions.restore.mutateAsync(environment.id), "Nie udało się przywrócić firmy")}
                      onExtend={(months) => void attempt(actions.extend.mutateAsync({ id: environment.id, months }), "Nie udało się przedłużyć")}
                      onDelete={() => setSensitive({ kind: "DELETE", environment })} />
                    : (
                    <EnvironmentCard key={environment.id} environment={environment} releases={overview.releases} busy={actions.pending}
                      onAction={(action) => request(action, environment)} onArchive={() => setSensitive({ kind: "ARCHIVE", environment })} onInvite={() => setInviting(environment)} onLimit={() => setLimiting(environment)}
                      onEnter={() => setSensitive({ kind: "ENTER", environment })}
                      onSharedMail={() => void attempt(actions.sharedMail.mutateAsync({ id: environment.id, enabled: !environment.sharedMail }), "Nie udało się zmienić poczty firmy")}
                      onLink={(email) => void showLink(environment, email)} />
                  ))}</ul>}
              </>
            )}
        </div>
      </main>

      {creating && <CreateDialog pending={actions.create.isPending} onClose={() => setCreating(false)} onSubmit={async (input) => {
        try {
          await actions.create.mutateAsync(input)
          setCreating(false)
        } catch (error) {
          notify.error(t("Nie udało się dodać środowiska"), userError(error))
        }
      }} />}
      {inviting && <InviteDialog environment={inviting} pending={actions.inviteAdmin.isPending} onClose={() => setInviting(undefined)} onSubmit={async (admin) => {
        try {
          await actions.inviteAdmin.mutateAsync({ id: inviting.id, admin })
          setInviting(undefined)
        } catch (error) {
          notify.error(t("Nie udało się zaprosić administratora"), userError(error))
        }
      }} />}
      {limiting && <AiLimitDialog environment={limiting} pending={actions.aiLimit.isPending} onClose={() => setLimiting(undefined)} onSubmit={async (limitCents) => {
        try {
          await actions.aiLimit.mutateAsync({ id: limiting.id, limitCents })
          setLimiting(undefined)
          notify.success(t("Zapisano limit AI."))
        } catch (error) {
          notify.error(t("Nie udało się zapisać limitu AI."), userError(error))
        }
      }} />}
      {sensitive?.kind === "ENTER" && <CodeDialog title={t("Wejść do firmy {{name}}?", { name: sensitive.environment.name })}
        description={t("Otworzysz ją z pełnymi uprawnieniami administratora na 8 godzin. Wejście zapisze się w historii tej firmy.")}
        codeLabel={t("Twój kod z aplikacji")} confirmLabel={t("Wejdź do firmy")} confirmVariant="default" pending={actions.enter.isPending}
        onClose={() => setSensitive(undefined)} onConfirm={(code) => {
          const { environment } = sensitive
          void attempt(actions.enter.mutateAsync({ id: environment.id, code }), "Nie udało się wejść do firmy").then((ok) => ok && setOpening(environment))
        }} />}
      {opening && <EntryDialog environment={overview?.environments.find((item) => item.id === opening.id) ?? opening} onClose={() => setOpening(undefined)} />}
      {sensitive?.kind === "ARCHIVE" && <ArchiveDialog environment={sensitive.environment} pending={actions.archive.isPending} onClose={() => setSensitive(undefined)}
        onConfirm={(name, code) => void attempt(actions.archive.mutateAsync({ id: sensitive.environment.id, name, code }), "Nie udało się usunąć firmy")} />}
      {sensitive?.kind === "DELETE" && <DeleteDialog environment={sensitive.environment} mailReady={overview?.deletionCodeAvailable ?? false}
        pending={actions.deleteNow.isPending || actions.sendDeletionCode.isPending} onClose={() => setSensitive(undefined)}
        onSend={() => actions.sendDeletionCode.mutateAsync(sensitive.environment.id)}
        onConfirm={(code) => void attempt(actions.deleteNow.mutateAsync({ id: sensitive.environment.id, code }), "Nie udało się usunąć danych")} />}
      {asked && <ConfirmDialog open onOpenChange={(open) => !open && setAsked(undefined)}
        title={t(confirmations[asked.action].title, { name: asked.environment.name })} description={t(confirmations[asked.action].description)}
        confirmLabel={confirmations[asked.action].confirm} destructive={confirmations[asked.action].destructive}
        onConfirm={() => void run(asked.action, asked.environment)} />}
      <Dialog open={Boolean(link)} onOpenChange={(open) => !open && setLink(undefined)}>
        <DialogContent>
          <DialogHeader>
            <DialogTitle>{t("Link aktywacyjny")}</DialogTitle>
            <DialogDescription>{t("Widać go tylko teraz. Przekaż go bezpiecznie: kto go otworzy, ustawi hasło administratora {{email}}.", { email: link?.email ?? "" })}</DialogDescription>
          </DialogHeader>
          <div className="flex gap-2">
            <Input readOnly aria-label={t("Link aktywacyjny")} value={link?.url ?? ""} onFocus={(event) => event.currentTarget.select()} />
            <Button variant="outline" onClick={() => void copyLink()} aria-live="polite">{copied ? <><Check /> {t("Skopiowano")}</> : <><Copy /> {t("Kopiuj")}</>}</Button>
          </div>
          <DialogFooter><Button onClick={() => setLink(undefined)}>{t("Gotowe")}</Button></DialogFooter>
        </DialogContent>
      </Dialog>
    </>
  )
}

function stateChip(environment: PlatformEnvironment) {
  if (environment.state === "RUNNING") {
    return environment.healthy === false ? { label: "Nie odpowiada", tone: "usi-c-rk" } : { label: "Działa", tone: "usi-c-ok" }
  }
  if (environment.state === "CREATING") return { label: "Zakładane", tone: "usi-c-vi" }
  if (environment.state === "FAILED") return { label: "Instalacja przerwana", tone: "usi-c-rk" }
  return { label: "Zatrzymane", tone: "usi-c-pa" }
}

function EnvironmentCard({ environment, releases, busy, onAction, onArchive, onInvite, onLimit, onEnter, onSharedMail, onLink }: {
  environment: PlatformEnvironment
  releases: string[]
  busy: boolean
  onAction: (action: Action) => void
  onArchive: () => void
  onInvite: () => void
  onLimit: () => void
  onEnter: () => void
  onSharedMail: () => void
  onLink: (email: string) => void
}) {
  const t = useT()
  const money = locale(useLanguagePreference().selectedLanguage)
  const { job, state } = environment
  const running = state === "RUNNING"
  const working = jobActive(job)
  const blocked = busy || working
  const chip = stateChip(environment)
  const canUpdate = updateAvailable(environment, releases)
  return (
    <li className="usi-card grid min-w-0 content-start gap-3 p-4" data-environment={environment.slug}>
      <div className="flex items-start gap-2">
        <div className="min-w-0 flex-1">
          <h2 className="truncate text-[15px] font-semibold">{environment.name}</h2>
          {running
            ? <a className="inline-flex max-w-full items-center gap-1 text-[12.5px] text-muted-foreground underline-offset-2 hover:underline" href={environment.url} target="_blank" rel="noreferrer"><span className="truncate">{environment.url}</span><ExternalLink aria-hidden="true" className="size-3 shrink-0" /></a>
            : <p className="truncate text-[12.5px] text-muted-foreground">{environment.url}</p>}
        </div>
        <span className={`usi-chip ${chip.tone}`}>{t(chip.label)}</span>
        <DropdownMenu>
          <DropdownMenuTrigger render={<Button variant="ghost" size="icon-sm" aria-label={t("Akcje dla {{value0}}", { value0: environment.name })} />}><MoreHorizontal /></DropdownMenuTrigger>
          <DropdownMenuContent align="end" className="w-[250px] p-1.5">
            {running
              ? <>
                <DropdownMenuItem disabled={blocked} onClick={onEnter}>{t("Wejdź do firmy…")}</DropdownMenuItem>
                <DropdownMenuSeparator />
                <DropdownMenuItem disabled={blocked} onClick={() => onAction("BACKUP")}>{t("Zrób kopię teraz")}</DropdownMenuItem>
                <DropdownMenuItem disabled={blocked || !environment.previousRelease} onClick={() => onAction("ROLLBACK")}>{t("Wróć do poprzedniej wersji")}</DropdownMenuItem>
                <DropdownMenuSeparator />
                <DropdownMenuItem variant="destructive" disabled={blocked} onClick={() => onAction("STOP")}>{t("Zatrzymaj")}</DropdownMenuItem>
              </>
              : <>
                <DropdownMenuItem disabled={blocked || state === "CREATING"} onClick={() => onAction("START")}>{state === "FAILED" ? t("Ponów instalację") : t("Uruchom")}</DropdownMenuItem>
              </>}
            <DropdownMenuItem disabled={busy} onClick={onLimit}>{t("Limit AI…")}</DropdownMenuItem>
            <DropdownMenuItem disabled={busy} onClick={onSharedMail}>{environment.sharedMail ? t("Wyłącz pocztę HDInbox") : t("Włącz pocztę HDInbox")}</DropdownMenuItem>
            <DropdownMenuItem variant="destructive" disabled={blocked || state === "CREATING"} onClick={onArchive}>{t("Usuń firmę…")}</DropdownMenuItem>
          </DropdownMenuContent>
        </DropdownMenu>
      </div>

      <JobStatus job={job} />

      <dl className="grid grid-cols-2 gap-x-4 gap-y-1.5 text-[13px] sm:grid-cols-4">
        <Fact label={t("Wersja")} value={environment.release ?? "-"} />
        <Fact label={t("Aktywne konta")} value={environment.activeUsers ?? "-"} />
        <Fact label={t("Połączone usługi")} value={environment.connectedProviders ?? "-"} />
        <Fact label={t("Ostatnia kopia")} value={environment.lastBackupAt ? formatDateTime(environment.lastBackupAt) : t("brak")} />
        {environment.sharedMail !== undefined && <Fact label={t("Poczta HDInbox")} value={environment.sharedMail ? t("włączona") : t("wyłączona")} />}
        {environment.aiLimitCents !== undefined && <Fact label={t("AI w tym miesiącu")} value={t("{{used}} z {{limit}}", {
          used: environment.aiCostMicroUsd === undefined ? "-" : formatUsd(environment.aiCostMicroUsd, money), limit: formatUsd(environment.aiLimitCents * 10_000, money) })} />}
      </dl>

      {canUpdate && (
        <div className="flex flex-wrap items-center gap-2 rounded-lg border p-2.5 text-[13px]">
          <span className="min-w-0 flex-1">{t("Dostępna nowa wersja {{version}}", { version: releases[0] })}</span>
          <Button size="sm" disabled={blocked} onClick={() => onAction("UPDATE")}><ArrowUpCircle /> {t("Aktualizuj")}</Button>
        </div>
      )}

      <section aria-label={t("Administratorzy")} className="grid gap-1.5 border-t pt-3">
        <div className="flex items-center gap-2"><h3 className="flex-1 text-[13px] font-medium">{t("Administratorzy")}</h3>
          <Button variant="outline" size="sm" disabled={busy || !running} onClick={onInvite}><Plus /> {t("Dodaj")}</Button></div>
        <ul className="grid gap-1.5">{environment.admins.map((admin) => (
          <li key={admin.email} className="flex flex-wrap items-center gap-2 text-[13px]">
            <span className="min-w-0 flex-1 truncate">{admin.fullName} <span className="text-muted-foreground">{admin.email}</span></span>
            {admin.linkReady
              ? <Button size="sm" variant="outline" disabled={busy} onClick={() => onLink(admin.email)}>{t("Pokaż link")}</Button>
              : <span className="text-xs text-muted-foreground">{admin.invitedAt ? t("link już pokazany albo wygasł") : t("zaproszenie w przygotowaniu")}</span>}
          </li>
        ))}</ul>
      </section>
    </li>
  )
}

function JobStatus({ job }: { job?: EnvironmentJob }) {
  const t = useT()
  return (
    <>
      {job && jobActive(job) && (
        <p role="status" className="usi-alert usi-a-info text-[13px]"><Loader2 aria-hidden="true" className="size-4 animate-spin" />
          <span>{t(jobLabels[job.kind] ?? "Operacja w toku")}{job.status === "QUEUED" ? `: ${t("czeka w kolejce")}` : job.step ? `: ${t(stepLabels[job.step] ?? "w toku")}` : ""}</span></p>
      )}
      {job?.status === "FAILED" && (
        <p role="alert" className="usi-alert usi-a-warn text-[13px]"><TriangleAlert aria-hidden="true" className="size-4" />
          <span><b>{t(jobLabels[job.kind] ?? "Operacja w toku")}</b> {t(jobErrorText(job.errorCode))}</span></p>
      )}
    </>
  )
}

/** DEC-COMPANY-DELETION-001: a removed company, restorable until its data is deleted. */
function ArchivedCard({ environment, busy, onRestore, onExtend, onDelete }: {
  environment: PlatformEnvironment
  busy: boolean
  onRestore: () => void
  onExtend: (months: number) => void
  onDelete: () => void
}) {
  const t = useT()
  const [now] = useState(() => Date.now())
  const deleting = environment.job?.kind === "DELETE" && jobActive(environment.job)
  const blocked = busy || jobActive(environment.job)
  const days = environment.deleteAt ? daysLeft(environment.deleteAt, now) : 0
  return (
    <li className="usi-card grid min-w-0 content-start gap-3 border-dashed p-4" data-environment={environment.slug} data-archived>
      <div className="flex items-start gap-2">
        <div className="min-w-0 flex-1">
          <h2 className="truncate text-[15px] font-semibold text-muted-foreground">{environment.name}</h2>
          <p className="truncate text-[12.5px] text-muted-foreground">{environment.url}</p>
        </div>
        <span className="usi-chip usi-c-pa">{t("Zarchiwizowana")}</span>
      </div>
      <JobStatus job={environment.job} />
      {!deleting && environment.deleteAt && (
        <p className="usi-alert usi-a-warn text-[13px]"><Trash2 aria-hidden="true" className="size-4" />
          <span><b>{days <= 1 ? t("Dane zostaną usunięte w ciągu 1 dnia.") : t("Dane zostaną usunięte za {{days}} dni.", { days })}</b> {t("Termin: {{date}}. Do tego czasu firmę można w całości przywrócić.", { date: formatDateTime(environment.deleteAt) })}</span></p>
      )}
      <div className="flex flex-wrap items-center gap-2">
        <Button size="sm" disabled={blocked} onClick={onRestore}><RotateCcw /> {t("Przywróć")}</Button>
        <DropdownMenu>
          <DropdownMenuTrigger render={<Button size="sm" variant="outline" disabled={blocked} />}>{t("Przedłuż")}</DropdownMenuTrigger>
          <DropdownMenuContent className="p-1.5">
            {[1, 2, 3, 6, 12].map((months) => <DropdownMenuItem key={months} onClick={() => onExtend(months)}>{t("o {{months}} mies.", { months })}</DropdownMenuItem>)}
          </DropdownMenuContent>
        </DropdownMenu>
        <Button size="sm" variant="ghost" className="text-destructive" disabled={blocked} onClick={onDelete}>{t("Usuń teraz…")}</Button>
      </div>
    </li>
  )
}

function ArchiveDialog({ environment, pending, onClose, onConfirm }: {
  environment: PlatformEnvironment
  pending: boolean
  onClose: () => void
  onConfirm: (name: string, code: string) => void
}) {
  const t = useT()
  const [name, setName] = useState("")
  return (
    <CodeDialog title={t("Usunąć firmę {{name}}?", { name: environment.name })}
      description={t("Wszyscy w tej firmie od razu stracą dostęp. Dane zostaną jeszcze 30 dni i przez ten czas można ją przywrócić. Potem zostaną usunięte na zawsze.")}
      codeLabel={t("Twój kod z aplikacji")} confirmLabel={t("Usuń firmę")} pending={pending} ready={name.trim() === environment.name}
      onClose={onClose} onConfirm={(code) => onConfirm(name.trim(), code)}>
      <label className="grid gap-1.5 text-[13px]"><span className="font-medium">{t("Wpisz nazwę firmy: {{name}}", { name: environment.name })}</span>
        <Input value={name} onChange={(event) => setName(event.target.value)} autoComplete="off" /></label>
    </CodeDialog>
  )
}

/** In the first 30 days a code sent by e-mail is needed; the address is deliberately not shown. */
function DeleteDialog({ environment, mailReady, pending, onClose, onSend, onConfirm }: {
  environment: PlatformEnvironment
  mailReady: boolean
  pending: boolean
  onClose: () => void
  onSend: () => Promise<string>
  onConfirm: (code: string) => void
}) {
  const t = useT()
  const [expiresAt, setExpiresAt] = useState<number>()
  const [now, setNow] = useState(() => Date.now())
  useEffect(() => {
    if (!expiresAt) return
    const timer = window.setInterval(() => setNow(Date.now()), 1_000)
    return () => window.clearInterval(timer)
  }, [expiresAt])
  const title = t("Usunąć dane firmy {{name}} na zawsze?", { name: environment.name })
  const warning = t("Znikną rozmowy, pliki, konta i kopie zapasowe. Tego nie da się cofnąć.")
  if (!environment.deletionNeedsEmailCode) {
    return <CodeDialog title={title} description={warning} codeLabel={t("Twój kod z aplikacji")} confirmLabel={t("Usuń na zawsze")} pending={pending} onClose={onClose} onConfirm={onConfirm} />
  }
  const send = async () => {
    try {
      const expires = Date.parse(await onSend())
      setNow(Date.now())
      setExpiresAt(expires)
    } catch (error) {
      notify.error(t("Nie udało się wysłać kodu"), userError(error))
    }
  }
  if (!expiresAt) {
    return (
      <Dialog open onOpenChange={(open) => !open && onClose()}>
        <DialogContent>
          <DialogHeader><DialogTitle>{title}</DialogTitle><DialogDescription>{warning}</DialogDescription></DialogHeader>
          <p className="text-[13px]">{mailReady ? t("Od usunięcia firmy nie minęło 30 dni, dlatego potrzebne jest potwierdzenie z maila. Wyślemy 6 cyfr, ważnych 5 minut.")
            : t("Od usunięcia firmy nie minęło 30 dni, dlatego potrzebne jest potwierdzenie z maila. Najpierw ustaw pocztę: Ustawienia → Poczta Superadmina.")}</p>
          <DialogFooter>
            <Button variant="outline" onClick={onClose}>{t("Anuluj")}</Button>
            <Button disabled={!mailReady || pending} onClick={() => void send()}>{t("Wyślij kod")}</Button>
          </DialogFooter>
        </DialogContent>
      </Dialog>
    )
  }
  const seconds = Math.max(0, Math.ceil((expiresAt - now) / 1_000))
  return (
    <CodeDialog title={title} description={warning} codeLabel={t("6 cyfr z maila")} confirmLabel={t("Usuń na zawsze")} pending={pending} ready={seconds > 0}
      onClose={onClose} onConfirm={onConfirm}
      footer={seconds <= 240 && <Button type="button" variant="ghost" disabled={pending} onClick={() => void send()}>{t("Wyślij nowy kod")}</Button>}>
      <p role="status" className="usi-alert usi-a-info text-[13px]">{seconds > 0
        ? t("Potwierdzenie usunięcia zostało wysłane na maila. Kod jest ważny jeszcze {{time}}.", { time: `${Math.floor(seconds / 60)}:${String(seconds % 60).padStart(2, "0")}` })
        : t("Kod wygasł. Wyślij nowy.")}</p>
    </CodeDialog>
  )
}

function Fact({ label, value }: { label: string; value: string | number }) {
  return <div className="min-w-0"><dt className="text-xs text-muted-foreground">{label}</dt><dd className="truncate font-medium" title={String(value)}>{value}</dd></div>
}

function CreateDialog({ pending, onClose, onSubmit }: { pending: boolean; onClose: () => void; onSubmit: (input: EnvironmentInput) => Promise<void> }) {
  const t = useT()
  const [name, setName] = useState("")
  const [slug, setSlug] = useState<string>()
  const [adminName, setAdminName] = useState("")
  const [adminEmail, setAdminEmail] = useState("")
  const address = slug ?? suggestSlug(name)
  const submit = (event: FormEvent) => {
    event.preventDefault()
    void onSubmit({ name: name.trim(), slug: address, adminEmail: adminEmail.trim(), adminName: adminName.trim() })
  }
  return (
    <Dialog open onOpenChange={(open) => !open && onClose()}>
      <DialogContent>
        <form className="grid gap-4" onSubmit={submit}>
          <DialogHeader>
            <DialogTitle>{t("Nowe środowisko")}</DialogTitle>
            <DialogDescription>{t("Powstanie osobny HDInbox z własną bazą i hasłami. Zajmie to kilka minut; możesz zamknąć tę stronę.")}</DialogDescription>
          </DialogHeader>
          <LabelledInput label={t("Nazwa firmy")} value={name} onChange={setName} maxLength={120} />
          <LabelledInput label={t("Adres")} hint={t("3-31 znaków: małe litery, cyfry i myślniki. Później nie można go zmienić.")} value={address} onChange={setSlug} maxLength={31} pattern="[a-z][a-z0-9\-]{1,29}[a-z0-9]" />
          <LabelledInput label={t("Imię i nazwisko administratora")} value={adminName} onChange={setAdminName} maxLength={200} />
          <LabelledInput label={t("E-mail administratora")} type="email" value={adminEmail} onChange={setAdminEmail} maxLength={320} />
          <DialogFooter><Button type="button" variant="outline" onClick={onClose}>{t("Anuluj")}</Button><Button type="submit" disabled={pending}>{t("Utwórz")}</Button></DialogFooter>
        </form>
      </DialogContent>
    </Dialog>
  )
}

function InviteDialog({ environment, pending, onClose, onSubmit }: {
  environment: PlatformEnvironment
  pending: boolean
  onClose: () => void
  onSubmit: (admin: { email: string; fullName: string }) => Promise<void>
}) {
  const t = useT()
  const [fullName, setFullName] = useState("")
  const [email, setEmail] = useState("")
  return (
    <Dialog open onOpenChange={(open) => !open && onClose()}>
      <DialogContent>
        <form className="grid gap-4" onSubmit={(event) => { event.preventDefault(); void onSubmit({ email: email.trim(), fullName: fullName.trim() }) }}>
          <DialogHeader>
            <DialogTitle>{t("Dodaj administratora")}</DialogTitle>
            <DialogDescription>{t("Dostanie pełne uprawnienia tylko w środowisku {{name}}. Po chwili pojawi się link do ustawienia hasła.", { name: environment.name })}</DialogDescription>
          </DialogHeader>
          <LabelledInput label={t("Imię i nazwisko administratora")} value={fullName} onChange={setFullName} maxLength={200} />
          <LabelledInput label={t("E-mail administratora")} type="email" value={email} onChange={setEmail} maxLength={320} />
          <DialogFooter><Button type="button" variant="outline" onClick={onClose}>{t("Anuluj")}</Button><Button type="submit" disabled={pending}>{t("Zaproś")}</Button></DialogFooter>
        </form>
      </DialogContent>
    </Dialog>
  )
}

/** The link opens in a new tab by the person's own click, because browsers block windows opened later by a page. */
function EntryDialog({ environment, onClose }: { environment: PlatformEnvironment; onClose: () => void }) {
  const t = useT()
  const entry = useCompanyEntry(environment.id)
  return (
    <Dialog open onOpenChange={(open) => !open && onClose()}>
      <DialogContent>
        <DialogHeader>
          <DialogTitle>{t("Wejście do firmy {{name}}", { name: environment.name })}</DialogTitle>
          <DialogDescription>{t("Link działa raz, przez 2 minuty.")}</DialogDescription>
        </DialogHeader>
        {entry.isError
          ? <p role="alert" className="text-[13px] text-destructive">{environment.job?.kind === "ENTER" && environment.job.status === "FAILED" ? t(jobErrorText(environment.job.errorCode)) : userError(entry.error)}</p>
          : !entry.data && <p role="status" className="flex items-center gap-2 text-[13px]"><Loader2 aria-hidden="true" className="size-4 animate-spin" /> {t("Przygotowuję wejście. To zwykle trwa kilka sekund.")}</p>}
        <DialogFooter>
          <Button variant="outline" onClick={onClose}>{t("Zamknij")}</Button>
          {entry.data && <a className={buttonVariants()} href={entry.data} target="_blank" rel="noreferrer" onClick={onClose}><ExternalLink aria-hidden="true" /> {t("Otwórz firmę")}</a>}
        </DialogFooter>
      </DialogContent>
    </Dialog>
  )
}

/** DEC-AI-LIMIT-001: the company's administrator sees this limit but cannot change it. */
function AiLimitDialog({ environment, pending, onClose, onSubmit }: {
  environment: PlatformEnvironment
  pending: boolean
  onClose: () => void
  onSubmit: (limitCents: number) => Promise<void>
}) {
  const t = useT()
  const current = environment.aiLimitCents ?? 0
  const [value, setValue] = useState(String(current / 100))
  const cents = usdToCents(value)
  return (
    <Dialog open onOpenChange={(open) => !open && onClose()}>
      <DialogContent>
        <form className="grid gap-4" onSubmit={(event) => { event.preventDefault(); if (cents !== undefined) void onSubmit(cents) }}>
          <DialogHeader>
            <DialogTitle>{t("Limit AI: {{name}}", { name: environment.name })}</DialogTitle>
            <DialogDescription>{t("Limit dotyczy tylko tej firmy i zacznie działać w ciągu minuty.")}</DialogDescription>
          </DialogHeader>
          {environment.aiCostMicroUsd !== undefined && <AiCost limitCents={current} costMicroUsd={environment.aiCostMicroUsd} />}
          <AiLimitInput value={value} onChange={setValue} />
          <DialogFooter><Button type="button" variant="outline" onClick={onClose}>{t("Anuluj")}</Button><Button type="submit" disabled={pending || cents === undefined}>{t("Zapisz limit")}</Button></DialogFooter>
        </form>
      </DialogContent>
    </Dialog>
  )
}

function LabelledInput({ label, hint, value, onChange, ...input }: {
  label: string; hint?: string; value: string; onChange: (value: string) => void; maxLength: number; type?: string; pattern?: string
}) {
  return <label className="grid gap-1.5 text-[13px]"><span className="font-medium">{label}</span>
    <Input required value={value} onChange={(event) => onChange(event.target.value)} {...input} />
    {hint && <span className="text-xs text-muted-foreground">{hint}</span>}</label>
}
