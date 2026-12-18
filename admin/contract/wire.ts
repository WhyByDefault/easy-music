// 由 scripts/contract/generate.py 生成，请勿手改。
function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === "object" && value !== null && !Array.isArray(value)
}

const ISO_UTC_RE = /^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(\.\d{1,9})?Z$/
function isIsoUtcDateTime(value: unknown): value is string {
  if (typeof value !== "string" || !ISO_UTC_RE.test(value)) return false
  const ms = Date.parse(value)
  if (Number.isNaN(ms)) return false
  return new Date(ms).toISOString().startsWith(value.slice(0, 19))
}

export interface BootstrapStatus {
  initialized: boolean
}
export function isBootstrapStatus(value: unknown): value is BootstrapStatus {
  if (!isRecord(value)) return false
  const o = value
  return typeof o.initialized === "boolean"
}
export function readBootstrapStatus(value: unknown): BootstrapStatus {
  if (!isBootstrapStatus(value)) throw Error("契约不匹配")
  return value
}

export interface BootstrapAdminRequest {
  setupToken: string
  username: string
  password: string
  displayName?: string
  transport?: "cookie" | "bearer"
  deviceName?: string
}
export function isBootstrapAdminRequest(value: unknown): value is BootstrapAdminRequest {
  if (!isRecord(value)) return false
  const o = value
  return (typeof o.setupToken === "string" && o.setupToken.length >= 16 && o.setupToken.length <= 256) &&
    (typeof o.username === "string" && o.username.length >= 3 && o.username.length <= 32) &&
    (typeof o.password === "string" && o.password.length >= 10 && o.password.length <= 128) &&
    (o.displayName === undefined || (typeof o.displayName === "string" && o.displayName.length >= 1 && o.displayName.length <= 64)) &&
    (o.transport === undefined || (typeof o.transport === "string" && (o.transport === "cookie" || o.transport === "bearer"))) &&
    (o.deviceName === undefined || (typeof o.deviceName === "string" && o.deviceName.length >= 1 && o.deviceName.length <= 64))
}
export function readBootstrapAdminRequest(value: unknown): BootstrapAdminRequest {
  if (!isBootstrapAdminRequest(value)) throw Error("契约不匹配")
  return value
}

export interface LoginRequest {
  username: string
  password: string
  transport?: "cookie" | "bearer"
  deviceName?: string
}
export function isLoginRequest(value: unknown): value is LoginRequest {
  if (!isRecord(value)) return false
  const o = value
  return (typeof o.username === "string" && o.username.length >= 1 && o.username.length <= 64) &&
    (typeof o.password === "string" && o.password.length >= 1 && o.password.length <= 128) &&
    (o.transport === undefined || (typeof o.transport === "string" && (o.transport === "cookie" || o.transport === "bearer"))) &&
    (o.deviceName === undefined || (typeof o.deviceName === "string" && o.deviceName.length >= 1 && o.deviceName.length <= 64))
}
export function readLoginRequest(value: unknown): LoginRequest {
  if (!isLoginRequest(value)) throw Error("契约不匹配")
  return value
}

export interface RefreshRequest {
  refreshToken?: string
}
export function isRefreshRequest(value: unknown): value is RefreshRequest {
  if (!isRecord(value)) return false
  const o = value
  return (o.refreshToken === undefined || (typeof o.refreshToken === "string" && o.refreshToken.length >= 16 && o.refreshToken.length <= 256))
}
export function readRefreshRequest(value: unknown): RefreshRequest {
  if (!isRefreshRequest(value)) throw Error("契约不匹配")
  return value
}

export interface AuthUser {
  id: string
  username: string
  displayName: string
  role: "admin" | "member"
  status: "active" | "disabled"
  lastLoginAt?: string
}
export function isAuthUser(value: unknown): value is AuthUser {
  if (!isRecord(value)) return false
  const o = value
  return (typeof o.id === "string" && o.id.length >= 1) &&
    (typeof o.username === "string" && o.username.length >= 1) &&
    (typeof o.displayName === "string" && o.displayName.length >= 1) &&
    (typeof o.role === "string" && (o.role === "admin" || o.role === "member")) &&
    (typeof o.status === "string" && (o.status === "active" || o.status === "disabled")) &&
    (o.lastLoginAt === undefined || isIsoUtcDateTime(o.lastLoginAt))
}
export function readAuthUser(value: unknown): AuthUser {
  if (!isAuthUser(value)) throw Error("契约不匹配")
  return value
}

export interface SessionMeta {
  id: string
  transport: "cookie" | "bearer"
  deviceName?: string
  accessExpiresAt: string
  refreshExpiresAt: string
  absoluteExpiresAt: string
}
export function isSessionMeta(value: unknown): value is SessionMeta {
  if (!isRecord(value)) return false
  const o = value
  return (typeof o.id === "string" && o.id.length >= 1) &&
    (typeof o.transport === "string" && (o.transport === "cookie" || o.transport === "bearer")) &&
    (o.deviceName === undefined || (typeof o.deviceName === "string" && o.deviceName.length >= 1 && o.deviceName.length <= 64)) &&
    isIsoUtcDateTime(o.accessExpiresAt) &&
    isIsoUtcDateTime(o.refreshExpiresAt) &&
    isIsoUtcDateTime(o.absoluteExpiresAt)
}
export function readSessionMeta(value: unknown): SessionMeta {
  if (!isSessionMeta(value)) throw Error("契约不匹配")
  return value
}

export interface AuthSessionResponse {
  user: AuthUser
  session: SessionMeta
  accessToken?: string
  refreshToken?: string
  csrfToken?: string
}
export function isAuthSessionResponse(value: unknown): value is AuthSessionResponse {
  if (!isRecord(value)) return false
  const o = value
  return isAuthUser(o.user) &&
    isSessionMeta(o.session) &&
    (o.accessToken === undefined || (typeof o.accessToken === "string" && o.accessToken.length >= 16)) &&
    (o.refreshToken === undefined || (typeof o.refreshToken === "string" && o.refreshToken.length >= 16)) &&
    (o.csrfToken === undefined || (typeof o.csrfToken === "string" && o.csrfToken.length >= 16))
}
export function readAuthSessionResponse(value: unknown): AuthSessionResponse {
  if (!isAuthSessionResponse(value)) throw Error("契约不匹配")
  return value
}

export interface CurrentAuthResponse {
  user: AuthUser
  session: SessionMeta
}
export function isCurrentAuthResponse(value: unknown): value is CurrentAuthResponse {
  if (!isRecord(value)) return false
  const o = value
  return isAuthUser(o.user) &&
    isSessionMeta(o.session)
}
export function readCurrentAuthResponse(value: unknown): CurrentAuthResponse {
  if (!isCurrentAuthResponse(value)) throw Error("契约不匹配")
  return value
}

export interface AdminStatus {
  initialized: boolean
  activeUsers: number
  activeAdmins: number
}
export function isAdminStatus(value: unknown): value is AdminStatus {
  if (!isRecord(value)) return false
  const o = value
  return typeof o.initialized === "boolean" &&
    (typeof o.activeUsers === "number" && Number.isInteger(o.activeUsers) && o.activeUsers >= -2147483648 && o.activeUsers <= 2147483647 && o.activeUsers >= 0) &&
    (typeof o.activeAdmins === "number" && Number.isInteger(o.activeAdmins) && o.activeAdmins >= -2147483648 && o.activeAdmins <= 2147483647 && o.activeAdmins >= 0)
}
export function readAdminStatus(value: unknown): AdminStatus {
  if (!isAdminStatus(value)) throw Error("契约不匹配")
  return value
}

export interface HealthStatus {
  ready: boolean
}
export function isHealthStatus(value: unknown): value is HealthStatus {
  if (!isRecord(value)) return false
  const o = value
  return typeof o.ready === "boolean"
}
export function readHealthStatus(value: unknown): HealthStatus {
  if (!isHealthStatus(value)) throw Error("契约不匹配")
  return value
}

export interface ServiceInfo {
  apiVersion: string
  version: string
  audio: boolean
  transcode?: boolean
  relay?: boolean
}
export function isServiceInfo(value: unknown): value is ServiceInfo {
  if (!isRecord(value)) return false
  const o = value
  return typeof o.apiVersion === "string" &&
    typeof o.version === "string" &&
    typeof o.audio === "boolean" &&
    (o.transcode === undefined || typeof o.transcode === "boolean") &&
    (o.relay === undefined || typeof o.relay === "boolean")
}
export function readServiceInfo(value: unknown): ServiceInfo {
  if (!isServiceInfo(value)) throw Error("契约不匹配")
  return value
}

export interface FieldError {
  field: string
  code: string
  detail: string
}
export function isFieldError(value: unknown): value is FieldError {
  if (!isRecord(value)) return false
  const o = value
  return typeof o.field === "string" &&
    typeof o.code === "string" &&
    typeof o.detail === "string"
}
export function readFieldError(value: unknown): FieldError {
  if (!isFieldError(value)) throw Error("契约不匹配")
  return value
}

export interface Problem {
  status: number
  code: string
  detail: string
  requestId: string
  errors?: FieldError[]
}
export function isProblem(value: unknown): value is Problem {
  if (!isRecord(value)) return false
  const o = value
  return (typeof o.status === "number" && Number.isInteger(o.status) && o.status >= -2147483648 && o.status <= 2147483647) &&
    typeof o.code === "string" &&
    typeof o.detail === "string" &&
    typeof o.requestId === "string" &&
    (o.errors === undefined || (Array.isArray(o.errors) && o.errors.every((v0: unknown) => isFieldError(v0))))
}
export function readProblem(value: unknown): Problem {
  if (!isProblem(value)) throw Error("契约不匹配")
  return value
}

export interface HealthProblem {
  ready: boolean
  status: number
  code: string
  detail: string
  requestId: string
  errors?: FieldError[]
}
export function isHealthProblem(value: unknown): value is HealthProblem {
  if (!isRecord(value)) return false
  const o = value
  return typeof o.ready === "boolean" &&
    (typeof o.status === "number" && Number.isInteger(o.status) && o.status >= -2147483648 && o.status <= 2147483647) &&
    typeof o.code === "string" &&
    typeof o.detail === "string" &&
    typeof o.requestId === "string" &&
    (o.errors === undefined || (Array.isArray(o.errors) && o.errors.every((v0: unknown) => isFieldError(v0))))
}
export function readHealthProblem(value: unknown): HealthProblem {
  if (!isHealthProblem(value)) throw Error("契约不匹配")
  return value
}

export interface CreateMemberRequest {
  username: string
  password: string
  displayName?: string
  role: "admin" | "member"
}
export function isCreateMemberRequest(value: unknown): value is CreateMemberRequest {
  if (!isRecord(value)) return false
  const o = value
  return (typeof o.username === "string" && o.username.length >= 3 && o.username.length <= 32) &&
    (typeof o.password === "string" && o.password.length >= 10 && o.password.length <= 128) &&
    (o.displayName === undefined || (typeof o.displayName === "string" && o.displayName.length >= 1 && o.displayName.length <= 64)) &&
    (typeof o.role === "string" && (o.role === "admin" || o.role === "member"))
}
export function readCreateMemberRequest(value: unknown): CreateMemberRequest {
  if (!isCreateMemberRequest(value)) throw Error("契约不匹配")
  return value
}

export interface MemberStatusRequest {
  status: "active" | "disabled"
}
export function isMemberStatusRequest(value: unknown): value is MemberStatusRequest {
  if (!isRecord(value)) return false
  const o = value
  return (typeof o.status === "string" && (o.status === "active" || o.status === "disabled"))
}
export function readMemberStatusRequest(value: unknown): MemberStatusRequest {
  if (!isMemberStatusRequest(value)) throw Error("契约不匹配")
  return value
}

export interface ResetPasswordRequest {
  password: string
}
export function isResetPasswordRequest(value: unknown): value is ResetPasswordRequest {
  if (!isRecord(value)) return false
  const o = value
  return (typeof o.password === "string" && o.password.length >= 10 && o.password.length <= 128)
}
export function readResetPasswordRequest(value: unknown): ResetPasswordRequest {
  if (!isResetPasswordRequest(value)) throw Error("契约不匹配")
  return value
}

export interface ChangePasswordRequest {
  currentPassword: string
  newPassword: string
}
export function isChangePasswordRequest(value: unknown): value is ChangePasswordRequest {
  if (!isRecord(value)) return false
  const o = value
  return (typeof o.currentPassword === "string" && o.currentPassword.length >= 1 && o.currentPassword.length <= 128) &&
    (typeof o.newPassword === "string" && o.newPassword.length >= 10 && o.newPassword.length <= 128)
}
export function readChangePasswordRequest(value: unknown): ChangePasswordRequest {
  if (!isChangePasswordRequest(value)) throw Error("契约不匹配")
  return value
}

export interface AuditSummary {
  occurredAt: string
  action: string
  outcome: "success" | "failure" | "denied"
  code: string
  requestId: string
}
export function isAuditSummary(value: unknown): value is AuditSummary {
  if (!isRecord(value)) return false
  const o = value
  return isIsoUtcDateTime(o.occurredAt) &&
    (typeof o.action === "string" && o.action.length >= 1) &&
    (typeof o.outcome === "string" && (o.outcome === "success" || o.outcome === "failure" || o.outcome === "denied")) &&
    typeof o.code === "string" &&
    typeof o.requestId === "string"
}
export function readAuditSummary(value: unknown): AuditSummary {
  if (!isAuditSummary(value)) throw Error("契约不匹配")
  return value
}

export interface MemberPage {
  items: AuthUser[]
  nextCursor?: string
}
export function isMemberPage(value: unknown): value is MemberPage {
  if (!isRecord(value)) return false
  const o = value
  return (Array.isArray(o.items) && o.items.every((v0: unknown) => isAuthUser(v0))) &&
    (o.nextCursor === undefined || (typeof o.nextCursor === "string" && o.nextCursor.length >= 22 && o.nextCursor.length <= 22))
}
export function readMemberPage(value: unknown): MemberPage {
  if (!isMemberPage(value)) throw Error("契约不匹配")
  return value
}

export interface SessionPage {
  items: SessionMeta[]
  nextCursor?: string
}
export function isSessionPage(value: unknown): value is SessionPage {
  if (!isRecord(value)) return false
  const o = value
  return (Array.isArray(o.items) && o.items.every((v0: unknown) => isSessionMeta(v0))) &&
    (o.nextCursor === undefined || (typeof o.nextCursor === "string" && o.nextCursor.length >= 22 && o.nextCursor.length <= 22))
}
export function readSessionPage(value: unknown): SessionPage {
  if (!isSessionPage(value)) throw Error("契约不匹配")
  return value
}

export interface AuditPage {
  items: AuditSummary[]
  nextCursor?: string
}
export function isAuditPage(value: unknown): value is AuditPage {
  if (!isRecord(value)) return false
  const o = value
  return (Array.isArray(o.items) && o.items.every((v0: unknown) => isAuditSummary(v0))) &&
    (o.nextCursor === undefined || (typeof o.nextCursor === "string" && o.nextCursor.length >= 1 && o.nextCursor.length <= 19))
}
export function readAuditPage(value: unknown): AuditPage {
  if (!isAuditPage(value)) throw Error("契约不匹配")
  return value
}
