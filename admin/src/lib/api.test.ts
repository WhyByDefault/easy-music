import { describe, it } from "node:test"
import assert from "node:assert/strict"
import { ApiError, createAdminApiClient } from "./api.ts"

function jsonResponse(
  status: number,
  body: unknown,
  extraHeaders: Record<string, string> = {},
): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: {
      "Content-Type": "application/json",
      "X-Request-Id": "req-test-001",
      ...extraHeaders,
    },
  })
}

const sampleAuthSession = {
  user: {
    id: "aaaaaaaaaaaaaaaaaaaaaa",
    username: "owner",
    displayName: "Family Admin",
    role: "admin",
    status: "active",
  },
  session: {
    id: "bbbbbbbbbbbbbbbbbbbbbb",
    transport: "cookie",
    deviceName: "EasyMusic Web Admin",
    accessExpiresAt: "2026-12-18T18:00:00Z",
    refreshExpiresAt: "2027-01-17T18:00:00Z",
    absoluteExpiresAt: "2027-03-18T18:00:00Z",
  },
  csrfToken: "csrf-rotated-token-0123456789",
}

describe("AdminApiClient", () => {
  it("attaches Content-Type: application/json, credentials: same-origin, and X-CSRF-Token on cookie writes", async () => {
    const seen: Array<{ url: string; init?: RequestInit }> = []
    const client = createAdminApiClient({
      getCsrfToken: () => "csrf-cookie-token-0123456789",
      fetchImpl: async (input, init) => {
        seen.push({ url: String(input), init })
        return new Response(null, {
          status: 204,
          headers: { "X-Request-Id": "req-del-1" },
        })
      },
    })

    await client.revokeOwnSession("bbbbbbbbbbbbbbbbbbbbbb")
    assert.equal(seen.length, 1)
    assert.equal(seen[0]?.url, "/v1/auth/sessions/bbbbbbbbbbbbbbbbbbbbbb")
    assert.equal(seen[0]?.init?.method, "DELETE")
    assert.equal(seen[0]?.init?.credentials, "same-origin")
    const headers = new Headers(seen[0]?.init?.headers)
    assert.equal(headers.get("Content-Type"), "application/json")
    assert.equal(headers.get("X-CSRF-Token"), "csrf-cookie-token-0123456789")
  })

  it("refreshes once via single-flight on 401 session_expired and retries the original request", async () => {
    let refreshCount = 0
    let memberAttempts = 0
    let currentCsrf = "csrf-initial-token-0123456789"
    let rotated = false

    const client = createAdminApiClient({
      getCsrfToken: () => currentCsrf,
      onSessionRotated: () => {
        rotated = true
        currentCsrf = sampleAuthSession.csrfToken
      },
      fetchImpl: async (input) => {
        const url = String(input)
        if (url === "/v1/auth/refresh") {
          refreshCount++
          return jsonResponse(200, sampleAuthSession)
        }
        if (url.startsWith("/v1/admin/members")) {
          memberAttempts++
          if (memberAttempts === 1) {
            return jsonResponse(401, {
              status: 401,
              code: "session_expired",
              detail: "expired",
              requestId: "req-exp-1",
            })
          }
          return jsonResponse(200, { items: [sampleAuthSession.user] })
        }
        throw new Error(`unexpected url ${url}`)
      },
    })

    const page = await client.listMembers()
    assert.equal(refreshCount, 1)
    assert.equal(memberAttempts, 2)
    assert.equal(rotated, true)
    assert.equal(page.items.length, 1)
  })

  it("does NOT clear session on 401 invalid_credentials when changing own password", async () => {
    const invalidated: string[] = []
    const client = createAdminApiClient({
      getCsrfToken: () => "csrf-cookie-token-0123456789",
      onAuthInvalidated: (reason) => invalidated.push(reason),
      fetchImpl: async () =>
        jsonResponse(401, {
          status: 401,
          code: "invalid_credentials",
          detail: "当前密码不正确",
          requestId: "req-pw-1",
        }),
    })

    await assert.rejects(
      () => client.changeOwnPassword({ currentPassword: "wrong", newPassword: "NewStrongPassword!1" }),
      (err: unknown) => err instanceof ApiError && err.code === "invalid_credentials",
    )
    assert.deepEqual(invalidated, [])
  })

  it("notifies onAuthInvalidated('forbidden') on 403 forbidden without treating csrf_rejected as role loss", async () => {
    const invalidated: string[] = []
    const client = createAdminApiClient({
      getCsrfToken: () => "csrf-cookie-token-0123456789",
      onAuthInvalidated: (reason) => invalidated.push(reason),
      fetchImpl: async (input) => {
        if (String(input) === "/v1/admin/status") {
          return jsonResponse(403, {
            status: 403,
            code: "forbidden",
            detail: "需要管理员权限",
            requestId: "req-403-1",
          })
        }
        return jsonResponse(403, {
          status: 403,
          code: "csrf_rejected",
          detail: "bad csrf",
          requestId: "req-csrf-1",
        })
      },
    })

    await assert.rejects(() => client.setMemberStatus("aaaaaaaaaaaaaaaaaaaaaa", "disabled"))
    assert.deepEqual(invalidated, [])

    await assert.rejects(() => client.getAdminStatus())
    assert.deepEqual(invalidated, ["forbidden"])
  })

  it("classifies AbortError as kind='aborted' and parses Retry-After on 429", async () => {
    const abortClient = createAdminApiClient({
      fetchImpl: async () => {
        const err = new Error("The operation was aborted")
        err.name = "AbortError"
        throw err
      },
    })
    await assert.rejects(
      () => abortClient.getBootstrapStatus(),
      (err: unknown) => err instanceof ApiError && err.kind === "aborted",
    )

    const limitClient = createAdminApiClient({
      fetchImpl: async () =>
        jsonResponse(
          429,
          {
            status: 429,
            code: "rate_limited",
            detail: "too fast",
            requestId: "req-429-1",
          },
          { "Retry-After": "90" },
        ),
    })
    await assert.rejects(
      () => limitClient.login({ username: "owner", password: "wrong" }),
      (err: unknown) =>
        err instanceof ApiError &&
        err.status === 429 &&
        err.code === "rate_limited" &&
        err.retryAfterSeconds === 90 &&
        err.requestId === "req-429-1",
    )
  })

  it("refreshes expired access session before retrying logout so server session and cookies are revoked", async () => {
    let refreshCount = 0
    let logoutAttempts = 0
    let currentCsrf = "csrf-old-token-0123456789"
    const logoutCsrfHeaders: Array<string | null> = []

    const client = createAdminApiClient({
      getCsrfToken: () => currentCsrf,
      onSessionRotated: (resp) => {
        if (resp.csrfToken) {
          currentCsrf = resp.csrfToken
        }
      },
      fetchImpl: async (input, init) => {
        const url = String(input)
        const headers = new Headers(init?.headers)
        if (url === "/v1/auth/logout") {
          logoutAttempts++
          logoutCsrfHeaders.push(headers.get("X-CSRF-Token"))
          if (logoutAttempts === 1) {
            return jsonResponse(401, {
              status: 401,
              code: "session_expired",
              detail: "expired",
              requestId: "req-logout-exp",
            })
          }
          return new Response(null, { status: 204, headers: { "X-Request-Id": "req-logout-ok" } })
        }
        if (url === "/v1/auth/refresh") {
          refreshCount++
          return jsonResponse(200, sampleAuthSession)
        }
        throw new Error(`unexpected url ${url}`)
      },
    })

    await client.logout()
    assert.equal(refreshCount, 1)
    assert.equal(logoutAttempts, 2)
    assert.deepEqual(logoutCsrfHeaders, [
      "csrf-old-token-0123456789",
      sampleAuthSession.csrfToken,
    ])
  })

  it("does not abort shared single-flight refresh when one concurrent caller aborts its signal", async () => {
    let refreshCount = 0
    let refreshAborted = false
    const gate: { release: (() => void) | null } = { release: null }
    let statusAttempts = 0
    let memberAttempts = 0
    let currentCsrf = "csrf-initial-token-0123456789"

    const client = createAdminApiClient({
      getCsrfToken: () => currentCsrf,
      onSessionRotated: (resp) => {
        if (resp.csrfToken) {
          currentCsrf = resp.csrfToken
        }
      },
      fetchImpl: async (input, init) => {
        const url = String(input)
        if (url === "/v1/auth/refresh") {
          refreshCount++
          return await new Promise<Response>((resolve, reject) => {
            if (init?.signal) {
              init.signal.addEventListener("abort", () => {
                refreshAborted = true
                const err = new Error("aborted")
                err.name = "AbortError"
                reject(err)
              })
            }
            gate.release = () => resolve(jsonResponse(200, sampleAuthSession))
          })
        }
        if (url === "/v1/admin/status") {
          statusAttempts++
          if (statusAttempts === 1) {
            return jsonResponse(401, {
              status: 401,
              code: "session_expired",
              detail: "expired",
              requestId: "req-st-1",
            })
          }
          return jsonResponse(200, { initialized: true, activeUsers: 3, activeAdmins: 1 })
        }
        if (url.startsWith("/v1/admin/members")) {
          memberAttempts++
          if (memberAttempts === 1) {
            return jsonResponse(401, {
              status: 401,
              code: "session_expired",
              detail: "expired",
              requestId: "req-mem-1",
            })
          }
          return jsonResponse(200, { items: [sampleAuthSession.user] })
        }
        throw new Error(`unexpected url ${url}`)
      },
    })

    const controllerA = new AbortController()
    const reqA = client.getAdminStatus(controllerA.signal)
    const reqB = client.listMembers(undefined)

    // 等待共享 refresh 已发起
    for (let i = 0; i < 20 && !gate.release; i++) {
      await new Promise((r) => setTimeout(r, 5))
    }
    assert.ok(gate.release, "expected shared refresh to start")

    // 取消首个触发 refresh 的请求 A
    controllerA.abort()
    await assert.rejects(
      () => reqA,
      (err: unknown) => err instanceof ApiError && err.kind === "aborted",
    )

    // 放行共享 refresh：不能被 reqA 连带中止，请求 B 必须顺利续期并重试成功
    assert.equal(refreshAborted, false)
    gate.release()
    const page = await reqB
    assert.equal(refreshCount, 1)
    assert.equal(page.items.length, 1)
  })
})
