import { readProblem, readServiceInfo } from "./wire.ts"

// 仅输出实验断言所需的字段，缺失的能力按关闭处理。
export async function sample(url: string): Promise<string> {
  const response = await fetch(url, { redirect: "error", signal: AbortSignal.timeout(5000) })
  const body: unknown = await response.json()
  if (response.status === 200) {
    const info = readServiceInfo(body)
    return [info.apiVersion, info.version, info.audio, info.transcode ?? false, info.relay ?? false].join(" ")
  }
  const problem = readProblem(body)
  if (problem.status !== response.status || !problem.detail || !problem.requestId ||
      problem.requestId !== response.headers.get("X-Request-Id")) {
    throw Error("错误响应不一致")
  }
  return [problem.status, problem.code].join(" ")
}
