import { describe, it } from "node:test"
import assert from "node:assert/strict"
import { normalizeAdminPath, resolveRouteGuard, sanitizeNextPath } from "./router.ts"

describe("router guards", () => {
  it("forces uninitialized instances to /admin/setup even on direct protected paths", () => {
    assert.deepEqual(resolveRouteGuard("/admin/users", "uninitialized"), {
      target: "/admin/setup",
      preserveNext: null,
    })
    assert.deepEqual(resolveRouteGuard("/admin/login", "uninitialized"), {
      target: "/admin/setup",
      preserveNext: null,
    })
    assert.deepEqual(resolveRouteGuard("/admin/", "uninitialized"), {
      target: "/admin/setup",
      preserveNext: null,
    })
  })

  it("redirects unauthenticated access to /admin/login and preserves safe next route", () => {
    assert.deepEqual(resolveRouteGuard("/admin/users", "unauthenticated"), {
      target: "/admin/login",
      preserveNext: "/admin/users",
    })
    assert.deepEqual(resolveRouteGuard("/admin/audit", "unauthenticated"), {
      target: "/admin/login",
      preserveNext: "/admin/audit",
    })
    assert.deepEqual(resolveRouteGuard("/admin/setup", "unauthenticated"), {
      target: "/admin/login",
      preserveNext: null,
    })
  })

  it("forces non-admin forbidden accounts onto /admin/forbidden", () => {
    assert.deepEqual(resolveRouteGuard("/admin/users", "forbidden"), {
      target: "/admin/forbidden",
      preserveNext: null,
    })
    assert.deepEqual(resolveRouteGuard("/admin/account", "forbidden"), {
      target: "/admin/forbidden",
      preserveNext: null,
    })
  })

  it("routes authenticated admins to requested protected page or defaults to /admin/users", () => {
    assert.deepEqual(resolveRouteGuard("/admin/audit", "authenticated"), {
      target: "/admin/audit",
      preserveNext: null,
    })
    assert.deepEqual(resolveRouteGuard("/admin/login", "authenticated", "/admin/account"), {
      target: "/admin/account",
      preserveNext: null,
    })
    assert.deepEqual(resolveRouteGuard("/admin/", "authenticated"), {
      target: "/admin/users",
      preserveNext: null,
    })
  })

  it("rejects open redirect candidates in sanitizeNextPath", () => {
    assert.equal(sanitizeNextPath("https://evil.example/admin/users"), null)
    assert.equal(sanitizeNextPath("//evil.example"), null)
    assert.equal(sanitizeNextPath("/admin/login"), null)
    assert.equal(sanitizeNextPath("/admin/users/"), "/admin/users")
    assert.equal(sanitizeNextPath("/admin/overview/"), "/admin/overview")
    assert.equal(sanitizeNextPath("/admin/sources"), "/admin/sources")
    assert.equal(sanitizeNextPath("/admin/catalog"), "/admin/catalog")
    assert.equal(normalizeAdminPath("/admin/unknown"), null)
  })
})
