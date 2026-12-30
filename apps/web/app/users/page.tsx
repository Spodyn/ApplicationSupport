"use client"

import { userError } from "@/lib/i18n/errors"
import { useT } from "@/lib/i18n/provider"
import { useCallback, useMemo, useState, type CSSProperties, type FormEvent, type ReactNode } from "react"
import {
  Check,
  Copy,
  Inbox,
  KeyRound,
  Mail,
  MoreHorizontal,
  Plus,
  RefreshCw,
  Power,
  Settings2,
  ShieldCheck,
  Unplug,
  Users,
  X,
  type LucideIcon,
} from "lucide-react"
import { PageHeader } from "@/components/layout/page-header"
import { Button } from "@/components/ui/button"
import { Input } from "@/components/ui/input"
import { Label } from "@/components/ui/label"
import { Switch } from "@/components/ui/switch"
import {
  Select,
  SelectContent,
  SelectItem,
  SelectTrigger,
  SelectValue,
} from "@/components/ui/select"
import {
  Dialog,
  DialogClose,
  DialogContent,
  DialogDescription,
  DialogFooter,
  DialogHeader,
  DialogTitle,
} from "@/components/ui/dialog"
import {
  DropdownMenu,
  DropdownMenuContent,
  DropdownMenuItem,
  DropdownMenuSeparator,
  DropdownMenuTrigger,
} from "@/components/ui/dropdown-menu"
import { DataTable, type DataTableColumn } from "@/components/design-system/data-table"
import {
  ALL_VALUE,
  FilterSelect,
  SearchFilter,
} from "@/components/design-system/filter-bar"
import { CodeDialog, CodeInput } from "@/components/design-system/code-dialog"
import { ConfirmDialog } from "@/components/design-system/confirm-dialog"
import { EmptyState, ErrorState } from "@/components/design-system/data-states"
import { InitialsAvatar } from "@/components/design-system/initials-avatar"
import { userPresenceLabels } from "@/lib/domain/labels"
import { notify } from "@/components/design-system/notify"
import {
  administrationPermissionLabels,
  administrationRoleDescriptions,
  administrationRoleLabels,
  administrationRoles,
  customRolePermissions,
  hasAdministrationPermission,
  isAdministratorRole,
} from "@/lib/domain/administration"
import type {
  AdministrationPermission,
  AdministrationRole,
  AdministrationUser,
  AdministrationUserInput,
} from "@/lib/domain/administration"
import { formatDateTime } from "@/lib/format"
import { locale } from "@/lib/i18n/catalog"
import {
  useAdministrationUserActions,
  useAdministrationUsers,
  useCurrentAdministrationUser,
  useCurrentUser,
  useTwoFactor,
  useTwoFactorActions,
} from "@/lib/services/queries"

const emptyForm: AdministrationUserInput = {
  fullName: "",
  email: "",
  role: "USER",
  active: true,
  validFrom: new Date().toISOString().slice(0, 10),
  validUntil: undefined,
  permissions: [],
}

export default function UsersRoute() {
  const t = useT()
  const [search, setSearch] = useState("")
  const [role, setRole] = useState(ALL_VALUE)
  const [active, setActive] = useState(ALL_VALUE)
  const [editedUser, setEditedUser] = useState<AdministrationUser | null>(null)
  const [dialogOpen, setDialogOpen] = useState(false)
  const [deactivatedUser, setDeactivatedUser] = useState<AdministrationUser | null>(null)
  const [twoFactorUser, setTwoFactorUser] = useState<AdministrationUser | null>(null)
  const twoFactor = useTwoFactorActions()
  const ownTwoFactor = useTwoFactor().data?.enabled ?? false
  const [deletedUser, setDeletedUser] = useState<AdministrationUser | null>(null)
  const [credentialResult, setCredentialResult] = useState<{
    kind: "invitation" | "reset"
    user: AdministrationUser
    token: string
    expiresAt: string
    emailQueued?: boolean
  } | null>(null)
  const [linkCopied, setLinkCopied] = useState(false)

  const query = useMemo(
    () => ({
      search: search || undefined,
      role: role === ALL_VALUE ? undefined : (role as AdministrationRole),
      active: active === ALL_VALUE ? undefined : active === "active",
    }),
    [active, role, search],
  )
  const usersQuery = useAdministrationUsers(query)
  const currentAdministrationUserQuery = useCurrentAdministrationUser()
  const actions = useAdministrationUserActions()
  const currentUserId = useCurrentUser().data?.id
  const users = usersQuery.data ?? []
  const superadmin = currentAdministrationUserQuery.data?.role === "SUPERADMIN"
  const canManageUsers = actions.supported && hasAdministrationPermission(
    currentAdministrationUserQuery.data,
    "manage_users",
  )

  const issueCredential = useCallback(async (
    user: AdministrationUser,
    kind: "invitation" | "reset",
  ) => {
    try {
      const result = kind === "invitation"
        ? await actions.issueInvitation.mutateAsync(user.id)
        : await actions.issuePasswordReset.mutateAsync(user.id)
      setLinkCopied(false)
      setCredentialResult({ kind, user, ...result })
    } catch (error) {
      notify.error(t("Nie udało się wygenerować bezpiecznego linku"), getErrorMessage(error))
    }
  }, [actions.issueInvitation, actions.issuePasswordReset, t])

  const activate = useCallback(async (user: AdministrationUser) => {
    try {
      await actions.save.mutateAsync({ id: user.id, input: {
        fullName: user.fullName, email: user.email, role: user.role, active: true,
        validFrom: user.validFrom, validUntil: user.validUntil, permissions: [...user.permissions],
      } })
      notify.success(t("Użytkownik został aktywowany"), user.fullName)
    } catch (error) {
      notify.error(t("Nie udało się aktywować użytkownika"), getErrorMessage(error))
    }
  }, [actions.save, t])

  // The person opens one address; the token sits after "#", which browsers never send to a server.
  const oneTimeLink = credentialResult
    ? [window.location.origin, "/activate#", credentialResult.kind, "=", credentialResult.token].join("") : ""

  const copyLink = async () => {
    if (!credentialResult) return
    try {
      await navigator.clipboard.writeText(oneTimeLink)
      setLinkCopied(true)
    } catch {
      notify.error(t("Nie udało się skopiować linku"), t("Zaznacz link i skopiuj go ręcznie."))
    }
  }

  const openCreate = () => {
    setEditedUser(null)
    setDialogOpen(true)
  }
  const openEdit = (user: AdministrationUser) => {
    setEditedUser(user)
    setDialogOpen(true)
  }

  const columns = useMemo<DataTableColumn<AdministrationUser>[]>(
    () => [
      {
        id: "user",
        header: t("Użytkownik"),
        className: "min-w-64",
        cell: (user) => (
          <div className="flex items-center gap-[11px]">
            <InitialsAvatar name={user.fullName} src={user.pictureUrl} seed={user.id} size={34} tone={user.id === currentUserId ? "me" : "color"}
              presence={user.presence} presenceLabel={t("Obecność: {{value0}}", { value0: t(userPresenceLabels[user.presence]) })}
              style={{ "--usi-pres-border": "var(--usi-card)" } as CSSProperties} />
            <div className="min-w-0">
              <p className="truncate font-semibold">{user.fullName}{user.id === currentUserId && <span className="text-xs font-normal text-muted-foreground"> · {t("to Ty")}</span>}</p>
              <p className="truncate text-[12.5px] text-muted-foreground">{user.jobTitle ? `${user.email} · ${user.jobTitle}` : user.email}</p>
            </div>
          </div>
        ),
      },
      {
        id: "role",
        header: t("Rola"),
        cell: (user) => (
          <span className={isAdministratorRole(user.role) ? "usi-chip usi-c-vi" : "usi-chip usi-c-pa"}>
            {isAdministratorRole(user.role) && <ShieldCheck aria-hidden="true" className="size-[13px]" strokeWidth={2} />}
            {t(administrationRoleLabels[user.role])}
          </span>
        ),
      },
      {
        id: "active",
        header: t("Status"),
        cell: (user) => (
          <span className={user.active ? "usi-chip usi-c-ok" : "usi-chip usi-c-pa"}>
            {user.active ? t("Aktywny") : t("Nieaktywny")}
          </span>
        ),
      },
      {
        id: "validity",
        header: t("Okres ważności"),
        className: "min-w-40",
        cell: (user) => (
          <div>
            <p>{user.validFrom ? t("od {{date}}", { date: shortDate(user.validFrom) }) : t("bez daty początkowej")}</p>
            <p className="text-xs text-muted-foreground">
              {user.validUntil ? t("do {{date}}", { date: shortDate(user.validUntil) }) : t("bezterminowo")}
            </p>
          </div>
        ),
      },
      {
        id: "cases",
        header: t("Aktywne case’y"),
        align: "end",
        cell: (user) => <span className="usi-mono-p font-semibold tabular-nums">{user.activeAssignedCases}</span>,
      },
      {
        id: "login",
        header: t("Ostatnie logowanie"),
        className: "min-w-40 text-muted-foreground usi-mono-p",
        cell: (user) => user.lastLoginAt ? formatDateTime(user.lastLoginAt) : t("Jeszcze nigdy"),
      },
      {
        id: "actions",
        header: t("Akcje"),
        align: "end",
        cell: (user) => user.role === "SUPERADMIN" && !superadmin ? <span className="text-xs text-muted-foreground">{t("tylko superadmin")}</span> : (
          <DropdownMenu>
            <DropdownMenuTrigger
              render={<Button variant="ghost" size="icon-sm" className="text-muted-foreground aria-expanded:border-line2 aria-expanded:bg-card" aria-label={t("Akcje dla {{value0}}", { value0: user.fullName })} />}
            >
              <MoreHorizontal />
            </DropdownMenuTrigger>
            <DropdownMenuContent align="end" className="w-[230px] p-1.5">
              <DropdownMenuItem disabled={!canManageUsers} onClick={() => openEdit(user)}>
                <Settings2 /> {t("Edytuj")} </DropdownMenuItem>
              <DropdownMenuItem
                disabled={!canManageUsers}
                onClick={() => void issueCredential(user, "invitation")}
              >
                <Mail /> {t("Wygeneruj zaproszenie")} </DropdownMenuItem>
              <DropdownMenuItem
                disabled={!canManageUsers}
                onClick={() => void issueCredential(user, "reset")}
              >
                <KeyRound /> {t("Resetuj hasło")} </DropdownMenuItem>
              <DropdownMenuItem
                disabled={!canManageUsers}
                onClick={() => setTwoFactorUser(user)}
              >
                <ShieldCheck /> {t("Wyłącz drugi krok logowania")} </DropdownMenuItem>
              <DropdownMenuSeparator />
              {user.active ? <DropdownMenuItem
                disabled={!canManageUsers}
                onClick={() => setDeactivatedUser(user)}
              >
                <Unplug /> {t("Dezaktywuj")} </DropdownMenuItem>
                : <DropdownMenuItem
                  disabled={!canManageUsers || actions.save.isPending}
                  onClick={() => void activate(user)}
                >
                  <Power /> {t("Aktywuj")} </DropdownMenuItem>}
              <DropdownMenuItem
                variant="destructive"
                disabled={!canManageUsers || user.id === currentAdministrationUserQuery.data?.id}
                onClick={() => setDeletedUser(user)}
              >
                <X /> {t("Usuń użytkownika")} </DropdownMenuItem>
            </DropdownMenuContent>
          </DropdownMenu>
        ),
      },
    ],
    [actions.save.isPending, activate, canManageUsers, currentAdministrationUserQuery.data?.id, currentUserId, issueCredential, superadmin, t],
  )

  const activeCount = users.filter((user) => user.active).length
  const adminCount = users.filter((user) => isAdministratorRole(user.role)).length
  const assignedCount = users.reduce((sum, user) => sum + user.activeAssignedCases, 0)

  const resetFilters = () => {
    setSearch("")
    setRole(ALL_VALUE)
    setActive(ALL_VALUE)
  }

  const deactivate = async () => {
    if (!deactivatedUser) return
    try {
      await actions.deactivate.mutateAsync(deactivatedUser.id)
      notify.success(t("Użytkownik został dezaktywowany"), deactivatedUser.fullName)
      setDeactivatedUser(null)
    } catch (error) {
      notify.error(t("Nie udało się dezaktywować użytkownika"), getErrorMessage(error))
    }
  }

  const resetTwoFactor = async (code: string) => {
    if (!twoFactorUser) return
    try {
      await twoFactor.reset.mutateAsync({ userId: twoFactorUser.id, code: code || undefined })
      notify.success(t("Logowanie dwuetapowe jest wyłączone."), twoFactorUser.fullName)
      setTwoFactorUser(null)
    } catch (error) {
      notify.error(t("Nie udało się wyłączyć drugiego kroku logowania"), getErrorMessage(error))
    }
  }

  const deleteUser = async () => {
    if (!deletedUser) return
    try {
      await actions.delete.mutateAsync(deletedUser.id)
      notify.success(t("Użytkownik został usunięty"), deletedUser.fullName)
      setDeletedUser(null)
    } catch (error) {
      notify.error(t("Nie udało się usunąć użytkownika"), getErrorMessage(error))
    }
  }

  return (
    <>
      <PageHeader
        title={t("Użytkownicy")}
        description={t("Konta i uprawnienia zespołu wsparcia")}
        actions={
          <div className="flex items-center gap-2">
            <Button
              variant="outline"
              size="sm"
              onClick={() => void usersQuery.refetch()}
              disabled={usersQuery.isFetching}
            >
              <RefreshCw className={usersQuery.isFetching ? "animate-spin" : undefined} />
              <span className="hidden sm:inline">{t("Odśwież")}</span>
            </Button>
            <Button size="sm" onClick={openCreate} disabled={!canManageUsers}>
              <Plus /> {t("Dodaj użytkownika")} </Button>
          </div>
        }
      />

      <main className="usi-scroll min-h-0 flex-1 overflow-y-auto bg-background">
        <div className="flex w-full flex-col gap-4 p-3 md:px-7 md:py-5">
          <section className="grid gap-3 sm:grid-cols-3" aria-label={t("Podsumowanie użytkowników")}>
            <Metric icon={Users} label={t("Aktywne konta")} value={activeCount} />
            <Metric icon={ShieldCheck} label={t("Administratorzy")} value={adminCount} />
            <Metric icon={Inbox} label={t("Przypisane aktywne case’y")} value={assignedCount} />
          </section>

          <div className="usi-card overflow-hidden">
            <div className="flex flex-wrap items-center gap-2 border-b border-border px-3.5 py-3">
              <SearchFilter value={search} onChange={setSearch} placeholder={t("Szukaj po nazwie lub e-mailu…")} className="sm:w-80" />
              <FilterSelect
                value={role}
                onChange={setRole}
                placeholder={t("Rola")}
                allLabel={t("Wszystkie role")}
                options={administrationRoles.map((value) => ({ value, label: t(administrationRoleLabels[value]) }))}
              />
              <FilterSelect
                value={active}
                onChange={setActive}
                placeholder={t("Status")}
                allLabel={t("Wszystkie statusy")}
                options={[
                  { value: "active", label: t("Aktywni") },
                  { value: "inactive", label: t("Nieaktywni") },
                ]}
              />
              {(search || role !== ALL_VALUE || active !== ALL_VALUE) && (
                <Button variant="ghost" size="sm" onClick={resetFilters}>{t("Wyczyść filtry")}</Button>
              )}
              {usersQuery.isSuccess && <span className="ml-auto text-[12.5px] text-muted-foreground">{t("Liczba użytkowników: {{count}}", { count: users.length })}</span>}
            </div>

            {usersQuery.isError || currentAdministrationUserQuery.isError ? (
              <ErrorState onRetry={() => { void usersQuery.refetch(); void currentAdministrationUserQuery.refetch() }} />
            ) : (
              <DataTable
                className="!rounded-none !border-0 [&_tbody_tr:last-child_td]:border-0"
                columns={columns}
                data={users}
                getRowId={(user) => user.id}
                isLoading={usersQuery.isLoading || currentAdministrationUserQuery.isLoading}
                emptyState={
                  <EmptyState
                    icon={Users}
                    title={t("Nie znaleziono użytkowników")}
                    description={t("Zmień kryteria wyszukiwania albo dodaj pierwsze konto.")}
                    action={<Button onClick={openCreate} disabled={!canManageUsers}><Plus /> {t("Dodaj użytkownika")}</Button>}
                  />
                }
              />
            )}
          </div>
        </div>
      </main>

      {dialogOpen ? (
        <UserDialog
          key={editedUser?.id ?? "new-user"}
          open
          onOpenChange={setDialogOpen}
          user={editedUser}
          saving={actions.save.isPending}
          superadmin={superadmin}
          onSave={async (input) => {
            try {
              await actions.save.mutateAsync({ input, id: editedUser?.id })
              notify.success(editedUser ? t("Zapisano zmiany użytkownika") : t("Dodano użytkownika"), input.fullName)
              setDialogOpen(false)
            } catch (error) {
              notify.error(t("Nie udało się zapisać użytkownika"), getErrorMessage(error))
            }
          }}
        />
      ) : null}

      <ConfirmDialog
        open={Boolean(deactivatedUser)}
        onOpenChange={(open) => !open && setDeactivatedUser(null)}
        title={t("Dezaktywować użytkownika?")}
        description={deactivatedUser ? t("{{value0}} utraci dostęp do aplikacji. Aktywne case’y pozostaną widoczne i będzie można je przepisać.", { value0: deactivatedUser.fullName }) : undefined}
        confirmLabel={t("Dezaktywuj")}
        destructive
        onConfirm={() => void deactivate()}
      />

      {twoFactorUser && <CodeDialog
        title={t("Wyłączyć drugi krok logowania?")}
        description={t("Użyj tego, gdy {{value0}} nie ma już telefonu. Do zalogowania wystarczy wtedy samo hasło, a jeśli drugi krok jest obowiązkowy, ustawi go od nowa.", { value0: twoFactorUser.fullName })}
        codeLabel={t("Twój kod z aplikacji")}
        codeRequired={ownTwoFactor}
        confirmLabel={t("Wyłącz")}
        pending={twoFactor.reset.isPending}
        onClose={() => setTwoFactorUser(null)}
        onConfirm={(code) => void resetTwoFactor(code)}
      />}

      <ConfirmDialog
        open={Boolean(deletedUser)}
        onOpenChange={(open) => !open && setDeletedUser(null)}
        title={t("Usunąć użytkownika?")}
        description={deletedUser ? t("{{value0}} zostanie trwale usunięty z listy użytkowników. Tej operacji nie można cofnąć.", { value0: deletedUser.fullName }) : undefined}
        confirmLabel={t("Usuń")}
        destructive
        onConfirm={() => void deleteUser()}
      />

      <Dialog open={Boolean(credentialResult)} onOpenChange={(open) => !open && setCredentialResult(null)}>
        <DialogContent>
          <DialogHeader>
            <DialogTitle>{credentialResult?.kind === "invitation" ? t("Zaproszenie gotowe") : t("Reset hasła gotowy")}</DialogTitle>
            <DialogDescription>
              {t("Link jest widoczny tylko teraz i działa jeden raz. Przekaż go tej osobie prywatnie. Wygaśnie")} {credentialResult ? formatDateTime(credentialResult.expiresAt) : ""}.
            </DialogDescription>
          </DialogHeader>
          {credentialResult?.emailQueued ? (
            <p role="status" className="usi-alert usi-a-info text-[13px]">
              {t("Link wysłaliśmy też e-mailem na adres {{value0}}.", { value0: credentialResult.user.email })}
            </p>
          ) : null}
          <div className="grid gap-2">
            <Label htmlFor="credential-token">{t("Jednorazowy link dla")} {credentialResult?.user.fullName}</Label>
            <div className="flex gap-2">
              <Input id="credential-token" readOnly value={oneTimeLink} onFocus={(event) => event.currentTarget.select()} />
              <Button type="button" variant="outline" onClick={() => void copyLink()} aria-live="polite">
                {linkCopied ? <><Check /> {t("Skopiowano")}</> : <><Copy /> {t("Kopiuj")}</>}
              </Button>
            </div>
          </div>
          <DialogFooter>
            <Button type="button" onClick={() => setCredentialResult(null)}>{t("Gotowe")}</Button>
          </DialogFooter>
        </DialogContent>
      </Dialog>
    </>
  )
}

function UserDialog({
  open,
  onOpenChange,
  user,
  saving,
  superadmin,
  onSave,
}: {
  open: boolean
  onOpenChange: (open: boolean) => void
  user: AdministrationUser | null
  saving: boolean
  superadmin: boolean
  onSave: (input: AdministrationUserInput) => Promise<void>
}) {
  const t = useT()
  const [form, setForm] = useState<AdministrationUserInput>(() =>
    user
      ? {
          fullName: user.fullName,
          email: user.email,
          role: user.role,
          active: user.active,
          validFrom: user.validFrom,
          validUntil: user.validUntil,
          permissions: [...user.permissions],
        }
      : structuredClone(emptyForm),
  )

  const [code, setCode] = useState("")
  const previousRole = user?.role
  // Only a superadmin gives or takes this role, each time with a fresh code.
  const codeNeeded = form.role !== previousRole && (form.role === "SUPERADMIN" || previousRole === "SUPERADMIN")
  const roles = administrationRoles.filter((role) => role !== "SUPERADMIN" || superadmin)

  const togglePermission = (permission: AdministrationPermission, checked: boolean) => {
    setForm((current) => ({
      ...current,
      permissions: checked
        ? [...new Set([...current.permissions, permission])]
        : current.permissions.filter((item) => item !== permission),
    }))
  }

  const submit = (event: FormEvent) => {
    event.preventDefault()
    if (!form.fullName.trim() || !form.email.trim()) {
      notify.warning(t("Uzupełnij wymagane pola"), t("Nazwa i adres e-mail są wymagane."))
      return
    }
    void onSave(codeNeeded ? { ...form, twoFactorCode: code.replace(/\s/g, "") } : form)
  }

  return (
    <Dialog
      open={open}
      onOpenChange={onOpenChange}
    >
      <DialogContent className="max-h-[90svh] overflow-y-auto sm:max-w-2xl">
        <form onSubmit={submit} className="grid gap-4">
          <DialogHeader>
            <DialogTitle>{user ? t("Edytuj użytkownika") : t("Dodaj użytkownika")}</DialogTitle>
            <DialogDescription>
              {t("Konto i uprawnienia zostaną zapisane w backendzie aplikacji.")} </DialogDescription>
          </DialogHeader>

          <div className="grid gap-4 sm:grid-cols-2">
            <Field label={t("Imię i nazwisko")} required>
              <Input value={form.fullName} onChange={(event) => setForm({ ...form, fullName: event.target.value })} autoFocus />
            </Field>
            <Field label={t("E-mail")} required>
              <Input type="email" value={form.email} onChange={(event) => setForm({ ...form, email: event.target.value })} />
            </Field>
            <Field label={t("Rola")}>
              <Select
                value={form.role}
                onValueChange={(next) => {
                  const role = String(next) as AdministrationRole
                  setForm({ ...form, role, permissions: role === "CUSTOM" && previousRole === "CUSTOM" ? [...(user?.permissions ?? [])] : [] })
                }}
              >
                <SelectTrigger className="w-full" aria-label={t("Rola")}><SelectValue>{t(administrationRoleLabels[form.role])}</SelectValue></SelectTrigger>
                <SelectContent>
                  {roles.map((role) => <SelectItem key={role} value={role}>{t(administrationRoleLabels[role])}</SelectItem>)}
                </SelectContent>
              </Select>
            </Field>
            <Field label={t("Ważny od")}>
              <Input type="date" value={form.validFrom} onChange={(event) => setForm({ ...form, validFrom: event.target.value })} />
            </Field>
            <Field label={t("Ważny do (opcjonalnie)")}>
              <Input type="date" value={form.validUntil ?? ""} onChange={(event) => setForm({ ...form, validUntil: event.target.value || undefined })} />
            </Field>
          </div>

          <div className="flex items-center justify-between rounded-lg border p-3">
            <div>
              <Label htmlFor="user-active">{t("Aktywne konto")}</Label>
              <p className="text-xs text-muted-foreground">{t("Użytkownik może zalogować się do aplikacji.")}</p>
            </div>
            <Switch id="user-active" checked={form.active} onCheckedChange={(checked) => setForm({ ...form, active: checked })} />
          </div>

          <p className="rounded-lg border p-3 text-[13px] text-muted-foreground">{t(administrationRoleDescriptions[form.role])}</p>

          {form.role === "CUSTOM" && <fieldset className="grid gap-2 rounded-lg border p-3">
            <legend className="px-1 text-sm font-medium">{t("Dodatkowe uprawnienia")}</legend>
            <div className="grid gap-2 sm:grid-cols-2">
              {customRolePermissions.map((permission) => (
                <label key={permission} className="flex items-center gap-2 rounded-md p-2 text-sm hover:bg-muted/50">
                  <input
                    type="checkbox"
                    className="size-4 accent-primary"
                    checked={form.permissions.includes(permission)}
                    onChange={(event) => togglePermission(permission, event.target.checked)}
                  />
                  {t(administrationPermissionLabels[permission])}
                </label>
              ))}
            </div>
          </fieldset>}

          {codeNeeded && <CodeInput label={t("Twój kod z aplikacji")} value={code} onChange={setCode} />}

          <DialogFooter>
            <DialogClose render={<Button variant="outline" type="button" />}>{t("Anuluj")}</DialogClose>
            <Button type="submit" disabled={saving}>{saving ? t("Zapisywanie…") : t("Zapisz")}</Button>
          </DialogFooter>
        </form>
      </DialogContent>
    </Dialog>
  )
}

function Field({ label, required, children }: { label: string; required?: boolean; children: ReactNode }) {
  return (
    <label className="grid gap-1.5 text-sm">
      <span className="font-medium">{label}{required && <span className="text-destructive"> *</span>}</span>
      {children}
    </label>
  )
}

function Metric({ icon: Icon, label, value }: { icon: LucideIcon; label: string; value: number }) {
  return (
    <div className="usi-card flex items-center gap-3.5 px-[18px] py-4">
      <span aria-hidden="true" className="grid size-[38px] shrink-0 place-items-center rounded-[var(--usi-r)] bg-soft text-softink">
        <Icon className="size-[18px]" strokeWidth={1.8} />
      </span>
      <div className="min-w-0">
        <p className="usi-mono-p text-2xl font-bold leading-[1.1] tabular-nums">{value}</p>
        <p className="text-[12.5px] text-muted-foreground">{label}</p>
      </div>
    </div>
  )
}

/** Calendar dates are shown in the day they were entered, independent of the viewer's zone. */
function shortDate(value: string) {
  return new Intl.DateTimeFormat(locale(), { day: "numeric", month: "short", year: "numeric", timeZone: "UTC" }).format(new Date(`${value.slice(0, 10)}T12:00:00Z`))
}

function getErrorMessage(error: unknown) {
  return userError(error)
}
