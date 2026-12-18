import {
  readHealthProblem,
  readHealthStatus,
  readProblem,
  readServiceInfo,
  type FieldError,
} from "./wire.ts"

function assertStandardHeaders(headers: Headers): string {
  const requestId = headers.get("X-Request-Id")
  if (!requestId) {
    throw Error("错误响应不一致: 缺少 X-Request-Id")
  }
  if (headers.get("Cache-Control") !== "no-store") {
    throw Error("错误响应不一致: Cache-Control 非 no-store")
  }
  return requestId
}

function assertProblemConsistent(
  problem: { status: number; code: string; detail: string; requestId: string; errors?: FieldError[] },
  httpStatus: number,
  requestId: string,
): void {
  if (
    problem.status !== httpStatus ||
    !problem.code ||
    !problem.detail ||
    !problem.requestId ||
    problem.requestId !== requestId
  ) {
    throw Error("错误响应不一致")
  }
}

// 核对正式服务说明、就绪状态与统一错误响应，缺失的可选能力按关闭处理。
export async function sample(url: string, method = "GET"): Promise<string> {
  const response = await fetch(url, {
    method,
    redirect: "error",
    signal: AbortSignal.timeout(5000),
  })
  const requestId = assertStandardHeaders(response.headers)
  const pathname = new URL(url).pathname
  const body: unknown = await response.json()

  if (pathname === "/v1/health" && method === "GET") {
    if (response.status === 200) {
      const health = readHealthStatus(body)
      return `ready=${health.ready}`
    }
    const problem = readHealthProblem(body)
    if (problem.ready !== false) {
      throw Error("错误响应不一致")
    }
    assertProblemConsistent(problem, response.status, requestId)
    return `${problem.status} ${problem.code} ready=${problem.ready}`
  }

  if (response.status === 200) {
    const info = readServiceInfo(body)
    return [
      info.apiVersion,
      info.version,
      info.audio,
      info.transcode ?? false,
      info.relay ?? false,
    ].join(" ")
  }

  const problem = readProblem(body)
  assertProblemConsistent(problem, response.status, requestId)
  if (response.status === 405 && !response.headers.get("Allow")) {
    throw Error("错误响应不一致: 405 缺少 Allow")
  }
  if (problem.errors !== undefined) {
    return `${problem.status} ${problem.code} errors=${problem.errors.length}`
  }
  return `${problem.status} ${problem.code}`
}
