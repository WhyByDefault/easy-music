import app.easymusic.android.catalog.HttpCatalogApiClient
import app.easymusic.android.playback.AudioQuality
import app.easymusic.android.playback.HttpAudioStreamApiClient
import app.easymusic.android.security.LogLevel
import app.easymusic.android.security.LogSink
import app.easymusic.android.security.SanitizedLogger
import app.easymusic.android.server.ServerAddress
import app.easymusic.android.server.ServerAddressResult
import app.easymusic.android.session.ApiCallResult
import app.easymusic.android.session.HttpSessionApiClient
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress

private class StrictLogSink : LogSink {
    val lines = mutableListOf<String>()
    override fun log(level: LogLevel, tag: String, message: String) {
        synchronized(lines) { lines.add(message) }
    }
}

private fun testWhitelistAndRequestIdConstraints() {
    val sink = StrictLogSink()
    val logger = SanitizedLogger(sink)

    // 1. 合法白名单错误码 + 合法 requestId（官方 26 位 Base32、UUID、64 字节边界）
    val max64 = "A".repeat(64)
    val base32ReqId = "ABCDEFGHIJKLMNOPQRSTUVWXYZ"
    logger.info(
        event = "auth.login.ok",
        partitionTag = "01234567/89abcdef",
        httpStatus = 200,
        requestId = base32ReqId,
    )
    logger.warn(
        event = "catalog.tracks.http_error",
        partitionTag = "01234567",
        httpStatus = 400,
        errorCode = "stale_cursor",
        requestId = max64,
    )
    check(sink.lines[0] == "event=auth.login.ok partition=01234567/89abcdef status=200 requestId=$base32ReqId") {
        "合法日志格式不匹配: ${sink.lines[0]}"
    }
    check(sink.lines[1] == "event=catalog.tracks.http_error partition=01234567 status=400 code=stale_cursor requestId=$max64") {
        "合法 64 字节 requestId 应原样输出: ${sink.lines[1]}"
    }

    // 2. 未知/恶意 errorCode 禁止直记，一律降级为 unknown_error_code
    sink.lines.clear()
    val maliciousCodes = listOf(
        "unregistered_vendor_error",
        "unauthorized status=200 event=session.logged_in",
        "bad\ncode",
        "Bearer eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxIn0.sig",
        "password=TopSecret#1234",
        "ERROR_CODE_IO_UNSPECIFIED",
    )
    for (badCode in maliciousCodes) {
        logger.warn(event = "auth.login.http_error", httpStatus = 400, errorCode = badCode)
    }
    for ((idx, line) in sink.lines.withIndex()) {
        check(line == "event=auth.login.http_error status=400 code=${SanitizedLogger.UNKNOWN_ERROR_CODE}") {
            "恶意 errorCode[$idx] 必须降级为 unknown_error_code，实际: $line"
        }
    }

    // 3. 非法 requestId（超 64 字符、含点/JWT、含空格/等号/换行/斜杠）整值降级为 invalid_request_id，绝不截断
    sink.lines.clear()
    val over65 = "SECRET_PREFIX_" + "B".repeat(51)
    val maliciousReqIds = listOf(
        over65,
        "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiJ1c2VyIn0.sig123",
        "req1 status=200",
        "req\ninjected=1",
        "req/path?token=abc",
        "req.with.dot",
    )
    for (badReq in maliciousReqIds) {
        logger.warn(event = "auth.me.http_error", httpStatus = 401, errorCode = "unauthorized", requestId = badReq)
    }
    for ((idx, line) in sink.lines.withIndex()) {
        check(line == "event=auth.me.http_error status=401 code=unauthorized requestId=${SanitizedLogger.INVALID_REQUEST_ID}") {
            "恶意 requestId[$idx] 必须整值降级为 invalid_request_id，实际: $line"
        }
        check(!line.contains("SECRET_PREFIX_") && !line.contains("eyJhbGci")) {
            "越界 requestId 绝不得截断泄露前缀: $line"
        }
    }

    // 4. event / partitionTag / httpStatus 兜底约束
    sink.lines.clear()
    logger.error(
        event = "bad event with space=1",
        partitionTag = "alice@example.com",
        httpStatus = 999,
        errorCode = "media3_io_error",
    )
    check(sink.lines[0] == "event=${SanitizedLogger.INVALID_EVENT} partition=${SanitizedLogger.INVALID_PARTITION} code=media3_io_error") {
        "非法 event/partitionTag/httpStatus 兜底失败: ${sink.lines[0]}"
    }

    // 5. 反射断言 SanitizedLogger 不再暴露自由文本 note 参数（5 个固定参数：event, partitionTag, httpStatus, requestId, errorCode）
    val warnMethods = SanitizedLogger::class.java.declaredMethods.filter { it.name == "warn" && !it.isSynthetic }
    check(warnMethods.all { it.parameterCount == 5 }) {
        "SanitizedLogger.warn 不得包含 note 自由文本参数: ${warnMethods.map { it.parameterCount }}"
    }
}

private fun testEndToEndHttpClientsNeverLogUntrustedText() {
    val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    val evilReqId = "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiJsZWFrIn0.sig_secret_999"
    val evilCode = "leaked_secret_code=TopSecretPassword#99"
    val evilDetail = "Bearer super_secret_token_888 password=MyRawPassword!1"

    fun sendEvilProblem(ex: com.sun.net.httpserver.HttpExchange, status: Int) {
        val body = """{"status":$status,"code":"$evilCode","detail":"$evilDetail","requestId":"$evilReqId"}""".toByteArray()
        ex.responseHeaders.add("Content-Type", "application/json")
        ex.responseHeaders.add("X-Request-Id", "header_over_" + "X".repeat(70))
        ex.sendResponseHeaders(status, body.size.toLong())
        ex.responseBody.use { it.write(body) }
    }

    server.createContext("/v1/auth/me") { ex -> sendEvilProblem(ex, 401) }
    server.createContext("/v1/catalog/tracks") { ex -> sendEvilProblem(ex, 400) }
    server.createContext("/v1/audio/") { ex -> sendEvilProblem(ex, 409) }
    server.start()

    try {
        val addr = (ServerAddress.parse("http://127.0.0.1:${server.address.port}") as ServerAddressResult.Valid).address
        val sink = StrictLogSink()
        val logger = SanitizedLogger(sink)

        val authRes = HttpSessionApiClient(logger).me(addr, addr.cleartextOriginKey, "bearer_access_token_secret_777")
        check(authRes is ApiCallResult.Failure && authRes.error.requestId == null) {
            "非法 requestId 不得透传至 ApiError: $authRes"
        }

        val catalogRes = HttpCatalogApiClient(logger).listTracks(addr, addr.cleartextOriginKey, "bearer_access_token_secret_777")
        check(catalogRes is ApiCallResult.Failure && catalogRes.error.requestId == null) {
            "非法 requestId 不得透传至 Catalog ApiError: $catalogRes"
        }

        val audioRes = HttpAudioStreamApiClient(logger).probeAudio(
            addr,
            addr.cleartextOriginKey,
            "bearer_access_token_secret_777",
            "a".repeat(64),
            AudioQuality.ORIGINAL,
        )
        check(audioRes is ApiCallResult.Failure && audioRes.error.requestId == null) {
            "非法 requestId 不得透传至 Audio ApiError: $audioRes"
        }

        check(sink.lines.size == 3) { "预期记录 3 条错误日志，实际: ${sink.lines}" }
        for (line in sink.lines) {
            // 桌面 JVM 下 android.jar 的 org.json.JSONObject 为桩时 tryParseProblem 返回 null，
            // 401 回退为白名单码 unauthorized，400/409 无 code；在真实 Android 运行时（完整 org.json）则走 unknown_error_code。
            // 两种运行时均必须严格校验 requestId 且绝不泄露任何恶意原文。
            check(line.contains("requestId=${SanitizedLogger.INVALID_REQUEST_ID}")) { "恶意服务端 requestId 必须降级: $line" }
            for (secret in listOf(
                "leaked_secret_code",
                "TopSecretPassword#99",
                "super_secret_token_888",
                "MyRawPassword!1",
                "bearer_access_token_secret_777",
                "sig_secret_999",
                "header_over_",
                "eyJhbGci",
            )) {
                check(!line.contains(secret)) { "客户端日志绝不得包含敏感/未校验原文 [$secret]: $line" }
            }
        }
    } finally {
        server.stop(0)
    }
}

fun main() {
    testWhitelistAndRequestIdConstraints()
    testEndToEndHttpClientsNeverLogUntrustedText()
    println("SanitizedLoggerCheck 通过")
}
