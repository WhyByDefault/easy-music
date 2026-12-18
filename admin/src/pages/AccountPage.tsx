import { useCallback, useEffect, useRef, useState, type FormEvent } from "react"
import type { AuthSessionResponse, AuthUser, SessionMeta } from "../../contract/wire.ts"
import { ConfirmDialog } from "../components/ConfirmDialog.tsx"
import { TextField } from "../components/FormField.tsx"
import { DeviceIcon, RefreshIcon } from "../components/Icons.tsx"
import { StatusBadge } from "../components/StatusBadge.tsx"
import { describeApiError, FeedbackBanner, StatusFeedback } from "../components/StatusFeedback.tsx"
import { ApiError, type AdminApiClient } from "../lib/api.ts"
import { formatDateTime, formatShortId } from "../lib/format.ts"
import { t, translateValidation, type Locale } from "../lib/i18n.ts"
import {
  mapFieldErrors,
  validateConfirmPassword,
  validateCurrentPassword,
  validateNewPassword,
} from "../lib/validation.ts"

interface AccountPageProps {
  api: AdminApiClient
  locale: Locale
  user: AuthUser
  currentSession: SessionMeta
  sessions: SessionMeta[]
  onSessionsLoaded: (items: SessionMeta[]) => void
  onSessionRotated: (resp: AuthSessionResponse) => void
  onSelfSessionRevoked: () => void
}

export function AccountPage({
  api,
  locale,
  user,
  currentSession,
  sessions,
  onSessionsLoaded,
  onSessionRotated,
  onSelfSessionRevoked,
}: AccountPageProps) {
  const [currentPassword, setCurrentPassword] = useState("")
  const [newPassword, setNewPassword] = useState("")
  const [confirmNewPassword, setConfirmNewPassword] = useState("")
  const [pwSubmitting, setPwSubmitting] = useState(false)
  const [pwFieldErrors, setPwFieldErrors] = useState<Record<string, string>>({})
  const [pwError, setPwError] = useState<{ message: string; requestId?: string } | null>(null)
  const [pwSuccess, setPwSuccess] = useState<string | null>(null)

  const [sessionsLoading, setSessionsLoading] = useState(false)
  const [sessionsError, setSessionsError] = useState<{
    kind: "error" | "aborted"
    message: string
    requestId?: string
  } | null>(null)
  const [sessionSuccess, setSessionSuccess] = useState<string | null>(null)
  const [revokeTarget, setRevokeTarget] = useState<SessionMeta | null>(null)
  const [revoking, setRevoking] = useState(false)
  const [revokeError, setRevokeError] = useState<{ message: string; requestId?: string } | null>(
    null,
  )

  const localeRef = useRef(locale)
  localeRef.current = locale
  const abortRef = useRef<AbortController | null>(null)

  const fetchSessions = useCallback(async () => {
    abortRef.current?.abort()
    const controller = new AbortController()
    abortRef.current = controller
    setSessionsLoading(true)
    setSessionsError(null)
    try {
      const page = await api.listOwnSessions({ limit: 50 }, controller.signal)
      onSessionsLoaded(page.items)
    } catch (err) {
      setSessionsError(describeApiError(localeRef.current, err))
    } finally {
      setSessionsLoading(false)
    }
  }, [api, onSessionsLoaded])

  useEffect(() => {
    void fetchSessions()
    return () => abortRef.current?.abort()
  }, [fetchSessions])

  const handlePasswordChange = async (event: FormEvent<HTMLFormElement>) => {
    event.preventDefault()
    const nextErrors: Record<string, string> = {}

    const curErr = validateCurrentPassword(currentPassword)
    if (curErr) nextErrors.currentPassword = translateValidation(locale, curErr)

    const newErr = validateNewPassword(newPassword)
    if (newErr) nextErrors.newPassword = translateValidation(locale, newErr)

    const confirmErr = validateConfirmPassword(newPassword, confirmNewPassword)
    if (confirmErr) nextErrors.confirmNewPassword = translateValidation(locale, confirmErr)

    if (Object.keys(nextErrors).length > 0) {
      setPwFieldErrors(nextErrors)
      setPwError(null)
      return
    }

    setPwSubmitting(true)
    setPwFieldErrors({})
    setPwError(null)
    setPwSuccess(null)

    try {
      const rotated = await api.changeOwnPassword({
        currentPassword,
        newPassword,
      })
      onSessionRotated(rotated)
      setCurrentPassword("")
      setNewPassword("")
      setConfirmNewPassword("")
      setPwSuccess(t(locale, "account.changePasswordSuccess"))
      void fetchSessions()
    } catch (err) {
      const described = describeApiError(locale, err)
      if (err instanceof ApiError && err.fieldErrors) {
        const mapped = mapFieldErrors(err.fieldErrors)
        const serverFields: Record<string, string> = {}
        for (const [field, item] of Object.entries(mapped)) {
          serverFields[field] = item.detail
        }
        setPwFieldErrors(serverFields)
      }
      setPwError({ message: described.message, requestId: described.requestId })
    } finally {
      setPwSubmitting(false)
    }
  }

  const confirmRevokeSession = async () => {
    if (!revokeTarget) return
    setRevoking(true)
    setRevokeError(null)
    setSessionSuccess(null)
    const targetId = revokeTarget.id
    try {
      await api.revokeOwnSession(targetId)
      setRevokeTarget(null)
      if (targetId === currentSession.id) {
        onSelfSessionRevoked()
        return
      }
      setSessionSuccess(t(locale, "memberDetail.sessionRevoked"))
      await fetchSessions()
    } catch (err) {
      const described = describeApiError(locale, err)
      setRevokeError({ message: described.message, requestId: described.requestId })
    } finally {
      setRevoking(false)
    }
  }

  return (
    <div className="space-y-6">
      <div>
        <h1 className="text-2xl font-semibold text-[#181b19]">{t(locale, "account.title")}</h1>
        <p className="mt-1 text-sm text-[#4a534e]">{t(locale, "account.subtitle")}</p>
      </div>

      {/* 账号摘要 */}
      <section className="em-surface rounded-xl p-5">
        <h2 className="text-base font-semibold text-[#181b19]">
          {t(locale, "account.profileSection")}
        </h2>
        <dl className="mt-4 grid grid-cols-1 gap-4 sm:grid-cols-3 text-sm">
          <div className="min-w-0">
            <dt className="text-xs text-[#5b645f]">{t(locale, "memberDetail.displayName")}</dt>
            <dd className="mt-1 font-medium text-[#181b19] em-wrap-anywhere">{user.displayName}</dd>
          </div>
          <div className="min-w-0">
            <dt className="text-xs text-[#5b645f]">{t(locale, "memberDetail.username")}</dt>
            <dd className="mt-1 text-[#181b19] em-font-mono em-wrap-anywhere">@{user.username}</dd>
          </div>
          <div className="min-w-0">
            <dt className="text-xs text-[#5b645f]">{t(locale, "memberDetail.role")}</dt>
            <dd className="mt-1">
              <StatusBadge tone="accent" label={t(locale, "role.admin")} />
            </dd>
          </div>
        </dl>
      </section>

      <div className="grid grid-cols-1 gap-6 lg:grid-cols-2">
        {/* 本人改密 */}
        <section className="em-surface rounded-xl p-5">
          <h2 className="text-base font-semibold text-[#181b19]">
            {t(locale, "account.passwordSection")}
          </h2>
          <p className="mt-1 text-sm text-[#4a534e]">{t(locale, "account.passwordDesc")}</p>

          {pwSuccess ? (
            <div className="mt-4">
              <FeedbackBanner
                tone="success"
                locale={locale}
                message={pwSuccess}
                onDismiss={() => setPwSuccess(null)}
              />
            </div>
          ) : null}

          {pwError ? (
            <div className="mt-4">
              <FeedbackBanner
                tone="error"
                locale={locale}
                message={pwError.message}
                requestId={pwError.requestId}
              />
            </div>
          ) : null}

          <form className="mt-4 space-y-4" onSubmit={handlePasswordChange} noValidate>
            <TextField
              label={t(locale, "account.currentPasswordLabel")}
              value={currentPassword}
              onChange={(e) => setCurrentPassword(e.target.value)}
              error={pwFieldErrors.currentPassword}
              locale={locale}
              passwordToggle
              autoComplete="current-password"
              required
              disabled={pwSubmitting}
            />
            <TextField
              label={t(locale, "account.newPasswordLabel")}
              hint={t(locale, "setup.passwordHint")}
              value={newPassword}
              onChange={(e) => setNewPassword(e.target.value)}
              error={pwFieldErrors.newPassword}
              locale={locale}
              passwordToggle
              autoComplete="new-password"
              required
              disabled={pwSubmitting}
            />
            <TextField
              label={t(locale, "account.confirmNewPasswordLabel")}
              value={confirmNewPassword}
              onChange={(e) => setConfirmNewPassword(e.target.value)}
              error={pwFieldErrors.confirmNewPassword}
              locale={locale}
              passwordToggle
              autoComplete="new-password"
              required
              disabled={pwSubmitting}
            />
            <button type="submit" disabled={pwSubmitting} className="em-btn em-btn-primary">
              {pwSubmitting
                ? t(locale, "account.changePasswordSubmitting")
                : t(locale, "account.changePasswordSubmit")}
            </button>
          </form>
        </section>

        {/* 本人设备列表 */}
        <section className="em-surface rounded-xl p-5 flex flex-col">
          <div className="flex items-center justify-between gap-2">
            <h2 className="text-base font-semibold text-[#181b19]">
              {t(locale, "account.sessionsSection")}
            </h2>
            <button
              type="button"
              disabled={sessionsLoading}
              className="em-btn em-btn-secondary em-btn-sm"
              onClick={() => void fetchSessions()}
            >
              <RefreshIcon className="h-4 w-4" />
              <span>{t(locale, "app.refresh")}</span>
            </button>
          </div>

          {sessionSuccess ? (
            <div className="mt-4">
              <FeedbackBanner
                tone="success"
                locale={locale}
                message={sessionSuccess}
                onDismiss={() => setSessionSuccess(null)}
              />
            </div>
          ) : null}

          <div className="mt-4 flex-1">
            {sessionsLoading && sessions.length === 0 ? (
              <StatusFeedback kind="loading" locale={locale} />
            ) : sessionsError && sessions.length === 0 ? (
              <StatusFeedback
                kind={sessionsError.kind}
                locale={locale}
                description={sessionsError.message}
                requestId={sessionsError.requestId}
                onRetry={() => void fetchSessions()}
              />
            ) : sessions.length === 0 ? (
              <StatusFeedback
                kind="empty"
                locale={locale}
                title={t(locale, "account.sessionsEmptyTitle")}
                description={t(locale, "account.sessionsEmptyBody")}
                onRetry={() => void fetchSessions()}
              />
            ) : (
              <ul className="space-y-3">
                {sessions.map((sess) => {
                  const isCurrent = sess.id === currentSession.id
                  return (
                    <li
                      key={sess.id}
                      className="rounded-lg border border-[#e2e5e0] bg-[#fafaf8] p-3.5"
                    >
                      <div className="flex flex-wrap items-start justify-between gap-2">
                        <div className="flex min-w-0 items-start gap-2.5">
                          <DeviceIcon className="mt-0.5 h-4 w-4 shrink-0 text-[#4a534e]" />
                          <div className="min-w-0">
                            <div className="flex flex-wrap items-center gap-2">
                              <span className="text-sm font-medium text-[#181b19] em-wrap-anywhere">
                                {sess.deviceName || t(locale, "memberDetail.deviceUnnamed")}
                              </span>
                              {isCurrent ? (
                                <StatusBadge tone="accent" label={t(locale, "app.currentSession")} />
                              ) : null}
                            </div>
                            <div className="mt-1 flex flex-wrap gap-x-3 gap-y-1 text-xs text-[#5b645f]">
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
                            setRevokeError(null)
                            setRevokeTarget(sess)
                          }}
                        >
                          {t(locale, "memberDetail.revokeSession")}
                        </button>
                      </div>

                      <dl className="mt-2.5 grid grid-cols-1 gap-1 border-t border-[#e2e5e0] pt-2 text-xs text-[#4a534e] sm:grid-cols-2">
                        <div>
                          <span className="text-[#5b645f]">
                            {t(locale, "memberDetail.sessionAccessExp")}:{" "}
                          </span>
                          <span className="em-font-mono">
                            {formatDateTime(sess.accessExpiresAt, locale, t(locale, "app.none"))}
                          </span>
                        </div>
                        <div>
                          <span className="text-[#5b645f]">
                            {t(locale, "memberDetail.sessionAbsExp")}:{" "}
                          </span>
                          <span className="em-font-mono">
                            {formatDateTime(sess.absoluteExpiresAt, locale, t(locale, "app.none"))}
                          </span>
                        </div>
                      </dl>
                    </li>
                  )
                })}
              </ul>
            )}
          </div>
        </section>
      </div>

      <ConfirmDialog
        open={Boolean(revokeTarget)}
        locale={locale}
        title={t(locale, "confirm.revokeTitle")}
        description={t(locale, "confirm.revokeBody")}
        warning={
          revokeTarget && revokeTarget.id === currentSession.id
            ? t(locale, "confirm.revokeSelfWarning")
            : undefined
        }
        confirmLabel={t(locale, "confirm.revokeAction")}
        tone="danger"
        busy={revoking}
        errorBanner={
          revokeError ? (
            <FeedbackBanner
              tone="error"
              locale={locale}
              message={revokeError.message}
              requestId={revokeError.requestId}
            />
          ) : undefined
        }
        onCancel={() => {
          setRevokeTarget(null)
          setRevokeError(null)
        }}
        onConfirm={() => void confirmRevokeSession()}
      />
    </div>
  )
}
