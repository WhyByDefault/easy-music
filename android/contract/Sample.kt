import java.net.HttpURLConnection
import java.net.URL
import org.json.JSONObject

private fun assertStandardHeaders(connection: HttpURLConnection): String {
    val requestId = connection.getHeaderField("X-Request-Id")
    check(!requestId.isNullOrEmpty()) { "缺少 X-Request-Id" }
    check(connection.getHeaderField("Cache-Control") == "no-store") { "Cache-Control 非 no-store" }
    return requestId
}

private fun assertProblemConsistent(
    status: Int,
    code: String,
    detail: String,
    requestId: String,
    httpStatus: Int,
    headerRequestId: String,
) {
    check(
        status == httpStatus &&
            code.isNotEmpty() &&
            detail.isNotEmpty() &&
            requestId.isNotEmpty() &&
            requestId == headerRequestId
    )
}

fun main(args: Array<String>) {
    check(args.size in 1..2) { "用法: SampleKt <url> [method]" }
    val targetUrl = URL(args[0])
    val method = if (args.size == 2) args[1] else "GET"
    val connection = targetUrl.openConnection() as HttpURLConnection
    try {
        connection.requestMethod = method
        if (method == "POST" || method == "PUT" || method == "PATCH") {
            connection.doOutput = true
            connection.outputStream.close()
        }
        connection.connectTimeout = 5000
        connection.readTimeout = 5000
        connection.instanceFollowRedirects = false
        val status = connection.responseCode
        val requestId = assertStandardHeaders(connection)
        val stream = if (status in 200..299) connection.inputStream else connection.errorStream
        val body = JSONObject(stream.bufferedReader().use { it.readText() })

        if (targetUrl.path == "/v1/health" && method == "GET") {
            if (status == 200) {
                val health = readHealthStatus(body)
                println("ready=${health.ready}")
            } else {
                val problem = readHealthProblem(body)
                check(!problem.ready)
                assertProblemConsistent(problem.status, problem.code, problem.detail, problem.requestId, status, requestId)
                println("${problem.status} ${problem.code} ready=${problem.ready}")
            }
            return
        }

        if (status == 200) {
            val info = readServiceInfo(body)
            println("${info.apiVersion} ${info.version} ${info.audio} ${info.transcode ?: false} ${info.relay ?: false}")
        } else {
            val problem = readProblem(body)
            assertProblemConsistent(problem.status, problem.code, problem.detail, problem.requestId, status, requestId)
            if (status == 405) {
                check(!connection.getHeaderField("Allow").isNullOrEmpty())
            }
            if (problem.errors != null) {
                println("${problem.status} ${problem.code} errors=${problem.errors.size}")
            } else {
                println("${problem.status} ${problem.code}")
            }
        }
    } finally {
        connection.disconnect()
    }
}
