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
  instanceId?: string
  favorites?: boolean
  playlists?: boolean
  playlistSubscriptions?: boolean
  playlistCopy?: boolean
}
export function isServiceInfo(value: unknown): value is ServiceInfo {
  if (!isRecord(value)) return false
  const o = value
  return typeof o.apiVersion === "string" &&
    typeof o.version === "string" &&
    typeof o.audio === "boolean" &&
    (o.transcode === undefined || typeof o.transcode === "boolean") &&
    (o.relay === undefined || typeof o.relay === "boolean") &&
    (o.instanceId === undefined || (typeof o.instanceId === "string" && o.instanceId.length >= 8 && o.instanceId.length <= 64)) &&
    (o.favorites === undefined || typeof o.favorites === "boolean") &&
    (o.playlists === undefined || typeof o.playlists === "boolean") &&
    (o.playlistSubscriptions === undefined || typeof o.playlistSubscriptions === "boolean") &&
    (o.playlistCopy === undefined || typeof o.playlistCopy === "boolean")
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

export interface CreateCatalogSourceRequest {
  path: string
  probe?: string
}
export function isCreateCatalogSourceRequest(value: unknown): value is CreateCatalogSourceRequest {
  if (!isRecord(value)) return false
  const o = value
  return (typeof o.path === "string" && o.path.length <= 4096) &&
    (o.probe === undefined || (typeof o.probe === "string" && o.probe.length <= 1024))
}
export function readCreateCatalogSourceRequest(value: unknown): CreateCatalogSourceRequest {
  if (!isCreateCatalogSourceRequest(value)) throw Error("契约不匹配")
  return value
}

export interface CatalogSource {
  id: string
  latestScanId?: string
  status?: "degraded" | "suspected_empty"
}
export function isCatalogSource(value: unknown): value is CatalogSource {
  if (!isRecord(value)) return false
  const o = value
  return (typeof o.id === "string" && o.id.length <= 64) &&
    (o.latestScanId === undefined || (typeof o.latestScanId === "string" && o.latestScanId.length <= 64)) &&
    (o.status === undefined || (typeof o.status === "string" && (o.status === "degraded" || o.status === "suspected_empty")))
}
export function readCatalogSource(value: unknown): CatalogSource {
  if (!isCatalogSource(value)) throw Error("契约不匹配")
  return value
}

export interface CatalogSourcePage {
  items: CatalogSource[]
  nextCursor?: string
}
export function isCatalogSourcePage(value: unknown): value is CatalogSourcePage {
  if (!isRecord(value)) return false
  const o = value
  return (Array.isArray(o.items) && o.items.length <= 100 && o.items.every((v0: unknown) => isCatalogSource(v0))) &&
    (o.nextCursor === undefined || (typeof o.nextCursor === "string" && o.nextCursor.length <= 64))
}
export function readCatalogSourcePage(value: unknown): CatalogSourcePage {
  if (!isCatalogSourcePage(value)) throw Error("契约不匹配")
  return value
}

export interface StartCatalogScanRequest {
  mode: "full" | "incremental"
}
export function isStartCatalogScanRequest(value: unknown): value is StartCatalogScanRequest {
  if (!isRecord(value)) return false
  const o = value
  return (typeof o.mode === "string" && (o.mode === "full" || o.mode === "incremental"))
}
export function readStartCatalogScanRequest(value: unknown): StartCatalogScanRequest {
  if (!isStartCatalogScanRequest(value)) throw Error("契约不匹配")
  return value
}

export interface CatalogScanFinding {
  code: string
  fileKey: string
}
export function isCatalogScanFinding(value: unknown): value is CatalogScanFinding {
  if (!isRecord(value)) return false
  const o = value
  return (typeof o.code === "string" && o.code.length <= 32) &&
    (typeof o.fileKey === "string" && o.fileKey.length <= 64)
}
export function readCatalogScanFinding(value: unknown): CatalogScanFinding {
  if (!isCatalogScanFinding(value)) throw Error("契约不匹配")
  return value
}

export interface CatalogScan {
  id: string
  sourceId: string
  mode: "full" | "incremental"
  state: "queued" | "running" | "canceling" | "canceled" | "failed" | "completed"
  reason?: string
  checkpoint?: string
  files: number
  unique: number
  duplicates: number
  parsed: number
  unsupported: number
  errors: number
  lyricsWarnings: number
  findings: CatalogScanFinding[]
  emptyImpact?: CatalogEmptyImpact
}
export function isCatalogScan(value: unknown): value is CatalogScan {
  if (!isRecord(value)) return false
  const o = value
  return (typeof o.id === "string" && o.id.length <= 64) &&
    (typeof o.sourceId === "string" && o.sourceId.length <= 64) &&
    (typeof o.mode === "string" && (o.mode === "full" || o.mode === "incremental")) &&
    (typeof o.state === "string" && (o.state === "queued" || o.state === "running" || o.state === "canceling" || o.state === "canceled" || o.state === "failed" || o.state === "completed")) &&
    (o.reason === undefined || (typeof o.reason === "string" && o.reason.length <= 32)) &&
    (o.checkpoint === undefined || (typeof o.checkpoint === "string" && o.checkpoint.length <= 64)) &&
    (typeof o.files === "number" && Number.isSafeInteger(o.files) && o.files >= 0) &&
    (typeof o.unique === "number" && Number.isSafeInteger(o.unique) && o.unique >= 0) &&
    (typeof o.duplicates === "number" && Number.isSafeInteger(o.duplicates) && o.duplicates >= 0) &&
    (typeof o.parsed === "number" && Number.isSafeInteger(o.parsed) && o.parsed >= 0) &&
    (typeof o.unsupported === "number" && Number.isSafeInteger(o.unsupported) && o.unsupported >= 0) &&
    (typeof o.errors === "number" && Number.isSafeInteger(o.errors) && o.errors >= 0) &&
    (typeof o.lyricsWarnings === "number" && Number.isSafeInteger(o.lyricsWarnings) && o.lyricsWarnings >= 0) &&
    (Array.isArray(o.findings) && o.findings.length <= 100 && o.findings.every((v0: unknown) => isCatalogScanFinding(v0))) &&
    (o.emptyImpact === undefined || isCatalogEmptyImpact(o.emptyImpact))
}
export function readCatalogScan(value: unknown): CatalogScan {
  if (!isCatalogScan(value)) throw Error("契约不匹配")
  return value
}

export interface CatalogText {
  value: string
  source: "embedded" | "sidecar" | "filename"
}
export function isCatalogText(value: unknown): value is CatalogText {
  if (!isRecord(value)) return false
  const o = value
  return (typeof o.value === "string" && o.value.length <= 65536) &&
    (typeof o.source === "string" && (o.source === "embedded" || o.source === "sidecar" || o.source === "filename"))
}
export function readCatalogText(value: unknown): CatalogText {
  if (!isCatalogText(value)) throw Error("契约不匹配")
  return value
}

export interface CatalogNames {
  value: string[]
  source: "embedded" | "sidecar" | "filename"
}
export function isCatalogNames(value: unknown): value is CatalogNames {
  if (!isRecord(value)) return false
  const o = value
  return (Array.isArray(o.value) && o.value.length <= 64 && o.value.every((v0: unknown) => (typeof v0 === "string" && v0.length <= 512))) &&
    (typeof o.source === "string" && (o.source === "embedded" || o.source === "sidecar" || o.source === "filename"))
}
export function readCatalogNames(value: unknown): CatalogNames {
  if (!isCatalogNames(value)) throw Error("契约不匹配")
  return value
}

export interface CatalogNumber {
  value: number
  source: "embedded" | "sidecar" | "filename"
}
export function isCatalogNumber(value: unknown): value is CatalogNumber {
  if (!isRecord(value)) return false
  const o = value
  return (typeof o.value === "number" && Number.isSafeInteger(o.value) && o.value >= 0) &&
    (typeof o.source === "string" && (o.source === "embedded" || o.source === "sidecar" || o.source === "filename"))
}
export function readCatalogNumber(value: unknown): CatalogNumber {
  if (!isCatalogNumber(value)) throw Error("契约不匹配")
  return value
}

export interface CatalogMetadata {
  title: CatalogText
  artists?: CatalogNames
  album?: CatalogText
  albumArtists?: CatalogNames
  disc?: CatalogNumber
  track?: CatalogNumber
  genre?: CatalogText
  lyrics?: CatalogLyrics
  cover?: CatalogText
}
export function isCatalogMetadata(value: unknown): value is CatalogMetadata {
  if (!isRecord(value)) return false
  const o = value
  return isCatalogText(o.title) &&
    (o.artists === undefined || isCatalogNames(o.artists)) &&
    (o.album === undefined || isCatalogText(o.album)) &&
    (o.albumArtists === undefined || isCatalogNames(o.albumArtists)) &&
    (o.disc === undefined || isCatalogNumber(o.disc)) &&
    (o.track === undefined || isCatalogNumber(o.track)) &&
    (o.genre === undefined || isCatalogText(o.genre)) &&
    (o.lyrics === undefined || isCatalogLyrics(o.lyrics)) &&
    (o.cover === undefined || isCatalogText(o.cover))
}
export function readCatalogMetadata(value: unknown): CatalogMetadata {
  if (!isCatalogMetadata(value)) throw Error("契约不匹配")
  return value
}

export interface CatalogTrack {
  id: string
  copies: number
  metadata: CatalogMetadata
}
export function isCatalogTrack(value: unknown): value is CatalogTrack {
  if (!isRecord(value)) return false
  const o = value
  return (typeof o.id === "string" && o.id.length <= 64) &&
    (typeof o.copies === "number" && Number.isSafeInteger(o.copies) && o.copies >= 0) &&
    isCatalogMetadata(o.metadata)
}
export function readCatalogTrack(value: unknown): CatalogTrack {
  if (!isCatalogTrack(value)) throw Error("契约不匹配")
  return value
}

export interface CatalogTrackPage {
  items: CatalogTrack[]
  nextCursor?: string
}
export function isCatalogTrackPage(value: unknown): value is CatalogTrackPage {
  if (!isRecord(value)) return false
  const o = value
  return (Array.isArray(o.items) && o.items.length <= 100 && o.items.every((v0: unknown) => isCatalogTrack(v0))) &&
    (o.nextCursor === undefined || (typeof o.nextCursor === "string" && o.nextCursor.length <= 64))
}
export function readCatalogTrackPage(value: unknown): CatalogTrackPage {
  if (!isCatalogTrackPage(value)) throw Error("契约不匹配")
  return value
}

export interface CatalogCopy {
  sourceId: string
  fileKey: string
  metadata: CatalogMetadata
}
export function isCatalogCopy(value: unknown): value is CatalogCopy {
  if (!isRecord(value)) return false
  const o = value
  return (typeof o.sourceId === "string" && o.sourceId.length <= 64) &&
    (typeof o.fileKey === "string" && o.fileKey.length <= 64) &&
    isCatalogMetadata(o.metadata)
}
export function readCatalogCopy(value: unknown): CatalogCopy {
  if (!isCatalogCopy(value)) throw Error("契约不匹配")
  return value
}

export interface CatalogCopyPage {
  items: CatalogCopy[]
  nextCursor?: string
}
export function isCatalogCopyPage(value: unknown): value is CatalogCopyPage {
  if (!isRecord(value)) return false
  const o = value
  return (Array.isArray(o.items) && o.items.length <= 100 && o.items.every((v0: unknown) => isCatalogCopy(v0))) &&
    (o.nextCursor === undefined || (typeof o.nextCursor === "string" && o.nextCursor.length <= 64))
}
export function readCatalogCopyPage(value: unknown): CatalogCopyPage {
  if (!isCatalogCopyPage(value)) throw Error("契约不匹配")
  return value
}

export interface CatalogLyricWord {
  atMs: number
  text: string
}
export function isCatalogLyricWord(value: unknown): value is CatalogLyricWord {
  if (!isRecord(value)) return false
  const o = value
  return (typeof o.atMs === "number" && Number.isSafeInteger(o.atMs) && o.atMs >= 0) &&
    (typeof o.text === "string" && o.text.length <= 65536)
}
export function readCatalogLyricWord(value: unknown): CatalogLyricWord {
  if (!isCatalogLyricWord(value)) throw Error("契约不匹配")
  return value
}

export interface CatalogLyricLine {
  atMs: number
  text: string
  words?: CatalogLyricWord[]
}
export function isCatalogLyricLine(value: unknown): value is CatalogLyricLine {
  if (!isRecord(value)) return false
  const o = value
  return (typeof o.atMs === "number" && Number.isSafeInteger(o.atMs) && o.atMs >= 0) &&
    (typeof o.text === "string" && o.text.length <= 65536) &&
    (o.words === undefined || (Array.isArray(o.words) && o.words.length <= 12000 && o.words.every((v0: unknown) => isCatalogLyricWord(v0))))
}
export function readCatalogLyricLine(value: unknown): CatalogLyricLine {
  if (!isCatalogLyricLine(value)) throw Error("契约不匹配")
  return value
}

export interface CatalogLyrics {
  value: string
  source: "embedded" | "sidecar" | "filename"
  lines?: CatalogLyricLine[]
}
export function isCatalogLyrics(value: unknown): value is CatalogLyrics {
  if (!isRecord(value)) return false
  const o = value
  return (typeof o.value === "string" && o.value.length <= 65536) &&
    (typeof o.source === "string" && (o.source === "embedded" || o.source === "sidecar" || o.source === "filename")) &&
    (o.lines === undefined || (Array.isArray(o.lines) && o.lines.length <= 12000 && o.lines.every((v0: unknown) => isCatalogLyricLine(v0))))
}
export function readCatalogLyrics(value: unknown): CatalogLyrics {
  if (!isCatalogLyrics(value)) throw Error("契约不匹配")
  return value
}

export interface CatalogFindingPage {
  items: CatalogScanFinding[]
  nextCursor?: string
}
export function isCatalogFindingPage(value: unknown): value is CatalogFindingPage {
  if (!isRecord(value)) return false
  const o = value
  return (Array.isArray(o.items) && o.items.length <= 100 && o.items.every((v0: unknown) => isCatalogScanFinding(v0))) &&
    (o.nextCursor === undefined || (typeof o.nextCursor === "string" && o.nextCursor.length <= 64))
}
export function readCatalogFindingPage(value: unknown): CatalogFindingPage {
  if (!isCatalogFindingPage(value)) throw Error("契约不匹配")
  return value
}

export interface CatalogEmptyImpact {
  copies: number
  tracks: number
  tracksWithoutOtherCopies: number
  expiresAt: string
}
export function isCatalogEmptyImpact(value: unknown): value is CatalogEmptyImpact {
  if (!isRecord(value)) return false
  const o = value
  return (typeof o.copies === "number" && Number.isSafeInteger(o.copies) && o.copies >= 0) &&
    (typeof o.tracks === "number" && Number.isSafeInteger(o.tracks) && o.tracks >= 0) &&
    (typeof o.tracksWithoutOtherCopies === "number" && Number.isSafeInteger(o.tracksWithoutOtherCopies) && o.tracksWithoutOtherCopies >= 0) &&
    isIsoUtcDateTime(o.expiresAt)
}
export function readCatalogEmptyImpact(value: unknown): CatalogEmptyImpact {
  if (!isCatalogEmptyImpact(value)) throw Error("契约不匹配")
  return value
}

export interface CatalogTrackAvailability {
  id: string
  status: "active" | "missing" | "unavailable" | "manual"
  copies: number
  delistedAt?: string
  restoredAt?: string
}
export function isCatalogTrackAvailability(value: unknown): value is CatalogTrackAvailability {
  if (!isRecord(value)) return false
  const o = value
  return (typeof o.id === "string" && o.id.length <= 64) &&
    (typeof o.status === "string" && (o.status === "active" || o.status === "missing" || o.status === "unavailable" || o.status === "manual")) &&
    (typeof o.copies === "number" && Number.isSafeInteger(o.copies) && o.copies >= 0) &&
    (o.delistedAt === undefined || isIsoUtcDateTime(o.delistedAt)) &&
    (o.restoredAt === undefined || isIsoUtcDateTime(o.restoredAt))
}
export function readCatalogTrackAvailability(value: unknown): CatalogTrackAvailability {
  if (!isCatalogTrackAvailability(value)) throw Error("契约不匹配")
  return value
}

export interface CatalogUploadItem {
  itemId: string
  status: "pending" | "created" | "duplicate" | "failed"
  trackId?: string
  code?: "invalid_filename" | "unsupported_format" | "item_too_large" | "invalid_audio" | "item_unavailable" | "processing_timeout" | "interrupted"
}
export function isCatalogUploadItem(value: unknown): value is CatalogUploadItem {
  if (!isRecord(value)) return false
  const o = value
  return (typeof o.itemId === "string" && o.itemId.length >= 1 && o.itemId.length <= 64) &&
    (typeof o.status === "string" && (o.status === "pending" || o.status === "created" || o.status === "duplicate" || o.status === "failed")) &&
    (o.trackId === undefined || (typeof o.trackId === "string" && o.trackId.length >= 1 && o.trackId.length <= 64)) &&
    (o.code === undefined || (typeof o.code === "string" && (o.code === "invalid_filename" || o.code === "unsupported_format" || o.code === "item_too_large" || o.code === "invalid_audio" || o.code === "item_unavailable" || o.code === "processing_timeout" || o.code === "interrupted")))
}
export function readCatalogUploadItem(value: unknown): CatalogUploadItem {
  if (!isCatalogUploadItem(value)) throw Error("契约不匹配")
  return value
}

export interface CatalogUploadBatch {
  batchId: string
  items: CatalogUploadItem[]
}
export function isCatalogUploadBatch(value: unknown): value is CatalogUploadBatch {
  if (!isRecord(value)) return false
  const o = value
  return (typeof o.batchId === "string" && o.batchId.length >= 1 && o.batchId.length <= 64) &&
    (Array.isArray(o.items) && o.items.length >= 1 && o.items.length <= 8 && o.items.every((v0: unknown) => isCatalogUploadItem(v0)))
}
export function readCatalogUploadBatch(value: unknown): CatalogUploadBatch {
  if (!isCatalogUploadBatch(value)) throw Error("契约不匹配")
  return value
}

export interface MemberTrack {
  id: string
  copies: number
  status: "active" | "unavailable"
  metadata: CatalogMetadata
}
export function isMemberTrack(value: unknown): value is MemberTrack {
  if (!isRecord(value)) return false
  const o = value
  return (typeof o.id === "string" && o.id.length <= 64) &&
    (typeof o.copies === "number" && Number.isSafeInteger(o.copies) && o.copies >= 0) &&
    (typeof o.status === "string" && (o.status === "active" || o.status === "unavailable")) &&
    isCatalogMetadata(o.metadata)
}
export function readMemberTrack(value: unknown): MemberTrack {
  if (!isMemberTrack(value)) throw Error("契约不匹配")
  return value
}

export interface MemberTrackPage {
  items: MemberTrack[]
  nextCursor?: string
  total: number
}
export function isMemberTrackPage(value: unknown): value is MemberTrackPage {
  if (!isRecord(value)) return false
  const o = value
  return (Array.isArray(o.items) && o.items.length <= 100 && o.items.every((v0: unknown) => isMemberTrack(v0))) &&
    (o.nextCursor === undefined || (typeof o.nextCursor === "string" && o.nextCursor.length <= 512)) &&
    (typeof o.total === "number" && Number.isSafeInteger(o.total) && o.total >= 0)
}
export function readMemberTrackPage(value: unknown): MemberTrackPage {
  if (!isMemberTrackPage(value)) throw Error("契约不匹配")
  return value
}

export interface MemberCatalogGroup {
  id: string
  name: string
  trackCount: number
  albumArtists?: string[]
  sourceAlias?: string
  relativePath?: string
  parentId?: string
}
export function isMemberCatalogGroup(value: unknown): value is MemberCatalogGroup {
  if (!isRecord(value)) return false
  const o = value
  return (typeof o.id === "string" && o.id.length <= 64) &&
    (typeof o.name === "string" && o.name.length <= 4096) &&
    (typeof o.trackCount === "number" && Number.isSafeInteger(o.trackCount) && o.trackCount >= 0) &&
    (o.albumArtists === undefined || (Array.isArray(o.albumArtists) && o.albumArtists.length <= 64 && o.albumArtists.every((v0: unknown) => (typeof v0 === "string" && v0.length <= 512)))) &&
    (o.sourceAlias === undefined || (typeof o.sourceAlias === "string" && o.sourceAlias.length <= 64)) &&
    (o.relativePath === undefined || (typeof o.relativePath === "string" && o.relativePath.length <= 4096)) &&
    (o.parentId === undefined || (typeof o.parentId === "string" && o.parentId.length <= 64))
}
export function readMemberCatalogGroup(value: unknown): MemberCatalogGroup {
  if (!isMemberCatalogGroup(value)) throw Error("契约不匹配")
  return value
}

export interface MemberCatalogGroupPage {
  items: MemberCatalogGroup[]
  nextCursor?: string
  total: number
}
export function isMemberCatalogGroupPage(value: unknown): value is MemberCatalogGroupPage {
  if (!isRecord(value)) return false
  const o = value
  return (Array.isArray(o.items) && o.items.length <= 100 && o.items.every((v0: unknown) => isMemberCatalogGroup(v0))) &&
    (o.nextCursor === undefined || (typeof o.nextCursor === "string" && o.nextCursor.length <= 512)) &&
    (typeof o.total === "number" && Number.isSafeInteger(o.total) && o.total >= 0)
}
export function readMemberCatalogGroupPage(value: unknown): MemberCatalogGroupPage {
  if (!isMemberCatalogGroupPage(value)) throw Error("契约不匹配")
  return value
}

export interface MemberSearchPage {
  items: MemberTrack[]
  nextCursor?: string
  truncated: boolean
}
export function isMemberSearchPage(value: unknown): value is MemberSearchPage {
  if (!isRecord(value)) return false
  const o = value
  return (Array.isArray(o.items) && o.items.length <= 100 && o.items.every((v0: unknown) => isMemberTrack(v0))) &&
    (o.nextCursor === undefined || (typeof o.nextCursor === "string" && o.nextCursor.length <= 512)) &&
    typeof o.truncated === "boolean"
}
export function readMemberSearchPage(value: unknown): MemberSearchPage {
  if (!isMemberSearchPage(value)) throw Error("契约不匹配")
  return value
}

export interface MemberSearchRebuild {
  indexed: number
}
export function isMemberSearchRebuild(value: unknown): value is MemberSearchRebuild {
  if (!isRecord(value)) return false
  const o = value
  return (typeof o.indexed === "number" && Number.isSafeInteger(o.indexed) && o.indexed >= 0)
}
export function readMemberSearchRebuild(value: unknown): MemberSearchRebuild {
  if (!isMemberSearchRebuild(value)) throw Error("契约不匹配")
  return value
}

export interface PlayEventInput {
  eventId: string
  trackId: string
  playedAt: string
}
export function isPlayEventInput(value: unknown): value is PlayEventInput {
  if (!isRecord(value)) return false
  const o = value
  return (typeof o.eventId === "string" && o.eventId.length >= 1 && o.eventId.length <= 64) &&
    (typeof o.trackId === "string" && o.trackId.length >= 64 && o.trackId.length <= 64) &&
    isIsoUtcDateTime(o.playedAt)
}
export function readPlayEventInput(value: unknown): PlayEventInput {
  if (!isPlayEventInput(value)) throw Error("契约不匹配")
  return value
}

export interface PlayEventBatchRequest {
  events: PlayEventInput[]
}
export function isPlayEventBatchRequest(value: unknown): value is PlayEventBatchRequest {
  if (!isRecord(value)) return false
  const o = value
  return (Array.isArray(o.events) && o.events.length >= 1 && o.events.length <= 100 && o.events.every((v0: unknown) => isPlayEventInput(v0)))
}
export function readPlayEventBatchRequest(value: unknown): PlayEventBatchRequest {
  if (!isPlayEventBatchRequest(value)) throw Error("契约不匹配")
  return value
}

export interface PlayEventBatchResult {
  accepted: number
  deduplicated: number
}
export function isPlayEventBatchResult(value: unknown): value is PlayEventBatchResult {
  if (!isRecord(value)) return false
  const o = value
  return (typeof o.accepted === "number" && Number.isInteger(o.accepted) && o.accepted >= -2147483648 && o.accepted <= 2147483647 && o.accepted >= 0) &&
    (typeof o.deduplicated === "number" && Number.isInteger(o.deduplicated) && o.deduplicated >= -2147483648 && o.deduplicated <= 2147483647 && o.deduplicated >= 0)
}
export function readPlayEventBatchResult(value: unknown): PlayEventBatchResult {
  if (!isPlayEventBatchResult(value)) throw Error("契约不匹配")
  return value
}

export interface PlayEventRecord {
  eventId: string
  trackId: string
  playedAt: string
  receivedAt: string
}
export function isPlayEventRecord(value: unknown): value is PlayEventRecord {
  if (!isRecord(value)) return false
  const o = value
  return (typeof o.eventId === "string" && o.eventId.length >= 1 && o.eventId.length <= 64) &&
    (typeof o.trackId === "string" && o.trackId.length >= 64 && o.trackId.length <= 64) &&
    isIsoUtcDateTime(o.playedAt) &&
    isIsoUtcDateTime(o.receivedAt)
}
export function readPlayEventRecord(value: unknown): PlayEventRecord {
  if (!isPlayEventRecord(value)) throw Error("契约不匹配")
  return value
}

export interface PlayEventPage {
  items: PlayEventRecord[]
  nextCursor?: string
  total: number
}
export function isPlayEventPage(value: unknown): value is PlayEventPage {
  if (!isRecord(value)) return false
  const o = value
  return (Array.isArray(o.items) && o.items.length <= 100 && o.items.every((v0: unknown) => isPlayEventRecord(v0))) &&
    (o.nextCursor === undefined || (typeof o.nextCursor === "string" && o.nextCursor.length >= 1 && o.nextCursor.length <= 128)) &&
    (typeof o.total === "number" && Number.isSafeInteger(o.total) && o.total >= 0)
}
export function readPlayEventPage(value: unknown): PlayEventPage {
  if (!isPlayEventPage(value)) throw Error("契约不匹配")
  return value
}

export interface AdminTranscodeStatus {
  enabled: boolean
  configuredMaxJobs: number
  effectiveMaxJobs: number
  activeJobs: number
  waitingRequests: number
  maxWaitingQueue: number
  cacheMaxBytes: number
  cacheUsedBytes: number
  cacheEntryCount: number
  cleanupScope: string
  supportedQualities: ("original" | "aac_256" | "aac_128" | "aac_64")[]
  profileVersion: string
}
export function isAdminTranscodeStatus(value: unknown): value is AdminTranscodeStatus {
  if (!isRecord(value)) return false
  const o = value
  return typeof o.enabled === "boolean" &&
    (typeof o.configuredMaxJobs === "number" && Number.isInteger(o.configuredMaxJobs) && o.configuredMaxJobs >= -2147483648 && o.configuredMaxJobs <= 2147483647 && o.configuredMaxJobs >= 0 && o.configuredMaxJobs <= 8) &&
    (typeof o.effectiveMaxJobs === "number" && Number.isInteger(o.effectiveMaxJobs) && o.effectiveMaxJobs >= -2147483648 && o.effectiveMaxJobs <= 2147483647 && o.effectiveMaxJobs >= 0 && o.effectiveMaxJobs <= 8) &&
    (typeof o.activeJobs === "number" && Number.isInteger(o.activeJobs) && o.activeJobs >= -2147483648 && o.activeJobs <= 2147483647 && o.activeJobs >= 0) &&
    (typeof o.waitingRequests === "number" && Number.isInteger(o.waitingRequests) && o.waitingRequests >= -2147483648 && o.waitingRequests <= 2147483647 && o.waitingRequests >= 0) &&
    (typeof o.maxWaitingQueue === "number" && Number.isInteger(o.maxWaitingQueue) && o.maxWaitingQueue >= -2147483648 && o.maxWaitingQueue <= 2147483647 && o.maxWaitingQueue >= 0) &&
    (typeof o.cacheMaxBytes === "number" && Number.isSafeInteger(o.cacheMaxBytes) && o.cacheMaxBytes >= 0) &&
    (typeof o.cacheUsedBytes === "number" && Number.isSafeInteger(o.cacheUsedBytes) && o.cacheUsedBytes >= 0) &&
    (typeof o.cacheEntryCount === "number" && Number.isInteger(o.cacheEntryCount) && o.cacheEntryCount >= -2147483648 && o.cacheEntryCount <= 2147483647 && o.cacheEntryCount >= 0) &&
    (typeof o.cleanupScope === "string" && o.cleanupScope.length >= 1) &&
    (Array.isArray(o.supportedQualities) && o.supportedQualities.every((v0: unknown) => (typeof v0 === "string" && (v0 === "original" || v0 === "aac_256" || v0 === "aac_128" || v0 === "aac_64")))) &&
    (typeof o.profileVersion === "string" && o.profileVersion.length >= 1)
}
export function readAdminTranscodeStatus(value: unknown): AdminTranscodeStatus {
  if (!isAdminTranscodeStatus(value)) throw Error("契约不匹配")
  return value
}

export interface AdminDegradedSource {
  id: string
  status: "degraded" | "suspected_empty"
  latestScanId: string
}
export function isAdminDegradedSource(value: unknown): value is AdminDegradedSource {
  if (!isRecord(value)) return false
  const o = value
  return (typeof o.id === "string" && o.id.length >= 1) &&
    (typeof o.status === "string" && (o.status === "degraded" || o.status === "suspected_empty")) &&
    (typeof o.latestScanId === "string" && o.latestScanId.length >= 1)
}
export function readAdminDegradedSource(value: unknown): AdminDegradedSource {
  if (!isAdminDegradedSource(value)) throw Error("契约不匹配")
  return value
}

export interface AdminOverview {
  sampledAt: string
  totalTracks: number
  activeTracks: number
  delistedTracks: number
  unavailableTracks: number
  missingTracks: number
  sourceCount: number
  degradedSources: AdminDegradedSource[]
  transcode: AdminTranscodeStatus
}
export function isAdminOverview(value: unknown): value is AdminOverview {
  if (!isRecord(value)) return false
  const o = value
  return isIsoUtcDateTime(o.sampledAt) &&
    (typeof o.totalTracks === "number" && Number.isSafeInteger(o.totalTracks) && o.totalTracks >= 0) &&
    (typeof o.activeTracks === "number" && Number.isSafeInteger(o.activeTracks) && o.activeTracks >= 0) &&
    (typeof o.delistedTracks === "number" && Number.isSafeInteger(o.delistedTracks) && o.delistedTracks >= 0) &&
    (typeof o.unavailableTracks === "number" && Number.isSafeInteger(o.unavailableTracks) && o.unavailableTracks >= 0) &&
    (typeof o.missingTracks === "number" && Number.isSafeInteger(o.missingTracks) && o.missingTracks >= 0) &&
    (typeof o.sourceCount === "number" && Number.isSafeInteger(o.sourceCount) && o.sourceCount >= 0) &&
    (Array.isArray(o.degradedSources) && o.degradedSources.every((v0: unknown) => isAdminDegradedSource(v0))) &&
    isAdminTranscodeStatus(o.transcode)
}
export function readAdminOverview(value: unknown): AdminOverview {
  if (!isAdminOverview(value)) throw Error("契约不匹配")
  return value
}

export interface AdminConfigEntry {
  key: string
  value: string
  source: "default" | "db" | "file" | "env"
  locked: boolean
  sensitive: boolean
}
export function isAdminConfigEntry(value: unknown): value is AdminConfigEntry {
  if (!isRecord(value)) return false
  const o = value
  return (typeof o.key === "string" && o.key.length >= 1) &&
    typeof o.value === "string" &&
    (typeof o.source === "string" && (o.source === "default" || o.source === "db" || o.source === "file" || o.source === "env")) &&
    typeof o.locked === "boolean" &&
    typeof o.sensitive === "boolean"
}
export function readAdminConfigEntry(value: unknown): AdminConfigEntry {
  if (!isAdminConfigEntry(value)) throw Error("契约不匹配")
  return value
}

export interface AdminDiagnosticError {
  at: string
  requestId: string
  route: string
  status: number
  code: string
  latencyMs: number
}
export function isAdminDiagnosticError(value: unknown): value is AdminDiagnosticError {
  if (!isRecord(value)) return false
  const o = value
  return isIsoUtcDateTime(o.at) &&
    typeof o.requestId === "string" &&
    typeof o.route === "string" &&
    (typeof o.status === "number" && Number.isInteger(o.status) && o.status >= -2147483648 && o.status <= 2147483647 && o.status >= 400 && o.status <= 599) &&
    typeof o.code === "string" &&
    (typeof o.latencyMs === "number" && Number.isFinite(o.latencyMs) && o.latencyMs >= 0)
}
export function readAdminDiagnosticError(value: unknown): AdminDiagnosticError {
  if (!isAdminDiagnosticError(value)) throw Error("契约不匹配")
  return value
}

export interface AdminDiagnostics {
  sampledAt: string
  config: AdminConfigEntry[]
  degradedSources: AdminDegradedSource[]
  recentErrors: AdminDiagnosticError[]
}
export function isAdminDiagnostics(value: unknown): value is AdminDiagnostics {
  if (!isRecord(value)) return false
  const o = value
  return isIsoUtcDateTime(o.sampledAt) &&
    (Array.isArray(o.config) && o.config.every((v0: unknown) => isAdminConfigEntry(v0))) &&
    (Array.isArray(o.degradedSources) && o.degradedSources.every((v0: unknown) => isAdminDegradedSource(v0))) &&
    (Array.isArray(o.recentErrors) && o.recentErrors.every((v0: unknown) => isAdminDiagnosticError(v0)))
}
export function readAdminDiagnostics(value: unknown): AdminDiagnostics {
  if (!isAdminDiagnostics(value)) throw Error("契约不匹配")
  return value
}

export interface AssetTrack {
  trackId: string
  title: string
  artist: string
  status: "active" | "unavailable" | "delisted" | "missing"
}
export function isAssetTrack(value: unknown): value is AssetTrack {
  if (!isRecord(value)) return false
  const o = value
  return (typeof o.trackId === "string" && o.trackId.length >= 64 && o.trackId.length <= 64) &&
    (typeof o.title === "string" && o.title.length <= 65536) &&
    (typeof o.artist === "string" && o.artist.length <= 65536) &&
    (typeof o.status === "string" && (o.status === "active" || o.status === "unavailable" || o.status === "delisted" || o.status === "missing"))
}
export function readAssetTrack(value: unknown): AssetTrack {
  if (!isAssetTrack(value)) throw Error("契约不匹配")
  return value
}

export interface FavoritePage {
  items: AssetTrack[]
  nextCursor?: string
}
export function isFavoritePage(value: unknown): value is FavoritePage {
  if (!isRecord(value)) return false
  const o = value
  return (Array.isArray(o.items) && o.items.length <= 100 && o.items.every((v0: unknown) => isAssetTrack(v0))) &&
    (o.nextCursor === undefined || (typeof o.nextCursor === "string" && o.nextCursor.length <= 128))
}
export function readFavoritePage(value: unknown): FavoritePage {
  if (!isFavoritePage(value)) throw Error("契约不匹配")
  return value
}

export interface PlaylistSummary {
  id: string
  title: string
  description: string
  public: boolean
  version: number
  owned: boolean
  subscribed: boolean
  hasCover: boolean
}
export function isPlaylistSummary(value: unknown): value is PlaylistSummary {
  if (!isRecord(value)) return false
  const o = value
  return (typeof o.id === "string" && o.id.length >= 1 && o.id.length <= 64) &&
    (typeof o.title === "string" && o.title.length >= 1 && o.title.length <= 200) &&
    (typeof o.description === "string" && o.description.length <= 2000) &&
    typeof o.public === "boolean" &&
    (typeof o.version === "number" && Number.isSafeInteger(o.version) && o.version >= 1) &&
    typeof o.owned === "boolean" &&
    typeof o.subscribed === "boolean" &&
    typeof o.hasCover === "boolean"
}
export function readPlaylistSummary(value: unknown): PlaylistSummary {
  if (!isPlaylistSummary(value)) throw Error("契约不匹配")
  return value
}

export interface PlaylistPage {
  items: PlaylistSummary[]
  nextCursor?: string
}
export function isPlaylistPage(value: unknown): value is PlaylistPage {
  if (!isRecord(value)) return false
  const o = value
  return (Array.isArray(o.items) && o.items.length <= 100 && o.items.every((v0: unknown) => isPlaylistSummary(v0))) &&
    (o.nextCursor === undefined || (typeof o.nextCursor === "string" && o.nextCursor.length <= 128))
}
export function readPlaylistPage(value: unknown): PlaylistPage {
  if (!isPlaylistPage(value)) throw Error("契约不匹配")
  return value
}

export interface PlaylistDetail {
  playlist: PlaylistSummary
  tracks: AssetTrack[]
}
export function isPlaylistDetail(value: unknown): value is PlaylistDetail {
  if (!isRecord(value)) return false
  const o = value
  return isPlaylistSummary(o.playlist) &&
    (Array.isArray(o.tracks) && o.tracks.length <= 1000 && o.tracks.every((v0: unknown) => isAssetTrack(v0)))
}
export function readPlaylistDetail(value: unknown): PlaylistDetail {
  if (!isPlaylistDetail(value)) throw Error("契约不匹配")
  return value
}

export interface PlaylistCreate {
  title: string
  description: string
}
export function isPlaylistCreate(value: unknown): value is PlaylistCreate {
  if (!isRecord(value)) return false
  const o = value
  return (typeof o.title === "string" && o.title.length >= 1 && o.title.length <= 200) &&
    (typeof o.description === "string" && o.description.length <= 2000)
}
export function readPlaylistCreate(value: unknown): PlaylistCreate {
  if (!isPlaylistCreate(value)) throw Error("契约不匹配")
  return value
}

export interface PlaylistUpdate {
  version: number
  title: string
  description: string
  public: boolean
  trackIds: string[]
}
export function isPlaylistUpdate(value: unknown): value is PlaylistUpdate {
  if (!isRecord(value)) return false
  const o = value
  return (typeof o.version === "number" && Number.isSafeInteger(o.version) && o.version >= 1) &&
    (typeof o.title === "string" && o.title.length >= 1 && o.title.length <= 200) &&
    (typeof o.description === "string" && o.description.length <= 2000) &&
    typeof o.public === "boolean" &&
    (Array.isArray(o.trackIds) && o.trackIds.length <= 1000 && o.trackIds.every((v0: unknown) => (typeof v0 === "string" && v0.length >= 64 && v0.length <= 64)))
}
export function readPlaylistUpdate(value: unknown): PlaylistUpdate {
  if (!isPlaylistUpdate(value)) throw Error("契约不匹配")
  return value
}
