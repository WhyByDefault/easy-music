import { useCallback, useEffect, useRef, useState, type FormEvent } from "react"
import type {
  CatalogCopy,
  CatalogMetadata,
  CatalogTrack,
  CatalogTrackAvailability,
  CatalogUploadBatch,
  MemberTrack,
} from "../../contract/wire.ts"
import { ConfirmDialog } from "../components/ConfirmDialog.tsx"
import { DetailDrawer } from "../components/DetailDrawer.tsx"
import { RefreshIcon } from "../components/Icons.tsx"
import { StatusBadge } from "../components/StatusBadge.tsx"
import {
  describeApiError,
  FeedbackBanner,
  StatusFeedback,
} from "../components/StatusFeedback.tsx"
import type { AdminApiClient, AudioProbeResult } from "../lib/api.ts"
import { t, type Locale } from "../lib/i18n.ts"

type Quality = "original" | "aac_256" | "aac_128" | "aac_64"

const MAX_UPLOAD_FILES = 8
const MAX_UPLOAD_ITEM_BYTES = 16 * 1024 * 1024
const MAX_UPLOAD_BATCH_BYTES = 64 * 1024 * 1024

interface CatalogPageProps {
  api: AdminApiClient
  locale: Locale
}

interface PendingUploadEntry {
  itemId: string
  file: File
}

function makeSafeId(prefix: string): string {
  const rand = Math.random().toString(36).slice(2, 10)
  return `${prefix}-${Date.now().toString(36)}-${rand}`
}

function displayTrackTitle(meta: CatalogMetadata): string {
  return meta.title.value || "-"
}

function displayArtists(meta: CatalogMetadata): string {
  return meta.artists?.value?.join(", ") || "-"
}

function displayAlbum(meta: CatalogMetadata): string {
  return meta.album?.value || "-"
}

export function CatalogPage({ api, locale }: CatalogPageProps) {
  const [tab, setTab] = useState<"browse" | "upload">("browse")

  // 曲目浏览与搜索状态
  const [searchInput, setSearchInput] = useState("")
  const [activeQuery, setActiveQuery] = useState("")
  const [tracks, setTracks] = useState<Array<CatalogTrack | MemberTrack>>([])
  const [nextCursor, setNextCursor] = useState<string | null>(null)
  const [loading, setLoading] = useState(true)
  const [error, setError] = useState<{
    kind: "error" | "aborted"
    message: string
    requestId?: string
  } | null>(null)
  const [notice, setNotice] = useState<string | null>(null)

  // 曲目详情抽屉与音频试听状态
  const [selectedTrack, setSelectedTrack] = useState<CatalogTrack | MemberTrack | null>(null)
  const [availability, setAvailability] = useState<CatalogTrackAvailability | null>(null)
  const [copies, setCopies] = useState<CatalogCopy[]>([])
  const [detailLoading, setDetailLoading] = useState(false)
  const [detailError, setDetailError] = useState<{ message: string; requestId?: string } | null>(null)
  const [quality, setQuality] = useState<Quality>("original")
  const [probe, setProbe] = useState<AudioProbeResult | null>(null)
  const [probeError, setProbeError] = useState<{ message: string; requestId?: string } | null>(null)
  const [audioSrc, setAudioSrc] = useState<string | null>(null)
  const [confirmAction, setConfirmAction] = useState<"delist" | "restore" | null>(null)
  const [actionBusy, setActionBusy] = useState(false)
  const probeAbortRef = useRef<AbortController | null>(null)

  // 批量上传状态
  const [batchId, setBatchId] = useState(() => makeSafeId("batch"))
  const [entries, setEntries] = useState<PendingUploadEntry[]>([])
  const [uploadResult, setUploadResult] = useState<CatalogUploadBatch | null>(null)
  const [uploading, setUploading] = useState(false)
  const [uploadError, setUploadError] = useState<{ message: string; requestId?: string } | null>(null)

  const localeRef = useRef(locale)
  localeRef.current = locale

  const loadList = useCallback(async (query: string, cursor?: string, append = false, signal?: AbortSignal) => {
    setLoading(true)
    setError(null)
    try {
      if (query.trim()) {
        const page = await api.searchCatalog(query.trim(), { limit: 30, cursor }, signal)
        setTracks((prev) => (append ? [...prev, ...page.items] : page.items))
        setNextCursor(page.nextCursor ?? null)
      } else {
        const page = await api.listCatalogTracks({ limit: 30, cursor }, signal)
        setTracks((prev) => (append ? [...prev, ...page.items] : page.items))
        setNextCursor(page.nextCursor ?? null)
      }
    } catch (err) {
      if (signal?.aborted) return
      setError(describeApiError(localeRef.current, err))
    } finally {
      if (!signal?.aborted) setLoading(false)
    }
  }, [api])

  useEffect(() => {
    const controller = new AbortController()
    void loadList(activeQuery, undefined, false, controller.signal)
    return () => controller.abort()
  }, [activeQuery, loadList])

  const probeSelectedAudio = useCallback(async (trackId: string, q: Quality) => {
    probeAbortRef.current?.abort()
    const controller = new AbortController()
    probeAbortRef.current = controller
    setProbe(null)
    setProbeError(null)
    setAudioSrc(null)
    try {
      const res = await api.probeAudio(trackId, q, controller.signal)
      if (controller.signal.aborted) return
      setProbe(res)
      setAudioSrc(`/v1/audio/${encodeURIComponent(trackId)}?quality=${encodeURIComponent(q)}&v=${Date.now()}`)
    } catch (err) {
      if (controller.signal.aborted) return
      const desc = describeApiError(localeRef.current, err)
      setProbeError({ message: desc.message, requestId: desc.requestId })
    }
  }, [api])

  const openTrack = useCallback(async (track: CatalogTrack | MemberTrack) => {
    setSelectedTrack(track)
    setAvailability(null)
    setCopies([])
    setDetailError(null)
    setDetailLoading(true)
    setError(null)
    setQuality("original")
    try {
      const [avail, copyPage] = await Promise.all([
        api.getTrackAvailability(track.id),
        api.listTrackCopies(track.id, { limit: 50 }),
      ])
      setAvailability(avail)
      setCopies(copyPage.items)
      void probeSelectedAudio(track.id, "original")
    } catch (err) {
      const desc = describeApiError(localeRef.current, err)
      setDetailError({ message: desc.message, requestId: desc.requestId })
    } finally {
      setDetailLoading(false)
    }
  }, [api, probeSelectedAudio])

  useEffect(() => {
    return () => {
      probeAbortRef.current?.abort()
    }
  }, [])

  const handleQualityChange = useCallback((nextQ: Quality) => {
    setQuality(nextQ)
    if (selectedTrack) {
      void probeSelectedAudio(selectedTrack.id, nextQ)
    }
  }, [selectedTrack, probeSelectedAudio])

  const handleAvailabilityAction = useCallback(async () => {
    if (!selectedTrack || !confirmAction) return
    setActionBusy(true)
    setError(null)
    try {
      const updated =
        confirmAction === "delist"
          ? await api.delistTrack(selectedTrack.id)
          : await api.restoreTrack(selectedTrack.id)
      setAvailability(updated)
      setConfirmAction(null)
      setNotice(
        confirmAction === "delist"
          ? t(locale, "catalog.statusManual")
          : t(locale, "catalog.statusActive"),
      )
      await loadList(activeQuery)
      void probeSelectedAudio(selectedTrack.id, quality)
    } catch (err) {
      setConfirmAction(null)
      setError(describeApiError(locale, err))
    } finally {
      setActionBusy(false)
    }
  }, [api, locale, selectedTrack, confirmAction, loadList, activeQuery, probeSelectedAudio, quality])

  const handleSearchSubmit = useCallback((e: FormEvent) => {
    e.preventDefault()
    setActiveQuery(searchInput.trim())
  }, [searchInput])

  const availabilityBadge = (status: string) => {
    if (status === "active") return <StatusBadge tone="success" label={t(locale, "catalog.statusActive")} />
    if (status === "manual") return <StatusBadge tone="warning" label={t(locale, "catalog.statusManual")} />
    if (status === "missing") return <StatusBadge tone="danger" label={t(locale, "catalog.statusMissing")} />
    return <StatusBadge tone="danger" label={t(locale, "catalog.statusUnavailable")} />
  }

  // 批量上传处理函数
  const handleSelectFiles = useCallback((fileList: FileList | null) => {
    setUploadError(null)
    setUploadResult(null)
    if (!fileList || fileList.length === 0) {
      setEntries([])
      return
    }
    const picked = Array.from(fileList)
    if (picked.length > MAX_UPLOAD_FILES) {
      setUploadError({ message: t(locale, "catalog.uploadLimitError") })
      return
    }
    const totalBytes = picked.reduce((sum, f) => sum + f.size, 0)
    if (totalBytes > MAX_UPLOAD_BATCH_BYTES || picked.some((f) => f.size > MAX_UPLOAD_ITEM_BYTES)) {
      setUploadError({ message: t(locale, "catalog.uploadLimitError") })
      return
    }
    setBatchId(makeSafeId("batch"))
    setEntries(picked.map((file, idx) => ({ itemId: `item-${idx + 1}`, file })))
  }, [locale])

  const handleStartUpload = useCallback(async (subset?: PendingUploadEntry[]) => {
    const target = subset ?? entries
    if (target.length === 0) return
    setUploading(true)
    setUploadError(null)
    try {
      const res = await api.uploadBatch(
        batchId,
        target.map((x) => x.itemId),
        target.map((x) => x.file),
      )
      setUploadResult(res)
      void loadList(activeQuery)
    } catch (err) {
      const desc = describeApiError(locale, err)
      setUploadError({ message: desc.message, requestId: desc.requestId })
    } finally {
      setUploading(false)
    }
  }, [api, locale, batchId, entries, loadList, activeQuery])

  const handleRefreshBatch = useCallback(async () => {
    setUploading(true)
    setUploadError(null)
    try {
      const res = await api.getUploadBatch(batchId)
      setUploadResult(res)
    } catch (err) {
      const desc = describeApiError(locale, err)
      setUploadError({ message: desc.message, requestId: desc.requestId })
    } finally {
      setUploading(false)
    }
  }, [api, locale, batchId])

  const failedEntries = uploadResult
    ? entries.filter((entry) =>
        uploadResult.items.some((item) => item.itemId === entry.itemId && item.status === "failed"),
      )
    : []

  const metadataRows = (meta: CatalogMetadata) => [
    { key: "title", value: meta.title.value, source: meta.title.source },
    { key: "artists", value: meta.artists?.value?.join(", ") ?? "", source: meta.artists?.source ?? "" },
    { key: "album", value: meta.album?.value ?? "", source: meta.album?.source ?? "" },
    { key: "albumArtists", value: meta.albumArtists?.value?.join(", ") ?? "", source: meta.albumArtists?.source ?? "" },
    { key: "genre", value: meta.genre?.value ?? "", source: meta.genre?.source ?? "" },
    { key: "disc", value: meta.disc?.value !== undefined ? String(meta.disc.value) : "", source: meta.disc?.source ?? "" },
    { key: "track", value: meta.track?.value !== undefined ? String(meta.track.value) : "", source: meta.track?.source ?? "" },
  ]

  return (
    <div className="space-y-6">
      <div className="flex flex-col gap-3 sm:flex-row sm:items-start sm:justify-between">
        <div className="min-w-0">
          <h1 className="text-2xl font-semibold text-[#181b19]">{t(locale, "catalog.title")}</h1>
          <p className="mt-1 text-sm text-[#4a534e]">{t(locale, "catalog.subtitle")}</p>
        </div>
        <div className="inline-flex rounded-lg border border-[#c7cec9] bg-white p-0.5">
          <button
            type="button"
            className={`min-h-10 rounded-md px-3 text-sm font-medium transition-colors ${
              tab === "browse" ? "bg-[#0f6b64] text-white" : "text-[#4a534e] hover:bg-[#f1f2ef]"
            }`}
            onClick={() => setTab("browse")}
          >
            {t(locale, "catalog.tabBrowse")}
          </button>
          <button
            type="button"
            className={`min-h-10 rounded-md px-3 text-sm font-medium transition-colors ${
              tab === "upload" ? "bg-[#0f6b64] text-white" : "text-[#4a534e] hover:bg-[#f1f2ef]"
            }`}
            onClick={() => setTab("upload")}
          >
            {t(locale, "catalog.tabUpload")}
          </button>
        </div>
      </div>

      {notice ? <FeedbackBanner locale={locale} tone="success" message={notice} onDismiss={() => setNotice(null)} /> : null}
      {error ? (
        <StatusFeedback
          kind={error.kind}
          locale={locale}
          description={error.message}
          requestId={error.requestId}
          onRetry={() => void loadList(activeQuery)}
        />
      ) : null}

      {tab === "browse" ? (
        <>
          <form onSubmit={handleSearchSubmit} className="flex flex-col gap-2 sm:flex-row">
            <input
              type="search"
              value={searchInput}
              onChange={(e) => setSearchInput(e.target.value)}
              placeholder={t(locale, "catalog.searchPlaceholder")}
              className="min-h-10 flex-1 rounded-lg border border-[#c7cec9] bg-white px-3 text-sm text-[#181b19] focus:border-[#0f6b64]"
            />
            <div className="flex gap-2">
              <button
                type="submit"
                className="min-h-10 rounded-lg bg-[#0f6b64] px-4 text-sm font-medium text-white hover:bg-[#0c5751]"
              >
                {t(locale, "catalog.searchButton")}
              </button>
              {activeQuery ? (
                <button
                  type="button"
                  className="min-h-10 rounded-lg border border-[#c7cec9] bg-white px-4 text-sm font-medium text-[#181b19] hover:bg-[#f1f2ef]"
                  onClick={() => {
                    setSearchInput("")
                    setActiveQuery("")
                  }}
                >
                  {t(locale, "catalog.clearSearch")}
                </button>
              ) : null}
              <button
                type="button"
                className="inline-flex min-h-10 items-center justify-center rounded-lg border border-[#c7cec9] bg-white px-3 text-[#181b19] hover:bg-[#f1f2ef]"
                onClick={() => void loadList(activeQuery)}
                aria-label={t(locale, "app.refresh")}
              >
                <RefreshIcon className="h-4 w-4" />
              </button>
            </div>
          </form>

          <section className="em-surface overflow-hidden rounded-xl">
            {loading && tracks.length === 0 ? (
              <div className="p-6">
                <StatusFeedback kind="loading" locale={locale} />
              </div>
            ) : tracks.length === 0 ? (
              <div className="p-6">
                <StatusFeedback
                  kind={activeQuery ? "no-match" : "empty"}
                  locale={locale}
                  description={activeQuery ? t(locale, "catalog.noMatch") : t(locale, "catalog.empty")}
                  action={
                    activeQuery ? (
                      <button
                        type="button"
                        className="min-h-10 rounded-lg border border-[#c7cec9] bg-white px-4 text-sm font-medium text-[#181b19] hover:bg-[#f1f2ef]"
                        onClick={() => {
                          setSearchInput("")
                          setActiveQuery("")
                        }}
                      >
                        {t(locale, "catalog.clearSearch")}
                      </button>
                    ) : undefined
                  }
                />
              </div>
            ) : (
              <>
                <div className="hidden overflow-x-auto md:block">
                  <table className="w-full text-left text-sm">
                    <thead className="bg-[#f7f7f5] text-xs font-medium text-[#4a534e]">
                      <tr>
                        <th className="px-4 py-3">{t(locale, "catalog.colTrack")}</th>
                        <th className="px-4 py-3">{t(locale, "catalog.colArtists")}</th>
                        <th className="px-4 py-3">{t(locale, "catalog.colAlbum")}</th>
                        <th className="px-4 py-3">{t(locale, "catalog.colCopies")}</th>
                        <th className="px-4 py-3 text-right">{t(locale, "catalog.colAction")}</th>
                      </tr>
                    </thead>
                    <tbody className="divide-y divide-[#e2e5e0]">
                      {tracks.map((track) => (
                        <tr key={track.id} className="hover:bg-[#f7f7f5]">
                          <td className="px-4 py-3 font-medium text-[#181b19]">
                            {displayTrackTitle(track.metadata)}
                          </td>
                          <td className="px-4 py-3 text-[#4a534e]">
                            {displayArtists(track.metadata)}
                          </td>
                          <td className="px-4 py-3 text-[#4a534e]">
                            {displayAlbum(track.metadata)}
                          </td>
                          <td className="px-4 py-3 font-mono text-xs text-[#5b645f] tabular-nums">
                            {track.copies}
                          </td>
                          <td className="px-4 py-3 text-right">
                            <button
                              type="button"
                              className="min-h-10 rounded-lg border border-[#c7cec9] bg-white px-3 text-xs font-medium text-[#181b19] hover:bg-[#f1f2ef]"
                              onClick={() => void openTrack(track)}
                            >
                              {t(locale, "catalog.inspect")}
                            </button>
                          </td>
                        </tr>
                      ))}
                    </tbody>
                  </table>
                </div>

                <div className="divide-y divide-[#e2e5e0] md:hidden">
                  {tracks.map((track) => (
                    <div key={track.id} className="space-y-2 px-4 py-3">
                      <div className="flex items-start justify-between gap-2">
                        <div className="min-w-0">
                          <div className="font-medium text-[#181b19] break-words">
                            {displayTrackTitle(track.metadata)}
                          </div>
                          <div className="text-xs text-[#5b645f] break-words">
                            {displayArtists(track.metadata)} · {displayAlbum(track.metadata)}
                          </div>
                        </div>
                        <span className="shrink-0 font-mono text-xs text-[#5b645f]">
                          {track.copies}
                        </span>
                      </div>
                      <button
                        type="button"
                        className="min-h-10 w-full rounded-lg border border-[#c7cec9] bg-white px-3 text-xs font-medium text-[#181b19] hover:bg-[#f1f2ef]"
                        onClick={() => void openTrack(track)}
                      >
                        {t(locale, "catalog.inspect")}
                      </button>
                    </div>
                  ))}
                </div>
              </>
            )}

            {nextCursor ? (
              <div className="border-t border-[#e2e5e0] p-4 text-center">
                <button
                  type="button"
                  className="min-h-10 rounded-lg border border-[#c7cec9] bg-white px-4 text-sm font-medium text-[#181b19] hover:bg-[#f1f2ef]"
                  onClick={() => void loadList(activeQuery, nextCursor, true)}
                >
                  {t(locale, "app.loadMore")}
                </button>
              </div>
            ) : null}
          </section>
        </>
      ) : (
        <section className="em-surface space-y-4 rounded-xl p-5">
          <div>
            <h2 className="text-base font-semibold text-[#181b19]">{t(locale, "catalog.uploadTitle")}</h2>
            <p className="mt-1 text-xs text-[#5b645f]">{t(locale, "catalog.uploadHint")}</p>
            <p className="mt-1 font-mono text-xs text-[#5b645f] em-wrap-anywhere">
              {t(locale, "catalog.uploadBatchId")}: {batchId}
            </p>
          </div>

          {uploadError ? (
            <FeedbackBanner
              locale={locale}
              tone="error"
              message={uploadError.message}
              requestId={uploadError.requestId}
              onDismiss={() => setUploadError(null)}
            />
          ) : null}

          <div className="flex flex-wrap items-center gap-3">
            <label className="inline-flex min-h-10 cursor-pointer items-center justify-center rounded-lg border border-[#c7cec9] bg-white px-4 text-sm font-medium text-[#181b19] hover:bg-[#f1f2ef]">
              <span>{t(locale, "catalog.uploadSelect")}</span>
              <input
                type="file"
                multiple
                accept=".flac,.alac,.m4a,.mp3,.aac,audio/*"
                className="sr-only"
                onChange={(e) => handleSelectFiles(e.target.files)}
              />
            </label>
            <button
              type="button"
              disabled={uploading || entries.length === 0}
              className="min-h-10 rounded-lg bg-[#0f6b64] px-4 text-sm font-medium text-white hover:bg-[#0c5751] disabled:opacity-50"
              onClick={() => void handleStartUpload()}
            >
              {t(locale, "catalog.uploadStart")}
            </button>
            {uploadResult ? (
              <button
                type="button"
                disabled={uploading}
                className="min-h-10 rounded-lg border border-[#c7cec9] bg-white px-4 text-sm font-medium text-[#181b19] hover:bg-[#f1f2ef] disabled:opacity-50"
                onClick={() => void handleRefreshBatch()}
              >
                {t(locale, "catalog.uploadRefresh")}
              </button>
            ) : null}
            {failedEntries.length > 0 ? (
              <button
                type="button"
                disabled={uploading}
                className="min-h-10 rounded-lg bg-[#b42318] px-4 text-sm font-medium text-white hover:bg-[#912018] disabled:opacity-50"
                onClick={() => void handleStartUpload(failedEntries)}
              >
                {t(locale, "catalog.uploadRetryFailed")} ({failedEntries.length})
              </button>
            ) : null}
            <button
              type="button"
              className="min-h-10 rounded-lg border border-[#c7cec9] bg-white px-3 text-xs font-medium text-[#4a534e] hover:bg-[#f1f2ef]"
              onClick={() => {
                setBatchId(makeSafeId("batch"))
                setEntries([])
                setUploadResult(null)
                setUploadError(null)
              }}
            >
              {t(locale, "catalog.uploadNewBatch")}
            </button>
          </div>

          {entries.length > 0 ? (
            <div className="overflow-x-auto rounded-lg border border-[#e2e5e0]">
              <table className="w-full text-left text-xs">
                <thead className="bg-[#f7f7f5] text-[#4a534e]">
                  <tr>
                    <th className="px-3 py-2">{t(locale, "catalog.uploadItemId")}</th>
                    <th className="px-3 py-2">{t(locale, "catalog.uploadFileName")}</th>
                    <th className="px-3 py-2">{t(locale, "catalog.uploadStatus")}</th>
                    <th className="px-3 py-2">{t(locale, "catalog.uploadCode")}</th>
                    <th className="px-3 py-2">{t(locale, "catalog.uploadTrackId")}</th>
                  </tr>
                </thead>
                <tbody className="divide-y divide-[#e2e5e0]">
                  {entries.map((entry) => {
                    const resItem = uploadResult?.items.find((i) => i.itemId === entry.itemId)
                    return (
                      <tr key={entry.itemId}>
                        <td className="px-3 py-2 font-mono text-[#5b645f]">{entry.itemId}</td>
                        <td className="px-3 py-2 break-all text-[#181b19]">{entry.file.name}</td>
                        <td className="px-3 py-2">
                          {resItem ? (
                            <StatusBadge
                              tone={
                                resItem.status === "created"
                                  ? "success"
                                  : resItem.status === "duplicate"
                                    ? "accent"
                                    : resItem.status === "failed"
                                      ? "danger"
                                      : "neutral"
                              }
                              label={
                                resItem.status === "created"
                                  ? t(locale, "catalog.uploadCreated")
                                  : resItem.status === "duplicate"
                                    ? t(locale, "catalog.uploadDuplicate")
                                    : resItem.status === "failed"
                                      ? t(locale, "catalog.uploadFailed")
                                      : t(locale, "catalog.uploadPending")
                              }
                            />
                          ) : (
                            <span className="text-[#5b645f]">-</span>
                          )}
                        </td>
                        <td className="px-3 py-2 font-mono text-[#b42318]">{resItem?.code ?? "-"}</td>
                        <td className="px-3 py-2 font-mono text-[#4a534e] break-all">
                          {resItem?.trackId ?? "-"}
                        </td>
                      </tr>
                    )
                  })}
                </tbody>
              </table>
            </div>
          ) : null}
        </section>
      )}

      <DetailDrawer
        open={selectedTrack !== null}
        locale={locale}
        title={selectedTrack ? displayTrackTitle(selectedTrack.metadata) : t(locale, "catalog.detailTitle")}
        onClose={() => {
          probeAbortRef.current?.abort()
          setSelectedTrack(null)
          setAudioSrc(null)
        }}
      >
        {selectedTrack ? (
          <div className="space-y-5">
            {detailLoading ? <StatusFeedback kind="loading" locale={locale} /> : null}
            {detailError ? (
              <FeedbackBanner
                locale={locale}
                tone="error"
                message={detailError.message}
                requestId={detailError.requestId}
                onDismiss={() => setDetailError(null)}
              />
            ) : null}

            <div className="space-y-2 rounded-xl border border-[#e2e5e0] bg-[#f7f7f5] p-4">
              <div className="flex flex-wrap items-center justify-between gap-2">
                <span className="text-xs font-medium text-[#4a534e]">
                  {t(locale, "catalog.availability")}
                </span>
                {availability ? availabilityBadge(availability.status) : null}
              </div>
              {availability ? (
                <div className="space-y-1 text-xs text-[#5b645f]">
                  <div>
                    {t(locale, "catalog.affectedCopies")}:{" "}
                    <span className="font-mono font-semibold text-[#181b19]">{availability.copies}</span>
                  </div>
                  {availability.delistedAt ? (
                    <div className="font-mono">{t(locale, "catalog.delistedAt")}: {availability.delistedAt}</div>
                  ) : null}
                  {availability.restoredAt ? (
                    <div className="font-mono">{t(locale, "catalog.restoredAt")}: {availability.restoredAt}</div>
                  ) : null}
                </div>
              ) : null}
              <div className="flex flex-wrap gap-2 pt-2">
                {availability?.status === "manual" ? (
                  <button
                    type="button"
                    disabled={actionBusy}
                    className="min-h-10 rounded-lg bg-[#0f6b64] px-4 text-xs font-medium text-white hover:bg-[#0c5751] disabled:opacity-50"
                    onClick={() => setConfirmAction("restore")}
                  >
                    {t(locale, "catalog.restore")}
                  </button>
                ) : (
                  <button
                    type="button"
                    disabled={actionBusy || !availability}
                    className="min-h-10 rounded-lg border border-[#fecaca] bg-[#fef2f2] px-4 text-xs font-medium text-[#b42318] hover:bg-[#fee2e2] disabled:opacity-50"
                    onClick={() => setConfirmAction("delist")}
                  >
                    {t(locale, "catalog.delist")}
                  </button>
                )}
              </div>
            </div>

            <div className="space-y-3 rounded-xl border border-[#e2e5e0] bg-white p-4">
              <div className="flex flex-wrap items-center justify-between gap-2">
                <h3 className="text-sm font-semibold text-[#181b19]">
                  {t(locale, "catalog.previewTitle")}
                </h3>
                <button
                  type="button"
                  className="min-h-10 rounded-lg border border-[#c7cec9] bg-white px-3 text-xs font-medium text-[#181b19] hover:bg-[#f1f2ef]"
                  onClick={() => void probeSelectedAudio(selectedTrack.id, quality)}
                >
                  {t(locale, "catalog.probeRetry")}
                </button>
              </div>
              <div className="flex flex-wrap gap-2">
                {(["original", "aac_256", "aac_128", "aac_64"] as Quality[]).map((q) => (
                  <button
                    key={q}
                    type="button"
                    className={`min-h-10 rounded-lg px-3 font-mono text-xs font-medium transition-colors ${
                      quality === q
                        ? "bg-[#0f6b64] text-white"
                        : "border border-[#c7cec9] bg-white text-[#4a534e] hover:bg-[#f1f2ef]"
                    }`}
                    onClick={() => handleQualityChange(q)}
                  >
                    {q}
                  </button>
                ))}
              </div>
              {probe ? (
                <dl className="grid grid-cols-2 gap-2 rounded-lg bg-[#f7f7f5] p-3 text-xs">
                  <div>
                    <dt className="text-[#5b645f]">{t(locale, "catalog.actualQuality")}</dt>
                    <dd className="font-mono font-semibold text-[#0f6b64]">{probe.actualQuality}</dd>
                  </div>
                  <div>
                    <dt className="text-[#5b645f]">{t(locale, "catalog.responseStatus")}</dt>
                    <dd className="font-mono font-semibold text-[#181b19]">{probe.status}</dd>
                  </div>
                  <div className="col-span-2">
                    <dt className="text-[#5b645f]">{t(locale, "catalog.responseType")}</dt>
                    <dd className="font-mono text-[#4a534e] em-wrap-anywhere">
                      {probe.contentType} {probe.contentLength !== null ? `(${probe.contentLength} B)` : ""}
                      {probe.acceptRanges ? ` · ${probe.acceptRanges}` : ""}
                    </dd>
                  </div>
                  {probe.etag ? (
                    <div className="col-span-2">
                      <dt className="text-[#5b645f]">ETag</dt>
                      <dd className="font-mono text-[#5b645f] em-wrap-anywhere">{probe.etag}</dd>
                    </div>
                  ) : null}
                </dl>
              ) : null}
              {probeError ? (
                <FeedbackBanner
                  locale={locale}
                  tone="error"
                  message={`${t(locale, "catalog.previewError")}: ${probeError.message}`}
                  requestId={probeError.requestId}
                />
              ) : null}
              {audioSrc ? (
                <audio
                  key={audioSrc}
                  controls
                  preload="metadata"
                  src={audioSrc}
                  className="w-full"
                  onError={() =>
                    setProbeError({
                      message: t(locale, "catalog.previewError"),
                    })
                  }
                />
              ) : null}
            </div>

            <div className="space-y-2">
              <h3 className="text-sm font-semibold text-[#181b19]">
                {t(locale, "catalog.metadataTitle")}
              </h3>
              <div className="overflow-x-auto rounded-lg border border-[#e2e5e0]">
                <table className="w-full text-left text-xs">
                  <tbody className="divide-y divide-[#e2e5e0]">
                    {metadataRows(selectedTrack.metadata).map((row) => (
                      <tr key={row.key}>
                        <th className="w-28 bg-[#f7f7f5] px-3 py-2 font-mono text-[#4a534e]">
                          {row.key}
                        </th>
                        <td className="px-3 py-2 text-[#181b19] break-words">{row.value || "-"}</td>
                        <td className="w-24 px-3 py-2 font-mono text-[#5b645f]">
                          {row.source || "-"}
                        </td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              </div>
            </div>

            <div className="space-y-2">
              <h3 className="text-sm font-semibold text-[#181b19]">
                {t(locale, "catalog.lyricsTitle")}
              </h3>
              {selectedTrack.metadata.lyrics?.value ? (
                <div className="space-y-1">
                  <div className="font-mono text-[11px] text-[#5b645f]">
                    {t(locale, "catalog.lyricsTitle")}: {selectedTrack.metadata.lyrics.source}
                  </div>
                  <pre className="max-h-48 overflow-y-auto whitespace-pre-wrap rounded-lg border border-[#e2e5e0] bg-[#f7f7f5] p-3 font-sans text-xs text-[#181b19]">
                    {selectedTrack.metadata.lyrics.value}
                  </pre>
                </div>
              ) : (
                <div className="space-y-1">
                  <p className="text-xs text-[#5b645f]">{t(locale, "catalog.lyricsEmpty")}</p>
                  <p className="text-xs text-[#92400e]">{t(locale, "catalog.lyricsWarning")}</p>
                </div>
              )}
            </div>

            <div className="space-y-2">
              <h3 className="text-sm font-semibold text-[#181b19]">
                {t(locale, "catalog.copiesTitle")} ({copies.length})
              </h3>
              <div className="space-y-2">
                {copies.map((cp, idx) => (
                  <div
                    key={`${cp.sourceId}-${cp.fileKey}-${idx}`}
                    className="rounded-lg border border-[#e2e5e0] bg-[#f7f7f5] p-3 text-xs"
                  >
                    <div className="font-mono font-medium text-[#181b19]">{cp.sourceId}</div>
                    <div className="mt-0.5 break-all font-mono text-[#5b645f]">{cp.fileKey}</div>
                  </div>
                ))}
              </div>
            </div>
          </div>
        ) : null}
      </DetailDrawer>

      <ConfirmDialog
        open={confirmAction !== null}
        locale={locale}
        title={
          confirmAction === "delist"
            ? t(locale, "catalog.delistTitle")
            : t(locale, "catalog.restoreTitle")
        }
        description={`${
          confirmAction === "delist"
            ? t(locale, "catalog.delistDesc")
            : t(locale, "catalog.restoreDesc")
        }${
          availability ? ` (${t(locale, "catalog.affectedCopies")}: ${availability.copies})` : ""
        }`}
        confirmLabel={
          confirmAction === "delist"
            ? t(locale, "catalog.delist")
            : t(locale, "catalog.restore")
        }
        cancelLabel={t(locale, "app.cancel")}
        tone={confirmAction === "delist" ? "danger" : "primary"}
        busy={actionBusy}
        onCancel={() => setConfirmAction(null)}
        onConfirm={() => void handleAvailabilityAction()}
      />
    </div>
  )
}
