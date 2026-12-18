// 由 scripts/contract/generate.py 生成，请勿手改。
function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === "object" && value !== null && !Array.isArray(value)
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
