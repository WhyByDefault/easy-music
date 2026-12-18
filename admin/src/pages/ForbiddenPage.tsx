import type { AuthUser } from "../../contract/wire.ts"
import { LocaleSwitch } from "../components/AppShell.tsx"
import { BrandMark, LockIcon, LogoutIcon } from "../components/Icons.tsx"
import { t, type Locale } from "../lib/i18n.ts"

interface ForbiddenPageProps {
  locale: Locale
  onLocaleChange: (next: Locale) => void
  user: AuthUser | null
  signingOut: boolean
  onSignOut: () => void
}

export function ForbiddenPage({
  locale,
  onLocaleChange,
  user,
  signingOut,
  onSignOut,
}: ForbiddenPageProps) {
  return (
    <div className="min-h-[100dvh] bg-[#f7f7f5] px-4 py-10 sm:px-6 em-safe-top em-safe-bottom">
      <div className="mx-auto flex w-full max-w-md flex-col gap-6">
        <div className="flex items-center justify-between gap-3">
          <div className="flex items-center gap-3 min-w-0">
            <BrandMark className="h-9 w-9 shrink-0" />
            <div className="min-w-0">
              <div className="truncate text-sm font-semibold text-[#181b19]">
                {t(locale, "app.name")}
              </div>
              <div className="truncate text-xs text-[#5b645f]">{t(locale, "app.subtitle")}</div>
            </div>
          </div>
          <LocaleSwitch locale={locale} onChange={onLocaleChange} />
        </div>

        <main className="em-surface rounded-xl p-6 sm:p-7" role="alert">
          <div className="flex h-12 w-12 items-center justify-center rounded-full border border-[#fecaca] bg-[#fef2f2] text-[#b42318]">
            <LockIcon className="h-5 w-5" />
          </div>
          <h1 className="mt-4 text-xl font-semibold text-[#181b19]">
            {t(locale, "forbidden.title")}
          </h1>
          <p className="mt-2 text-sm text-[#4a534e]">{t(locale, "forbidden.description")}</p>

          {user ? (
            <div className="mt-4 rounded-lg border border-[#e2e5e0] bg-[#f7f7f5] px-4 py-3 text-sm">
              <div className="text-xs text-[#5b645f]">{t(locale, "forbidden.accountSummary")}</div>
              <div className="mt-1 font-medium text-[#181b19] em-wrap-anywhere">
                {user.displayName}{" "}
                <span className="text-xs text-[#4a534e] em-font-mono">(@{user.username})</span>
              </div>
            </div>
          ) : null}

          <div className="mt-6">
            <button
              type="button"
              disabled={signingOut}
              className="em-btn em-btn-primary w-full"
              onClick={onSignOut}
            >
              <LogoutIcon className="h-4 w-4" />
              <span>
                {signingOut ? t(locale, "app.signingOut") : t(locale, "forbidden.signOutAction")}
              </span>
            </button>
          </div>
        </main>
      </div>
    </div>
  )
}
