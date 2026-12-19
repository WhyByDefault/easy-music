import { useCallback, useEffect, useRef, useState } from "react"
import type { AdminDiagnostics, AdminOverview } from "../../contract/wire.ts"
import { ConfirmDialog } from "../components/ConfirmDialog.tsx"
import { RefreshIcon } from "../components/Icons.tsx"
import { StatusBadge } from "../components/StatusBadge.tsx"
import {
  describeApiError,
  FeedbackBanner,
  StatusFeedback,
} from "../components/StatusFeedback.tsx"
import type { AdminApiClient } from "../lib/api.ts"
import { t, type Locale } from "../lib/i18n.ts"
import type { ProtectedAdminRoute } from "../lib/router.ts"

interface OverviewPageProps {
  api: AdminApiClient
  locale: Locale
  onNavigate: (route: ProtectedAdminRoute) => void
}

function formatBytes(bytes: number): string {
  if (!Number.isFinite(bytes) || bytes <= 0) return "0 B"
  const units = ["B", "KiB", "MiB", "GiB"]
  let idx = 0
  let val = bytes
  while (val >= 1024 && idx < units.length - 1) {
    val /= 1024
    idx += 1
  }
  return `${val >= 10 || idx === 0 ? val.toFixed(0) : val.toFixed(1)} ${units[idx]}`
}

export function OverviewPage({ api, locale, onNavigate }: OverviewPageProps) {
  const [overview, setOverview] = useState<AdminOverview | null>(null)
  const [diagnostics, setDiagnostics] = useState<AdminDiagnostics | null>(null)
  const [loading, setLoading] = useState(true)
  const [error, setError] = useState<{
    kind: "error" | "aborted"
    message: string
    requestId?: string
  } | null>(null)
  const [notice, setNotice] = useState<string | null>(null)
  const [clearDialogOpen, setClearDialogOpen] = useState(false)
  const [clearing, setClearing] = useState(false)
  const [copiedId, setCopiedId] = useState<string | null>(null)

  const localeRef = useRef(locale)
  localeRef.current = locale

  const load = useCallback(async (signal?: AbortSignal) => {
    setLoading(true)
    setError(null)
    try {
      const [ov, diag] = await Promise.all([
        api.getAdminOverview(signal),
        api.getAdminDiagnostics(signal),
      ])
      setOverview(ov)
      setDiagnostics(diag)
    } catch (err) {
      if (signal?.aborted) return
      setError(describeApiError(localeRef.current, err))
    } finally {
      if (!signal?.aborted) {
        setLoading(false)
      }
    }
  }, [api])

  useEffect(() => {
    const controller = new AbortController()
    void load(controller.signal)
    return () => controller.abort()
  }, [load])

  const handleClearCache = useCallback(async () => {
    setClearing(true)
    setNotice(null)
    try {
      await api.clearTranscodeCache()
      setClearDialogOpen(false)
      setNotice(t(locale, "overview.clearCacheDone"))
      await load()
    } catch (err) {
      setClearDialogOpen(false)
      setError(describeApiError(locale, err))
    } finally {
      setClearing(false)
    }
  }, [api, locale, load])

  const handleCopyId = useCallback(async (requestId: string) => {
    try {
      await navigator.clipboard.writeText(requestId)
      setCopiedId(requestId)
      setTimeout(() => {
        setCopiedId((prev) => (prev === requestId ? null : prev))
      }, 1500)
    } catch {
      // 忽略剪贴板权限拒绝
    }
  }, [])

  const tr = overview?.transcode

  return (
    <div className="space-y-6">
      <div className="flex flex-col gap-3 sm:flex-row sm:items-start sm:justify-between">
        <div className="min-w-0">
          <h1 className="text-2xl font-semibold text-[#181b19]">{t(locale, "overview.title")}</h1>
          <p className="mt-1 text-sm text-[#4a534e]">{t(locale, "overview.subtitle")}</p>
          {overview ? (
            <p className="mt-1 font-mono text-xs text-[#5b645f] tabular-nums">
              {t(locale, "overview.sampledAt")}: {overview.sampledAt}
            </p>
          ) : null}
        </div>
        <button
          type="button"
          className="inline-flex min-h-10 shrink-0 items-center justify-center gap-2 rounded-lg border border-[#c7cec9] bg-white px-4 text-sm font-medium text-[#181b19] transition-colors hover:bg-[#f1f2ef]"
          onClick={() => void load()}
          disabled={loading}
        >
          <RefreshIcon className="h-4 w-4" />
          <span>{t(locale, "app.refresh")}</span>
        </button>
      </div>

      {notice ? <FeedbackBanner locale={locale} tone="success" message={notice} onDismiss={() => setNotice(null)} /> : null}
      {error ? (
        <StatusFeedback
          kind={error.kind}
          locale={locale}
          description={error.message}
          requestId={error.requestId}
          onRetry={() => void load()}
        />
      ) : null}

      {loading && !overview ? (
        <div className="em-surface rounded-xl p-6">
          <StatusFeedback kind="loading" locale={locale} />
        </div>
      ) : null}

      {overview ? (
        <>
          <div className="grid grid-cols-2 gap-3 sm:grid-cols-3 lg:grid-cols-6">
            {[
              { label: t(locale, "overview.totalTracks"), value: overview.totalTracks },
              { label: t(locale, "overview.activeTracks"), value: overview.activeTracks },
              { label: t(locale, "overview.unavailableTracks"), value: overview.unavailableTracks },
              { label: t(locale, "overview.delistedTracks"), value: overview.delistedTracks },
              { label: t(locale, "overview.missingTracks"), value: overview.missingTracks },
              { label: t(locale, "overview.sourceCount"), value: overview.sourceCount },
            ].map((item) => (
              <div key={item.label} className="em-surface rounded-xl p-4">
                <div className="text-xs text-[#5b645f]">{item.label}</div>
                <div className="mt-1 font-mono text-2xl font-semibold text-[#181b19] tabular-nums">
                  {item.value}
                </div>
              </div>
            ))}
          </div>

          {overview.degradedSources.length > 0 ? (
            <section className="rounded-xl border border-[#fde68a] bg-[#fffbeb] p-4">
              <div className="flex flex-col gap-3 sm:flex-row sm:items-center sm:justify-between">
                <div className="min-w-0">
                  <h2 className="text-sm font-semibold text-[#92400e]">
                    {t(locale, "overview.degradedTitle")} ({overview.degradedSources.length})
                  </h2>
                  <p className="mt-1 text-xs text-[#92400e]">{t(locale, "overview.degradedHint")}</p>
                </div>
                <button
                  type="button"
                  className="inline-flex min-h-10 shrink-0 items-center justify-center rounded-lg border border-[#fde68a] bg-white px-3 text-xs font-medium text-[#92400e] transition-colors hover:bg-[#fef3c7]"
                  onClick={() => onNavigate("/admin/sources")}
                >
                  {t(locale, "overview.goSources")}
                </button>
              </div>
              <ul className="mt-3 space-y-2">
                {overview.degradedSources.map((src) => (
                  <li
                    key={src.id}
                    className="flex flex-wrap items-center justify-between gap-2 rounded-lg border border-[#fde68a] bg-white px-3 py-2 text-xs"
                  >
                    <span className="min-w-0 break-all font-mono text-[#181b19]">{src.id}</span>
                    <div className="flex flex-wrap items-center gap-2">
                      <StatusBadge
                        tone="warning"
                        label={
                          src.status === "suspected_empty"
                            ? t(locale, "sources.statusSuspectedEmpty")
                            : t(locale, "sources.statusDegraded")
                        }
                      />
                      <span className="font-mono text-[#5b645f]">{src.latestScanId}</span>
                    </div>
                  </li>
                ))}
              </ul>
            </section>
          ) : null}

          {tr ? (
            <section className="em-surface rounded-xl p-5">
              <div className="flex flex-col gap-3 sm:flex-row sm:items-center sm:justify-between">
                <div>
                  <h2 className="text-base font-semibold text-[#181b19]">
                    {t(locale, "overview.transcodeTitle")}
                  </h2>
                  <p className="mt-0.5 text-xs text-[#5b645f]">
                    {t(locale, "overview.transcodeScope")}: <span className="font-mono">{tr.cleanupScope}</span>
                    {" · "}
                    {t(locale, "overview.transcodeProfile")}: <span className="font-mono">{tr.profileVersion}</span>
                  </p>
                </div>
                <button
                  type="button"
                  className="inline-flex min-h-10 shrink-0 items-center justify-center rounded-lg border border-[#fecaca] bg-[#fef2f2] px-4 text-sm font-medium text-[#b42318] transition-colors hover:bg-[#fee2e2]"
                  onClick={() => setClearDialogOpen(true)}
                  disabled={clearing}
                >
                  {t(locale, "overview.clearCache")}
                </button>
              </div>
              <dl className="mt-4 grid grid-cols-1 gap-3 sm:grid-cols-2 lg:grid-cols-5">
                <div className="rounded-lg bg-[#f7f7f5] p-3">
                  <dt className="text-xs text-[#5b645f]">{t(locale, "overview.transcodeEnabled")}</dt>
                  <dd className="mt-1">
                    <StatusBadge
                      tone={tr.enabled && tr.effectiveMaxJobs > 0 ? "success" : "warning"}
                      label={
                        tr.enabled && tr.effectiveMaxJobs > 0
                          ? t(locale, "overview.transcodeOn")
                          : t(locale, "overview.transcodeOff")
                      }
                    />
                  </dd>
                </div>
                <div className="rounded-lg bg-[#f7f7f5] p-3">
                  <dt className="text-xs text-[#5b645f]">{t(locale, "overview.transcodeJobs")}</dt>
                  <dd className="mt-1 font-mono text-sm font-semibold text-[#181b19] tabular-nums">
                    {tr.configuredMaxJobs} / {tr.effectiveMaxJobs}
                  </dd>
                </div>
                <div className="rounded-lg bg-[#f7f7f5] p-3">
                  <dt className="text-xs text-[#5b645f]">{t(locale, "overview.transcodeActive")}</dt>
                  <dd className="mt-1 font-mono text-sm font-semibold text-[#181b19] tabular-nums">
                    {tr.activeJobs} / {tr.waitingRequests} ({tr.maxWaitingQueue})
                  </dd>
                </div>
                <div className="rounded-lg bg-[#f7f7f5] p-3">
                  <dt className="text-xs text-[#5b645f]">{t(locale, "overview.transcodeCache")}</dt>
                  <dd className="mt-1 font-mono text-sm font-semibold text-[#181b19] tabular-nums">
                    {formatBytes(tr.cacheUsedBytes)} / {formatBytes(tr.cacheMaxBytes)}
                  </dd>
                </div>
                <div className="rounded-lg bg-[#f7f7f5] p-3">
                  <dt className="text-xs text-[#5b645f]">{t(locale, "overview.transcodeEntries")}</dt>
                  <dd className="mt-1 font-mono text-sm font-semibold text-[#181b19] tabular-nums">
                    {tr.cacheEntryCount}
                  </dd>
                </div>
              </dl>
            </section>
          ) : null}
        </>
      ) : null}

      {diagnostics ? (
        <>
          <section className="em-surface overflow-hidden rounded-xl">
            <div className="border-b border-[#e2e5e0] px-5 py-4">
              <h2 className="text-base font-semibold text-[#181b19]">
                {t(locale, "overview.configTitle")}
              </h2>
            </div>
            <div className="hidden overflow-x-auto md:block">
              <table className="w-full text-left text-sm">
                <thead className="bg-[#f7f7f5] text-xs font-medium text-[#4a534e]">
                  <tr>
                    <th className="px-4 py-3">{t(locale, "overview.configKey")}</th>
                    <th className="px-4 py-3">{t(locale, "overview.configValue")}</th>
                    <th className="px-4 py-3">{t(locale, "overview.configSource")}</th>
                    <th className="px-4 py-3">{t(locale, "overview.configLocked")}</th>
                  </tr>
                </thead>
                <tbody className="divide-y divide-[#e2e5e0]">
                  {diagnostics.config.map((entry) => (
                    <tr key={entry.key} className="hover:bg-[#f7f7f5]">
                      <td className="px-4 py-2.5 font-mono text-xs text-[#181b19] em-wrap-anywhere">
                        {entry.key}
                      </td>
                      <td className="px-4 py-2.5 font-mono text-xs text-[#4a534e] em-wrap-anywhere">
                        {entry.value}
                      </td>
                      <td className="px-4 py-2.5">
                        <StatusBadge tone="neutral" label={entry.source} />
                      </td>
                      <td className="px-4 py-2.5">
                        <StatusBadge
                          tone={entry.locked ? "accent" : "neutral"}
                          label={entry.locked ? t(locale, "overview.locked") : t(locale, "overview.editable")}
                        />
                      </td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
            <div className="divide-y divide-[#e2e5e0] md:hidden">
              {diagnostics.config.map((entry) => (
                <div key={entry.key} className="space-y-1.5 px-4 py-3 text-xs">
                  <div className="font-mono font-medium text-[#181b19] em-wrap-anywhere">{entry.key}</div>
                  <div className="font-mono text-[#4a534e] em-wrap-anywhere">{entry.value}</div>
                  <div className="flex flex-wrap gap-2">
                    <StatusBadge tone="neutral" label={entry.source} />
                    <StatusBadge
                      tone={entry.locked ? "accent" : "neutral"}
                      label={entry.locked ? t(locale, "overview.locked") : t(locale, "overview.editable")}
                    />
                  </div>
                </div>
              ))}
            </div>
          </section>

          <section className="em-surface overflow-hidden rounded-xl">
            <div className="border-b border-[#e2e5e0] px-5 py-4">
              <h2 className="text-base font-semibold text-[#181b19]">
                {t(locale, "overview.errorsTitle")}
              </h2>
            </div>
            {diagnostics.recentErrors.length === 0 ? (
              <div className="p-6">
                <StatusFeedback
                  kind="empty"
                  locale={locale}
                  description={t(locale, "overview.errorsEmpty")}
                />
              </div>
            ) : (
              <>
                <div className="hidden overflow-x-auto md:block">
                  <table className="w-full text-left text-sm">
                    <thead className="bg-[#f7f7f5] text-xs font-medium text-[#4a534e]">
                      <tr>
                        <th className="px-4 py-3">{t(locale, "overview.errorTime")}</th>
                        <th className="px-4 py-3">{t(locale, "overview.errorStatus")}</th>
                        <th className="px-4 py-3">{t(locale, "overview.errorCode")}</th>
                        <th className="px-4 py-3">{t(locale, "overview.errorRoute")}</th>
                        <th className="px-4 py-3">{t(locale, "overview.errorLatency")}</th>
                        <th className="px-4 py-3">{t(locale, "overview.errorRequestId")}</th>
                      </tr>
                    </thead>
                    <tbody className="divide-y divide-[#e2e5e0]">
                      {diagnostics.recentErrors.map((err, idx) => (
                        <tr key={`${err.requestId}-${idx}`} className="hover:bg-[#f7f7f5]">
                          <td className="whitespace-nowrap px-4 py-2.5 font-mono text-xs text-[#5b645f] tabular-nums">
                            {err.at}
                          </td>
                          <td className="px-4 py-2.5">
                            <StatusBadge tone={err.status >= 500 ? "danger" : "warning"} label={String(err.status)} />
                          </td>
                          <td className="px-4 py-2.5 font-mono text-xs text-[#181b19]">{err.code || "-"}</td>
                          <td className="px-4 py-2.5 font-mono text-xs text-[#4a534e] em-wrap-anywhere">{err.route}</td>
                          <td className="whitespace-nowrap px-4 py-2.5 font-mono text-xs text-[#5b645f] tabular-nums">
                            {err.latencyMs} ms
                          </td>
                          <td className="px-4 py-2.5">
                            <div className="flex flex-wrap items-center gap-2">
                              <span className="font-mono text-xs text-[#4a534e] em-wrap-anywhere">
                                {err.requestId}
                              </span>
                              {err.requestId ? (
                                <button
                                  type="button"
                                  className="min-h-10 rounded-lg border border-[#c7cec9] bg-white px-3 text-xs font-medium text-[#181b19] hover:bg-[#f1f2ef]"
                                  onClick={() => void handleCopyId(err.requestId)}
                                >
                                  {copiedId === err.requestId
                                    ? t(locale, "overview.copied")
                                    : t(locale, "overview.copyId")}
                                </button>
                              ) : null}
                            </div>
                          </td>
                        </tr>
                      ))}
                    </tbody>
                  </table>
                </div>
                <div className="divide-y divide-[#e2e5e0] md:hidden">
                  {diagnostics.recentErrors.map((err, idx) => (
                    <div key={`${err.requestId}-${idx}`} className="space-y-2 px-4 py-3 text-xs">
                      <div className="flex flex-wrap items-center justify-between gap-2">
                        <StatusBadge tone={err.status >= 500 ? "danger" : "warning"} label={String(err.status)} />
                        <span className="font-mono text-[#5b645f] tabular-nums">{err.latencyMs} ms</span>
                      </div>
                      <div className="font-mono font-medium text-[#181b19] em-wrap-anywhere">{err.code || "-"} · {err.route}</div>
                      <div className="font-mono text-[#5b645f] tabular-nums">{err.at}</div>
                      {err.requestId ? (
                        <div className="flex flex-wrap items-center justify-between gap-2">
                          <span className="font-mono text-[#4a534e] em-wrap-anywhere">{err.requestId}</span>
                          <button
                            type="button"
                            className="min-h-10 rounded-lg border border-[#c7cec9] bg-white px-3 text-xs font-medium text-[#181b19]"
                            onClick={() => void handleCopyId(err.requestId)}
                          >
                            {copiedId === err.requestId
                              ? t(locale, "overview.copied")
                              : t(locale, "overview.copyId")}
                          </button>
                        </div>
                      ) : null}
                    </div>
                  ))}
                </div>
              </>
            )}
          </section>
        </>
      ) : null}

      <ConfirmDialog
        open={clearDialogOpen}
        locale={locale}
        title={t(locale, "overview.clearCacheTitle")}
        description={t(locale, "overview.clearCacheDesc")}
        confirmLabel={t(locale, "overview.clearCache")}
        cancelLabel={t(locale, "app.cancel")}
        tone="danger"
        busy={clearing}
        onCancel={() => setClearDialogOpen(false)}
        onConfirm={() => void handleClearCache()}
      />
    </div>
  )
}
