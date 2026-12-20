package app.easymusic.android.playhistory

import PlayEventBatchResult
import PlayEventInput
import PlayEventPage
import PlayEventRecord
import app.easymusic.android.security.CleartextBlockedException
import app.easymusic.android.security.CleartextHostEvaluator
import app.easymusic.android.security.HttpConnectionFactory
import app.easymusic.android.security.SimpleJson
import app.easymusic.android.security.VariantCleartextPolicy
import app.easymusic.android.server.ServerAddress
import app.easymusic.android.server.ServerProbeError
import app.easymusic.android.server.classifyProbeException
import app.easymusic.android.session.ApiCallResult
import app.easymusic.android.session.ApiError
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URLEncoder
import java.time.Instant

sealed interface PlayEventSubmission {
    data class Received(val receipt: PlayEventBatchResult) : PlayEventSubmission
    data class RejectedRows(val reasons: Map<Int, String>) : PlayEventSubmission
}

interface PlayEventApiClient {
    fun submit(address: ServerAddress, confirmedOrigin: String?, token: String, events: List<PlayEventInput>): ApiCallResult<PlayEventSubmission>

    fun list(address: ServerAddress, confirmedOrigin: String?, token: String, limit: Int, cursor: String?): ApiCallResult<PlayEventPage>
}

/** 成员本人事件接口。认证、明文确认、TLS 和禁止重定向沿用现有客户端的安全边界。 */
class HttpPlayEventApiClient(
    private val connectTimeoutMs: Int = 8_000,
    private val readTimeoutMs: Int = 10_000,
    private val cleartextEvaluator: CleartextHostEvaluator = VariantCleartextPolicy::evaluateHost,
    private val hostResolver: (String) -> Array<InetAddress> = InetAddress::getAllByName,
) : PlayEventApiClient {
    override fun submit(address: ServerAddress, confirmedOrigin: String?, token: String, events: List<PlayEventInput>): ApiCallResult<PlayEventSubmission> {
        if (events.size !in 1..100) return badResponse()
        val json = SimpleJson.encode(mapOf("events" to events.map { event ->
            mapOf("eventId" to event.eventId, "trackId" to event.trackId, "playedAt" to event.playedAt)
        }))
        return request(address, confirmedOrigin, token, "/v1/history/events", json) { status, body ->
            if (status == 200) {
                val accepted = number(body, "accepted")
                val deduplicated = number(body, "deduplicated")
                require(accepted in 0L..events.size.toLong() && deduplicated in 0L..events.size.toLong())
                require(accepted + deduplicated == events.size.toLong())
                return@request ApiCallResult.Success(PlayEventSubmission.Received(PlayEventBatchResult(accepted.toInt(), deduplicated.toInt())))
            }
            val rejection = rejectedRows(status, body, events.size)
            if (rejection != null) ApiCallResult.Success(PlayEventSubmission.RejectedRows(rejection)) else httpError(status, body)
        }
    }

    override fun list(address: ServerAddress, confirmedOrigin: String?, token: String, limit: Int, cursor: String?): ApiCallResult<PlayEventPage> {
        if (limit !in 1..100 || cursor != null && cursor.length !in 1..128) return badResponse()
        val path = "/v1/history/events?limit=$limit" + (cursor?.let { "&cursor=${URLEncoder.encode(it, Charsets.UTF_8.name())}" } ?: "")
        return request(address, confirmedOrigin, token, path, null) { status, body ->
            if (status != 200) return@request httpError(status, body)
            val items = body["items"] as? List<*> ?: error("invalid history items")
            require(items.size <= limit)
            val records = items.map { item ->
                val row = item as? Map<*, *> ?: error("invalid history row")
                val eventId = row["eventId"] as? String ?: error("invalid event id")
                val trackId = row["trackId"] as? String ?: error("invalid track id")
                val playedAt = row["playedAt"] as? String ?: error("invalid playedAt")
                val receivedAt = row["receivedAt"] as? String ?: error("invalid receivedAt")
                require(eventId.length in 1..64 && TRACK_ID.matches(trackId))
                Instant.parse(playedAt)
                Instant.parse(receivedAt)
                PlayEventRecord(eventId, trackId, playedAt, receivedAt)
            }
            val next = body["nextCursor"]?.let { value -> (value as String).also { require(it.length in 1..128) } }
            val total = number(body, "total")
            require(total >= records.size)
            ApiCallResult.Success(PlayEventPage(records, next, total))
        }
    }

    private fun <T> request(
        address: ServerAddress,
        confirmedOrigin: String?,
        token: String,
        path: String,
        payload: String?,
        decode: (Int, Map<String, Any?>) -> ApiCallResult<T>,
    ): ApiCallResult<T> {
        var connection: HttpURLConnection? = null
        return try {
            val bytes = payload?.toByteArray(Charsets.UTF_8)
            connection = HttpConnectionFactory.open(
                address = address,
                pathAndQuery = path,
                cleartextConfirmedOrigin = confirmedOrigin,
                method = if (bytes == null) "GET" else "POST",
                connectTimeoutMs = connectTimeoutMs,
                readTimeoutMs = readTimeoutMs,
                evaluator = cleartextEvaluator,
                hostResolver = hostResolver,
            ).apply {
                setRequestProperty("Accept", "application/json")
                setRequestProperty("Authorization", "Bearer $token")
                if (bytes != null) {
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json; charset=utf-8")
                    setFixedLengthStreamingMode(bytes.size)
                }
            }
            if (bytes != null) connection.outputStream.use { it.write(bytes) }
            val status = connection.responseCode
            val body = (if (status in 200..299) connection.inputStream else connection.errorStream)?.use(::readBoundedBody).orEmpty()
            val value = runCatching { SimpleJson.parseObject(body) }.getOrNull()
            if (status == 200 && value == null) return badResponse()
            if (status != 200 && value == null) return httpError(status, emptyMap())
            decode(status, checkNotNull(value))
        } catch (blocked: CleartextBlockedException) {
            ApiCallResult.Failure(ApiError.TransportBlocked(blocked.detail))
        } catch (error: Exception) {
            if (error is IllegalArgumentException || error is IllegalStateException || error is ClassCastException) return badResponse()
            val result = classifyProbeException(error)
            ApiCallResult.Failure(when (result) {
                is ServerProbeError.CertificateError -> ApiError.CertificateError("播放事件连接证书校验失败")
                else -> ApiError.Unreachable("播放事件服务暂不可用，已保留原批次")
            })
        } finally {
            connection?.disconnect()
        }
    }

    private fun rejectedRows(status: Int, body: Map<String, Any?>, size: Int): Map<Int, String>? {
        val code = responseCode(status, body) ?: return null
        if ((body["detail"] as? String).isNullOrBlank() || (body["requestId"] as? String).isNullOrBlank()) return null
        val expectedFieldCode = when (status to code) {
            400 to "validation_error" -> "invalid_format"
            400 to "unknown_track" -> "unknown_track"
            409 to "event_conflict" -> "event_conflict"
            409 to "track_delisted" -> "track_delisted"
            else -> return null
        }
        val errors = body["errors"] as? List<*> ?: return null
        if (errors.isEmpty()) return null
        val rows = LinkedHashMap<Int, String>()
        for (error in errors) {
            val field = error as? Map<*, *> ?: return null
            if (field["code"] != expectedFieldCode) return null
            if ((field["detail"] as? String).isNullOrBlank()) return null
            val name = field["field"] as? String ?: return null
            val match = ROW_FIELD.matchEntire(name) ?: return null
            val index = match.groupValues[1].toIntOrNull()?.takeIf { it in 0 until size } ?: return null
            val expectedFields = when (code) {
                "unknown_track" -> setOf("trackId")
                "track_delisted" -> setOf("playedAt")
                "event_conflict" -> setOf("")
                else -> setOf("eventId", "trackId", "playedAt")
            }
            if (name.substringAfter('.', "") !in expectedFields) return null
            rows[index] = code
        }
        return rows
    }

    private fun httpError(status: Int, body: Map<String, Any?>): ApiCallResult.Failure {
        val code = responseCode(status, body)
        return ApiCallResult.Failure(when {
            status == 401 -> ApiError.Unauthorized(code ?: "unauthorized", "播放事件会话需要重新验证")
            status in 300..399 -> ApiError.HttpFailure(status, "redirect_blocked", "已阻止重定向，原批次保留待报")
            else -> ApiError.HttpFailure(status, code, "播放事件请求失败，已保留原批次")
        })
    }

    private fun responseCode(status: Int, body: Map<String, Any?>): String? {
        if (body["status"] != status.toLong()) return null
        return (body["code"] as? String)?.takeIf(SAFE_CODE::matches)
    }

    private fun number(body: Map<String, Any?>, field: String): Long =
        body[field] as? Long ?: error("non-integer result field")

    private fun readBoundedBody(input: InputStream): String {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            require(out.size() + read <= MAX_RESPONSE_BYTES)
            out.write(buffer, 0, read)
        }
        return out.toString(Charsets.UTF_8.name())
    }

    private fun badResponse(): ApiCallResult.Failure =
        ApiCallResult.Failure(ApiError.HttpFailure(502, "invalid_event_response", "播放事件回执无法验证，已保留原批次"))

    private companion object {
        const val MAX_RESPONSE_BYTES = 256 * 1024
        val ROW_FIELD = Regex("events\\[([0-9]+)](?:\\.(eventId|trackId|playedAt))?")
        val TRACK_ID = Regex("[0-9a-f]{64}")
        val SAFE_CODE = Regex("[a-z_]{1,64}")
    }
}
