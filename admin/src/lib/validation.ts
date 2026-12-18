import type { FieldError } from "../../contract/wire.ts"

export const USERNAME_PATTERN = /^[a-z0-9][a-z0-9._-]{2,31}$/

export type ValidationErrorKey =
  | "setup_token_required"
  | "setup_token_length"
  | "username_required"
  | "username_format"
  | "display_name_length"
  | "password_required"
  | "password_min_length"
  | "password_max_length"
  | "password_confirm_mismatch"
  | "current_password_required"

function runeLength(value: string): number {
  return Array.from(value).length
}

function utf8ByteLength(value: string): number {
  return new TextEncoder().encode(value).byteLength
}

export function normalizeUsernameInput(raw: string): string {
  return raw.trim().toLowerCase()
}

export function validateSetupToken(raw: string): ValidationErrorKey | null {
  const trimmed = raw.trim()
  if (!trimmed) return "setup_token_required"
  const len = runeLength(trimmed)
  if (len < 16 || len > 256) return "setup_token_length"
  return null
}

export function validateNewUsername(raw: string): ValidationErrorKey | null {
  const normalized = normalizeUsernameInput(raw)
  if (!normalized) return "username_required"
  if (!USERNAME_PATTERN.test(normalized)) return "username_format"
  return null
}

export function validateLoginUsername(raw: string): ValidationErrorKey | null {
  if (!raw.trim()) return "username_required"
  return null
}

export function validateDisplayName(raw: string): ValidationErrorKey | null {
  const trimmed = raw.trim()
  if (!trimmed) return null
  if (runeLength(trimmed) > 64) return "display_name_length"
  return null
}

export function validateNewPassword(raw: string): ValidationErrorKey | null {
  if (!raw) return "password_required"
  const len = runeLength(raw)
  if (len < 10) return "password_min_length"
  if (len > 128 || utf8ByteLength(raw) > 512) return "password_max_length"
  return null
}

export function validateCurrentPassword(raw: string): ValidationErrorKey | null {
  if (!raw) return "current_password_required"
  if (runeLength(raw) > 128 || utf8ByteLength(raw) > 512) return "password_max_length"
  return null
}

export function validateConfirmPassword(password: string, confirm: string): ValidationErrorKey | null {
  if (password !== confirm) return "password_confirm_mismatch"
  return null
}

/**
 * 将服务端 Problem.errors 映射为以字段名为键的查找表，便于紧贴字段展示并保留输入。
 */
export function mapFieldErrors(errors?: readonly FieldError[]): Record<string, FieldError> {
  const mapped: Record<string, FieldError> = {}
  if (!errors) return mapped
  for (const item of errors) {
    if (!mapped[item.field]) {
      mapped[item.field] = item
    }
  }
  return mapped
}
