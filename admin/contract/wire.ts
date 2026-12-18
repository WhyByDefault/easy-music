// 由 scripts/contract/generate.py 生成，请勿手改。

export interface ServiceInfo {
  apiVersion: string
  version: string
  audio: boolean
  transcode?: boolean
  relay?: boolean
}
export function readServiceInfo(value: unknown): ServiceInfo {
  const o = value as Record<string, unknown>
  if (!o || !(typeof o.apiVersion === "string" &&
      typeof o.version === "string" &&
      typeof o.audio === "boolean" &&
      (o.transcode === undefined || typeof o.transcode === "boolean") &&
      (o.relay === undefined || typeof o.relay === "boolean"))) throw Error("契约不匹配")
  return value as ServiceInfo
}

export interface Problem {
  status: number
  code: string
  detail: string
  requestId: string
}
export function readProblem(value: unknown): Problem {
  const o = value as Record<string, unknown>
  if (!o || !(Number.isInteger(o.status) &&
      typeof o.code === "string" &&
      typeof o.detail === "string" &&
      typeof o.requestId === "string")) throw Error("契约不匹配")
  return value as Problem
}
