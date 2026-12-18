import type { ReactNode } from "react"
import type { ApiError } from "../lib/api.ts"
import { t, translateProblemCode, type Locale } from "../lib/i18n.ts"
import { AlertTriangleIcon, CheckCircleIcon, LockIcon, RefreshIcon, SearchIcon, XCircleIcon } from "./Icons.tsx"

export type FeedbackStateKind = "loading" | "empty" | "no-match" | "error" | "aborted" | "forbidden"

interface StatusFeedbackProps {
  kind: FeedbackStateKind
  locale: Locale
  title?: string
  description?: string
  requestId?: string
  action?: ReactNode
  onRetry?: () => void
}

/**
 * 公共反馈样板：明确区分加载骨架、空态、无匹配、失败（含追踪号与重试）、请求中断与权限拒绝。
 */
export function StatusFeedback({
  kind,
  locale,
  title,
  description,
  requestId,
  action,
  onRetry,
}: StatusFeedbackProps) {
  if (kind === "loading") {
    return (
      <div className="space-y-3 p-4" role="status" aria-live="polite" aria-label={t(locale, "app.loading")}>
        <div className="em-skeleton h-10 w-full" />
        <div className="em-skeleton h-12 w-full" />
        <div className="em-skeleton h-12 w-full" />
        <div className="em-skeleton h-12 w-3/4" />
      </div>
    )
  }

  const icon =
    kind === "error" ? (
      <XCircleIcon className="h-6 w-6 text-[#b42318]" />
    ) : kind === "aborted" ? (
      <AlertTriangleIcon className="h-6 w-6 text-[#92400e]" />
    ) : kind === "forbidden" ? (
      <LockIcon className="h-6 w-6 text-[#b42318]" />
    ) : kind === "no-match" ? (
      <SearchIcon className="h-6 w-6 text-[#4a534e]" />
    ) : (
      <SearchIcon className="h-6 w-6 text-[#4a534e]" />
    )

  const resolvedTitle =
    title ??
    (kind === "error"
      ? t(locale, "feedback.errorTitle")
      : kind === "aborted"
        ? t(locale, "feedback.abortedTitle")
        : kind === "forbidden"
          ? t(locale, "forbidden.title")
          : "")

  const resolvedDescription =
    description ??
    (kind === "aborted"
      ? t(locale, "feedback.abortedBody")
      : kind === "forbidden"
        ? t(locale, "forbidden.description")
        : "")

  return (
    <div
      className="flex flex-col items-center justify-center rounded-xl border border-dashed border-[#c7cec9] bg-[#f7f7f5] px-6 py-10 text-center"
      role={kind === "error" || kind === "aborted" ? "alert" : "status"}
    >
      <div className="mb-3 flex h-12 w-12 items-center justify-center rounded-full bg-white border border-[#e2e5e0]">
        {icon}
      </div>
      {resolvedTitle ? (
        <h3 className="text-base font-semibold text-[#181b19]">{resolvedTitle}</h3>
      ) : null}
      {resolvedDescription ? (
        <p className="mt-1.5 max-w-md text-sm text-[#4a534e] em-wrap-anywhere">{resolvedDescription}</p>
      ) : null}
      {requestId ? (
        <p className="mt-2 rounded bg-white px-2.5 py-1 text-xs text-[#4a534e] border border-[#e2e5e0] em-font-mono em-wrap-anywhere">
          {t(locale, "app.requestId")}: {requestId}
        </p>
      ) : null}
      <div className="mt-4 flex flex-wrap items-center justify-center gap-2">
        {onRetry ? (
          <button type="button" className="em-btn em-btn-secondary em-btn-sm" onClick={onRetry}>
            <RefreshIcon className="h-4 w-4" />
            <span>{t(locale, "app.retry")}</span>
          </button>
        ) : null}
        {action}
      </div>
    </div>
  )
}

interface FeedbackBannerProps {
  tone: "error" | "success" | "warning"
  locale: Locale
  message: string
  requestId?: string
  action?: ReactNode
  onDismiss?: () => void
}

export function FeedbackBanner({
  tone,
  locale,
  message,
  requestId,
  action,
  onDismiss,
}: FeedbackBannerProps) {
  const styles =
    tone === "error"
      ? "bg-[#fef2f2] border-[#fecaca] text-[#991b1b]"
      : tone === "warning"
        ? "bg-[#fffbeb] border-[#fde68a] text-[#92400e]"
        : "bg-[#ecfdf3] border-[#bbf7d0] text-[#166534]"

  const icon =
    tone === "error" ? (
      <XCircleIcon className="mt-0.5 h-4 w-4 shrink-0" />
    ) : tone === "warning" ? (
      <AlertTriangleIcon className="mt-0.5 h-4 w-4 shrink-0" />
    ) : (
      <CheckCircleIcon className="mt-0.5 h-4 w-4 shrink-0" />
    )

  return (
    <div
      role={tone === "error" ? "alert" : "status"}
      className={`flex flex-wrap items-start justify-between gap-3 rounded-lg border px-4 py-3 text-sm ${styles}`}
    >
      <div className="flex min-w-0 flex-1 items-start gap-2.5">
        {icon}
        <div className="min-w-0 flex-1">
          <p className="font-medium em-wrap-anywhere">{message}</p>
          {requestId ? (
            <p className="mt-1 text-xs opacity-90 em-font-mono em-wrap-anywhere">
              {t(locale, "app.requestId")}: {requestId}
            </p>
          ) : null}
        </div>
      </div>
      <div className="flex shrink-0 items-center gap-2">
        {action}
        {onDismiss ? (
          <button
            type="button"
            className="rounded px-2 py-1 text-xs font-medium underline underline-offset-2"
            onClick={onDismiss}
          >
            {t(locale, "app.close")}
          </button>
        ) : null}
      </div>
    </div>
  )
}

export function describeApiError(locale: Locale, error: unknown): {
  kind: "error" | "aborted"
  message: string
  requestId?: string
} {
  const apiErr = error as ApiError | undefined
  if (apiErr && typeof apiErr === "object" && "kind" in apiErr) {
    if (apiErr.kind === "aborted") {
      return { kind: "aborted", message: t(locale, "feedback.abortedBody") }
    }
    if (apiErr.kind === "network") {
      return { kind: "error", message: t(locale, "feedback.networkError") }
    }
    if (apiErr.kind === "contract") {
      return {
        kind: "error",
        message: t(locale, "feedback.contractError"),
        requestId: apiErr.requestId,
      }
    }
    return {
      kind: "error",
      message: translateProblemCode(
        locale,
        apiErr.code,
        apiErr.detail,
        apiErr.retryAfterSeconds,
      ),
      requestId: apiErr.requestId,
    }
  }
  return {
    kind: "error",
    message: t(locale, "feedback.networkError"),
  }
}
