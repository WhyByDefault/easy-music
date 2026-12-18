import java.net.HttpURLConnection
import java.net.URL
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
            problem.detail.isNotEmpty() &&
            problem.requestId.isNotEmpty() &&
            problem.requestId == requestId
    )
    val extra = if (problem.errors != null) " errors=${problem.errors.size}" else ""
    return "${problem.status} ${problem.code}$extra"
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
                val status = connection.responseCode
                val requestId = assertStandardHeaders(connection)
                val stream = if (status == 200) connection.inputStream else connection.errorStream
                val body = JSONObject(stream.bufferedReader().use { it.readText() })
                if (status != 200) {
                    println(formatCheckedProblem(body, status, requestId))
                    return
                }
                val page = readTrackPage(body)
                val first = page.items.firstOrNull()
                val tags = first?.tagGroups?.joinToString("/") { it.joinToString("+") } ?: "none"
                val album = first?.album?.let { "${it.albumId}:${it.discNumber ?: 0}" } ?: "none"
                println("count=${page.items.size} first=${first?.trackId ?: "none"} album=$album tags=$tags next=${page.nextCursor ?: "end"}")
            }

            "upload" -> {
                connection.requestMethod = "POST"
                connection.doOutput = true
                connection.setRequestProperty("Cookie", "em_session=fixture-cookie")
                connection.outputStream.close()
                val status = connection.responseCode
                val requestId = assertStandardHeaders(connection)
                val stream = if (status == 200) connection.inputStream else connection.errorStream
                val body = JSONObject(stream.bufferedReader().use { it.readText() })
                if (status != 200) {
                    println(formatCheckedProblem(body, status, requestId))
                    return
                }
                val batch = readUploadBatchResult(body)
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
                val payload = """{"events":[{"eventId":"evt_1","trackId":"trk_001","listenedMs":32000,"occurredAt":"2026-12-18T12:35:00Z"}]}"""
                connection.outputStream.use { it.write(payload.toByteArray()) }
                val status = connection.responseCode
                val requestId = assertStandardHeaders(connection)
                val stream = if (status == 200) connection.inputStream else connection.errorStream
                val body = JSONObject(stream.bufferedReader().use { it.readText() })
                if (status != 200) {
                    println(formatCheckedProblem(body, status, requestId))
                    return
                }
                val res = readPlayEventBatchResult(body)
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
                val bytes = if (isHead) ByteArray(0) else connection.inputStream.use { it.readBytes() }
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
