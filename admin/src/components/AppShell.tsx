import { useEffect, useRef, useState, type ReactNode } from "react"
import type { AuthUser, ServiceInfo } from "../../contract/wire.ts"
import { t, type Locale } from "../lib/i18n.ts"
import type { ProtectedAdminRoute } from "../lib/router.ts"
import { acquireScrollLock } from "../lib/scrollLock.ts"
import {
  AuditIcon,
  BrandMark,
  CloseIcon,
  FolderIcon,
  GlobeIcon,
  LogoutIcon,
  MenuIcon,
  MusicIcon,
  OverviewIcon,
  UsersIcon,
  UserShieldIcon,
} from "./Icons.tsx"

interface LocaleSwitchProps {
  locale: Locale
  onChange: (next: Locale) => void
}

export function LocaleSwitch({ locale, onChange }: LocaleSwitchProps) {
  return (
    <div
      className="inline-flex items-center rounded-lg border border-[#c7cec9] bg-white p-0.5"
      role="group"
      aria-label={t(locale, "app.languageLabel")}
    >
      <button
        type="button"
        aria-pressed={locale === "zh-CN"}
        className={`flex min-h-10 items-center gap-1 rounded-md px-3 text-xs font-medium transition-colors ${
          locale === "zh-CN"
            ? "bg-[#0f6b64] text-white"
            : "text-[#4a534e] hover:bg-[#f1f2ef] hover:text-[#181b19]"
        }`}
        onClick={() => onChange("zh-CN")}
      >
        <GlobeIcon className="h-3.5 w-3.5" />
        <span>中</span>
      </button>
      <button
        type="button"
        aria-pressed={locale === "en"}
        className={`flex min-h-10 items-center rounded-md px-3 text-xs font-medium transition-colors ${
          locale === "en"
            ? "bg-[#0f6b64] text-white"
            : "text-[#4a534e] hover:bg-[#f1f2ef] hover:text-[#181b19]"
        }`}
        onClick={() => onChange("en")}
      >
        <span>EN</span>
      </button>
    </div>
  )
}

interface AppShellProps {
  locale: Locale
  onLocaleChange: (next: Locale) => void
  route: ProtectedAdminRoute
  onNavigate: (route: ProtectedAdminRoute) => void
  user: AuthUser
  serviceInfo: ServiceInfo | null
  signingOut: boolean
  onSignOut: () => void
  children: ReactNode
}

/**
 * 公共应用外壳样板：桌面固定侧栏 + 375px 窄屏抽屉导航，仅暴露已上线的 P1-12/P1-13 功能分区。
 */
export function AppShell({
  locale,
  onLocaleChange,
  route,
  onNavigate,
  user,
  serviceInfo,
  signingOut,
  onSignOut,
  children,
}: AppShellProps) {
  const [drawerOpen, setDrawerOpen] = useState(false)
  const menuBtnRef = useRef<HTMLButtonElement>(null)
  const closeDrawerRef = useRef<HTMLButtonElement>(null)

  useEffect(() => {
    if (!drawerOpen) return
    const releaseScrollLock = acquireScrollLock()
    const raf = window.requestAnimationFrame(() => closeDrawerRef.current?.focus())
    const onKeyDown = (event: KeyboardEvent) => {
      if (event.key === "Escape") {
        event.preventDefault()
        setDrawerOpen(false)
      }
    }
    document.addEventListener("keydown", onKeyDown)
    return () => {
      window.cancelAnimationFrame(raf)
      document.removeEventListener("keydown", onKeyDown)
      releaseScrollLock()
      menuBtnRef.current?.focus()
    }
  }, [drawerOpen])

  const navItems: Array<{
    route: ProtectedAdminRoute
    label: string
    icon: ReactNode
  }> = [
    {
      route: "/admin/overview",
      label: t(locale, "nav.overview"),
      icon: <OverviewIcon className="h-4 w-4 shrink-0" />,
    },
    {
      route: "/admin/sources",
      label: t(locale, "nav.sources"),
      icon: <FolderIcon className="h-4 w-4 shrink-0" />,
    },
    {
      route: "/admin/catalog",
      label: t(locale, "nav.catalog"),
      icon: <MusicIcon className="h-4 w-4 shrink-0" />,
    },
    {
      route: "/admin/users",
      label: t(locale, "nav.users"),
      icon: <UsersIcon className="h-4 w-4 shrink-0" />,
    },
    {
      route: "/admin/audit",
      label: t(locale, "nav.audit"),
      icon: <AuditIcon className="h-4 w-4 shrink-0" />,
    },
    {
      route: "/admin/account",
      label: t(locale, "nav.account"),
      icon: <UserShieldIcon className="h-4 w-4 shrink-0" />,
    },
  ]

  const renderSidebarBody = (onItemClick?: () => void) => (
    <div className="flex h-full flex-col">
      <div className="flex items-center gap-3 border-b border-[#e2e5e0] px-4 py-4">
        <BrandMark className="h-8 w-8 shrink-0" />
        <div className="min-w-0">
          <div className="truncate text-sm font-semibold text-[#181b19]">
            {t(locale, "app.name")}
          </div>
          <div className="truncate text-xs text-[#5b645f]">{t(locale, "app.subtitle")}</div>
        </div>
      </div>

      <nav aria-label={t(locale, "nav.sectionLabel")} className="flex-1 space-y-1 p-3">
        {navItems.map((item) => (
          <button
            key={item.route}
            type="button"
            className="em-nav-item"
            aria-current={route === item.route ? "page" : undefined}
            onClick={() => {
              onNavigate(item.route)
              onItemClick?.()
            }}
          >
            {item.icon}
            <span className="truncate">{item.label}</span>
          </button>
        ))}
      </nav>

      <div className="border-t border-[#e2e5e0] p-3 space-y-3">
        <div className="rounded-lg bg-[#f7f7f5] px-3 py-2.5 border border-[#e2e5e0]">
          <div className="text-[11px] font-medium text-[#5b645f]">
            {t(locale, "app.signedInAs")}
          </div>
          <div className="mt-0.5 truncate text-sm font-semibold text-[#181b19]">
            {user.displayName}
          </div>
          <div className="truncate text-xs text-[#4a534e] em-font-mono">@{user.username}</div>
          {serviceInfo ? (
            <div className="mt-1.5 text-[11px] text-[#5b645f] em-font-mono">
              {t(locale, "app.versionLabel")}: {serviceInfo.version}
            </div>
          ) : null}
        </div>
        <button
          type="button"
          disabled={signingOut}
          className="em-btn em-btn-secondary w-full"
          onClick={onSignOut}
        >
          <LogoutIcon className="h-4 w-4" />
          <span>{signingOut ? t(locale, "app.signingOut") : t(locale, "app.signOut")}</span>
        </button>
      </div>
    </div>
  )

  return (
    <div className="min-h-[100dvh] bg-[#f7f7f5] text-[#181b19]">
      <a
        href="#admin-main"
        className="sr-only focus:not-sr-only focus:fixed focus:left-4 focus:top-4 focus:z-50 focus:rounded-lg focus:bg-[#0f6b64] focus:px-4 focus:py-2 focus:text-sm focus:font-medium focus:text-white"
      >
        {t(locale, "app.skipToMain")}
      </a>

      {/* 桌面固定侧栏 */}
      <aside className="hidden md:fixed md:inset-y-0 md:left-0 md:flex md:w-60 md:flex-col md:border-r md:border-[#e2e5e0] md:bg-white">
        {renderSidebarBody()}
      </aside>

      {/* 手机抽屉导航 */}
      {drawerOpen ? (
        <div
          className="fixed inset-0 z-40 flex bg-[#181b19]/50 md:hidden"
          role="presentation"
          onMouseDown={(event) => {
            if (event.target === event.currentTarget) {
              setDrawerOpen(false)
            }
          }}
        >
          <div
            role="dialog"
            aria-modal="true"
            aria-label={t(locale, "nav.sectionLabel")}
            className="relative flex h-[100dvh] w-72 max-w-[85vw] flex-col bg-white shadow-xl em-safe-top em-safe-bottom"
          >
            <button
              ref={closeDrawerRef}
              type="button"
              aria-label={t(locale, "app.menuClose")}
              className="absolute right-2 top-2.5 flex h-11 w-11 items-center justify-center rounded-lg text-[#4a534e] hover:bg-[#f1f2ef] hover:text-[#181b19]"
              onClick={() => setDrawerOpen(false)}
            >
              <CloseIcon className="h-5 w-5" />
            </button>
            {renderSidebarBody(() => setDrawerOpen(false))}
          </div>
        </div>
      ) : null}

      {/* 主内容列 */}
      <div className="flex min-h-[100dvh] flex-col md:pl-60">
        <header className="sticky top-0 z-30 flex h-14 items-center justify-between gap-3 border-b border-[#e2e5e0] bg-white/95 px-4 backdrop-blur md:px-6 em-safe-top">
          <div className="flex min-w-0 items-center gap-2">
            <button
              ref={menuBtnRef}
              type="button"
              aria-label={t(locale, "app.menuOpen")}
              aria-expanded={drawerOpen}
              className="flex h-11 w-11 -ml-2 items-center justify-center rounded-lg text-[#181b19] hover:bg-[#f1f2ef] md:hidden"
              onClick={() => setDrawerOpen(true)}
            >
              <MenuIcon className="h-5 w-5" />
            </button>
            <div className="flex min-w-0 items-center gap-2 md:hidden">
              <BrandMark className="h-7 w-7 shrink-0" />
              <span className="truncate text-sm font-semibold text-[#181b19]">
                {t(locale, "app.name")}
              </span>
            </div>
          </div>

          <div className="flex items-center gap-2">
            <LocaleSwitch locale={locale} onChange={onLocaleChange} />
          </div>
        </header>

        <main id="admin-main" className="mx-auto w-full max-w-5xl flex-1 px-4 py-6 md:px-8 em-safe-bottom">
          {children}
        </main>
      </div>
    </div>
  )
}
