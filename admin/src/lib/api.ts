import {
  isProblem,
  readAdminStatus,
  readAuditPage,
  readAuthSessionResponse,
  readAuthUser,
  readBootstrapStatus,
  readCurrentAuthResponse,
  readMemberPage,
  readServiceInfo,
  readSessionPage,
  type AdminStatus,
  type AuditPage,
  type AuthSessionResponse,
  type AuthUser,
  type BootstrapStatus,
  type CurrentAuthResponse,
  type FieldError,
  type MemberPage,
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
