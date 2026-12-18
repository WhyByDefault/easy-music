import { useState, type FormEvent } from "react"
import type { AuthSessionResponse } from "../../contract/wire.ts"
import { LocaleSwitch } from "../components/AppShell.tsx"
import { TextField } from "../components/FormField.tsx"
import { BrandMark } from "../components/Icons.tsx"
import { describeApiError, FeedbackBanner } from "../components/StatusFeedback.tsx"
import { ApiError, type AdminApiClient } from "../lib/api.ts"
import { t, translateValidation, type Locale } from "../lib/i18n.ts"
import {
  mapFieldErrors,
  normalizeUsernameInput,
  validateConfirmPassword,
  validateDisplayName,
  validateNewPassword,
  validateNewUsername,
  validateSetupToken,
} from "../lib/validation.ts"

interface SetupPageProps {
  api: AdminApiClient
  locale: Locale
  onLocaleChange: (next: Locale) => void
  onInitializedAndSignedIn: (resp: AuthSessionResponse) => void
  onAlreadyInitialized: () => void
}

export function SetupPage({
  api,
  locale,
  onLocaleChange,
  onInitializedAndSignedIn,
  onAlreadyInitialized,
}: SetupPageProps) {
  const [setupToken, setSetupToken] = useState("")
  const [username, setUsername] = useState("")
  const [displayName, setDisplayName] = useState("")
  const [password, setPassword] = useState("")
  const [confirmPassword, setConfirmPassword] = useState("")
  const [submitting, setSubmitting] = useState(false)
  const [fieldErrors, setFieldErrors] = useState<Record<string, string>>({})
  const [formError, setFormError] = useState<{
    message: string
    requestId?: string
    alreadyInitialized?: boolean
  } | null>(null)

  const handleSubmit = async (event: FormEvent<HTMLFormElement>) => {
    event.preventDefault()
    const nextErrors: Record<string, string> = {}

    const tokenErr = validateSetupToken(setupToken)
    if (tokenErr) nextErrors.setupToken = translateValidation(locale, tokenErr)

    const userErr = validateNewUsername(username)
    if (userErr) nextErrors.username = translateValidation(locale, userErr)

    const displayErr = validateDisplayName(displayName)
    if (displayErr) nextErrors.displayName = translateValidation(locale, displayErr)

    const passErr = validateNewPassword(password)
    if (passErr) nextErrors.password = translateValidation(locale, passErr)

    const confirmErr = validateConfirmPassword(password, confirmPassword)
    if (confirmErr) nextErrors.confirmPassword = translateValidation(locale, confirmErr)

    if (Object.keys(nextErrors).length > 0) {
      setFieldErrors(nextErrors)
      setFormError(null)
      return
    }

    setSubmitting(true)
    setFieldErrors({})
    setFormError(null)

    try {
      const resp = await api.bootstrapAdmin({
        setupToken: setupToken.trim(),
        username: normalizeUsernameInput(username),
        password,
        displayName: displayName.trim() || undefined,
      })
      onInitializedAndSignedIn(resp)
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
        alreadyInitialized: err instanceof ApiError && err.code === "already_initialized",
      })
    } finally {
      setSubmitting(false)
    }
  }

  return (
    <div className="min-h-[100dvh] bg-[#f7f7f5] px-4 py-8 sm:px-6 em-safe-top em-safe-bottom">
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
          <h1 className="text-xl font-semibold text-[#181b19]">{t(locale, "setup.title")}</h1>
          <p className="mt-2 text-sm text-[#4a534e]">{t(locale, "setup.description")}</p>

          {formError ? (
            <div className="mt-4">
              <FeedbackBanner
                tone="error"
                locale={locale}
                message={formError.message}
                requestId={formError.requestId}
                action={
                  formError.alreadyInitialized ? (
                    <button
                      type="button"
                      className="em-btn em-btn-secondary em-btn-sm"
                      onClick={onAlreadyInitialized}
                    >
                      {t(locale, "setup.alreadyInitializedAction")}
                    </button>
                  ) : undefined
                }
              />
            </div>
          ) : null}

          <form className="mt-5 space-y-4" onSubmit={handleSubmit} noValidate>
            <TextField
              label={t(locale, "setup.tokenLabel")}
              hint={t(locale, "setup.tokenHint")}
              placeholder={t(locale, "setup.tokenPlaceholder")}
              value={setupToken}
              onChange={(e) => setSetupToken(e.target.value)}
              error={fieldErrors.setupToken}
              autoComplete="off"
              spellCheck={false}
              required
              disabled={submitting}
              className="em-font-mono"
            />

            <TextField
              label={t(locale, "setup.usernameLabel")}
              hint={t(locale, "setup.usernameHint")}
              placeholder={t(locale, "setup.usernamePlaceholder")}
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
              label={t(locale, "setup.displayNameLabel")}
              placeholder={t(locale, "setup.displayNamePlaceholder")}
              value={displayName}
              onChange={(e) => setDisplayName(e.target.value)}
              error={fieldErrors.displayName}
              autoComplete="name"
              disabled={submitting}
            />

            <TextField
              label={t(locale, "setup.passwordLabel")}
              hint={t(locale, "setup.passwordHint")}
              placeholder={t(locale, "setup.passwordPlaceholder")}
              value={password}
              onChange={(e) => setPassword(e.target.value)}
              error={fieldErrors.password}
              locale={locale}
              passwordToggle
              autoComplete="new-password"
              required
              disabled={submitting}
            />

            <TextField
              label={t(locale, "setup.confirmPasswordLabel")}
              placeholder={t(locale, "setup.confirmPasswordPlaceholder")}
              value={confirmPassword}
              onChange={(e) => setConfirmPassword(e.target.value)}
              error={fieldErrors.confirmPassword}
              locale={locale}
              passwordToggle
              autoComplete="new-password"
              required
              disabled={submitting}
            />

            <div className="pt-2">
              <button
                type="submit"
                disabled={submitting}
                className="em-btn em-btn-primary w-full"
              >
                {submitting ? t(locale, "setup.submitting") : t(locale, "setup.submit")}
              </button>
            </div>
          </form>
        </main>
      </div>
    </div>
  )
}
