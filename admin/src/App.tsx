import { useCallback, useEffect, useMemo, useReducer, useRef, useState } from "react"
import type {
  AdminStatus,
  AuditSummary,
  AuthSessionResponse,
  AuthUser,
  ServiceInfo,
  SessionMeta,
} from "../contract/wire.ts"
import { AppShell, LocaleSwitch } from "./components/AppShell.tsx"
import { BrandMark } from "./components/Icons.tsx"
import { describeApiError, StatusFeedback } from "./components/StatusFeedback.tsx"
import { ApiError, createAdminApiClient } from "./lib/api.ts"
import { persistLocale, resolveInitialLocale, t, type Locale } from "./lib/i18n.ts"
import {
  resolveRouteGuard,
  type AdminRoute,
  type ProtectedAdminRoute,
} from "./lib/router.ts"
import {
  appSessionReducer,
  createInitialAppSessionState,
} from "./lib/sessionStore.ts"
import { AccountPage } from "./pages/AccountPage.tsx"
import { AuditPage } from "./pages/AuditPage.tsx"
import { CatalogPage } from "./pages/CatalogPage.tsx"
import { ForbiddenPage } from "./pages/ForbiddenPage.tsx"
import { LoginPage } from "./pages/LoginPage.tsx"
import { OverviewPage } from "./pages/OverviewPage.tsx"
import { SetupPage } from "./pages/SetupPage.tsx"
import { clearActiveScanStorage, SourcesPage } from "./pages/SourcesPage.tsx"
import { UsersPage } from "./pages/UsersPage.tsx"

export function App() {
  const [locale, setLocale] = useState<Locale>(() =>
    resolveInitialLocale(
      typeof window !== "undefined" ? window.localStorage : null,
      typeof navigator !== "undefined" ? navigator.language : null,
    ),
  )

  const [state, dispatch] = useReducer(appSessionReducer, undefined, createInitialAppSessionState)
  const [pathname, setPathname] = useState<string>(() =>
    typeof window !== "undefined" ? window.location.pathname : "/admin/",
  )
  const [pendingNext, setPendingNext] = useState<ProtectedAdminRoute | null>(null)
  const [bootError, setBootError] = useState<{
    kind: "error" | "aborted"
    message: string
    requestId?: string
  } | null>(null)
  const [loginNotice, setLoginNotice] = useState<string | null>(null)
  const [signingOut, setSigningOut] = useState(false)

  const localeRef = useRef(locale)
  localeRef.current = locale

  const handleLocaleChange = useCallback((next: Locale) => {
    setLocale(next)
    if (typeof window !== "undefined") {
      persistLocale(window.localStorage, next)
    }
  }, [])

  useEffect(() => {
    if (typeof document !== "undefined") {
      document.documentElement.lang = locale
    }
  }, [locale])

  useEffect(() => {
    const onPopState = () => {
      setPathname(window.location.pathname)
    }
    window.addEventListener("popstate", onPopState)
    return () => window.removeEventListener("popstate", onPopState)
  }, [])

  const navigate = useCallback((target: AdminRoute, replace = false) => {
    if (typeof window !== "undefined" && window.location.pathname !== target) {
      if (replace) {
        window.history.replaceState(null, "", target)
      } else {
        window.history.pushState(null, "", target)
      }
    }
    setPathname(target)
  }, [])

  const api = useMemo(
    () =>
      createAdminApiClient({
        onSessionRotated: (resp) => {
          dispatch({
            type: "UPDATE_CURRENT_SESSION",
            user: resp.user,
            session: resp.session,
          })
        },
        onAuthInvalidated: (reason) => {
          clearActiveScanStorage()
          if (reason === "forbidden") {
            dispatch({ type: "CLEAR_PROTECTED_ON_FORBIDDEN" })
          } else {
            setLoginNotice(t(localeRef.current, "login.sessionExpiredNotice"))
            dispatch({ type: "CLEAR_PROTECTED_ON_UNAUTHORIZED" })
          }
        },
      }),
    [],
  )

  const bootstrapSession = useCallback(async () => {
    setBootError(null)
    try {
      const [status, info] = await Promise.all([
        api.getBootstrapStatus(),
        api.getServiceInfo().catch(() => null as ServiceInfo | null),
      ])

      if (!status.initialized) {
        dispatch({ type: "SET_UNINITIALIZED", serviceInfo: info })
        return
      }

      const isUnauthenticatedBootErr = (err: unknown): boolean =>
        err instanceof ApiError &&
        (err.status === 401 || (err.status === 403 && err.code === "csrf_rejected"))

      try {
        const me = await api.getMe()
        if (me.user.role !== "admin") {
          dispatch({
            type: "SET_FORBIDDEN",
            user: me.user,
            session: me.session,
            serviceInfo: info,
          })
          return
        }
        try {
          const adminStatus = await api.getAdminStatus()
          dispatch({
            type: "SET_AUTHENTICATED",
            user: me.user,
            session: me.session,
            adminStatus,
            serviceInfo: info,
          })
        } catch (adminErr) {
          if (adminErr instanceof ApiError && adminErr.status === 403 && adminErr.code === "forbidden") {
            dispatch({
              type: "SET_FORBIDDEN",
              user: me.user,
              session: me.session,
              serviceInfo: info,
            })
            return
          }
          if (isUnauthenticatedBootErr(adminErr)) {
            api.clearCachedCsrf()
            dispatch({ type: "SET_UNAUTHENTICATED", serviceInfo: info })
            return
          }
          throw adminErr
        }
      } catch (meErr) {
        if (isUnauthenticatedBootErr(meErr)) {
          api.clearCachedCsrf()
          dispatch({ type: "SET_UNAUTHENTICATED", serviceInfo: info })
          return
        }
        throw meErr
      }
    } catch (err) {
      setBootError(describeApiError(localeRef.current, err))
    }
  }, [api])

  useEffect(() => {
    void bootstrapSession()
  }, [bootstrapSession])

  // 路由守卫同步：任何阶段或 URL 变更均经由 resolveRouteGuard 强制落位
  const guarded = useMemo(() => {
    if (state.phase === "booting") return null
    return resolveRouteGuard(pathname, state.phase, pendingNext)
  }, [pathname, state.phase, pendingNext])

  useEffect(() => {
    if (!guarded) return
    if (guarded.preserveNext && guarded.preserveNext !== pendingNext) {
      setPendingNext(guarded.preserveNext)
    }
    if (guarded.target !== pathname) {
      navigate(guarded.target, true)
    }
    if (state.phase === "authenticated" && pendingNext && guarded.target === pendingNext) {
      setPendingNext(null)
    }
  }, [guarded, pathname, pendingNext, navigate, state.phase])

  const completeAuthenticatedEntry = useCallback(
    async (resp: AuthSessionResponse) => {
      setLoginNotice(null)
      if (resp.user.role !== "admin") {
        dispatch({
          type: "SET_FORBIDDEN",
          user: resp.user,
          session: resp.session,
        })
        navigate("/admin/forbidden", true)
        return
      }
      try {
        const adminStatus = await api.getAdminStatus()
        dispatch({
          type: "SET_AUTHENTICATED",
          user: resp.user,
          session: resp.session,
          adminStatus,
        })
      } catch (err) {
        if (err instanceof ApiError && err.status === 401) {
          dispatch({ type: "SET_UNAUTHENTICATED" })
          return
        }
        if (err instanceof ApiError && err.status === 403 && err.code === "forbidden") {
          dispatch({
            type: "SET_FORBIDDEN",
            user: resp.user,
            session: resp.session,
          })
          return
        }
        // 非 401/403 瞬时错误时允许进入管理视图，但不伪造统计数（留空由页内拉取或重试）
        dispatch({
          type: "SET_AUTHENTICATED",
          user: resp.user,
          session: resp.session,
          adminStatus: null,
        })
      }
    },
    [api, navigate],
  )

  const handleSignOut = useCallback(async () => {
    setSigningOut(true)
    try {
      await api.logout()
    } catch {
      // 会话可能已在服务端失效，仍必须清空本地受保护状态
    } finally {
      clearActiveScanStorage()
      api.clearCachedCsrf()
      setSigningOut(false)
      setLoginNotice(null)
      dispatch({ type: "LOGOUT_COMPLETE" })
      navigate("/admin/login", true)
    }
  }, [api, navigate])

  const handleSelfSessionRevoked = useCallback(() => {
    clearActiveScanStorage()
    api.clearCachedCsrf()
    setLoginNotice(t(localeRef.current, "login.sessionExpiredNotice"))
    dispatch({ type: "CLEAR_PROTECTED_ON_UNAUTHORIZED" })
    navigate("/admin/login", true)
  }, [api, navigate])

  const handleAdminStatusLoaded = useCallback((adminStatus: AdminStatus) => {
    dispatch({ type: "SET_ADMIN_STATUS", adminStatus })
  }, [])

  const handleMembersLoaded = useCallback(
    (items: AuthUser[], nextCursor: string | null, append: boolean) => {
      dispatch({ type: "SET_MEMBERS", items, nextCursor, append })
    },
    [],
  )

  const handleMemberStatusPatched = useCallback(
    (memberId: string, status: "active" | "disabled") => {
      dispatch({ type: "PATCH_MEMBER_STATUS", memberId, status })
    },
    [],
  )

  const handleSelectMember = useCallback((memberId: string | null) => {
    dispatch({ type: "SELECT_MEMBER", memberId })
  }, [])

  const handleMemberSessionsLoaded = useCallback((memberId: string, items: SessionMeta[]) => {
    dispatch({ type: "SET_MEMBER_SESSIONS", memberId, items })
  }, [])

  const handleOwnSessionsLoaded = useCallback((items: SessionMeta[]) => {
    dispatch({ type: "SET_OWN_SESSIONS", items })
  }, [])

  const handleAuditLoaded = useCallback(
    (items: AuditSummary[], nextCursor: string | null, append: boolean) => {
      dispatch({ type: "SET_AUDIT", items, nextCursor, append })
    },
    [],
  )

  const handleSessionRotated = useCallback((resp: AuthSessionResponse) => {
    dispatch({
      type: "UPDATE_CURRENT_SESSION",
      user: resp.user,
      session: resp.session,
    })
  }, [])

  if (state.phase === "booting") {
    return (
      <div className="min-h-[100dvh] bg-[#f7f7f5] px-4 py-12">
        <div className="mx-auto max-w-md space-y-6">
          <div className="flex items-center justify-between gap-3">
            <div className="flex items-center gap-3">
              <BrandMark className="h-9 w-9" />
              <span className="text-sm font-semibold text-[#181b19]">{t(locale, "app.name")}</span>
            </div>
            <LocaleSwitch locale={locale} onChange={handleLocaleChange} />
          </div>
          <div className="em-surface rounded-xl p-6">
            {bootError ? (
              <StatusFeedback
                kind={bootError.kind}
                locale={locale}
                description={bootError.message}
                requestId={bootError.requestId}
                onRetry={() => void bootstrapSession()}
              />
            ) : (
              <div className="space-y-3">
                <p className="text-sm font-medium text-[#4a534e]">{t(locale, "app.loading")}</p>
                <StatusFeedback kind="loading" locale={locale} />
              </div>
            )}
          </div>
        </div>
      </div>
    )
  }

  if (state.phase === "uninitialized") {
    return (
      <SetupPage
        api={api}
        locale={locale}
        onLocaleChange={handleLocaleChange}
        onInitializedAndSignedIn={(resp) => void completeAuthenticatedEntry(resp)}
        onAlreadyInitialized={() => {
          dispatch({ type: "SET_UNAUTHENTICATED" })
          navigate("/admin/login", true)
        }}
      />
    )
  }

  if (state.phase === "forbidden") {
    return (
      <ForbiddenPage
        locale={locale}
        onLocaleChange={handleLocaleChange}
        user={state.user}
        signingOut={signingOut}
        onSignOut={() => void handleSignOut()}
      />
    )
  }

  if (state.phase === "unauthenticated" || !state.user || !state.session) {
    return (
      <LoginPage
        api={api}
        locale={locale}
        onLocaleChange={handleLocaleChange}
        sessionNotice={loginNotice}
        onDismissNotice={() => setLoginNotice(null)}
        onLoggedIn={(resp) => void completeAuthenticatedEntry(resp)}
      />
    )
  }

  const activeRoute: ProtectedAdminRoute =
    guarded &&
    (guarded.target === "/admin/overview" ||
      guarded.target === "/admin/sources" ||
      guarded.target === "/admin/catalog" ||
      guarded.target === "/admin/users" ||
      guarded.target === "/admin/audit" ||
      guarded.target === "/admin/account")
      ? guarded.target
      : "/admin/users"

  return (
    <AppShell
      locale={locale}
      onLocaleChange={handleLocaleChange}
      route={activeRoute}
      onNavigate={(next) => navigate(next)}
      user={state.user}
      serviceInfo={state.serviceInfo}
      signingOut={signingOut}
      onSignOut={() => void handleSignOut()}
    >
      {activeRoute === "/admin/overview" ? (
        <OverviewPage api={api} locale={locale} onNavigate={(next) => navigate(next)} />
      ) : activeRoute === "/admin/sources" ? (
        <SourcesPage api={api} locale={locale} />
      ) : activeRoute === "/admin/catalog" ? (
        <CatalogPage api={api} locale={locale} />
      ) : activeRoute === "/admin/users" ? (
        <UsersPage
          api={api}
          locale={locale}
          currentUser={state.user}
          currentSession={state.session}
          adminStatus={state.protectedData.adminStatus}
          members={state.protectedData.members}
          nextCursor={state.protectedData.membersNextCursor}
          selectedMemberId={state.protectedData.selectedMemberId}
          memberSessions={state.protectedData.memberSessions}
          onAdminStatusLoaded={handleAdminStatusLoaded}
          onMembersLoaded={handleMembersLoaded}
          onMemberStatusPatched={handleMemberStatusPatched}
          onSelectMember={handleSelectMember}
          onMemberSessionsLoaded={handleMemberSessionsLoaded}
          onSelfSessionRevoked={handleSelfSessionRevoked}
        />
      ) : activeRoute === "/admin/audit" ? (
        <AuditPage
          api={api}
          locale={locale}
          items={state.protectedData.auditItems}
          nextCursor={state.protectedData.auditNextCursor}
          onLoaded={handleAuditLoaded}
        />
      ) : (
        <AccountPage
          api={api}
          locale={locale}
          user={state.user}
          currentSession={state.session}
          sessions={state.protectedData.ownSessions}
          onSessionsLoaded={handleOwnSessionsLoaded}
          onSessionRotated={handleSessionRotated}
          onSelfSessionRevoked={handleSelfSessionRevoked}
        />
      )}
    </AppShell>
  )
}
