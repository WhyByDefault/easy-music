import { useCallback, useEffect, useRef, useState, type FormEvent } from "react"
import type {
  CatalogScan,
  CatalogScanFinding,
  CatalogSource,
} from "../../contract/wire.ts"
import { ConfirmDialog } from "../components/ConfirmDialog.tsx"
import { TextField } from "../components/FormField.tsx"
import { PlusIcon, RefreshIcon } from "../components/Icons.tsx"
import { StatusBadge } from "../components/StatusBadge.tsx"
import {
  describeApiError,
  FeedbackBanner,
  StatusFeedback,
} from "../components/StatusFeedback.tsx"
import type { AdminApiClient } from "../lib/api.ts"
import { t, type Locale } from "../lib/i18n.ts"

const ACTIVE_SCAN_STORAGE_KEY = "easymusic.admin.activeScanId"
const ACTIVE_STATES = new Set(["queued", "running", "canceling"])

interface SourcesPageProps {
  api: AdminApiClient
  locale: Locale
}

function readPersistedScanId(): string | null {
  try {
    return window.sessionStorage.getItem(ACTIVE_SCAN_STORAGE_KEY)
  } catch {
    return null
  }
}

export function clearActiveScanStorage(): void {
  try {
    window.sessionStorage.removeItem(ACTIVE_SCAN_STORAGE_KEY)
  } catch {
    // 忽略隐私模式写入限制
  }
}

function persistScanId(scanId: string | null): void {
  try {
    if (scanId) {
      window.sessionStorage.setItem(ACTIVE_SCAN_STORAGE_KEY, scanId)
    } else {
      window.sessionStorage.removeItem(ACTIVE_SCAN_STORAGE_KEY)
    }
  } catch {
    // 忽略隐私模式写入限制
  }
}

export function SourcesPage({ api, locale }: SourcesPageProps) {
  const [sources, setSources] = useState<CatalogSource[]>([])
  const [nextCursor, setNextCursor] = useState<string | null>(null)
  const [loading, setLoading] = useState(true)
  const [error, setError] = useState<{
    kind: "error" | "aborted"
    message: string
    requestId?: string
  } | null>(null)
  const [notice, setNotice] = useState<string | null>(null)

  const [pathInput, setPathInput] = useState("")
  const [probeInput, setProbeInput] = useState("")
  const [submitting, setSubmitting] = useState(false)

  const [activeScanId, setActiveScanId] = useState<string | null>(() => readPersistedScanId())
  const [activeScan, setActiveScan] = useState<CatalogScan | null>(null)
  const [findings, setFindings] = useState<CatalogScanFinding[]>([])
  const [findingsCursor, setFindingsCursor] = useState<string | null>(null)
  const [scanBusy, setScanBusy] = useState(false)
  const [confirmEmptyOpen, setConfirmEmptyOpen] = useState(false)

  const localeRef = useRef(locale)
  localeRef.current = locale

  const selectScan = useCallback((scanId: string | null) => {
    setActiveScanId(scanId)
    persistScanId(scanId)
  }, [])

  const loadSources = useCallback(async (cursor?: string, append = false, signal?: AbortSignal) => {
    setLoading(true)
    setError(null)
    try {
      const page = await api.listSources({ limit: 50, cursor }, signal)
      setSources((prev) => (append ? [...prev, ...page.items] : page.items))
      setNextCursor(page.nextCursor ?? null)
    } catch (err) {
      if (signal?.aborted) return
      setError(describeApiError(localeRef.current, err))
    } finally {
      if (!signal?.aborted) {
        setLoading(false)
      }
    }
  }, [api])

  const loadScanDetails = useCallback(async (scanId: string, signal?: AbortSignal) => {
    try {
      const scan = await api.getScan(scanId, signal)
      setActiveScan(scan)
      const fPage = await api.listScanFindings(scanId, { limit: 50 }, signal)
      setFindings(fPage.items)
      setFindingsCursor(fPage.nextCursor ?? null)
    } catch (err) {
      if (signal?.aborted) return
      setError(describeApiError(localeRef.current, err))
    }
  }, [api])

  useEffect(() => {
    const controller = new AbortController()
    void loadSources(undefined, false, controller.signal)
    return () => controller.abort()
  }, [loadSources])

  useEffect(() => {
    if (!activeScanId) return
    const controller = new AbortController()
    void loadScanDetails(activeScanId, controller.signal)
    return () => controller.abort()
  }, [activeScanId, loadScanDetails])

  // 当选中任务处于活跃态时仅轮询任务进度，避免重置已加载的来源分页
  const prevScanStateRef = useRef<string | null>(null)
  useEffect(() => {
    if (!activeScan) return
    const prevState = prevScanStateRef.current
    prevScanStateRef.current = activeScan.state
    if (prevState && ACTIVE_STATES.has(prevState) && !ACTIVE_STATES.has(activeScan.state)) {
      void loadSources()
    }
    if (!ACTIVE_STATES.has(activeScan.state)) return
    const timer = window.setInterval(() => {
      void loadScanDetails(activeScan.id)
    }, 2000)
    return () => window.clearInterval(timer)
  }, [activeScan, loadScanDetails, loadSources])

  const handleAddSource = useCallback(async (e: FormEvent) => {
    e.preventDefault()
    if (!pathInput.trim()) return
    setSubmitting(true)
    setError(null)
    setNotice(null)
    try {
      const scan = await api.createSource({
        path: pathInput.trim(),
        probe: probeInput.trim() || undefined,
      })
      setPathInput("")
      setProbeInput("")
      setActiveScan(scan)
      selectScan(scan.id)
      await loadSources()
    } catch (err) {
      setError(describeApiError(locale, err))
    } finally {
      setSubmitting(false)
    }
  }, [api, locale, pathInput, probeInput, loadSources, selectScan])

  const handleStartScan = useCallback(async (sourceId: string, mode: "full" | "incremental") => {
    setScanBusy(true)
    setError(null)
    setNotice(null)
    try {
      const scan = await api.startScan(sourceId, mode)
      setActiveScan(scan)
      setFindings([])
      setFindingsCursor(null)
      selectScan(scan.id)
      await loadSources()
    } catch (err) {
      setError(describeApiError(locale, err))
    } finally {
      setScanBusy(false)
    }
  }, [api, locale, loadSources, selectScan])

  const handleCancelScan = useCallback(async () => {
    if (!activeScan) return
    setScanBusy(true)
    setError(null)
    try {
      const updated = await api.cancelScan(activeScan.id)
      setActiveScan(updated)
      await loadSources()
    } catch (err) {
      setError(describeApiError(locale, err))
    } finally {
      setScanBusy(false)
    }
  }, [api, locale, activeScan, loadSources])

  const handleConfirmEmpty = useCallback(async () => {
    if (!activeScan) return
    setScanBusy(true)
    setError(null)
    try {
      const updated = await api.confirmEmptyScan(activeScan.id)
      setConfirmEmptyOpen(false)
      setActiveScan(updated)
      setNotice(t(locale, "sources.confirmEmptyTitle"))
      await loadSources()
    } catch (err) {
      setConfirmEmptyOpen(false)
      setError(describeApiError(locale, err))
      await loadScanDetails(activeScan.id)
    } finally {
      setScanBusy(false)
    }
  }, [api, locale, activeScan, loadSources, loadScanDetails])

  const handleLoadMoreFindings = useCallback(async () => {
    if (!activeScan || !findingsCursor) return
    try {
      const page = await api.listScanFindings(activeScan.id, { limit: 50, cursor: findingsCursor })
      setFindings((prev) => [...prev, ...page.items])
      setFindingsCursor(page.nextCursor ?? null)
    } catch (err) {
      setError(describeApiError(locale, err))
    }
  }, [api, locale, activeScan, findingsCursor])

  const statusTone = (status?: string): "success" | "warning" | "danger" => {
    if (status === "suspected_empty") return "warning"
    if (status === "degraded") return "danger"
    return "success"
  }

  const statusLabel = (status?: string): string => {
    if (status === "suspected_empty") return t(locale, "sources.statusSuspectedEmpty")
    if (status === "degraded") return t(locale, "sources.statusDegraded")
    return t(locale, "sources.statusReady")
  }

  const isRunning = activeScan ? ACTIVE_STATES.has(activeScan.state) : false

  return (
    <div className="space-y-6">
      <div className="flex flex-col gap-3 sm:flex-row sm:items-start sm:justify-between">
        <div className="min-w-0">
          <h1 className="text-2xl font-semibold text-[#181b19]">{t(locale, "sources.title")}</h1>
          <p className="mt-1 text-sm text-[#4a534e]">{t(locale, "sources.subtitle")}</p>
        </div>
        <button
          type="button"
          className="inline-flex min-h-10 shrink-0 items-center justify-center gap-2 rounded-lg border border-[#c7cec9] bg-white px-4 text-sm font-medium text-[#181b19] hover:bg-[#f1f2ef]"
          onClick={() => {
            void loadSources()
            if (activeScanId) void loadScanDetails(activeScanId)
          }}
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
          onRetry={() => void loadSources()}
        />
      ) : null}

      <section className="em-surface rounded-xl p-5">
        <h2 className="text-base font-semibold text-[#181b19]">{t(locale, "sources.addTitle")}</h2>
        <form onSubmit={(e) => void handleAddSource(e)} className="mt-4 grid grid-cols-1 gap-4 md:grid-cols-3 md:items-end">
          <TextField
            label={t(locale, "sources.pathLabel")}
            value={pathInput}
            onChange={(e) => setPathInput(e.target.value)}
            placeholder={t(locale, "sources.pathPlaceholder")}
            required
          />
          <TextField
            label={t(locale, "sources.probeLabel")}
            value={probeInput}
            onChange={(e) => setProbeInput(e.target.value)}
            placeholder={t(locale, "sources.probePlaceholder")}
          />
          <button
            type="submit"
            disabled={submitting || !pathInput.trim()}
            className="inline-flex min-h-10 items-center justify-center gap-2 rounded-lg bg-[#0f6b64] px-4 text-sm font-medium text-white transition-colors hover:bg-[#0c5751] disabled:opacity-50"
          >
            <PlusIcon className="h-4 w-4" />
            <span>{t(locale, "sources.addSubmit")}</span>
          </button>
        </form>
      </section>

      <section className="em-surface overflow-hidden rounded-xl">
        <div className="border-b border-[#e2e5e0] px-5 py-4">
          <h2 className="text-base font-semibold text-[#181b19]">{t(locale, "sources.listTitle")}</h2>
        </div>
        {loading && sources.length === 0 ? (
          <div className="p-6">
            <StatusFeedback kind="loading" locale={locale} />
          </div>
        ) : sources.length === 0 ? (
          <div className="p-6">
            <StatusFeedback
              kind="empty"
              locale={locale}
              description={t(locale, "sources.empty")}
            />
          </div>
        ) : (
          <div className="divide-y divide-[#e2e5e0]">
            {sources.map((src) => (
              <div
                key={src.id}
                className="flex flex-col gap-3 px-5 py-4 sm:flex-row sm:items-center sm:justify-between"
              >
                <div className="min-w-0 space-y-1">
                  <div className="flex flex-wrap items-center gap-2">
                    <span className="break-all font-mono text-sm font-medium text-[#181b19]">
                      {src.id}
                    </span>
                    <StatusBadge tone={statusTone(src.status)} label={statusLabel(src.status)} />
                  </div>
                  {src.latestScanId ? (
                    <div className="break-all font-mono text-xs text-[#5b645f]">
                      {t(locale, "sources.colLatestScan")}: {src.latestScanId}
                    </div>
                  ) : null}
                </div>
                <div className="flex flex-wrap gap-2">
                  <button
                    type="button"
                    disabled={scanBusy}
                    className="min-h-10 rounded-lg border border-[#c7cec9] bg-white px-3 text-xs font-medium text-[#181b19] hover:bg-[#f1f2ef] disabled:opacity-50"
                    onClick={() => void handleStartScan(src.id, "full")}
                  >
                    {t(locale, "sources.scanFull")}
                  </button>
                  <button
                    type="button"
                    disabled={scanBusy}
                    className="min-h-10 rounded-lg border border-[#c7cec9] bg-white px-3 text-xs font-medium text-[#181b19] hover:bg-[#f1f2ef] disabled:opacity-50"
                    onClick={() => void handleStartScan(src.id, "incremental")}
                  >
                    {t(locale, "sources.scanInc")}
                  </button>
                  {src.latestScanId ? (
                    <button
                      type="button"
                      className="min-h-10 rounded-lg bg-[#e8f4f2] px-3 text-xs font-medium text-[#0f6b64] hover:bg-[#d5ebe7]"
                      onClick={() => selectScan(src.latestScanId!)}
                    >
                      {t(locale, "sources.viewScan")}
                    </button>
                  ) : null}
                </div>
              </div>
            ))}
          </div>
        )}
        {nextCursor ? (
          <div className="border-t border-[#e2e5e0] p-4 text-center">
            <button
              type="button"
              className="min-h-10 rounded-lg border border-[#c7cec9] bg-white px-4 text-sm font-medium text-[#181b19] hover:bg-[#f1f2ef]"
              onClick={() => void loadSources(nextCursor, true)}
            >
              {t(locale, "app.loadMore")}
            </button>
          </div>
        ) : null}
      </section>

      {activeScan ? (
        <section className="em-surface space-y-4 rounded-xl p-5">
          <div className="flex flex-col gap-3 sm:flex-row sm:items-center sm:justify-between">
            <div className="min-w-0">
              <h2 className="text-base font-semibold text-[#181b19]">
                {t(locale, "sources.scanPanelTitle")}
              </h2>
              <p className="mt-0.5 break-all font-mono text-xs text-[#5b645f]">
                {t(locale, "sources.scanId")}: {activeScan.id} · {activeScan.mode}
              </p>
            </div>
            <div className="flex flex-wrap gap-2">
              <button
                type="button"
                className="min-h-10 rounded-lg border border-[#c7cec9] bg-white px-3 text-xs font-medium text-[#181b19] hover:bg-[#f1f2ef]"
                onClick={() => void loadScanDetails(activeScan.id)}
              >
                {t(locale, "sources.refreshScan")}
              </button>
              {isRunning ? (
                <button
                  type="button"
                  disabled={scanBusy}
                  className="min-h-10 rounded-lg border border-[#fecaca] bg-[#fef2f2] px-3 text-xs font-medium text-[#b42318] hover:bg-[#fee2e2] disabled:opacity-50"
                  onClick={() => void handleCancelScan()}
                >
                  {t(locale, "sources.cancelScan")}
                </button>
              ) : (
                <button
                  type="button"
                  disabled={scanBusy}
                  className="min-h-10 rounded-lg bg-[#0f6b64] px-3 text-xs font-medium text-white hover:bg-[#0c5751] disabled:opacity-50"
                  onClick={() => void handleStartScan(activeScan.sourceId, activeScan.mode as "full" | "incremental")}
                >
                  {t(locale, "sources.retryScan")}
                </button>
              )}
            </div>
          </div>

          <div className="flex flex-wrap items-center gap-2">
            <StatusBadge
              tone={
                activeScan.state === "completed"
                  ? "success"
                  : activeScan.state === "failed" || activeScan.state === "canceled"
                    ? "danger"
                    : "accent"
              }
              label={`${t(locale, "sources.scanState")}: ${activeScan.state}`}
            />
            {activeScan.reason ? (
              <StatusBadge tone="warning" label={`${t(locale, "sources.scanReason")}: ${activeScan.reason}`} />
            ) : null}
          </div>

          <dl className="grid grid-cols-2 gap-3 sm:grid-cols-4 lg:grid-cols-7">
            {[
              { label: t(locale, "sources.scanFiles"), value: activeScan.files },
              { label: t(locale, "sources.scanUnique"), value: activeScan.unique },
              { label: t(locale, "sources.scanDuplicates"), value: activeScan.duplicates },
              { label: t(locale, "sources.scanParsed"), value: activeScan.parsed },
              { label: t(locale, "sources.scanUnsupported"), value: activeScan.unsupported },
              { label: t(locale, "sources.scanErrors"), value: activeScan.errors },
              { label: t(locale, "sources.scanLyricsWarnings"), value: activeScan.lyricsWarnings },
            ].map((item) => (
              <div key={item.label} className="rounded-lg bg-[#f7f7f5] p-3">
                <dt className="text-xs text-[#5b645f]">{item.label}</dt>
                <dd className="mt-1 font-mono text-lg font-semibold text-[#181b19] tabular-nums">
                  {item.value}
                </dd>
              </div>
            ))}
          </dl>

          {activeScan.emptyImpact ? (
            <div className="rounded-xl border border-[#fde68a] bg-[#fffbeb] p-4 space-y-3">
              <div>
                <h3 className="text-sm font-semibold text-[#92400e]">
                  {t(locale, "sources.emptyWarningTitle")}
                </h3>
                <p className="mt-1 text-xs text-[#92400e]">{t(locale, "sources.emptyWarningDesc")}</p>
              </div>
              <dl className="grid grid-cols-2 gap-2 text-xs sm:grid-cols-4">
                <div>
                  <dt className="text-[#92400e]">{t(locale, "sources.emptyAffectedCopies")}</dt>
                  <dd className="font-mono font-semibold text-[#181b19]">{activeScan.emptyImpact.copies}</dd>
                </div>
                <div>
                  <dt className="text-[#92400e]">{t(locale, "sources.emptyAffectedTracks")}</dt>
                  <dd className="font-mono font-semibold text-[#181b19]">{activeScan.emptyImpact.tracks}</dd>
                </div>
                <div>
                  <dt className="text-[#92400e]">{t(locale, "sources.emptySoleTracks")}</dt>
                  <dd className="font-mono font-semibold text-[#181b19]">{activeScan.emptyImpact.tracksWithoutOtherCopies}</dd>
                </div>
                <div>
                  <dt className="text-[#92400e]">{t(locale, "sources.emptyExpiresAt")}</dt>
                  <dd className="break-all font-mono font-semibold text-[#181b19]">
                    {activeScan.emptyImpact.expiresAt}
                  </dd>
                </div>
              </dl>
              <button
                type="button"
                disabled={scanBusy}
                className="min-h-10 rounded-lg bg-[#b42318] px-4 text-sm font-medium text-white hover:bg-[#912018] disabled:opacity-50"
                onClick={() => setConfirmEmptyOpen(true)}
              >
                {t(locale, "sources.confirmEmpty")}
              </button>
            </div>
          ) : null}

          <div className="space-y-2">
            <h3 className="text-sm font-semibold text-[#181b19]">
              {t(locale, "sources.findingsTitle")} ({findings.length})
            </h3>
            {findings.length === 0 ? (
              <p className="text-xs text-[#5b645f]">{t(locale, "sources.findingsEmpty")}</p>
            ) : (
              <div className="overflow-x-auto rounded-lg border border-[#e2e5e0]">
                <table className="w-full text-left text-xs">
                  <thead className="bg-[#f7f7f5] text-[#4a534e]">
                    <tr>
                      <th className="px-3 py-2">{t(locale, "sources.findingCode")}</th>
                      <th className="px-3 py-2">{t(locale, "sources.findingFile")}</th>
                    </tr>
                  </thead>
                  <tbody className="divide-y divide-[#e2e5e0]">
                    {findings.map((f, idx) => (
                      <tr key={`${f.fileKey}-${idx}`}>
                        <td className="px-3 py-2 font-mono text-[#181b19]">{f.code}</td>
                        <td className="px-3 py-2 font-mono text-[#5b645f] break-all">{f.fileKey}</td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              </div>
            )}
            {findingsCursor ? (
              <button
                type="button"
                className="min-h-10 rounded-lg border border-[#c7cec9] bg-white px-3 text-xs font-medium text-[#181b19] hover:bg-[#f1f2ef]"
                onClick={() => void handleLoadMoreFindings()}
              >
                {t(locale, "app.loadMore")}
              </button>
            ) : null}
          </div>
        </section>
      ) : null}

      <ConfirmDialog
        open={confirmEmptyOpen}
        locale={locale}
        title={t(locale, "sources.confirmEmptyTitle")}
        description={t(locale, "sources.confirmEmptyDesc")}
        confirmLabel={t(locale, "sources.confirmEmpty")}
        cancelLabel={t(locale, "app.cancel")}
        tone="danger"
        busy={scanBusy}
        onCancel={() => setConfirmEmptyOpen(false)}
        onConfirm={() => void handleConfirmEmpty()}
      />
    </div>
  )
}
