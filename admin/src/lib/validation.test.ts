import { describe, it } from "node:test"
import assert from "node:assert/strict"
import {
  mapFieldErrors,
  validateConfirmPassword,
  validateDisplayName,
  validateNewPassword,
  validateNewUsername,
  validateSetupToken,
} from "./validation.ts"

describe("validation helpers", () => {
  it("validates username rules matching server constraints", () => {
    assert.equal(validateNewUsername(""), "username_required")
    assert.equal(validateNewUsername("ab"), "username_format")
    assert.equal(validateNewUsername("_admin"), "username_format")
    assert.equal(validateNewUsername("Owner_01"), null)
    assert.equal(validateNewUsername("alice.home-1"), null)
  })

  it("validates password length, confirmation, display name, and setup token", () => {
    assert.equal(validateNewPassword("short999"), "password_min_length")
    assert.equal(validateNewPassword("StrongPass!2026"), null)
    assert.equal(validateConfirmPassword("StrongPass!2026", "different"), "password_confirm_mismatch")
    assert.equal(validateConfirmPassword("StrongPass!2026", "StrongPass!2026"), null)
    assert.equal(validateSetupToken("short"), "setup_token_length")
    assert.equal(validateSetupToken("0123456789abcdef0123456789abcdef"), null)
    assert.equal(validateDisplayName("a".repeat(65)), "display_name_length")
    assert.equal(validateDisplayName("家庭管理员"), null)
  })

  it("maps backend FieldError array by field name", () => {
    const mapped = mapFieldErrors([
      { field: "username", code: "invalid_format", detail: "bad username" },
      { field: "password", code: "invalid_password", detail: "too weak" },
    ])
    assert.equal(mapped.username?.code, "invalid_format")
    assert.equal(mapped.password?.detail, "too weak")
  })
})
