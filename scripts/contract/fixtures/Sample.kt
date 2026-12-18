import java.net.HttpURLConnection
import java.net.URL
import org.json.JSONArray
import org.json.JSONObject

private fun assertStandardHeaders(connection: HttpURLConnection): String {
    val requestId = connection.getHeaderField("X-Request-Id")
    check(!requestId.isNullOrEmpty()) { "缺少 X-Request-Id" }
    check(connection.getHeaderField("Cache-Control") == "no-store") { "Cache-Control 非 no-store" }
    return requestId
}

private fun formatCheckedProblem(body: JSONObject, status: Int, requestId: String): String {
    val problem = readProblem(body)
    check(
        problem.status == status &&
            problem.code.isNotEmpty() &&
            problem.detail.isNotEmpty() &&
            problem.requestId.isNotEmpty() &&
            problem.requestId == requestId
    )
    val extra = if (problem.errors != null) " errors=${problem.errors.size}" else ""
    return "${problem.status} ${problem.code}$extra"
}

private data class JsonResponse(val status: Int, val requestId: String, val body: JSONObject)

private fun readJsonResponse(connection: HttpURLConnection): JsonResponse {
    val status = connection.responseCode
    val requestId = assertStandardHeaders(connection)
    val stream = if (status in 200..299) connection.inputStream else connection.errorStream
    val body = JSONObject(stream.bufferedReader().use { it.readText() })
    return JsonResponse(status, requestId, body)
}

private fun encodeEventBatch(req: PlayEventBatchRequest): ByteArray {
    val arr = JSONArray()
    for (ev in req.events) {
        arr.put(
            JSONObject()
                .put("eventId", ev.eventId)
                .put("trackId", ev.trackId)
                .put("listenedMs", ev.listenedMs)
                .put("occurredAt", ev.occurredAt)
        )
    }
    return JSONObject().put("events", arr).toString().toByteArray(Charsets.UTF_8)
}

fun main(args: Array<String>) {
    check(args.size in 2..3) { "用法: SampleKt <mode> <url> [option]" }
    val mode = args[0]
    val url = URL(args[1])
    val option = if (args.size == 3) args[2] else ""
    val connection = url.openConnection() as HttpURLConnection
    try {
        connection.connectTimeout = 5000
        connection.readTimeout = 5000
        connection.instanceFollowRedirects = false

        when (mode) {
            "tracks" -> {
                connection.requestMethod = "GET"
                connection.setRequestProperty("Authorization", "Bearer fixture-token")
                val resp = readJsonResponse(connection)
                if (resp.status != 200) {
                    println(formatCheckedProblem(resp.body, resp.status, resp.requestId))
                    return
                }
                val page = readTrackPage(resp.body)
                val first = page.items.firstOrNull()
                val tags = first?.tagGroups?.joinToString("/") { it.joinToString("+") } ?: "none"
                val album = first?.album?.let { "${it.albumId}:${it.discNumber ?: 0}" } ?: "none"
                println("count=${page.items.size} first=${first?.trackId ?: "none"} album=$album tags=$tags next=${page.nextCursor ?: "end"}")
            }

            "upload" -> {
                val boundary = "EasyMusicFixtureBoundary"
                connection.requestMethod = "POST"
                connection.doOutput = true
                connection.setRequestProperty("Cookie", "em_session=fixture-cookie")
                connection.setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
                val bodyBytes = buildString {
                    append("--$boundary\r\n")
                    append("Content-Disposition: form-data; name=\"batchId\"\r\n\r\n")
                    append("bat_01\r\n")
                    append("--$boundary\r\n")
                    append("Content-Disposition: form-data; name=\"files\"; filename=\"sample.m4a\"\r\n")
                    append("Content-Type: audio/mp4\r\n\r\n")
                    append("FAKE")
                    append("\r\n--$boundary--\r\n")
                }.toByteArray(Charsets.UTF_8)
                connection.outputStream.use { it.write(bodyBytes) }
                val resp = readJsonResponse(connection)
                if (resp.status != 200) {
                    println(formatCheckedProblem(resp.body, resp.status, resp.requestId))
                    return
                }
                val batch = readUploadBatchResult(resp.body)
                val summary = batch.items.joinToString(",") { item ->
                    val errCode = if (item.error != null) ":${item.error.code}" else ""
                    "${item.itemId}:${item.status}$errCode"
                }
                println("${batch.batchId} $summary")
            }

            "events" -> {
                connection.requestMethod = "POST"
                connection.doOutput = true
                connection.setRequestProperty("Authorization", "Bearer fixture-token")
                connection.setRequestProperty("Content-Type", "application/json")
                val payload = PlayEventBatchRequest(
                    events = listOf(
                        PlayEventInput(
                            eventId = "evt_1",
                            trackId = "trk_001",
                            listenedMs = 32000L,
                            occurredAt = "2026-12-18T12:35:00Z",
                        )
                    )
                )
                connection.outputStream.use { it.write(encodeEventBatch(payload)) }
                val resp = readJsonResponse(connection)
                if (resp.status != 200) {
                    println(formatCheckedProblem(resp.body, resp.status, resp.requestId))
                    return
                }
                val res = readPlayEventBatchResult(resp.body)
                println("accepted=${res.accepted} deduplicated=${res.deduplicated}")
            }

            "audio" -> {
                val isHead = option == "HEAD"
                connection.requestMethod = if (isHead) "HEAD" else "GET"
                connection.setRequestProperty("Authorization", "Bearer fixture-token")
                if (option.startsWith("bytes=")) {
                    connection.setRequestProperty("Range", option)
                }
                val status = connection.responseCode
                val requestId = assertStandardHeaders(connection)
                if (status == 416) {
                    val contentRange = connection.getHeaderField("Content-Range")
                    check(!contentRange.isNullOrEmpty())
                    val body = JSONObject(connection.errorStream.bufferedReader().use { it.readText() })
                    println("${formatCheckedProblem(body, status, requestId)} range=$contentRange")
                    return
                }
                if (status != 200 && status != 206) {
                    val body = JSONObject(connection.errorStream.bufferedReader().use { it.readText() })
                    println(formatCheckedProblem(body, status, requestId))
                    return
                }
                val acceptRanges = connection.getHeaderField("Accept-Ranges")
                val etag = connection.getHeaderField("ETag")
                val quality = connection.getHeaderField("X-Quality")
                check(acceptRanges == "bytes" && !etag.isNullOrEmpty() && !quality.isNullOrEmpty())
                val contentRange = connection.getHeaderField("Content-Range")
                if (status == 206) check(!contentRange.isNullOrEmpty())
                val bytes = connection.inputStream.use { it.readBytes() }
                if (isHead) check(bytes.isEmpty()) { "HEAD 返回了正文" }
                val rangeSuffix = if (!contentRange.isNullOrEmpty()) " range=$contentRange" else ""
                println("status=$status bytes=${bytes.size} quality=$quality etag=$etag$rangeSuffix")
            }

            "cache" -> {
                connection.requestMethod = "DELETE"
                connection.setRequestProperty("Cookie", "em_session=fixture-cookie")
                val status = connection.responseCode
                assertStandardHeaders(connection)
                check(status == 204)
                val bytes = connection.inputStream.use { it.readBytes() }
                check(bytes.isEmpty())
                println("status=204 bytes=0")
            }

            else -> error("未知夹具模式: $mode")
        }
    } finally {
        connection.disconnect()
    }
}
