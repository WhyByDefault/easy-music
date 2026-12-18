import { useCallback, useEffect, useMemo, useRef, useState, type FormEvent } from "react"
import type { AdminStatus, AuthUser, SessionMeta } from "../../contract/wire.ts"
import { ConfirmDialog } from "../components/ConfirmDialog.tsx"
import { DataList, type DataListColumn } from "../components/DataList.tsx"
import { DetailDrawer } from "../components/DetailDrawer.tsx"
import { FormField, TextField } from "../components/FormField.tsx"
import { DeviceIcon, PlusIcon, RefreshIcon, SearchIcon } from "../components/Icons.tsx"
import { StatusBadge } from "../components/StatusBadge.tsx"
import { describeApiError, FeedbackBanner, StatusFeedback } from "../components/StatusFeedback.tsx"
import { ApiError, type AdminApiClient } from "../lib/api.ts"
import { formatDateTime, formatShortId } from "../lib/format.ts"
import { t, translateValidation, type Locale } from "../lib/i18n.ts"
import {
  mapFieldErrors,
  normalizeUsernameInput,
  validateConfirmPassword,
  validateDisplayName,
  validateNewPassword,
  validateNewUsername,
} from "../lib/validation.ts"

interface UsersPageProps {
  api: AdminApiClient
  locale: Locale
  currentUser: AuthUser
  currentSession: SessionMeta
  adminStatus: AdminStatus | null
  members: AuthUser[]
  nextCursor: string | null
  selectedMemberId: string | null
  memberSessions: Record<string, SessionMeta[]>
  onAdminStatusLoaded: (status: AdminStatus) => void
  onMembersLoaded: (items: AuthUser[], nextCursor: string | null, append: boolean) => void
  onMemberStatusPatched: (memberId: string, status: "active" | "disabled") => void
  onSelectMember: (memberId: string | null) => void
  onMemberSessionsLoaded: (memberId: string, items: SessionMeta[]) => void
  onSelfSessionRevoked: () => void
}

type PendingConfirm =
  | { kind: "status"; member: AuthUser; nextStatus: "active" | "disabled" }
  | { kind: "reset"; member: AuthUser; newPassword: string }
  | { kind: "revoke"; member: AuthUser; session: SessionMeta }

export function UsersPage({
  api,
  locale,
  currentUser,
  currentSession,
  adminStatus,
  members,
  nextCursor,
  selectedMemberId,
  memberSessions,
  onAdminStatusLoaded,
  onMembersLoaded,
  onMemberStatusPatched,
  onSelectMember,
  onMemberSessionsLoaded,
  onSelfSessionRevoked,
}: UsersPageProps) {
  const [loading, setLoading] = useState(false)
  const [loadingMore, setLoadingMore] = useState(false)
  const [listError, setListError] = useState<{
    kind: "error" | "aborted"
    message: string
    requestId?: string
  } | null>(null)
  const [pageBanner, setPageBanner] = useState<string | null>(null)

  const [query, setQuery] = useState("")
  const [roleFilter, setRoleFilter] = useState<"all" | "admin" | "member">("all")
  const [statusFilter, setStatusFilter] = useState<"all" | "active" | "disabled">("all")

  // 新建成员抽屉状态
  const [createOpen, setCreateOpen] = useState(false)
  const [newUsername, setNewUsername] = useState("")
  const [newDisplayName, setNewDisplayName] = useState("")
  const [newRole, setNewRole] = useState<"member" | "admin">("member")
  const [newPassword, setNewPassword] = useState("")
  const [newConfirmPassword, setNewConfirmPassword] = useState("")
  const [creating, setCreating] = useState(false)
  const [createFieldErrors, setCreateFieldErrors] = useState<Record<string, string>>({})
  const [createError, setCreateError] = useState<{ message: string; requestId?: string } | null>(
    null,
  )

  // 成员详情抽屉状态
  const [resetPassword, setResetPassword] = useState("")
  const [resetConfirmPassword, setResetConfirmPassword] = useState("")
  const [resetFieldErrors, setResetFieldErrors] = useState<Record<string, string>>({})
  const [detailNotice, setDetailNotice] = useState<string | null>(null)

  const [sessionsLoading, setSessionsLoading] = useState(false)
  const [sessionsNextCursor, setSessionsNextCursor] = useState<string | null>(null)
  const [sessionsLoadingMore, setSessionsLoadingMore] = useState(false)
  const [sessionsError, setSessionsError] = useState<{
    kind: "error" | "aborted"
    message: string
    requestId?: string
  } | null>(null)

  // 公共二次确认弹窗状态
  const [pendingConfirm, setPendingConfirm] = useState<PendingConfirm | null>(null)
  const [confirmBusy, setConfirmBusy] = useState(false)
  const [confirmError, setConfirmError] = useState<{ message: string; requestId?: string } | null>(
    null,
  )

  const localeRef = useRef(locale)
  localeRef.current = locale
  const memberSessionsRef = useRef(memberSessions)
  memberSessionsRef.current = memberSessions
  const listAbortRef = useRef<AbortController | null>(null)
  const sessionsAbortRef = useRef<AbortController | null>(null)

  const selectedMember = useMemo(
    () => members.find((item) => item.id === selectedMemberId) ?? null,
    [members, selectedMemberId],
  )

  const fetchMembersAndStatus = useCallback(
    async (cursor?: string) => {
      listAbortRef.current?.abort()
      const controller = new AbortController()
      listAbortRef.current = controller

      if (cursor) {
        setLoadingMore(true)
      } else {
        setLoading(true)
      }
      setListError(null)

      try {
        const [page, status] = await Promise.all([
          api.listMembers({ limit: 20, cursor }, controller.signal),
          cursor ? Promise.resolve(null) : api.getAdminStatus(controller.signal),
        ])
        onMembersLoaded(page.items, page.nextCursor ?? null, Boolean(cursor))
        if (status) {
          onAdminStatusLoaded(status)
        }
      } catch (err) {
        setListError(describeApiError(localeRef.current, err))
      } finally {
        setLoading(false)
        setLoadingMore(false)
      }
    },
    [api, onAdminStatusLoaded, onMembersLoaded],
  )

  useEffect(() => {
    void fetchMembersAndStatus()
    return () => listAbortRef.current?.abort()
  }, [fetchMembersAndStatus])

  const fetchMemberSessions = useCallback(
    async (memberId: string, cursor?: string) => {
      sessionsAbortRef.current?.abort()
      const controller = new AbortController()
      sessionsAbortRef.current = controller

      if (cursor) {
        setSessionsLoadingMore(true)
      } else {
        setSessionsLoading(true)
      }
      setSessionsError(null)

      try {
        const page = await api.listMemberSessions(memberId, { limit: 20, cursor }, controller.signal)
        const existing = cursor ? memberSessionsRef.current[memberId] ?? [] : []
        onMemberSessionsLoaded(memberId, cursor ? [...existing, ...page.items] : page.items)
        setSessionsNextCursor(page.nextCursor ?? null)
      } catch (err) {
        setSessionsError(describeApiError(localeRef.current, err))
      } finally {
        setSessionsLoading(false)
        setSessionsLoadingMore(false)
      }
    },
    [api, onMemberSessionsLoaded],
  )

  useEffect(() => {
    setResetPassword("")
    setResetConfirmPassword("")
    setResetFieldErrors({})
    setDetailNotice(null)
    setSessionsNextCursor(null)
    setSessionsError(null)
    if (!selectedMemberId) {
      sessionsAbortRef.current?.abort()
      return
    }
    void fetchMemberSessions(selectedMemberId)
    return () => sessionsAbortRef.current?.abort()
  }, [selectedMemberId, fetchMemberSessions])

  const filteredMembers = useMemo(() => {
    const q = query.trim().toLowerCase()
    return members.filter((member) => {
      if (roleFilter !== "all" && member.role !== roleFilter) return false
      if (statusFilter !== "all" && member.status !== statusFilter) return false
      if (!q) return true
      return (
        member.username.toLowerCase().includes(q) ||
        member.displayName.toLowerCase().includes(q) ||
        member.id.toLowerCase().includes(q)
      )
    })
  }, [members, query, roleFilter, statusFilter])

  const resetCreateForm = () => {
    setNewUsername("")
    setNewDisplayName("")
    setNewRole("member")
    setNewPassword("")
    setNewConfirmPassword("")
    setCreateFieldErrors({})
    setCreateError(null)
  }

  const handleCreateSubmit = async (event: FormEvent<HTMLFormElement>) => {
    event.preventDefault()
    const nextErrors: Record<string, string> = {}

    const userErr = validateNewUsername(newUsername)
    if (userErr) nextErrors.username = translateValidation(locale, userErr)

    const displayErr = validateDisplayName(newDisplayName)
    if (displayErr) nextErrors.displayName = translateValidation(locale, displayErr)

    const passErr = validateNewPassword(newPassword)
    if (passErr) nextErrors.password = translateValidation(locale, passErr)

    const confirmErr = validateConfirmPassword(newPassword, newConfirmPassword)
    if (confirmErr) nextErrors.confirmPassword = translateValidation(locale, confirmErr)

    if (Object.keys(nextErrors).length > 0) {
      setCreateFieldErrors(nextErrors)
      setCreateError(null)
      return
    }

    setCreating(true)
    setCreateFieldErrors({})
    setCreateError(null)

    try {
      await api.createMember({
        username: normalizeUsernameInput(newUsername),
        password: newPassword,
        displayName: newDisplayName.trim() || undefined,
        role: newRole,
      })
      resetCreateForm()
      setCreateOpen(false)
      setPageBanner(t(locale, "createMember.success"))
      await fetchMembersAndStatus()
    } catch (err) {
      const described = describeApiError(locale, err)
      if (err instanceof ApiError && err.fieldErrors) {
        const mapped = mapFieldErrors(err.fieldErrors)
        const serverFields: Record<string, string> = {}
        for (const [field, item] of Object.entries(mapped)) {
          serverFields[field] = item.detail
        }
        setCreateFieldErrors(serverFields)
      }
      setCreateError({ message: described.message, requestId: described.requestId })
    } finally {
      setCreating(false)
    }
  }

  const handleResetPasswordFormSubmit = (event: FormEvent<HTMLFormElement>) => {
    event.preventDefault()
    if (!selectedMember) return

    const nextErrors: Record<string, string> = {}
    const passErr = validateNewPassword(resetPassword)
    if (passErr) nextErrors.password = translateValidation(locale, passErr)
    const confirmErr = validateConfirmPassword(resetPassword, resetConfirmPassword)
    if (confirmErr) nextErrors.confirmPassword = translateValidation(locale, confirmErr)

    if (Object.keys(nextErrors).length > 0) {
      setResetFieldErrors(nextErrors)
      return
    }

    setResetFieldErrors({})
    setConfirmError(null)
    setPendingConfirm({
      kind: "reset",
      member: selectedMember,
      newPassword: resetPassword,
    })
  }

  const executeConfirm = async () => {
    if (!pendingConfirm) return
    setConfirmBusy(true)
    setConfirmError(null)

    try {
      if (pendingConfirm.kind === "status") {
        await api.setMemberStatus(pendingConfirm.member.id, pendingConfirm.nextStatus)
        const disabledSelf =
          pendingConfirm.member.id === currentUser.id && pendingConfirm.nextStatus === "disabled"
        setPendingConfirm(null)
        if (disabledSelf) {
          onSelfSessionRevoked()
          return
        }
        setDetailNotice(t(locale, "memberDetail.statusUpdated"))
        // 就地更新已加载列表中的成员状态并同步刷新汇总统计，避免丢失第 2+ 页分页或误关详情抽屉。
        onMemberStatusPatched(pendingConfirm.member.id, pendingConfirm.nextStatus)
        void api
          .getAdminStatus()
          .then(onAdminStatusLoaded)
          .catch(() => {})
        await fetchMemberSessions(pendingConfirm.member.id)
        return
      }

      if (pendingConfirm.kind === "reset") {
        await api.resetMemberPassword(pendingConfirm.member.id, pendingConfirm.newPassword)
        const resetSelf = pendingConfirm.member.id === currentUser.id
        setPendingConfirm(null)
        setResetPassword("")
        setResetConfirmPassword("")
        if (resetSelf) {
          onSelfSessionRevoked()
          return
        }
        setDetailNotice(t(locale, "memberDetail.passwordResetDone"))
        await fetchMemberSessions(pendingConfirm.member.id)
        return
      }

      if (pendingConfirm.kind === "revoke") {
        await api.revokeMemberSession(pendingConfirm.member.id, pendingConfirm.session.id)
        const revokedCurrent = pendingConfirm.session.id === currentSession.id
        setPendingConfirm(null)
        if (revokedCurrent) {
          onSelfSessionRevoked()
          return
        }
        setDetailNotice(t(locale, "memberDetail.sessionRevoked"))
        await fetchMemberSessions(pendingConfirm.member.id)
      }
    } catch (err) {
      const described = describeApiError(locale, err)
      setConfirmError({ message: described.message, requestId: described.requestId })
    } finally {
      setConfirmBusy(false)
    }
  }

  const columns: DataListColumn<AuthUser>[] = [
    {
      key: "member",
      header: t(locale, "users.colMember"),
      render: (member) => (
        <div className="min-w-0">
          <div className="flex flex-wrap items-center gap-2">
            <span className="font-medium text-[#181b19] em-wrap-anywhere">{member.displayName}</span>
            {member.id === currentUser.id ? (
              <span className="rounded bg-[#e8f4f2] px-1.5 py-0.5 text-[11px] font-medium text-[#0f6b64]">
                {t(locale, "users.selfBadge")}
              </span>
            ) : null}
          </div>
          <div className="text-xs text-[#4a534e] em-font-mono em-wrap-anywhere">
            @{member.username}
          </div>
        </div>
      ),
    },
    {
      key: "role",
      header: t(locale, "users.colRole"),
      render: (member) => (
        <StatusBadge
          tone={member.role === "admin" ? "accent" : "neutral"}
          label={member.role === "admin" ? t(locale, "role.admin") : t(locale, "role.member")}
        />
      ),
    },
    {
      key: "status",
      header: t(locale, "users.colStatus"),
      render: (member) => (
        <StatusBadge
          tone={member.status === "active" ? "success" : "warning"}
          label={
            member.status === "active" ? t(locale, "status.active") : t(locale, "status.disabled")
          }
        />
      ),
    },
    {
      key: "lastLogin",
      header: t(locale, "users.colLastLogin"),
      render: (member) => (
        <span className="text-xs text-[#4a534e] em-font-mono whitespace-nowrap">
          {formatDateTime(member.lastLoginAt, locale, t(locale, "app.neverLoggedIn"))}
        </span>
      ),
    },
    {
      key: "actions",
      header: t(locale, "users.colActions"),
      align: "right",
      render: (member) => (
        <button
          type="button"
          className="em-btn em-btn-secondary em-btn-sm"
          onClick={() => onSelectMember(member.id)}
        >
          {t(locale, "users.manageAction")}
        </button>
      ),
    },
  ]

  const confirmDialogConfig = (() => {
    if (!pendingConfirm) return null
    if (pendingConfirm.kind === "status") {
      const disabling = pendingConfirm.nextStatus === "disabled"
      const isSelf = pendingConfirm.member.id === currentUser.id
      return {
        title: disabling ? t(locale, "confirm.disableTitle") : t(locale, "confirm.enableTitle"),
        description: `${pendingConfirm.member.displayName} (@${pendingConfirm.member.username}) — ${
          disabling ? t(locale, "confirm.disableBody") : t(locale, "confirm.enableBody")
        }`,
        warning: disabling && isSelf ? t(locale, "confirm.disableSelfWarning") : undefined,
        confirmLabel: disabling
          ? t(locale, "confirm.disableAction")
          : t(locale, "confirm.enableAction"),
        tone: (disabling ? "danger" : "primary") as "danger" | "primary",
      }
    }
    if (pendingConfirm.kind === "reset") {
      const isSelf = pendingConfirm.member.id === currentUser.id
      return {
        title: t(locale, "confirm.resetTitle"),
        description: `${pendingConfirm.member.displayName} (@${pendingConfirm.member.username}) — ${t(locale, "confirm.resetBody")}`,
        warning: isSelf ? t(locale, "confirm.resetSelfWarning") : undefined,
        confirmLabel: t(locale, "confirm.resetAction"),
        tone: "danger" as const,
      }
    }
    const isCurrent = pendingConfirm.session.id === currentSession.id
    return {
      title: t(locale, "confirm.revokeTitle"),
      description: `${
        pendingConfirm.session.deviceName || t(locale, "memberDetail.deviceUnnamed")
      } (${formatShortId(pendingConfirm.session.id)}) — ${t(locale, "confirm.revokeBody")}`,
      warning: isCurrent ? t(locale, "confirm.revokeSelfWarning") : undefined,
      confirmLabel: t(locale, "confirm.revokeAction"),
      tone: "danger" as const,
    }
  })()

  const activeSessions = selectedMember ? memberSessions[selectedMember.id] ?? [] : []

  return (
    <div className="space-y-6">
      {/* 标题与主操作 */}
      <div className="flex flex-wrap items-start justify-between gap-4">
        <div className="min-w-0">
          <h1 className="text-2xl font-semibold text-[#181b19]">{t(locale, "users.title")}</h1>
          <p className="mt-1 text-sm text-[#4a534e]">{t(locale, "users.subtitle")}</p>
        </div>
        <div className="flex flex-wrap items-center gap-2">
          <button
            type="button"
            disabled={loading}
            className="em-btn em-btn-secondary"
            onClick={() => void fetchMembersAndStatus()}
          >
            <RefreshIcon className="h-4 w-4" />
            <span>{t(locale, "app.refresh")}</span>
          </button>
          <button
            type="button"
            className="em-btn em-btn-primary"
            onClick={() => {
              resetCreateForm()
              setCreateOpen(true)
            }}
          >
            <PlusIcon className="h-4 w-4" />
            <span>{t(locale, "users.createButton")}</span>
          </button>
        </div>
      </div>

      {/* 汇总指标卡 */}
      <div className="grid grid-cols-1 gap-4 sm:grid-cols-3">
        <div className="em-surface rounded-xl p-4">
          <div className="text-xs font-medium text-[#5b645f]">
            {t(locale, "users.statActiveUsers")}
          </div>
          <div className="mt-1 text-2xl font-semibold text-[#181b19] em-tabular">
            {adminStatus ? adminStatus.activeUsers : t(locale, "app.none")}
          </div>
        </div>
        <div className="em-surface rounded-xl p-4">
          <div className="text-xs font-medium text-[#5b645f]">
            {t(locale, "users.statActiveAdmins")}
          </div>
          <div className="mt-1 text-2xl font-semibold text-[#181b19] em-tabular">
            {adminStatus ? adminStatus.activeAdmins : t(locale, "app.none")}
          </div>
        </div>
        <div className="em-surface rounded-xl p-4">
          <div className="text-xs font-medium text-[#5b645f]">{t(locale, "users.statLoaded")}</div>
          <div className="mt-1 text-2xl font-semibold text-[#181b19] em-tabular">
            {members.length}
          </div>
        </div>
      </div>

      {pageBanner ? (
        <FeedbackBanner
          tone="success"
          locale={locale}
          message={pageBanner}
          onDismiss={() => setPageBanner(null)}
        />
      ) : null}

      {listError && members.length > 0 ? (
        <FeedbackBanner
          tone="error"
          locale={locale}
          message={listError.message}
          requestId={listError.requestId}
          action={
            <button
              type="button"
              className="em-btn em-btn-secondary em-btn-sm"
              onClick={() => void fetchMembersAndStatus()}
            >
              {t(locale, "app.retry")}
            </button>
          }
        />
      ) : null}

      {/* 成员列表 */}
      <DataList
        locale={locale}
        items={filteredMembers}
        totalRawCount={members.length}
        getKey={(member) => member.id}
        columns={columns}
        loading={loading}
        error={listError}
        emptyTitle={t(locale, "users.emptyTitle")}
        emptyDescription={t(locale, "users.emptyBody")}
        emptyAction={
          <button
            type="button"
            className="em-btn em-btn-primary em-btn-sm"
            onClick={() => {
              resetCreateForm()
              setCreateOpen(true)
            }}
          >
            {t(locale, "users.createButton")}
          </button>
        }
        noMatchTitle={t(locale, "users.noMatchTitle")}
        noMatchDescription={t(locale, "users.noMatchBody")}
        onResetFilters={() => {
          setQuery("")
          setRoleFilter("all")
          setStatusFilter("all")
        }}
        onRetry={() => void fetchMembersAndStatus()}
        hasMore={Boolean(nextCursor)}
        loadingMore={loadingMore}
        onLoadMore={nextCursor ? () => void fetchMembersAndStatus(nextCursor) : undefined}
        caption={t(locale, "users.title")}
        toolbar={
          <div className="flex flex-col gap-3 sm:flex-row sm:items-center">
            <div className="relative flex-1 min-w-0">
              <SearchIcon className="pointer-events-none absolute left-3 top-1/2 h-4 w-4 -translate-y-1/2 text-[#5b645f]" />
              <input
                type="search"
                value={query}
                onChange={(e) => setQuery(e.target.value)}
                placeholder={t(locale, "users.searchPlaceholder")}
                aria-label={t(locale, "users.searchPlaceholder")}
                className="em-input pl-9"
              />
            </div>
            <div className="grid grid-cols-2 gap-2 sm:flex">
              <select
                aria-label={t(locale, "users.roleFilterLabel")}
                value={roleFilter}
                onChange={(e) => setRoleFilter(e.target.value as "all" | "admin" | "member")}
                className="em-input sm:w-36"
              >
                <option value="all">{t(locale, "users.filterAll")}</option>
                <option value="admin">{t(locale, "role.admin")}</option>
                <option value="member">{t(locale, "role.member")}</option>
              </select>
              <select
                aria-label={t(locale, "users.statusFilterLabel")}
                value={statusFilter}
                onChange={(e) => setStatusFilter(e.target.value as "all" | "active" | "disabled")}
                className="em-input sm:w-36"
              >
                <option value="all">{t(locale, "users.filterAll")}</option>
                <option value="active">{t(locale, "status.active")}</option>
                <option value="disabled">{t(locale, "status.disabled")}</option>
              </select>
            </div>
          </div>
        }
        renderCard={(member) => (
          <div className="space-y-3">
            <div className="flex items-start justify-between gap-3">
              <div className="min-w-0">
                <div className="flex flex-wrap items-center gap-2">
                  <span className="text-sm font-semibold text-[#181b19] em-wrap-anywhere">
                    {member.displayName}
                  </span>
                  {member.id === currentUser.id ? (
                    <span className="rounded bg-[#e8f4f2] px-1.5 py-0.5 text-[11px] font-medium text-[#0f6b64]">
                      {t(locale, "users.selfBadge")}
                    </span>
                  ) : null}
                </div>
                <div className="mt-0.5 text-xs text-[#4a534e] em-font-mono em-wrap-anywhere">
                  @{member.username}
                </div>
              </div>
              <StatusBadge
                tone={member.status === "active" ? "success" : "warning"}
                label={
                  member.status === "active"
                    ? t(locale, "status.active")
                    : t(locale, "status.disabled")
                }
              />
            </div>

            <div className="flex items-center justify-between gap-2">
              <StatusBadge
                tone={member.role === "admin" ? "accent" : "neutral"}
                label={
                  member.role === "admin" ? t(locale, "role.admin") : t(locale, "role.member")
                }
              />
              <button
                type="button"
                className="em-btn em-btn-secondary em-btn-sm"
                onClick={() => onSelectMember(member.id)}
              >
                {t(locale, "users.manageAction")}
              </button>
            </div>
          </div>
        )}
      />

      <p className="text-xs text-[#5b645f]">{t(locale, "users.privacyNote")}</p>

      {/* 新建成员抽屉 */}
      <DetailDrawer
        open={createOpen}
        locale={locale}
        title={t(locale, "createMember.title")}
        subtitle={t(locale, "createMember.description")}
        busy={creating}
        onClose={() => setCreateOpen(false)}
      >
        {createError ? (
          <div className="mb-4">
            <FeedbackBanner
              tone="error"
              locale={locale}
              message={createError.message}
              requestId={createError.requestId}
            />
          </div>
        ) : null}

        <form className="space-y-4" onSubmit={handleCreateSubmit} noValidate>
          <TextField
            label={t(locale, "createMember.usernameLabel")}
            hint={t(locale, "createMember.usernameHint")}
            value={newUsername}
            onChange={(e) => setNewUsername(e.target.value)}
            error={createFieldErrors.username}
            autoComplete="off"
            autoCapitalize="none"
            spellCheck={false}
            required
            disabled={creating}
          />

          <TextField
            label={t(locale, "createMember.displayNameLabel")}
            placeholder={t(locale, "createMember.displayNamePlaceholder")}
            value={newDisplayName}
            onChange={(e) => setNewDisplayName(e.target.value)}
            error={createFieldErrors.displayName}
            disabled={creating}
          />

          <FormField label={t(locale, "createMember.roleLabel")} required error={createFieldErrors.role}>
            <div className="grid grid-cols-1 gap-2" role="radiogroup" aria-label={t(locale, "createMember.roleLabel")}>
              {(["member", "admin"] as const).map((roleValue) => {
                const selected = newRole === roleValue
                return (
                  <label
                    key={roleValue}
                    className={`flex cursor-pointer items-start gap-3 rounded-lg border p-3 text-sm transition-colors ${
                      selected
                        ? "border-[#0f6b64] bg-[#e8f4f2]"
                        : "border-[#c7cec9] bg-white hover:bg-[#fafaf8]"
                    }`}
                  >
                    <input
                      type="radio"
                      name="member-role"
                      value={roleValue}
                      checked={selected}
                      disabled={creating}
                      onChange={() => setNewRole(roleValue)}
                      className="mt-0.5 h-4 w-4 accent-[#0f6b64]"
                    />
                    <div className="min-w-0">
                      <div className="font-medium text-[#181b19]">
                        {roleValue === "admin" ? t(locale, "role.admin") : t(locale, "role.member")}
                      </div>
                      <div className="mt-0.5 text-xs text-[#4a534e]">
                        {roleValue === "admin"
                          ? t(locale, "createMember.roleAdminDesc")
                          : t(locale, "createMember.roleMemberDesc")}
                      </div>
                    </div>
                  </label>
                )
              })}
            </div>
          </FormField>

          <TextField
            label={t(locale, "createMember.passwordLabel")}
            hint={t(locale, "createMember.passwordHint")}
            value={newPassword}
            onChange={(e) => setNewPassword(e.target.value)}
            error={createFieldErrors.password}
            locale={locale}
            passwordToggle
            autoComplete="new-password"
            required
            disabled={creating}
          />

          <TextField
            label={t(locale, "createMember.confirmPasswordLabel")}
            value={newConfirmPassword}
            onChange={(e) => setNewConfirmPassword(e.target.value)}
            error={createFieldErrors.confirmPassword}
            locale={locale}
            passwordToggle
            autoComplete="new-password"
            required
            disabled={creating}
          />

          <div className="flex flex-wrap justify-end gap-2 pt-2">
            <button
              type="button"
              disabled={creating}
              className="em-btn em-btn-secondary"
              onClick={() => setCreateOpen(false)}
            >
              {t(locale, "app.cancel")}
            </button>
            <button type="submit" disabled={creating} className="em-btn em-btn-primary">
              {creating ? t(locale, "createMember.submitting") : t(locale, "createMember.submit")}
            </button>
          </div>
        </form>
      </DetailDrawer>

      {/* 成员详情与设备抽屉 */}
      <DetailDrawer
        open={Boolean(selectedMember)}
        locale={locale}
        title={selectedMember ? selectedMember.displayName : t(locale, "memberDetail.title")}
        subtitle={selectedMember ? `@${selectedMember.username}` : undefined}
        busy={confirmBusy}
        onClose={() => onSelectMember(null)}
      >
        {selectedMember ? (
          <div className="space-y-6">
            {detailNotice ? (
              <FeedbackBanner
                tone="success"
                locale={locale}
                message={detailNotice}
                onDismiss={() => setDetailNotice(null)}
              />
            ) : null}

            {/* 基本信息（最小字段集） */}
            <section className="rounded-xl border border-[#e2e5e0] bg-[#fafaf8] p-4">
              <dl className="grid grid-cols-1 gap-3 sm:grid-cols-2 text-sm">
                <div className="min-w-0">
                  <dt className="text-xs text-[#5b645f]">{t(locale, "memberDetail.username")}</dt>
                  <dd className="mt-0.5 em-font-mono text-[#181b19] em-wrap-anywhere">
                    @{selectedMember.username}
                  </dd>
                </div>
                <div className="min-w-0">
                  <dt className="text-xs text-[#5b645f]">{t(locale, "memberDetail.memberId")}</dt>
                  <dd className="mt-0.5 em-font-mono text-xs text-[#4a534e] em-wrap-anywhere">
                    {selectedMember.id}
                  </dd>
                </div>
                <div>
                  <dt className="text-xs text-[#5b645f]">{t(locale, "memberDetail.role")}</dt>
                  <dd className="mt-1">
                    <StatusBadge
                      tone={selectedMember.role === "admin" ? "accent" : "neutral"}
                      label={
                        selectedMember.role === "admin"
                          ? t(locale, "role.admin")
                          : t(locale, "role.member")
                      }
                    />
                  </dd>
                </div>
                <div>
                  <dt className="text-xs text-[#5b645f]">{t(locale, "memberDetail.status")}</dt>
                  <dd className="mt-1">
                    <StatusBadge
                      tone={selectedMember.status === "active" ? "success" : "warning"}
                      label={
                        selectedMember.status === "active"
                          ? t(locale, "status.active")
                          : t(locale, "status.disabled")
                      }
                    />
                  </dd>
                </div>
                <div className="sm:col-span-2">
                  <dt className="text-xs text-[#5b645f]">{t(locale, "memberDetail.lastLogin")}</dt>
                  <dd className="mt-0.5 text-xs text-[#4a534e] em-font-mono">
                    {formatDateTime(
                      selectedMember.lastLoginAt,
                      locale,
                      t(locale, "app.neverLoggedIn"),
                    )}
                  </dd>
                </div>
              </dl>
            </section>

            {/* 启停账号 */}
            <section className="rounded-xl border border-[#e2e5e0] bg-white p-4 space-y-3">
              <h3 className="text-sm font-semibold text-[#181b19]">
                {t(locale, "memberDetail.statusSection")}
              </h3>
              <p className="text-xs text-[#4a534e]">
                {selectedMember.status === "active"
                  ? t(locale, "memberDetail.disableHint")
                  : t(locale, "memberDetail.enableHint")}
              </p>
              <div>
                <button
                  type="button"
                  className={
                    selectedMember.status === "active"
                      ? "em-btn em-btn-danger-outline em-btn-sm"
                      : "em-btn em-btn-primary em-btn-sm"
                  }
                  onClick={() => {
                    setConfirmError(null)
                    setPendingConfirm({
                      kind: "status",
                      member: selectedMember,
                      nextStatus: selectedMember.status === "active" ? "disabled" : "active",
                    })
                  }}
                >
                  {selectedMember.status === "active"
                    ? t(locale, "memberDetail.disableButton")
                    : t(locale, "memberDetail.enableButton")}
                </button>
              </div>
            </section>

            {/* 重置密码 */}
            <section className="rounded-xl border border-[#e2e5e0] bg-white p-4 space-y-3">
              <h3 className="text-sm font-semibold text-[#181b19]">
                {t(locale, "memberDetail.resetSection")}
              </h3>
              <p className="text-xs text-[#4a534e]">{t(locale, "memberDetail.resetHint")}</p>
              <form className="space-y-3" onSubmit={handleResetPasswordFormSubmit} noValidate>
                <TextField
                  label={t(locale, "memberDetail.resetNewPassword")}
                  hint={t(locale, "setup.passwordHint")}
                  value={resetPassword}
                  onChange={(e) => setResetPassword(e.target.value)}
                  error={resetFieldErrors.password}
                  locale={locale}
                  passwordToggle
                  autoComplete="new-password"
                  required
                />
                <TextField
                  label={t(locale, "memberDetail.resetConfirmPassword")}
                  value={resetConfirmPassword}
                  onChange={(e) => setResetConfirmPassword(e.target.value)}
                  error={resetFieldErrors.confirmPassword}
                  locale={locale}
                  passwordToggle
                  autoComplete="new-password"
                  required
                />
                <button type="submit" className="em-btn em-btn-danger-outline em-btn-sm">
                  {t(locale, "memberDetail.resetButton")}
                </button>
              </form>
            </section>

            {/* 成员设备会话 */}
            <section className="rounded-xl border border-[#e2e5e0] bg-white p-4 space-y-3">
              <div className="flex items-center justify-between gap-2">
                <h3 className="text-sm font-semibold text-[#181b19]">
                  {t(locale, "memberDetail.sessionsSection")}
                </h3>
                <button
                  type="button"
                  disabled={sessionsLoading}
                  className="em-btn em-btn-secondary em-btn-sm"
                  onClick={() => void fetchMemberSessions(selectedMember.id)}
                >
                  <RefreshIcon className="h-4 w-4" />
                  <span>{t(locale, "app.refresh")}</span>
                </button>
              </div>

              {sessionsLoading && activeSessions.length === 0 ? (
                <StatusFeedback kind="loading" locale={locale} />
              ) : sessionsError && activeSessions.length === 0 ? (
                <StatusFeedback
                  kind={sessionsError.kind}
                  locale={locale}
                  description={sessionsError.message}
                  requestId={sessionsError.requestId}
                  onRetry={() => void fetchMemberSessions(selectedMember.id)}
                />
              ) : activeSessions.length === 0 ? (
                <StatusFeedback
                  kind="empty"
                  locale={locale}
                  title={t(locale, "memberDetail.sessionsEmptyTitle")}
                  description={t(locale, "memberDetail.sessionsEmptyBody")}
                />
              ) : (
                <div className="space-y-2.5">
                  <ul className="space-y-2.5">
                    {activeSessions.map((sess) => {
                      const isCurrent = sess.id === currentSession.id
                      return (
                        <li
                          key={sess.id}
                          className="rounded-lg border border-[#e2e5e0] bg-[#fafaf8] p-3"
                        >
                          <div className="flex flex-wrap items-start justify-between gap-2">
                            <div className="flex min-w-0 items-start gap-2">
                              <DeviceIcon className="mt-0.5 h-4 w-4 shrink-0 text-[#4a534e]" />
                              <div className="min-w-0">
                                <div className="flex flex-wrap items-center gap-1.5">
                                  <span className="text-sm font-medium text-[#181b19] em-wrap-anywhere">
                                    {sess.deviceName || t(locale, "memberDetail.deviceUnnamed")}
                                  </span>
                                  {isCurrent ? (
                                    <StatusBadge
                                      tone="accent"
                                      label={t(locale, "app.currentSession")}
                                    />
                                  ) : null}
                                </div>
                                <div className="mt-0.5 flex flex-wrap gap-x-2 text-xs text-[#5b645f]">
                                  <span>
                                    {sess.transport === "cookie"
                                      ? t(locale, "transport.cookie")
                                      : t(locale, "transport.bearer")}
                                  </span>
                                  <span className="em-font-mono">{formatShortId(sess.id)}</span>
                                </div>
                              </div>
                            </div>

                            <button
                              type="button"
                              className="em-btn em-btn-danger-outline em-btn-sm"
                              onClick={() => {
                                setConfirmError(null)
                                setPendingConfirm({
                                  kind: "revoke",
                                  member: selectedMember,
                                  session: sess,
                                })
                              }}
                            >
                              {t(locale, "memberDetail.revokeSession")}
                            </button>
                          </div>

                          <div className="mt-2 border-t border-[#e2e5e0] pt-1.5 text-[11px] text-[#4a534e] space-y-0.5">
                            <div>
                              {t(locale, "memberDetail.sessionAccessExp")}:{" "}
                              <span className="em-font-mono">
                                {formatDateTime(sess.accessExpiresAt, locale, t(locale, "app.none"))}
                              </span>
                            </div>
                            <div>
                              {t(locale, "memberDetail.sessionAbsExp")}:{" "}
                              <span className="em-font-mono">
                                {formatDateTime(
                                  sess.absoluteExpiresAt,
                                  locale,
                                  t(locale, "app.none"),
                                )}
                              </span>
                            </div>
                          </div>
                        </li>
                      )
                    })}
                  </ul>

                  {sessionsNextCursor ? (
                    <div className="flex justify-center pt-1">
                      <button
                        type="button"
                        disabled={sessionsLoadingMore}
                        className="em-btn em-btn-secondary em-btn-sm"
                        onClick={() =>
                          void fetchMemberSessions(selectedMember.id, sessionsNextCursor)
                        }
                      >
                        {sessionsLoadingMore ? t(locale, "app.loadingMore") : t(locale, "app.loadMore")}
                      </button>
                    </div>
                  ) : null}
                </div>
              )}
            </section>
          </div>
        ) : null}
      </DetailDrawer>

      {/* 二次确认弹窗 */}
      <ConfirmDialog
        open={Boolean(confirmDialogConfig)}
        locale={locale}
        title={confirmDialogConfig?.title ?? ""}
        description={confirmDialogConfig?.description ?? ""}
        warning={confirmDialogConfig?.warning}
        confirmLabel={confirmDialogConfig?.confirmLabel ?? t(locale, "app.confirm")}
        tone={confirmDialogConfig?.tone ?? "danger"}
        busy={confirmBusy}
        errorBanner={
          confirmError ? (
            <FeedbackBanner
              tone="error"
              locale={locale}
              message={confirmError.message}
              requestId={confirmError.requestId}
            />
          ) : undefined
        }
        onCancel={() => {
          setPendingConfirm(null)
          setConfirmError(null)
        }}
        onConfirm={() => void executeConfirm()}
      />
    </div>
  )
}
