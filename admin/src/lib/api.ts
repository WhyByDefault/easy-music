import {
  isProblem,
  readAdminDiagnostics,
  readAdminOverview,
  readAdminStatus,
  readAdminTranscodeStatus,
  readAuditPage,
  readAuthSessionResponse,
  readAuthUser,
  readBootstrapStatus,
  readCatalogCopyPage,
  readCatalogFindingPage,
  readCatalogScan,
  readCatalogSourcePage,
  readCatalogTrackAvailability,
  readCatalogTrackPage,
  readCatalogUploadBatch,
  readCurrentAuthResponse,
  readMemberPage,
  readMemberSearchPage,
  readMemberTrack,
  readServiceInfo,
  readSessionPage,
  type AdminDiagnostics,
  type AdminOverview,
  type AdminStatus,
  type AdminTranscodeStatus,
  type AuditPage,
  type AuthSessionResponse,
  type AuthUser,
  type BootstrapStatus,
  type CatalogCopyPage,
  type CatalogFindingPage,
  type CatalogScan,
  type CatalogSourcePage,
  type CatalogTrackAvailability,
  type CatalogTrackPage,
  type CatalogUploadBatch,
  type CurrentAuthResponse,
  type FieldError,
  type MemberPage,
  type MemberSearchPage,
  type MemberTrack,
  type ServiceInfo,
  type SessionPage,
} from "../../contract/wire.ts"
import { CSRF_HEADER_NAME, readBrowserCsrfToken } from "./csrf.ts"

export type ApiErrorKind = "problem" | "network" | "aborted" | "contract"

export interface ApiErrorInit {
  kind: ApiErrorKind
  detail: string
  status?: number
  code?: string
  requestId?: string
  fieldErrors?: FieldError[]
  retryAfterSeconds?: number
}

export class ApiError extends Error {
  readonly kind: ApiErrorKind
  readonly status: number | undefined
  readonly code: string | undefined
  readonly detail: string
  readonly requestId: string | undefined
  readonly fieldErrors: FieldError[] | undefined
  readonly retryAfterSeconds: number | undefined

  constructor(init: ApiErrorInit) {
    super(init.detail)
    this.name = "ApiError"
    this.kind = init.kind
    this.status = init.status
    this.code = init.code
    this.detail = init.detail
    this.requestId = init.requestId
    this.fieldErrors = init.fieldErrors
    this.retryAfterSeconds = init.retryAfterSeconds
  }
}

export type AuthInvalidationReason = "unauthorized" | "forbidden"

export interface AdminApiClientOptions {
  fetchImpl?: typeof fetch
  getCsrfToken?: () => string | null
  onAuthInvalidated?: (reason: AuthInvalidationReason) => void
  onSessionRotated?: (session: AuthSessionResponse) => void
}

export interface PageParams {
  limit?: number
  cursor?: string
}

const DEFAULT_DEVICE_NAME = "EasyMusic Web Admin"

const SESSION_LOST_401_CODES = new Set([
  "unauthorized",
  "session_expired",
  "session_revoked",
])

function isAbortError(err: unknown): boolean {
  if (!err || typeof err !== "object") return false
  const name = "name" in err ? String((err as { name?: unknown }).name) : ""
  return name === "AbortError"
}

function parseRetryAfter(headers: Headers): number | undefined {
  const raw = headers.get("Retry-After")
  if (!raw) return undefined
  const num = Number.parseInt(raw.trim(), 10)
  if (Number.isFinite(num) && num > 0) return num
  return undefined
}

function buildPageQuery(params?: PageParams): string {
  if (!params) return ""
  const qs = new URLSearchParams()
  if (params.limit !== undefined) {
    qs.set("limit", String(params.limit))
  }
  if (params.cursor) {
    qs.set("cursor", params.cursor)
  }
  const encoded = qs.toString()
  return encoded ? `?${encoded}` : ""
}

export interface AudioProbeResult {
  status: number
  contentType: string
  contentLength: number | null
  actualQuality: string
  acceptRanges: string
  etag: string
}

export interface AdminApiClient {
  getBootstrapStatus(signal?: AbortSignal): Promise<BootstrapStatus>
  getServiceInfo(signal?: AbortSignal): Promise<ServiceInfo>
  bootstrapAdmin(
    input: { setupToken: string; username: string; password: string; displayName?: string },
    signal?: AbortSignal,
  ): Promise<AuthSessionResponse>
  login(
    input: { username: string; password: string },
    signal?: AbortSignal,
  ): Promise<AuthSessionResponse>
  refresh(signal?: AbortSignal): Promise<AuthSessionResponse>
  logout(signal?: AbortSignal): Promise<void>
  getMe(signal?: AbortSignal): Promise<CurrentAuthResponse>
  getAdminStatus(signal?: AbortSignal): Promise<AdminStatus>
  getAdminOverview(signal?: AbortSignal): Promise<AdminOverview>
  getAdminDiagnostics(signal?: AbortSignal): Promise<AdminDiagnostics>
  getTranscodeStatus(signal?: AbortSignal): Promise<AdminTranscodeStatus>
  clearTranscodeCache(signal?: AbortSignal): Promise<void>
  listSources(params?: PageParams, signal?: AbortSignal): Promise<CatalogSourcePage>
  createSource(
    input: { path: string; probe?: string },
    signal?: AbortSignal,
  ): Promise<CatalogScan>
  startScan(
    sourceId: string,
    mode: "full" | "incremental",
    signal?: AbortSignal,
  ): Promise<CatalogScan>
  getScan(scanId: string, signal?: AbortSignal): Promise<CatalogScan>
  listScanFindings(
    scanId: string,
    params?: PageParams,
    signal?: AbortSignal,
  ): Promise<CatalogFindingPage>
  cancelScan(scanId: string, signal?: AbortSignal): Promise<CatalogScan>
  confirmEmptyScan(scanId: string, signal?: AbortSignal): Promise<CatalogScan>
  listCatalogTracks(params?: PageParams, signal?: AbortSignal): Promise<CatalogTrackPage>
  listTrackCopies(
    trackId: string,
    params?: PageParams,
    signal?: AbortSignal,
  ): Promise<CatalogCopyPage>
  getTrackAvailability(
    trackId: string,
    signal?: AbortSignal,
  ): Promise<CatalogTrackAvailability>
  delistTrack(trackId: string, signal?: AbortSignal): Promise<CatalogTrackAvailability>
  restoreTrack(trackId: string, signal?: AbortSignal): Promise<CatalogTrackAvailability>
  searchCatalog(
    query: string,
    params?: PageParams,
    signal?: AbortSignal,
  ): Promise<MemberSearchPage>
  getMemberTrack(trackId: string, signal?: AbortSignal): Promise<MemberTrack>
  getUploadBatch(batchId: string, signal?: AbortSignal): Promise<CatalogUploadBatch>
  uploadBatch(
    batchId: string,
    itemIds: string[],
    files: File[],
    signal?: AbortSignal,
  ): Promise<CatalogUploadBatch>
  probeAudio(
    trackId: string,
    quality: "original" | "aac_256" | "aac_128" | "aac_64",
    signal?: AbortSignal,
  ): Promise<AudioProbeResult>
  listMembers(params?: PageParams, signal?: AbortSignal): Promise<MemberPage>
  createMember(
    input: { username: string; password: string; displayName?: string; role: "admin" | "member" },
    signal?: AbortSignal,
  ): Promise<AuthUser>
  setMemberStatus(
    memberId: string,
    status: "active" | "disabled",
    signal?: AbortSignal,
  ): Promise<void>
  resetMemberPassword(
    memberId: string,
    password: string,
    signal?: AbortSignal,
  ): Promise<void>
  listMemberSessions(
    memberId: string,
    params?: PageParams,
    signal?: AbortSignal,
  ): Promise<SessionPage>
  revokeMemberSession(
    memberId: string,
    sessionId: string,
    signal?: AbortSignal,
  ): Promise<void>
  listOwnSessions(params?: PageParams, signal?: AbortSignal): Promise<SessionPage>
  revokeOwnSession(sessionId: string, signal?: AbortSignal): Promise<void>
  changeOwnPassword(
    input: { currentPassword: string; newPassword: string },
    signal?: AbortSignal,
  ): Promise<AuthSessionResponse>
  listAudit(params?: PageParams, signal?: AbortSignal): Promise<AuditPage>
  clearCachedCsrf(): void
}

export function createAdminApiClient(options: AdminApiClientOptions = {}): AdminApiClient {
  const fetchFn = options.fetchImpl ?? ((input: RequestInfo | URL, init?: RequestInit) => globalThis.fetch(input, init))
  const readCookieCsrf = options.getCsrfToken ?? readBrowserCsrfToken

  let cachedCsrfToken: string | null = null
  let inflightRefresh: Promise<AuthSessionResponse> | null = null

  function resolveCsrfToken(): string | null {
    const fromCookie = readCookieCsrf()
    if (fromCookie) {
      cachedCsrfToken = fromCookie
      return fromCookie
    }
    return cachedCsrfToken
  }

  function rememberCsrf(resp: AuthSessionResponse): void {
    if (resp.csrfToken) {
      cachedCsrfToken = resp.csrfToken
    }
  }

  async function parseErrorResponse(response: Response): Promise<ApiError> {
    const headerRequestId = response.headers.get("X-Request-Id") ?? undefined
    const retryAfterSeconds = parseRetryAfter(response.headers)
    try {
      const json: unknown = await response.json()
      if (isProblem(json)) {
        return new ApiError({
          kind: "problem",
          status: json.status,
          code: json.code,
          detail: json.detail,
          requestId: json.requestId || headerRequestId,
          fieldErrors: json.errors,
          retryAfterSeconds,
        })
      }
    } catch {
      // 非 JSON 错误正文回退到状态码错误
    }
    return new ApiError({
      kind: "problem",
      status: response.status,
      code: `http_${response.status}`,
      detail: response.statusText || `HTTP ${response.status}`,
      requestId: headerRequestId,
      retryAfterSeconds,
    })
  }

  async function performFetch(
    method: "GET" | "POST" | "PATCH" | "DELETE",
    path: string,
    opts: {
      body?: unknown
      sendCsrf?: boolean
      signal?: AbortSignal
    } = {},
  ): Promise<Response> {
    const headers = new Headers()
    headers.set("Accept", "application/json")

    const isWrite = method !== "GET"
    if (isWrite) {
      // Cookie 写通道（含无正文 POST/DELETE）均由服务端校验 application/json。
      headers.set("Content-Type", "application/json")
    }
    if (opts.sendCsrf) {
      const token = resolveCsrfToken()
      if (token) {
        headers.set(CSRF_HEADER_NAME, token)
      }
    }

    let response: Response
    try {
      response = await fetchFn(path, {
        method,
        credentials: "same-origin",
        headers,
        body: opts.body !== undefined ? JSON.stringify(opts.body) : undefined,
        signal: opts.signal,
      })
    } catch (err) {
      if (isAbortError(err)) {
        throw new ApiError({ kind: "aborted", detail: "Request aborted" })
      }
      throw new ApiError({ kind: "network", detail: "Network request failed" })
    }

    if (!response.ok) {
      throw await parseErrorResponse(response)
    }
    return response
  }

  function raceWithSignal<T>(promise: Promise<T>, signal?: AbortSignal): Promise<T> {
    if (!signal) return promise
    if (signal.aborted) {
      return Promise.reject(new ApiError({ kind: "aborted", detail: "Request aborted" }))
    }
    return new Promise<T>((resolve, reject) => {
      const onAbort = () => {
        reject(new ApiError({ kind: "aborted", detail: "Request aborted" }))
      }
      signal.addEventListener("abort", onAbort, { once: true })
      promise.then(
        (value) => {
          signal.removeEventListener("abort", onAbort)
          resolve(value)
        },
        (err: unknown) => {
          signal.removeEventListener("abort", onAbort)
          reject(err)
        },
      )
    })
  }

  async function refreshSingleFlight(signal?: AbortSignal): Promise<AuthSessionResponse> {
    if (signal?.aborted) {
      throw new ApiError({ kind: "aborted", detail: "Request aborted" })
    }
    if (!inflightRefresh) {
      const pending = (async () => {
        // 共享续期不透传单个调用方的局部 AbortSignal，避免切页或取消单次请求破坏一次性 Refresh 轮换链。
        const res = await performFetch("POST", "/v1/auth/refresh", {
          body: {},
          sendCsrf: true,
        })
        const raw: unknown = await res.json()
        let parsed: AuthSessionResponse
        try {
          parsed = readAuthSessionResponse(raw)
        } catch {
          throw new ApiError({
            kind: "contract",
            detail: "Invalid refresh response contract",
            requestId: res.headers.get("X-Request-Id") ?? undefined,
          })
        }
        rememberCsrf(parsed)
        options.onSessionRotated?.(parsed)
        return parsed
      })().finally(() => {
        inflightRefresh = null
      })
      // 若所有等待方提前取消而底层续期随后失败，防止触发未处理的 Promise 拒绝事件。
      pending.catch(() => {})
      inflightRefresh = pending
    }
    return raceWithSignal(inflightRefresh, signal)
  }

  async function requestJSON<T>(
    method: "GET" | "POST" | "PATCH" | "DELETE",
    path: string,
    reader: (value: unknown) => T,
    opts: {
      body?: unknown
      sendCsrf?: boolean
      allowRefreshRetry?: boolean
      notifyAuthLoss?: boolean
      signal?: AbortSignal
    } = {},
  ): Promise<T> {
    const attempt = async (): Promise<T> => {
      const res = await performFetch(method, path, {
        body: opts.body,
        sendCsrf: opts.sendCsrf,
        signal: opts.signal,
      })
      const raw: unknown = await res.json()
      try {
        return reader(raw)
      } catch {
        throw new ApiError({
          kind: "contract",
          detail: "Response did not match contract",
          requestId: res.headers.get("X-Request-Id") ?? undefined,
        })
      }
    }

    try {
      return await attempt()
    } catch (err) {
      if (!(err instanceof ApiError) || err.kind !== "problem") {
        throw err
      }

      const isSession401 =
        err.status === 401 && (!err.code || SESSION_LOST_401_CODES.has(err.code))

      if (opts.allowRefreshRetry && isSession401 && resolveCsrfToken()) {
        try {
          await refreshSingleFlight(opts.signal)
          return await attempt()
        } catch (refreshOrRetryErr) {
          if (opts.notifyAuthLoss && refreshOrRetryErr instanceof ApiError) {
            if (
              refreshOrRetryErr.status === 401 &&
              (!refreshOrRetryErr.code || SESSION_LOST_401_CODES.has(refreshOrRetryErr.code))
            ) {
              cachedCsrfToken = null
              options.onAuthInvalidated?.("unauthorized")
            } else if (
              refreshOrRetryErr.status === 403 &&
              refreshOrRetryErr.code === "forbidden"
            ) {
              options.onAuthInvalidated?.("forbidden")
            }
          }
          throw refreshOrRetryErr
        }
      }

      if (opts.notifyAuthLoss) {
        if (isSession401) {
          cachedCsrfToken = null
          options.onAuthInvalidated?.("unauthorized")
        } else if (err.status === 403 && err.code === "forbidden") {
          options.onAuthInvalidated?.("forbidden")
        }
      }
      throw err
    }
  }

  async function requestNoContent(
    method: "POST" | "PATCH" | "DELETE",
    path: string,
    opts: {
      body?: unknown
      sendCsrf?: boolean
      allowRefreshRetry?: boolean
      notifyAuthLoss?: boolean
      signal?: AbortSignal
    } = {},
  ): Promise<void> {
    const attempt = async (): Promise<void> => {
      await performFetch(method, path, {
        body: opts.body,
        sendCsrf: opts.sendCsrf,
        signal: opts.signal,
      })
    }

    try {
      await attempt()
    } catch (err) {
      if (!(err instanceof ApiError) || err.kind !== "problem") {
        throw err
      }
      const isSession401 =
        err.status === 401 && (!err.code || SESSION_LOST_401_CODES.has(err.code))

      if (opts.allowRefreshRetry && isSession401 && resolveCsrfToken()) {
        try {
          await refreshSingleFlight(opts.signal)
          await attempt()
          return
        } catch (refreshOrRetryErr) {
          if (opts.notifyAuthLoss && refreshOrRetryErr instanceof ApiError) {
            if (
              refreshOrRetryErr.status === 401 &&
              (!refreshOrRetryErr.code || SESSION_LOST_401_CODES.has(refreshOrRetryErr.code))
            ) {
              cachedCsrfToken = null
              options.onAuthInvalidated?.("unauthorized")
            } else if (
              refreshOrRetryErr.status === 403 &&
              refreshOrRetryErr.code === "forbidden"
            ) {
              options.onAuthInvalidated?.("forbidden")
            }
          }
          throw refreshOrRetryErr
        }
      }

      if (opts.notifyAuthLoss) {
        if (isSession401) {
          cachedCsrfToken = null
          options.onAuthInvalidated?.("unauthorized")
        } else if (err.status === 403 && err.code === "forbidden") {
          options.onAuthInvalidated?.("forbidden")
        }
      }
      throw err
    }
  }

  async function runWithAuthRetry<T>(task: () => Promise<T>, signal?: AbortSignal): Promise<T> {
    try {
      return await task()
    } catch (err) {
      if (
        err instanceof ApiError &&
        err.status === 401 &&
        (!err.code || SESSION_LOST_401_CODES.has(err.code))
      ) {
        try {
          await refreshSingleFlight(signal)
          return await task()
        } catch (refreshErr) {
          if (refreshErr instanceof ApiError && refreshErr.status === 401) {
            cachedCsrfToken = null
            options.onAuthInvalidated?.("unauthorized")
          } else if (
            refreshErr instanceof ApiError &&
            refreshErr.status === 403 &&
            refreshErr.code === "forbidden"
          ) {
            options.onAuthInvalidated?.("forbidden")
          }
          throw refreshErr
        }
      }
      if (err instanceof ApiError && err.status === 403 && err.code === "forbidden") {
        options.onAuthInvalidated?.("forbidden")
      }
      throw err
    }
  }

  return {
    getBootstrapStatus(signal?: AbortSignal) {
      return requestJSON("GET", "/v1/bootstrap/status", readBootstrapStatus, { signal })
    },

    getServiceInfo(signal?: AbortSignal) {
      return requestJSON("GET", "/v1/info", readServiceInfo, { signal })
    },

    async bootstrapAdmin(input, signal?: AbortSignal) {
      const payload: Record<string, string> = {
        setupToken: input.setupToken,
        username: input.username,
        password: input.password,
        transport: "cookie",
        deviceName: DEFAULT_DEVICE_NAME,
      }
      if (input.displayName && input.displayName.trim()) {
        payload.displayName = input.displayName.trim()
      }
      const resp = await requestJSON("POST", "/v1/bootstrap/admin", readAuthSessionResponse, {
        body: payload,
        signal,
      })
      rememberCsrf(resp)
      return resp
    },

    async login(input, signal?: AbortSignal) {
      const resp = await requestJSON("POST", "/v1/auth/login", readAuthSessionResponse, {
        body: {
          username: input.username,
          password: input.password,
          transport: "cookie",
          deviceName: DEFAULT_DEVICE_NAME,
        },
        signal,
      })
      rememberCsrf(resp)
      return resp
    },

    refresh(signal?: AbortSignal) {
      return refreshSingleFlight(signal)
    },

    async logout(signal?: AbortSignal) {
      try {
        // Access 过期时先自动续期再执行退出，确保服务端真正吊销会话并清除 Refresh/CSRF Cookie。
        await requestNoContent("POST", "/v1/auth/logout", {
          sendCsrf: true,
          allowRefreshRetry: true,
          notifyAuthLoss: false,
          signal,
        })
      } finally {
        cachedCsrfToken = null
      }
    },

    getMe(signal?: AbortSignal) {
      return requestJSON("GET", "/v1/auth/me", readCurrentAuthResponse, {
        allowRefreshRetry: true,
        notifyAuthLoss: false,
        signal,
      })
    },

    getAdminStatus(signal?: AbortSignal) {
      return requestJSON("GET", "/v1/admin/status", readAdminStatus, {
        allowRefreshRetry: true,
        notifyAuthLoss: true,
        signal,
      })
    },

    getAdminOverview(signal?: AbortSignal) {
      return requestJSON("GET", "/v1/admin/overview", readAdminOverview, {
        allowRefreshRetry: true,
        notifyAuthLoss: true,
        signal,
      })
    },

    getAdminDiagnostics(signal?: AbortSignal) {
      return requestJSON("GET", "/v1/admin/diagnostics", readAdminDiagnostics, {
        allowRefreshRetry: true,
        notifyAuthLoss: true,
        signal,
      })
    },

    getTranscodeStatus(signal?: AbortSignal) {
      return requestJSON("GET", "/v1/admin/transcode", readAdminTranscodeStatus, {
        allowRefreshRetry: true,
        notifyAuthLoss: true,
        signal,
      })
    },

    clearTranscodeCache(signal?: AbortSignal) {
      return requestNoContent("DELETE", "/v1/admin/transcode/cache", {
        sendCsrf: true,
        allowRefreshRetry: true,
        notifyAuthLoss: true,
        signal,
      })
    },

    listSources(params?: PageParams, signal?: AbortSignal) {
      return requestJSON(
        "GET",
        `/v1/admin/catalog/sources${buildPageQuery(params)}`,
        readCatalogSourcePage,
        {
          allowRefreshRetry: true,
          notifyAuthLoss: true,
          signal,
        },
      )
    },

    createSource(input, signal?: AbortSignal) {
      const body: Record<string, string> = { path: input.path.trim() }
      if (input.probe && input.probe.trim()) {
        body.probe = input.probe.trim()
      }
      return requestJSON("POST", "/v1/admin/catalog/sources", readCatalogScan, {
        body,
        sendCsrf: true,
        allowRefreshRetry: true,
        notifyAuthLoss: true,
        signal,
      })
    },

    startScan(sourceId, mode, signal?: AbortSignal) {
      return requestJSON(
        "POST",
        `/v1/admin/catalog/sources/${encodeURIComponent(sourceId)}/scans`,
        readCatalogScan,
        {
          body: { mode },
          sendCsrf: true,
          allowRefreshRetry: true,
          notifyAuthLoss: true,
          signal,
        },
      )
    },

    getScan(scanId, signal?: AbortSignal) {
      return requestJSON(
        "GET",
        `/v1/admin/catalog/scans/${encodeURIComponent(scanId)}`,
        readCatalogScan,
        {
          allowRefreshRetry: true,
          notifyAuthLoss: true,
          signal,
        },
      )
    },

    listScanFindings(scanId, params?: PageParams, signal?: AbortSignal) {
      return requestJSON(
        "GET",
        `/v1/admin/catalog/scans/${encodeURIComponent(scanId)}/findings${buildPageQuery(params)}`,
        readCatalogFindingPage,
        {
          allowRefreshRetry: true,
          notifyAuthLoss: true,
          signal,
        },
      )
    },

    cancelScan(scanId, signal?: AbortSignal) {
      return requestJSON(
        "POST",
        `/v1/admin/catalog/scans/${encodeURIComponent(scanId)}/cancel`,
        readCatalogScan,
        {
          sendCsrf: true,
          allowRefreshRetry: true,
          notifyAuthLoss: true,
          signal,
        },
      )
    },

    confirmEmptyScan(scanId, signal?: AbortSignal) {
      return requestJSON(
        "POST",
        `/v1/admin/catalog/scans/${encodeURIComponent(scanId)}/confirm-empty`,
        readCatalogScan,
        {
          sendCsrf: true,
          allowRefreshRetry: true,
          notifyAuthLoss: true,
          signal,
        },
      )
    },

    listCatalogTracks(params?: PageParams, signal?: AbortSignal) {
      return requestJSON(
        "GET",
        `/v1/admin/catalog/tracks${buildPageQuery(params)}`,
        readCatalogTrackPage,
        {
          allowRefreshRetry: true,
          notifyAuthLoss: true,
          signal,
        },
      )
    },

    listTrackCopies(trackId, params?: PageParams, signal?: AbortSignal) {
      return requestJSON(
        "GET",
        `/v1/admin/catalog/tracks/${encodeURIComponent(trackId)}/copies${buildPageQuery(params)}`,
        readCatalogCopyPage,
        {
          allowRefreshRetry: true,
          notifyAuthLoss: true,
          signal,
        },
      )
    },

    getTrackAvailability(trackId, signal?: AbortSignal) {
      return requestJSON(
        "GET",
        `/v1/admin/catalog/tracks/${encodeURIComponent(trackId)}/availability`,
        readCatalogTrackAvailability,
        {
          allowRefreshRetry: true,
          notifyAuthLoss: true,
          signal,
        },
      )
    },

    delistTrack(trackId, signal?: AbortSignal) {
      return requestJSON(
        "POST",
        `/v1/admin/catalog/tracks/${encodeURIComponent(trackId)}/delist`,
        readCatalogTrackAvailability,
        {
          sendCsrf: true,
          allowRefreshRetry: true,
          notifyAuthLoss: true,
          signal,
        },
      )
    },

    restoreTrack(trackId, signal?: AbortSignal) {
      return requestJSON(
        "POST",
        `/v1/admin/catalog/tracks/${encodeURIComponent(trackId)}/restore`,
        readCatalogTrackAvailability,
        {
          sendCsrf: true,
          allowRefreshRetry: true,
          notifyAuthLoss: true,
          signal,
        },
      )
    },

    searchCatalog(query, params?: PageParams, signal?: AbortSignal) {
      const qs = new URLSearchParams()
      qs.set("q", query)
      if (params?.limit !== undefined) qs.set("limit", String(params.limit))
      if (params?.cursor) qs.set("cursor", params.cursor)
      return requestJSON(
        "GET",
        `/v1/catalog/search?${qs.toString()}`,
        readMemberSearchPage,
        {
          allowRefreshRetry: true,
          notifyAuthLoss: true,
          signal,
        },
      )
    },

    getMemberTrack(trackId, signal?: AbortSignal) {
      return requestJSON(
        "GET",
        `/v1/catalog/tracks/${encodeURIComponent(trackId)}`,
        readMemberTrack,
        {
          allowRefreshRetry: true,
          notifyAuthLoss: true,
          signal,
        },
      )
    },

    getUploadBatch(batchId, signal?: AbortSignal) {
      return requestJSON(
        "GET",
        `/v1/admin/catalog/uploads/${encodeURIComponent(batchId)}`,
        readCatalogUploadBatch,
        {
          allowRefreshRetry: true,
          notifyAuthLoss: true,
          signal,
        },
      )
    },

    async uploadBatch(batchId, itemIds, files, signal?: AbortSignal) {
      const doUpload = async () => {
        const form = new FormData()
        form.append("itemIds", itemIds.join(","))
        for (const file of files) {
          form.append("files", file, file.name)
        }
        const headers = new Headers()
        headers.set("Accept", "application/json")
        const csrf = resolveCsrfToken()
        if (csrf) {
          headers.set(CSRF_HEADER_NAME, csrf)
        }
        let response: Response
        try {
          response = await fetchFn(`/v1/admin/catalog/uploads/${encodeURIComponent(batchId)}`, {
            method: "POST",
            credentials: "same-origin",
            headers,
            body: form,
            signal,
          })
        } catch (err) {
          if (isAbortError(err)) {
            throw new ApiError({ kind: "aborted", detail: "Request aborted" })
          }
          throw new ApiError({ kind: "network", detail: "Network request failed" })
        }
        if (!response.ok) {
          throw await parseErrorResponse(response)
        }
        const raw: unknown = await response.json()
        try {
          return readCatalogUploadBatch(raw)
        } catch {
          throw new ApiError({
            kind: "contract",
            detail: "Invalid upload response contract",
            requestId: response.headers.get("X-Request-Id") ?? undefined,
          })
        }
      }
      return runWithAuthRetry(doUpload, signal)
    },

    async probeAudio(trackId, quality, signal?: AbortSignal) {
      const doProbe = async () => {
        const url = `/v1/audio/${encodeURIComponent(trackId)}?quality=${encodeURIComponent(quality)}`
        let response: Response
        try {
          response = await fetchFn(url, {
            method: "HEAD",
            credentials: "same-origin",
            signal,
          })
        } catch (err) {
          if (isAbortError(err)) {
            throw new ApiError({ kind: "aborted", detail: "Request aborted" })
          }
          throw new ApiError({ kind: "network", detail: "Network request failed" })
        }
        if (!response.ok) {
          const code =
            response.status === 401
              ? "unauthorized"
              : response.status === 403
                ? "forbidden"
                : response.status === 410
                  ? "track_delisted"
                  : response.status === 409
                    ? "transcode_disabled"
                    : response.status === 404
                      ? "track_missing"
                      : response.status === 503
                        ? "audio_unavailable"
                        : "audio_error"
          throw new ApiError({
            kind: "problem",
            status: response.status,
            code,
            detail: code,
            requestId: response.headers.get("X-Request-Id") ?? undefined,
          })
        }
        const lenRaw = response.headers.get("Content-Length")
        const lenParsed = lenRaw ? Number.parseInt(lenRaw, 10) : NaN
        return {
          status: response.status,
          contentType: response.headers.get("Content-Type") ?? "",
          contentLength: Number.isFinite(lenParsed) ? lenParsed : null,
          actualQuality: response.headers.get("X-Quality") ?? quality,
          acceptRanges: response.headers.get("Accept-Ranges") ?? "",
          etag: response.headers.get("ETag") ?? "",
        }
      }
      return runWithAuthRetry(doProbe, signal)
    },

    listMembers(params?: PageParams, signal?: AbortSignal) {
      return requestJSON(
        "GET",
        `/v1/admin/members${buildPageQuery(params)}`,
        readMemberPage,
        {
          allowRefreshRetry: true,
          notifyAuthLoss: true,
          signal,
        },
      )
    },

    createMember(input, signal?: AbortSignal) {
      const payload: Record<string, string> = {
        username: input.username,
        password: input.password,
        role: input.role,
      }
      if (input.displayName && input.displayName.trim()) {
        payload.displayName = input.displayName.trim()
      }
      return requestJSON("POST", "/v1/admin/members", readAuthUser, {
        body: payload,
        sendCsrf: true,
        allowRefreshRetry: true,
        notifyAuthLoss: true,
        signal,
      })
    },

    setMemberStatus(memberId, status, signal?: AbortSignal) {
      return requestNoContent(
        "PATCH",
        `/v1/admin/members/${encodeURIComponent(memberId)}/status`,
        {
          body: { status },
          sendCsrf: true,
          allowRefreshRetry: true,
          notifyAuthLoss: true,
          signal,
        },
      )
    },

    resetMemberPassword(memberId, password, signal?: AbortSignal) {
      return requestNoContent(
        "POST",
        `/v1/admin/members/${encodeURIComponent(memberId)}/password`,
        {
          body: { password },
          sendCsrf: true,
          allowRefreshRetry: true,
          notifyAuthLoss: true,
          signal,
        },
      )
    },

    listMemberSessions(memberId, params?: PageParams, signal?: AbortSignal) {
      return requestJSON(
        "GET",
        `/v1/admin/members/${encodeURIComponent(memberId)}/sessions${buildPageQuery(params)}`,
        readSessionPage,
        {
          allowRefreshRetry: true,
          notifyAuthLoss: true,
          signal,
        },
      )
    },

    revokeMemberSession(memberId, sessionId, signal?: AbortSignal) {
      return requestNoContent(
        "DELETE",
        `/v1/admin/members/${encodeURIComponent(memberId)}/sessions/${encodeURIComponent(sessionId)}`,
        {
          sendCsrf: true,
          allowRefreshRetry: true,
          notifyAuthLoss: true,
          signal,
        },
      )
    },

    listOwnSessions(params?: PageParams, signal?: AbortSignal) {
      return requestJSON(
        "GET",
        `/v1/auth/sessions${buildPageQuery(params)}`,
        readSessionPage,
        {
          allowRefreshRetry: true,
          notifyAuthLoss: true,
          signal,
        },
      )
    },

    revokeOwnSession(sessionId, signal?: AbortSignal) {
      return requestNoContent(
        "DELETE",
        `/v1/auth/sessions/${encodeURIComponent(sessionId)}`,
        {
          sendCsrf: true,
          allowRefreshRetry: true,
          notifyAuthLoss: true,
          signal,
        },
      )
    },

    async changeOwnPassword(input, signal?: AbortSignal) {
      const resp = await requestJSON(
        "POST",
        "/v1/auth/password",
        readAuthSessionResponse,
        {
          body: {
            currentPassword: input.currentPassword,
            newPassword: input.newPassword,
          },
          sendCsrf: true,
          allowRefreshRetry: true,
          notifyAuthLoss: true,
          signal,
        },
      )
      rememberCsrf(resp)
      options.onSessionRotated?.(resp)
      return resp
    },

    listAudit(params?: PageParams, signal?: AbortSignal) {
      return requestJSON(
        "GET",
        `/v1/admin/audit${buildPageQuery(params)}`,
        readAuditPage,
        {
          allowRefreshRetry: true,
          notifyAuthLoss: true,
          signal,
        },
      )
    },

    clearCachedCsrf() {
      cachedCsrfToken = null
    },
  }
}
