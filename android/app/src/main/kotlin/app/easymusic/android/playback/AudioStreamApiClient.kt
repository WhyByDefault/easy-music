package app.easymusic.android.playback

import Problem
import app.easymusic.android.security.SanitizedLogger
import app.easymusic.android.server.ServerAddress
import app.easymusic.android.server.ServerProbeError
import app.easymusic.android.server.classifyProbeException
import app.easymusic.android.session.ApiCallResult
import app.easymusic.android.session.ApiError
import org.json.JSONObject
import readProblem
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL

data class AudioStreamMeta(
    val actualQuality: AudioQuality,
    val contentType: String,
    val contentLength: Long,
    val etag: String?,
    val acceptsRanges: Boolean,
    val requestId: String? = null,
)

data class AudioRangeChunk(
    val bytes: ByteArray,
    val statusCode: Int,
    val actualQuality: AudioQuality?,
    val totalLength: Long,
    val etag: String?,
)

interface AudioStreamApiClient {
    /**
     * 使用 GET + Range: bytes=0-0（仅探测首字节）获取实际 X-Quality、Content-Type、总字节数与强 ETag，
     * 同时在 409/410/503 等失败时完整读取服务端 JSON Problem 业务码（如 transcode_disabled）。
     */
    fun probeAudio(
        address: ServerAddress,
        cleartextConfirmedOrigin: String?,
        accessToken: String,
        trackId: String,
        quality: AudioQuality,
    ): ApiCallResult<AudioStreamMeta>

    /**
     * 按字节区间读取音频片段，携带 If-Range 强 ETag 校验副本一致性。
     */
    fun readAudioRange(
        address: ServerAddress,
        cleartextConfirmedOrigin: String?,
        accessToken: String,
        trackId: String,
        quality: AudioQuality,
        startByte: Long,
        endByteInclusive: Long,
        ifRangeEtag: String?,
    ): ApiCallResult<AudioRangeChunk>

    /**
     * 当兼容后台未声明 Accept-Ranges: bytes 时的流式落盘回退。
     */
    fun downloadAudioToFile(
        address: ServerAddress,
        cleartextConfirmedOrigin: String?,
        accessToken: String,
        trackId: String,
        quality: AudioQuality,
        destinationFile: File,
        isCancelled: () -> Boolean,
    ): ApiCallResult<AudioStreamMeta>
}

class HttpAudioStreamApiClient(
    private val logger: SanitizedLogger = SanitizedLogger(),
    private val connectTimeoutMs: Int = 8_000,
    private val probeReadTimeoutMs: Int = 30_000,
    private val chunkReadTimeoutMs: Int = 20_000,
) : AudioStreamApiClient {

    override fun probeAudio(
        address: ServerAddress,
        cleartextConfirmedOrigin: String?,
        accessToken: String,
        trackId: String,
        quality: AudioQuality,
    ): ApiCallResult<AudioStreamMeta> {
        validateRequest(address, cleartextConfirmedOrigin, trackId, "audio.probe")?.let { return it }

        var connection: HttpURLConnection? = null
        return try {
            val url = URL("${address.displayUrl}/v1/audio/$trackId?quality=${quality.wireValue}")
            connection = openAudioConnection(url, accessToken, probeReadTimeoutMs).apply {
                setRequestProperty("Range", "bytes=0-0")
            }

            val status = connection.responseCode
            val requestId = connection.getHeaderField("X-Request-Id")
            if (status == 206 || status == 200) {
                val actualQuality = AudioQuality.fromWire(connection.getHeaderField("X-Quality")) ?: quality
                val contentType = connection.getHeaderField("Content-Type").orEmpty().ifBlank { "application/octet-stream" }
                val etag = connection.getHeaderField("ETag")?.takeIf { it.isNotBlank() }
                val acceptRangesHeader = connection.getHeaderField("Accept-Ranges").orEmpty()
                val contentRange = connection.getHeaderField("Content-Range")
                val totalLength = parseTotalLength(status, contentRange, connection.contentLengthLong)
                val acceptsRanges = status == 206 || acceptRangesHeader.equals("bytes", ignoreCase = true)

                // 206 仅 1 字节，迅速排空以便连接复用；200 则不消耗正文直接断开。
                if (status == 206) {
                    connection.inputStream?.use { input ->
                        val drain = ByteArray(16)
                        input.read(drain)
                    }
                }
                logger.info(event = "audio.probe.ok", httpStatus = status, requestId = requestId)
                ApiCallResult.Success(
                    AudioStreamMeta(
                        actualQuality = actualQuality,
                        contentType = contentType,
                        contentLength = totalLength,
                        etag = etag,
                        acceptsRanges = acceptsRanges,
                        requestId = requestId,
                    ),
                    requestId = requestId,
                )
            } else {
                handleErrorResponse(connection, status, requestId, "audio.probe")
            }
        } catch (error: Exception) {
            classifyException(error, "audio.probe")
        } finally {
            connection?.disconnect()
        }
    }

    override fun readAudioRange(
        address: ServerAddress,
        cleartextConfirmedOrigin: String?,
        accessToken: String,
        trackId: String,
        quality: AudioQuality,
        startByte: Long,
        endByteInclusive: Long,
        ifRangeEtag: String?,
    ): ApiCallResult<AudioRangeChunk> {
        validateRequest(address, cleartextConfirmedOrigin, trackId, "audio.range")?.let { return it }
        if (startByte < 0L || endByteInclusive < startByte) {
            return ApiCallResult.Failure(ApiError.HttpFailure(400, "invalid_range", "请求的字节区间无效"))
        }

        var connection: HttpURLConnection? = null
        return try {
            val url = URL("${address.displayUrl}/v1/audio/$trackId?quality=${quality.wireValue}")
            connection = openAudioConnection(url, accessToken, chunkReadTimeoutMs).apply {
                setRequestProperty("Range", "bytes=$startByte-$endByteInclusive")
                if (!ifRangeEtag.isNullOrBlank()) {
                    setRequestProperty("If-Range", ifRangeEtag)
                }
            }

            val status = connection.responseCode
            val requestId = connection.getHeaderField("X-Request-Id")
            if (status == 206 || status == 200) {
                val actualQuality = AudioQuality.fromWire(connection.getHeaderField("X-Quality"))
                val etag = connection.getHeaderField("ETag")?.takeIf { it.isNotBlank() }
                val totalLength = parseTotalLength(status, connection.getHeaderField("Content-Range"), connection.contentLengthLong)
                val maxRead = if (status == 206) {
                    (endByteInclusive - startByte + 1L).coerceAtMost(MAX_CHUNK_BYTES.toLong()).toInt()
                } else {
                    MAX_FULL_RANGE_FALLBACK_BYTES
                }
                val bytes = connection.inputStream.use { readBoundedBytes(it, maxRead) }
                ApiCallResult.Success(
                    AudioRangeChunk(
                        bytes = bytes,
                        statusCode = status,
                        actualQuality = actualQuality,
                        totalLength = totalLength,
                        etag = etag,
                    ),
                    requestId = requestId,
                )
            } else {
                handleErrorResponse(connection, status, requestId, "audio.range")
            }
        } catch (error: Exception) {
            classifyException(error, "audio.range")
        } finally {
            connection?.disconnect()
        }
    }

    override fun downloadAudioToFile(
        address: ServerAddress,
        cleartextConfirmedOrigin: String?,
        accessToken: String,
        trackId: String,
        quality: AudioQuality,
        destinationFile: File,
        isCancelled: () -> Boolean,
    ): ApiCallResult<AudioStreamMeta> {
        validateRequest(address, cleartextConfirmedOrigin, trackId, "audio.download")?.let { return it }

        var connection: HttpURLConnection? = null
        val tmpFile = File(destinationFile.parentFile ?: File("."), "${destinationFile.name}.part")
        return try {
            destinationFile.parentFile?.mkdirs()
            val url = URL("${address.displayUrl}/v1/audio/$trackId?quality=${quality.wireValue}")
            connection = openAudioConnection(url, accessToken, probeReadTimeoutMs)

            val status = connection.responseCode
            val requestId = connection.getHeaderField("X-Request-Id")
            if (status == 200) {
                val actualQuality = AudioQuality.fromWire(connection.getHeaderField("X-Quality")) ?: quality
                val contentType = connection.getHeaderField("Content-Type").orEmpty().ifBlank { "application/octet-stream" }
                val etag = connection.getHeaderField("ETag")?.takeIf { it.isNotBlank() }
                val expectedLen = connection.contentLengthLong
                var written = 0L
                connection.inputStream.use { input ->
                    FileOutputStream(tmpFile).use { output ->
                        val buf = ByteArray(16 * 1024)
                        while (true) {
                            if (isCancelled()) {
                                return ApiCallResult.Failure(ApiError.Unreachable("播放请求已取消"))
                            }
                            val n = input.read(buf)
                            if (n <= 0) break
                            output.write(buf, 0, n)
                            written += n
                            if (written > MAX_FALLBACK_FILE_BYTES) {
                                return ApiCallResult.Failure(ApiError.HttpFailure(413, "audio_too_large", "音频文件超出临时缓存上限"))
                            }
                        }
                        output.fd.sync()
                    }
                }
                if (expectedLen >= 0L && written != expectedLen) {
                    tmpFile.delete()
                    return ApiCallResult.Failure(ApiError.Unreachable("音频流传输中断，请重试", requestId))
                }
                if (destinationFile.exists()) destinationFile.delete()
                if (!tmpFile.renameTo(destinationFile)) {
                    tmpFile.copyTo(destinationFile, overwrite = true)
                    tmpFile.delete()
                }
                ApiCallResult.Success(
                    AudioStreamMeta(
                        actualQuality = actualQuality,
                        contentType = contentType,
                        contentLength = written,
                        etag = etag,
                        acceptsRanges = false,
                        requestId = requestId,
                    ),
                    requestId = requestId,
                )
            } else {
                handleErrorResponse(connection, status, requestId, "audio.download")
            }
        } catch (error: Exception) {
            tmpFile.delete()
            classifyException(error, "audio.download")
        } finally {
            connection?.disconnect()
            if (tmpFile.exists()) tmpFile.delete()
        }
    }

    private fun validateRequest(
        address: ServerAddress,
        cleartextConfirmedOrigin: String?,
        trackId: String,
        actionName: String,
    ): ApiCallResult.Failure? {
        if (address.isCleartext && cleartextConfirmedOrigin != address.cleartextOriginKey) {
            logger.warn(event = "$actionName.cleartext_blocked", errorCode = "cleartext_unconfirmed")
            return ApiCallResult.Failure(
                ApiError.TransportBlocked("明文 HTTP 连接尚未针对当前协议、主机与端口确认，已阻止请求音频")
            )
        }
        if (!SAFE_TRACK_ID.matches(trackId)) {
            return ApiCallResult.Failure(
                ApiError.HttpFailure(404, "unknown_track", "曲目标识格式无效")
            )
        }
        return null
    }

    private fun openAudioConnection(url: URL, accessToken: String, timeoutMs: Int): HttpURLConnection =
        (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = connectTimeoutMs
            readTimeout = timeoutMs
            instanceFollowRedirects = false
            useCaches = false
            setRequestProperty("Accept", "*/*")
            setRequestProperty("Authorization", "Bearer $accessToken")
        }

    private fun handleErrorResponse(
        connection: HttpURLConnection,
        status: Int,
        requestId: String?,
        actionName: String,
    ): ApiCallResult.Failure {
        val body = connection.errorStream?.use { readBoundedUtf8(it) }.orEmpty()
        val problem = tryParseProblem(body)
        val effectiveRequestId = problem?.requestId?.takeIf { it.isNotBlank() } ?: requestId
        val err = mapHttpError(status, problem, effectiveRequestId)
        logger.warn(event = "$actionName.http_error", httpStatus = status, errorCode = err.code, requestId = effectiveRequestId)
        return ApiCallResult.Failure(err)
    }

    private fun mapHttpError(status: Int, problem: Problem?, requestId: String?): ApiError {
        if (status in 300..399) {
            return ApiError.HttpFailure(
                status = status,
                code = "redirect_blocked",
                detail = "服务器返回重定向（HTTP $status），客户端已拒绝自动跳转以保护凭据",
                requestId = requestId,
            )
        }
        if (status == 401) {
            return ApiError.Unauthorized(
                code = problem?.code?.takeIf { it.isNotBlank() } ?: "unauthorized",
                detail = problem?.detail?.takeIf { it.isNotBlank() } ?: "会话已过期，请重新登录",
                requestId = requestId,
            )
        }
        val code = problem?.code?.takeIf { it.isNotBlank() }
        if ((status == 502 || status == 503 || status == 504) && code == null) {
            return ApiError.Unreachable(
                detail = problem?.detail?.takeIf { it.isNotBlank() } ?: "音频服务暂不可用（HTTP $status），请稍后重试",
                requestId = requestId,
            )
        }
        return ApiError.HttpFailure(
            status = status,
            code = code,
            detail = problem?.detail?.takeIf { it.isNotBlank() } ?: "音频加载失败（HTTP $status）",
            requestId = requestId,
        )
    }

    private fun classifyException(error: Exception, actionName: String): ApiCallResult.Failure {
        val classified = classifyProbeException(error)
        val (apiErr, errCode) = when (classified) {
            is ServerProbeError.CertificateError -> ApiError.CertificateError(classified.detail) to "cert_error"
            else -> ApiError.Unreachable(classified.detail) to "network_unreachable"
        }
        logger.warn(event = "$actionName.io_error", errorCode = errCode)
        return ApiCallResult.Failure(apiErr)
    }

    private fun parseTotalLength(status: Int, contentRange: String?, contentLength: Long): Long {
        if (status == 206 && !contentRange.isNullOrBlank()) {
            val slashIdx = contentRange.lastIndexOf('/')
            if (slashIdx >= 0 && slashIdx + 1 < contentRange.length) {
                val totalStr = contentRange.substring(slashIdx + 1).trim()
                totalStr.toLongOrNull()?.let { if (it >= 0L) return it }
            }
        }
        return if (contentLength >= 0L) contentLength else -1L
    }

    private fun tryParseProblem(body: String): Problem? = try {
        if (body.isBlank()) null else readProblem(JSONObject(body))
    } catch (_: Exception) {
        null
    }

    private fun readBoundedUtf8(stream: InputStream): String =
        String(readBoundedBytes(stream, MAX_PROBLEM_BYTES), Charsets.UTF_8)

    private fun readBoundedBytes(stream: InputStream, maxBytes: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var total = 0
        while (total < maxBytes) {
            val read = stream.read(buf, 0, minOf(buf.size, maxBytes - total))
            if (read <= 0) break
            out.write(buf, 0, read)
            total += read
        }
        return out.toByteArray()
    }

    private companion object {
        val SAFE_TRACK_ID = Regex("^[0-9a-f]{64}$")
        const val MAX_PROBLEM_BYTES = 128 * 1024
        const val MAX_CHUNK_BYTES = 2 * 1024 * 1024
        const val MAX_FULL_RANGE_FALLBACK_BYTES = 16 * 1024 * 1024
        const val MAX_FALLBACK_FILE_BYTES = 128L * 1024L * 1024L
    }
}
