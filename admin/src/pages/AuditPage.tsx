import { useCallback, useEffect, useMemo, useRef, useState } from "react"
import type { AuditSummary } from "../../contract/wire.ts"
import { DataList, type DataListColumn } from "../components/DataList.tsx"
import { RefreshIcon, SearchIcon } from "../components/Icons.tsx"
import { StatusBadge } from "../components/StatusBadge.tsx"
import { describeApiError, FeedbackBanner } from "../components/StatusFeedback.tsx"
import type { AdminApiClient } from "../lib/api.ts"
import { formatDateTime } from "../lib/format.ts"
import { t, translateAuditAction, type Locale } from "../lib/i18n.ts"

interface AuditPageProps {
  api: AdminApiClient
  locale: Locale
  items: AuditSummary[]
  nextCursor: string | null
  onLoaded: (items: AuditSummary[], nextCursor: string | null, append: boolean) => void
}

export function AuditPage({ api, locale, items, nextCursor, onLoaded }: AuditPageProps) {
  const [loading, setLoading] = useState(false)
  const [loadingMore, setLoadingMore] = useState(false)
  const [error, setError] = useState<{
    kind: "error" | "aborted"
    message: string
    requestId?: string
  } | null>(null)
  const [query, setQuery] = useState("")
  const [outcomeFilter, setOutcomeFilter] = useState<"all" | "success" | "failure" | "denied">("all")
  const localeRef = useRef(locale)
  localeRef.current = locale
  const abortRef = useRef<AbortController | null>(null)

  const fetchAudit = useCallback(
    async (cursor?: string) => {
      abortRef.current?.abort()
      const controller = new AbortController()
      abortRef.current = controller

      if (cursor) {
        setLoadingMore(true)
      } else {
        setLoading(true)
      }
      setError(null)

      try {
        const page = await api.listAudit({ limit: 30, cursor }, controller.signal)
        onLoaded(page.items, page.nextCursor ?? null, Boolean(cursor))
      } catch (err) {
        const described = describeApiError(localeRef.current, err)
        setError(described)
      } finally {
        setLoading(false)
        setLoadingMore(false)
      }
    },
    [api, onLoaded],
  )

  useEffect(() => {
    void fetchAudit()
    return () => abortRef.current?.abort()
  }, [fetchAudit])

  const filtered = useMemo(() => {
    const q = query.trim().toLowerCase()
    return items.filter((item) => {
      if (outcomeFilter !== "all" && item.outcome !== outcomeFilter) return false
      if (!q) return true
      const actionLabel = translateAuditAction(locale, item.action).toLowerCase()
      return (
        item.action.toLowerCase().includes(q) ||
        actionLabel.includes(q) ||
        item.code.toLowerCase().includes(q) ||
        item.requestId.toLowerCase().includes(q)
      )
    })
  }, [items, outcomeFilter, query, locale])

  const outcomeTone = (outcome: AuditSummary["outcome"]) =>
    outcome === "success" ? "success" : outcome === "denied" ? "warning" : "danger"

  const outcomeLabel = (outcome: AuditSummary["outcome"]) =>
    outcome === "success"
      ? t(locale, "outcome.success")
      : outcome === "denied"
        ? t(locale, "outcome.denied")
        : t(locale, "outcome.failure")

  const columns: DataListColumn<AuditSummary>[] = [
    {
      key: "time",
      header: t(locale, "audit.colTime"),
      render: (item) => (
        <span className="text-xs text-[#4a534e] em-font-mono whitespace-nowrap">
          {formatDateTime(item.occurredAt, locale, t(locale, "app.none"))}
        </span>
      ),
    },
    {
      key: "action",
      header: t(locale, "audit.colAction"),
      render: (item) => (
        <div className="min-w-0">
          <div className="font-medium text-[#181b19] em-wrap-anywhere">
            {translateAuditAction(locale, item.action)}
          </div>
          <div className="text-xs text-[#5b645f] em-font-mono">{item.action}</div>
        </div>
      ),
    },
    {
      key: "outcome",
      header: t(locale, "audit.colOutcome"),
      render: (item) => (
        <StatusBadge tone={outcomeTone(item.outcome)} label={outcomeLabel(item.outcome)} />
      ),
    },
    {
      key: "code",
      header: t(locale, "audit.colCode"),
      render: (item) => (
        <span className="text-xs text-[#4a534e] em-font-mono em-wrap-anywhere">{item.code}</span>
      ),
    },
    {
      key: "requestId",
      header: t(locale, "audit.colRequestId"),
      render: (item) => (
        <span className="text-xs text-[#4a534e] em-font-mono em-wrap-anywhere">
          {item.requestId}
        </span>
      ),
    },
  ]

  return (
    <div className="space-y-6">
      <div className="flex flex-wrap items-start justify-between gap-4">
        <div className="min-w-0">
          <h1 className="text-2xl font-semibold text-[#181b19]">{t(locale, "audit.title")}</h1>
          <p className="mt-1 text-sm text-[#4a534e]">{t(locale, "audit.subtitle")}</p>
        </div>
        <button
          type="button"
          disabled={loading}
          className="em-btn em-btn-secondary"
          onClick={() => void fetchAudit()}
        >
          <RefreshIcon className="h-4 w-4" />
          <span>{t(locale, "app.refresh")}</span>
        </button>
      </div>

      {error && items.length > 0 ? (
        <FeedbackBanner
          tone="error"
          locale={locale}
          message={error.message}
          requestId={error.requestId}
          action={
            <button
              type="button"
              className="em-btn em-btn-secondary em-btn-sm"
              onClick={() => void fetchAudit()}
            >
              {t(locale, "app.retry")}
            </button>
          }
        />
      ) : null}

      <DataList
        locale={locale}
        items={filtered}
        totalRawCount={items.length}
        getKey={(item) => `${item.occurredAt}-${item.requestId}-${item.action}-${item.code}`}
        columns={columns}
        loading={loading}
        error={error}
        emptyTitle={t(locale, "audit.emptyTitle")}
        emptyDescription={t(locale, "audit.emptyBody")}
        noMatchTitle={t(locale, "audit.noMatchTitle")}
        noMatchDescription={t(locale, "audit.noMatchBody")}
        onResetFilters={() => {
          setQuery("")
          setOutcomeFilter("all")
        }}
        onRetry={() => void fetchAudit()}
        hasMore={Boolean(nextCursor)}
        loadingMore={loadingMore}
        onLoadMore={nextCursor ? () => void fetchAudit(nextCursor) : undefined}
        caption={t(locale, "audit.title")}
        toolbar={
          <div className="flex flex-col gap-3 sm:flex-row sm:items-center">
            <div className="relative flex-1 min-w-0">
              <SearchIcon className="pointer-events-none absolute left-3 top-1/2 h-4 w-4 -translate-y-1/2 text-[#5b645f]" />
              <input
                type="search"
                value={query}
                onChange={(e) => setQuery(e.target.value)}
                placeholder={t(locale, "audit.searchPlaceholder")}
                aria-label={t(locale, "audit.searchPlaceholder")}
                className="em-input pl-9"
              />
            </div>
            <div className="flex items-center gap-2">
              <label htmlFor="audit-outcome-filter" className="sr-only">
                {t(locale, "audit.outcomeFilterLabel")}
              </label>
              <select
                id="audit-outcome-filter"
                value={outcomeFilter}
                onChange={(e) =>
                  setOutcomeFilter(e.target.value as "all" | "success" | "failure" | "denied")
                }
                className="em-input sm:w-40"
              >
                <option value="all">{t(locale, "users.filterAll")}</option>
                <option value="success">{t(locale, "outcome.success")}</option>
                <option value="denied">{t(locale, "outcome.denied")}</option>
                <option value="failure">{t(locale, "outcome.failure")}</option>
              </select>
            </div>
          </div>
        }
        renderCard={(item) => (
          <div className="space-y-2">
            <div className="flex items-start justify-between gap-2">
              <div className="min-w-0">
                <div className="text-sm font-semibold text-[#181b19] em-wrap-anywhere">
                  {translateAuditAction(locale, item.action)}
                </div>
                <div className="text-xs text-[#5b645f] em-font-mono">{item.action}</div>
              </div>
              <StatusBadge tone={outcomeTone(item.outcome)} label={outcomeLabel(item.outcome)} />
            </div>
            <div className="grid grid-cols-1 gap-1 text-xs text-[#4a534e]">
              <div className="em-font-mono">
                {formatDateTime(item.occurredAt, locale, t(locale, "app.none"))}
              </div>
              <div className="em-font-mono em-wrap-anywhere">
                {t(locale, "audit.colCode")}: {item.code}
              </div>
              <div className="em-font-mono em-wrap-anywhere">
                {t(locale, "audit.colRequestId")}: {item.requestId}
              </div>
            </div>
          </div>
        )}
      />
    </div>
  )
}
