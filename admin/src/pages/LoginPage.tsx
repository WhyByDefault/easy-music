import { useState, type FormEvent } from "react"
import type { AuthSessionResponse } from "../../contract/wire.ts"
import { LocaleSwitch } from "../components/AppShell.tsx"
import { TextField } from "../components/FormField.tsx"
import { BrandMark } from "../components/Icons.tsx"
import { describeApiError, FeedbackBanner } from "../components/StatusFeedback.tsx"
import { ApiError, type AdminApiClient } from "../lib/api.ts"
import { t, translateValidation, type Locale } from "../lib/i18n.ts"
import { mapFieldErrors, validateCurrentPassword, validateLoginUsername } from "../lib/validation.ts"

interface LoginPageProps {
  api: AdminApiClient
  locale: Locale
  onLocaleChange: (next: Locale) => void
  sessionNotice?: string | null
  onDismissNotice?: () => void
  onLoggedIn: (resp: AuthSessionResponse) => void
}

export function LoginPage({
  api,
  locale,
  onLocaleChange,
  sessionNotice,
  onDismissNotice,
  onLoggedIn,
}: LoginPageProps) {
  const [username, setUsername] = useState("")
  const [password, setPassword] = useState("")
  const [submitting, setSubmitting] = useState(false)
  const [fieldErrors, setFieldErrors] = useState<Record<string, string>>({})
  const [formError, setFormError] = useState<{ message: string; requestId?: string } | null>(null)

  const handleSubmit = async (event: FormEvent<HTMLFormElement>) => {
    event.preventDefault()
    const nextErrors: Record<string, string> = {}

    const userErr = validateLoginUsername(username)
    if (userErr) nextErrors.username = translateValidation(locale, userErr)

    const passErr = validateCurrentPassword(password)
    if (passErr) nextErrors.password = translateValidation(locale, passErr)

    if (Object.keys(nextErrors).length > 0) {
      setFieldErrors(nextErrors)
      setFormError(null)
      return
    }

    setSubmitting(true)
    setFieldErrors({})
    setFormError(null)

    try {
      const resp = await api.login({
        username: username.trim(),
        password,
      })
      onLoggedIn(resp)
    } catch (err) {
      const described = describeApiError(locale, err)
      if (err instanceof ApiError && err.fieldErrors) {
        const mapped = mapFieldErrors(err.fieldErrors)
        const serverFields: Record<string, string> = {}
        for (const [field, item] of Object.entries(mapped)) {
          serverFields[field] = item.detail
        }
        setFieldErrors(serverFields)
      }
      setFormError({
        message: described.message,
        requestId: described.requestId,
      })
    } finally {
      setSubmitting(false)
    }
  }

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

        <main className="em-surface rounded-xl p-6 sm:p-7">
          <h1 className="text-xl font-semibold text-[#181b19]">{t(locale, "login.title")}</h1>
          <p className="mt-2 text-sm text-[#4a534e]">{t(locale, "login.description")}</p>

          {sessionNotice ? (
            <div className="mt-4">
              <FeedbackBanner
                tone="warning"
                locale={locale}
                message={sessionNotice}
                onDismiss={onDismissNotice}
              />
            </div>
          ) : null}

          {formError ? (
            <div className="mt-4">
              <FeedbackBanner
                tone="error"
                locale={locale}
                message={formError.message}
                requestId={formError.requestId}
              />
            </div>
          ) : null}

          <form className="mt-5 space-y-4" onSubmit={handleSubmit} noValidate>
            <TextField
              label={t(locale, "login.usernameLabel")}
              placeholder={t(locale, "login.usernamePlaceholder")}
              value={username}
              onChange={(e) => setUsername(e.target.value)}
              error={fieldErrors.username}
              autoComplete="username"
              autoCapitalize="none"
              spellCheck={false}
              required
              disabled={submitting}
            />

            <TextField
              label={t(locale, "login.passwordLabel")}
              placeholder={t(locale, "login.passwordPlaceholder")}
              value={password}
              onChange={(e) => setPassword(e.target.value)}
              error={fieldErrors.password}
              locale={locale}
              passwordToggle
              autoComplete="current-password"
              required
              disabled={submitting}
            />

            <div className="pt-2">
              <button
                type="submit"
                disabled={submitting}
                className="em-btn em-btn-primary w-full"
              >
                {submitting ? t(locale, "login.submitting") : t(locale, "login.submit")}
              </button>
            </div>
          </form>
        </main>
      </div>
    </div>
  )
}
