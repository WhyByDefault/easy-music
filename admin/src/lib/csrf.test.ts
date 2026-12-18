import { describe, it } from "node:test"
import assert from "node:assert/strict"
import { readCsrfTokenFromCookie } from "./csrf.ts"

describe("readCsrfTokenFromCookie", () => {
  it("extracts exact em_csrf token and ignores prefix-similar cookies", () => {
    const cookie = "other=1; em_csrf_fake=wrong; em_csrf=tok_1234567890abcdef; em_session=hidden"
    assert.equal(readCsrfTokenFromCookie(cookie), "tok_1234567890abcdef")
  })

  it("decodes URI-encoded token values safely", () => {
    const cookie = "em_csrf=abc%2Bdef%3D%3D"
    assert.equal(readCsrfTokenFromCookie(cookie), "abc+def==")
  })

  it("returns null when cookie is missing or empty", () => {
    assert.equal(readCsrfTokenFromCookie(""), null)
    assert.equal(readCsrfTokenFromCookie("em_csrf=; other=1"), null)
    assert.equal(readCsrfTokenFromCookie("foo=bar"), null)
  })
})
