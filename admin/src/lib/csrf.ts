export const CSRF_COOKIE_NAME = "em_csrf"
export const CSRF_HEADER_NAME = "X-CSRF-Token"

/**
 * 从 Cookie 头或 document.cookie 中精确读取 em_csrf 令牌。
 * 严格按名称匹配，避免前缀碰撞，并对 URL 编码值做安全解码。
 */
export function readCsrfTokenFromCookie(cookieSource: string): string | null {
  if (!cookieSource) return null
  const pairs = cookieSource.split(";")
  for (const rawPair of pairs) {
    const trimmed = rawPair.trim()
    if (!trimmed) continue
    const eqIndex = trimmed.indexOf("=")
    if (eqIndex <= 0) continue
    const name = trimmed.slice(0, eqIndex).trim()
    if (name !== CSRF_COOKIE_NAME) continue
    const rawValue = trimmed.slice(eqIndex + 1).trim()
    if (!rawValue) return null
    try {
      return decodeURIComponent(rawValue)
    } catch {
      return rawValue
    }
  }
  return null
}

export function readBrowserCsrfToken(): string | null {
  if (typeof document === "undefined") return null
  return readCsrfTokenFromCookie(document.cookie)
}
