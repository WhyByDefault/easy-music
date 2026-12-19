export const ADMIN_BASE_PATH = "/admin"

export type AdminRoute =
  | "/admin/setup"
  | "/admin/login"
  | "/admin/overview"
  | "/admin/sources"
  | "/admin/catalog"
  | "/admin/users"
  | "/admin/audit"
  | "/admin/account"
  | "/admin/forbidden"

export type ProtectedAdminRoute =
  | "/admin/overview"
  | "/admin/sources"
  | "/admin/catalog"
  | "/admin/users"
  | "/admin/audit"
  | "/admin/account"

export type AuthPhase =
  | "booting"
  | "uninitialized"
  | "unauthenticated"
  | "forbidden"
  | "authenticated"

const PROTECTED_ROUTES: ReadonlySet<string> = new Set<ProtectedAdminRoute>([
  "/admin/overview",
  "/admin/sources",
  "/admin/catalog",
  "/admin/users",
  "/admin/audit",
  "/admin/account",
])

const ALL_ROUTES: ReadonlySet<string> = new Set<AdminRoute>([
  "/admin/setup",
  "/admin/login",
  "/admin/overview",
  "/admin/sources",
  "/admin/catalog",
  "/admin/users",
  "/admin/audit",
  "/admin/account",
  "/admin/forbidden",
])

export function isProtectedRoute(route: string): route is ProtectedAdminRoute {
  return PROTECTED_ROUTES.has(route)
}

/**
 * 将浏览器 pathname 归一化为受支持的后台路由；未知或根路径返回 null。
 */
export function normalizeAdminPath(pathname: string): AdminRoute | null {
  const cleaned = pathname.replace(/\/+$/, "") || "/"
  if (cleaned === "/admin" || cleaned === "/") {
    return null
  }
  if (ALL_ROUTES.has(cleaned)) {
    return cleaned as AdminRoute
  }
  return null
}

/**
 * 仅允许回跳到站内已注册的受保护后台页面，杜绝开放重定向。
 */
export function sanitizeNextPath(candidate: string | null | undefined): ProtectedAdminRoute | null {
  if (!candidate) return null
  const normalized = normalizeAdminPath(candidate)
  if (normalized && isProtectedRoute(normalized)) {
    return normalized
  }
  return null
}

export interface RouteGuardResult {
  target: AdminRoute
  preserveNext: ProtectedAdminRoute | null
}

/**
 * 纯函数路由守卫：确保未初始化强制进 setup、未登录/普通成员严禁访问受保护页。
 */
export function resolveRouteGuard(
  pathname: string,
  phase: Exclude<AuthPhase, "booting">,
  requestedNext?: string | null,
): RouteGuardResult {
  const normalized = normalizeAdminPath(pathname)

  if (phase === "uninitialized") {
    return { target: "/admin/setup", preserveNext: null }
  }

  if (phase === "forbidden") {
    return { target: "/admin/forbidden", preserveNext: null }
  }

  if (phase === "unauthenticated") {
    const nextCandidate =
      normalized && isProtectedRoute(normalized)
        ? normalized
        : sanitizeNextPath(requestedNext)
    return { target: "/admin/login", preserveNext: nextCandidate }
  }

  // 已认证阶段（authenticated）
  if (normalized && isProtectedRoute(normalized)) {
    return { target: normalized, preserveNext: null }
  }
  const safeNext = sanitizeNextPath(requestedNext)
  return { target: safeNext ?? "/admin/users", preserveNext: null }
}
