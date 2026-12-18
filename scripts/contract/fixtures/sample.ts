import {
  readPlayEventBatchResult,
  readProblem,
  readTrackPage,
  readUploadBatchResult,
  type PlayEventBatchRequest,
} from "./wire.ts"

function assertStandardHeaders(headers: Headers): string {
  const requestId = headers.get("X-Request-Id")
  if (!requestId) throw Error("错误响应不一致: 缺少 X-Request-Id")
  if (headers.get("Cache-Control") !== "no-store") throw Error("错误响应不一致: Cache-Control 非 no-store")
  return requestId
}

function readCheckedProblem(body: unknown, status: number, requestId: string): string {
  const problem = readProblem(body)
  if (
    problem.status !== status ||
    !problem.detail ||
    !problem.requestId ||
    problem.requestId !== requestId
  ) {
    throw Error("错误响应不一致")
  }
  const extra = problem.errors !== undefined ? ` errors=${problem.errors.length}` : ""
  return `${problem.status} ${problem.code}${extra}`
}

export async function runFixture(mode: string, url: string, option = ""): Promise<string> {
  if (mode === "tracks") {
    const response = await fetch(url, {
      headers: { Authorization: "Bearer fixture-token" },
      redirect: "error",
      signal: AbortSignal.timeout(5000),
    })
    const requestId = assertStandardHeaders(response.headers)
    const body: unknown = await response.json()
    if (response.status !== 200) return readCheckedProblem(body, response.status, requestId)
    const page = readTrackPage(body)
    const first = page.items[0]
    const tags = first ? first.tagGroups.map((g) => g.join("+")).join("/") : "none"
    const album = first?.album ? `${first.album.albumId}:${first.album.discNumber ?? 0}` : "none"
    return `count=${page.items.length} first=${first?.trackId ?? "none"} album=${album} tags=${tags} next=${page.nextCursor ?? "end"}`
  }

  if (mode === "upload") {
    const response = await fetch(url, {
      method: "POST",
      headers: { Cookie: "em_session=fixture-cookie" },
      redirect: "error",
      signal: AbortSignal.timeout(5000),
    })
    const requestId = assertStandardHeaders(response.headers)
    const body: unknown = await response.json()
    if (response.status !== 200) return readCheckedProblem(body, response.status, requestId)
    const batch = readUploadBatchResult(body)
    const summary = batch.items.map((it) => `${it.itemId}:${it.status}${it.error ? ":" + it.error.code : ""}`).join(",")
    return `${batch.batchId} ${summary}`
  }

  if (mode === "events") {
    const payload: PlayEventBatchRequest = {
      events: [
        {
          eventId: "evt_1",
          trackId: "trk_001",
          listenedMs: 32000,
          occurredAt: "2026-12-18T12:35:00Z",
        },
      ],
    }
    const response = await fetch(url, {
      method: "POST",
      headers: {
        Authorization: "Bearer fixture-token",
        "Content-Type": "application/json",
      },
      body: JSON.stringify(payload),
      redirect: "error",
      signal: AbortSignal.timeout(5000),
    })
    const requestId = assertStandardHeaders(response.headers)
    const body: unknown = await response.json()
    if (response.status !== 200) return readCheckedProblem(body, response.status, requestId)
    const res = readPlayEventBatchResult(body)
    return `accepted=${res.accepted} deduplicated=${res.deduplicated}`
  }

  if (mode === "audio") {
    const isHead = option === "HEAD"
    const headers: Record<string, string> = { Authorization: "Bearer fixture-token" }
    if (option.startsWith("bytes=")) {
      headers.Range = option
    }
    const response = await fetch(url, {
      method: isHead ? "HEAD" : "GET",
      headers,
      redirect: "error",
      signal: AbortSignal.timeout(5000),
    })
    const requestId = assertStandardHeaders(response.headers)
    if (response.status === 416) {
      const contentRange = response.headers.get("Content-Range")
      if (!contentRange) throw Error("错误响应不一致: 416 缺少 Content-Range")
      const body: unknown = await response.json()
      return `${readCheckedProblem(body, response.status, requestId)} range=${contentRange}`
    }
    if (response.status !== 200 && response.status !== 206) {
      const body: unknown = await response.json()
      return readCheckedProblem(body, response.status, requestId)
    }
    const acceptRanges = response.headers.get("Accept-Ranges")
    const etag = response.headers.get("ETag")
    const quality = response.headers.get("X-Quality")
    if (acceptRanges !== "bytes" || !etag || !quality) {
      throw Error("错误响应不一致: 媒体响应头缺失")
    }
    const contentRange = response.headers.get("Content-Range") ?? ""
    if (response.status === 206 && !contentRange) {
      throw Error("错误响应不一致: 206 缺少 Content-Range")
    }
    const bytes = new Uint8Array(await response.arrayBuffer())
    if (isHead && bytes.byteLength !== 0) {
      throw Error("错误响应不一致: HEAD 返回了正文")
    }
    return `status=${response.status} bytes=${bytes.byteLength} quality=${quality} etag=${etag}${contentRange ? " range=" + contentRange : ""}`
  }

  if (mode === "cache") {
    const response = await fetch(url, {
      method: "DELETE",
      headers: { Cookie: "em_session=fixture-cookie" },
      redirect: "error",
      signal: AbortSignal.timeout(5000),
    })
    assertStandardHeaders(response.headers)
    const bytes = new Uint8Array(await response.arrayBuffer())
    if (response.status !== 204 || bytes.byteLength !== 0) {
      throw Error("错误响应不一致: 204 状态或正文异常")
    }
    return "status=204 bytes=0"
  }

  throw Error(`未知夹具模式: ${mode}`)
}
