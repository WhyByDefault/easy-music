package app.easymusic.android.playback

import Problem
import app.easymusic.android.security.CleartextBlockedException
import app.easymusic.android.security.CleartextHostEvaluator
import app.easymusic.android.security.CleartextPolicy
import app.easymusic.android.security.HttpConnectionFactory
import app.easymusic.android.security.SanitizedLogger
import app.easymusic.android.security.VariantCleartextPolicy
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
import java.net.InetAddress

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

data class AudioDownloadVersion(
    val quality: AudioQuality,
    val contentType: String,
    val totalBytes: Long,
    val etag: String,
)

sealed interface AudioDownloadSegment {
    val version: AudioDownloadVersion

    data class Partial(
        override val version: AudioDownloadVersion,
        val offset: Long,
        val bytes: ByteArray,
    ) : AudioDownloadSegment

    /** 正文已完整写入调用方提供的暂存文件。 */
    data class Full(override val version: AudioDownloadVersion) : AudioDownloadSegment
}

interface AudioDownloadTransport {
    fun fetchDownloadSegment(
        address: ServerAddress,
        cleartextConfirmedOrigin: String?,
        accessToken: String,
        trackId: String,
        quality: AudioQuality,
        offset: Long,
        previous: AudioDownloadVersion?,
        fullOutput: File,
        isCancelled: () -> Boolean,
    ): ApiCallResult<AudioDownloadSegment>

    fun fetchDownloadCover(
        address: ServerAddress,
        cleartextConfirmedOrigin: String?,
        accessToken: String,
        coverId: String,
    ): ApiCallResult<ByteArray>
}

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
    private val cleartextEvaluator: CleartextHostEvaluator = VariantCleartextPolicy::evaluateHost,
    private val hostResolver: (String) -> Array<InetAddress> = InetAddress::getAllByName,
) : AudioStreamApiClient, AudioDownloadTransport {

    override fun fetchDownloadSegment(
        address: ServerAddress,
        cleartextConfirmedOrigin: String?,
        accessToken: String,
        trackId: String,
        quality: AudioQuality,
        offset: Long,
        previous: AudioDownloadVersion?,
        fullOutput: File,
        isCancelled: () -> Boolean,
    ): ApiCallResult<AudioDownloadSegment> {
        val action = "audio.offline_download"
        validateRequest(address, cleartextConfirmedOrigin, trackId, action)?.let { return it }
        if (offset < 0L || offset > Long.MAX_VALUE - DOWNLOAD_CHUNK_BYTES || offset > 0L &&
            (previous == null || previous.totalBytes <= offset || !isDownloadValidator(previous.etag))
        ) {
            return ApiCallResult.Failure(ApiError.HttpFailure(400, "invalid_range", "下载续传位置无效"))
        }
        if (isCancelled()) return ApiCallResult.Failure(ApiError.Unreachable("下载已暂停"))
        val end = offset + DOWNLOAD_CHUNK_BYTES - 1L
        var connection: HttpURLConnection? = null
        return try {
            connection = openAudioConnection(
                address = address,
                cleartextConfirmedOrigin = cleartextConfirmedOrigin,
                pathAndQuery = "/v1/audio/$trackId?quality=${quality.wireValue}",
                accessToken = accessToken,
                timeoutMs = chunkReadTimeoutMs,
            ).apply {
                setRequestProperty("Range", "bytes=$offset-$end")
                if (offset > 0L && previous != null) setRequestProperty("If-Range", previous.etag)
            }
            val status = connection.responseCode
            val rawRequestId = connection.getHeaderField("X-Request-Id")
            val requestId = SanitizedLogger.sanitizeRequestIdOrNull(rawRequestId)
            if (status != 206 && status != 200) return handleErrorResponse(connection, status, rawRequestId, action)
            val encoding = connection.getHeaderField("Content-Encoding")
            if (encoding != null && !encoding.trim().equals("identity", ignoreCase = true)) throw InvalidAudioRange()
            val actual = AudioQuality.fromWire(connection.getHeaderField("X-Quality"))
            if (actual != quality) {
                return ApiCallResult.Failure(ApiError.HttpFailure(status, "download_quality_mismatch",
                    "后台未返回所选下载音质，请选择其他档位", requestId))
            }
            val etag = connection.getHeaderField("ETag")?.trim()?.takeIf(::isDownloadValidator)
                ?: throw InvalidAudioRange("下载需要可校验的强 ETag")
            val contentType = connection.getHeaderField("Content-Type")?.trim().orEmpty()
            val segment = if (status == 206) {
                val range = validateContentRange(connection, offset, end)
                val version = AudioDownloadVersion(actual, contentType, range.total, etag)
                if (range.total <= 0L || offset > 0L && previous != version) {
                    throw InvalidAudioRange("后台返回的续传范围或音频版本不一致")
                }
                val body = connection.inputStream.use { readExactRange(it, range.length, requireEof = true) }
                AudioDownloadSegment.Partial(version, offset, body)
            } else {
                val length = validateFullResponse(connection)
                if (length <= 0L) throw InvalidAudioRange("后台未声明完整音频长度")
                connection.inputStream.use { input ->
                    FileOutputStream(fullOutput).use { output ->
                        val buffer = ByteArray(64 * 1024)
                        var remaining = length
                        while (remaining > 0L) {
                            if (isCancelled()) return ApiCallResult.Failure(ApiError.Unreachable("下载已暂停"))
                            val count = input.read(buffer, 0, minOf(remaining, buffer.size.toLong()).toInt())
                            if (count <= 0) throw InvalidAudioRange()
                            output.write(buffer, 0, count)
                            remaining -= count
                        }
                        if (input.read() != -1) throw InvalidAudioRange()
                        output.fd.sync()
                    }
                }
                AudioDownloadSegment.Full(AudioDownloadVersion(actual, contentType, length, etag))
            }
            if (isCancelled()) return ApiCallResult.Failure(ApiError.Unreachable("下载已暂停"))
            ApiCallResult.Success(segment, requestId)
        } catch (error: Exception) {
            classifyException(error, action)
        } finally {
            connection?.disconnect()
        }
    }

    override fun fetchDownloadCover(
        address: ServerAddress,
        cleartextConfirmedOrigin: String?,
        accessToken: String,
        coverId: String,
    ): ApiCallResult<ByteArray> {
        val action = "audio.offline_cover"
        validateRequest(address, cleartextConfirmedOrigin, coverId, action)?.let { return it }
        var connection: HttpURLConnection? = null
        return try {
            connection = openAudioConnection(
                address = address,
                cleartextConfirmedOrigin = cleartextConfirmedOrigin,
                pathAndQuery = "/v1/catalog/covers/$coverId",
                accessToken = accessToken,
                timeoutMs = chunkReadTimeoutMs,
            )
            val status = connection.responseCode
            val rawRequestId = connection.getHeaderField("X-Request-Id")
            val requestId = SanitizedLogger.sanitizeRequestIdOrNull(rawRequestId)
            if (status != 200) return handleErrorResponse(connection, status, rawRequestId, action)
            val type = connection.getHeaderField("Content-Type")?.substringBefore(';')?.trim()
            val size = validateFullResponse(connection)
            if (type !in setOf("image/jpeg", "image/png") || size > MAX_COVER_BYTES) {
                return ApiCallResult.Failure(ApiError.HttpFailure(502, "invalid_cover", "封面格式或长度无效"))
            }
            val bytes = connection.inputStream.use { input ->
                val output = ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                while (true) {
                    val count = input.read(buffer)
                    if (count == -1) break
                    if (output.size() + count > MAX_COVER_BYTES) throw InvalidAudioRange("封面超出大小上限")
                    output.write(buffer, 0, count)
                }
                output.toByteArray()
            }
            if (bytes.isEmpty() || size >= 0L && bytes.size.toLong() != size) throw InvalidAudioRange("封面长度不完整")
            ApiCallResult.Success(bytes, requestId)
        } catch (error: Exception) {
            classifyException(error, action)
        } finally {
            connection?.disconnect()
        }
    }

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
            connection = openAudioConnection(
                address = address,
                cleartextConfirmedOrigin = cleartextConfirmedOrigin,
                pathAndQuery = "/v1/audio/$trackId?quality=${quality.wireValue}",
                accessToken = accessToken,
                timeoutMs = probeReadTimeoutMs,
            ).apply {
                setRequestProperty("Range", "bytes=0-0")
            }

            val status = connection.responseCode
            val rawRequestId = connection.getHeaderField("X-Request-Id")
            val requestId = SanitizedLogger.sanitizeRequestIdOrNull(rawRequestId)
            if (status == 206 || status == 200) {
                val actualQuality = AudioQuality.fromWire(connection.getHeaderField("X-Quality")) ?: quality
                val contentType = connection.getHeaderField("Content-Type").orEmpty().ifBlank { "application/octet-stream" }
                val etag = connection.getHeaderField("ETag")?.takeIf { it.isNotBlank() }
                val acceptRangesHeader = connection.getHeaderField("Accept-Ranges").orEmpty()
                val totalLength = if (status == 206) {
                    val range = validateContentRange(connection, 0L, 0L)
                    connection.inputStream.use { readExactRange(it, 1, requireEof = true) }
                    range.total
                } else {
                    validateFullResponse(connection)
                }
                val acceptsRanges = status == 206 || acceptRangesHeader.equals("bytes", ignoreCase = true)

                logger.info(event = "audio.probe.ok", httpStatus = status, requestId = rawRequestId)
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
                handleErrorResponse(connection, status, rawRequestId, "audio.probe")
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
        if (startByte < 0L || endByteInclusive < startByte || endByteInclusive - startByte >= MAX_CHUNK_BYTES) {
            return ApiCallResult.Failure(ApiError.HttpFailure(400, "invalid_range", "请求的字节区间无效"))
        }

        var connection: HttpURLConnection? = null
        return try {
            connection = openAudioConnection(
                address = address,
                cleartextConfirmedOrigin = cleartextConfirmedOrigin,
                pathAndQuery = "/v1/audio/$trackId?quality=${quality.wireValue}",
                accessToken = accessToken,
                timeoutMs = chunkReadTimeoutMs,
            ).apply {
                setRequestProperty("Range", "bytes=$startByte-$endByteInclusive")
                if (isStrongEtag(ifRangeEtag)) {
                    setRequestProperty("If-Range", ifRangeEtag)
                }
            }

            val status = connection.responseCode
            val rawRequestId = connection.getHeaderField("X-Request-Id")
            val requestId = SanitizedLogger.sanitizeRequestIdOrNull(rawRequestId)
            if (status == 206 || status == 200) {
                val actualQuality = AudioQuality.fromWire(connection.getHeaderField("X-Quality"))
                val etag = connection.getHeaderField("ETag")?.takeIf { it.isNotBlank() }
                if (isStrongEtag(ifRangeEtag) &&
                    ((etag != null && etag != ifRangeEtag) || (status == 200 && etag != ifRangeEtag))) {
                    throw InvalidAudioRange("音频版本已变更，请重试")
                }
                val totalLength: Long
                val bytes: ByteArray
                if (status == 206) {
                    val range = validateContentRange(connection, startByte, endByteInclusive)
                    totalLength = range.total
                    bytes = connection.inputStream.use { readExactRange(it, range.length, requireEof = true) }
                } else {
                    // 后台忽略 Range 时流式跳过前缀，只保留所需窗口。
                    totalLength = validateFullResponse(connection)
                    val end = if (totalLength >= 0) minOf(endByteInclusive, totalLength - 1) else endByteInclusive
                    if (end < startByte) throw InvalidAudioRange()
                    bytes = connection.inputStream.use {
                        skipRangePrefix(it, startByte)
                        readExactRange(it, (end - startByte + 1).toInt(), requireEof = end == totalLength - 1)
                    }
                }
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
                handleErrorResponse(connection, status, rawRequestId, "audio.range")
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
            connection = openAudioConnection(
                address = address,
                cleartextConfirmedOrigin = cleartextConfirmedOrigin,
                pathAndQuery = "/v1/audio/$trackId?quality=${quality.wireValue}",
                accessToken = accessToken,
                timeoutMs = probeReadTimeoutMs,
            )

            val status = connection.responseCode
            val rawRequestId = connection.getHeaderField("X-Request-Id")
            val requestId = SanitizedLogger.sanitizeRequestIdOrNull(rawRequestId)
            if (status == 200) {
                val actualQuality = AudioQuality.fromWire(connection.getHeaderField("X-Quality")) ?: quality
                val contentType = connection.getHeaderField("Content-Type").orEmpty().ifBlank { "application/octet-stream" }
                val etag = connection.getHeaderField("ETag")?.takeIf { it.isNotBlank() }
                val expectedLen = validateFullResponse(connection)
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
                handleErrorResponse(connection, status, rawRequestId, "audio.download")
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
        val blocked = CleartextPolicy.checkRequestAllowed(address, cleartextConfirmedOrigin, cleartextEvaluator)
        if (blocked != null) {
            logger.warn(event = "$actionName.cleartext_blocked", errorCode = blocked.errorCode)
            return ApiCallResult.Failure(ApiError.TransportBlocked(blocked.detail))
        }
        if (!SAFE_TRACK_ID.matches(trackId)) {
            return ApiCallResult.Failure(
                ApiError.HttpFailure(404, "unknown_track", "曲目标识格式无效")
            )
        }
        return null
    }

    private fun openAudioConnection(
        address: ServerAddress,
        cleartextConfirmedOrigin: String?,
        pathAndQuery: String,
        accessToken: String,
        timeoutMs: Int,
    ): HttpURLConnection =
        HttpConnectionFactory.open(
            address = address,
            pathAndQuery = pathAndQuery,
            cleartextConfirmedOrigin = cleartextConfirmedOrigin,
            method = "GET",
            connectTimeoutMs = connectTimeoutMs,
            readTimeoutMs = timeoutMs,
            evaluator = cleartextEvaluator,
            hostResolver = hostResolver,
        ).apply {
            setRequestProperty("Accept", "*/*")
            setRequestProperty("Accept-Encoding", "identity")
            setRequestProperty("Authorization", "Bearer $accessToken")
        }

    private fun handleErrorResponse(
        connection: HttpURLConnection,
        status: Int,
        rawRequestId: String?,
        actionName: String,
    ): ApiCallResult.Failure {
        val body = connection.errorStream?.use { readBoundedUtf8(it) }.orEmpty()
        val problem = tryParseProblem(body)?.takeIf { it.status == status }
        val rawEffectiveRequestId = problem?.requestId?.takeIf { it.isNotBlank() } ?: rawRequestId
        val safeEffectiveRequestId = SanitizedLogger.sanitizeRequestIdOrNull(problem?.requestId)
            ?: SanitizedLogger.sanitizeRequestIdOrNull(rawRequestId)
        val err = mapHttpError(status, problem, safeEffectiveRequestId)
        logger.warn(event = "$actionName.http_error", httpStatus = status, errorCode = err.code, requestId = rawEffectiveRequestId)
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
        if (error is CleartextBlockedException) {
            logger.warn(event = "$actionName.cleartext_blocked", errorCode = error.errorCode)
            return ApiCallResult.Failure(ApiError.TransportBlocked(error.detail))
        }
        if (error is InvalidAudioRange) {
            logger.warn(event = "$actionName.invalid_range", errorCode = "invalid_audio_range")
            return ApiCallResult.Failure(ApiError.HttpFailure(502, "invalid_audio_range", error.message.orEmpty()))
        }
        val classified = classifyProbeException(error)
        val (apiErr, errCode) = when (classified) {
            is ServerProbeError.CertificateError -> ApiError.CertificateError(classified.detail) to "cert_error"
            else -> ApiError.Unreachable(classified.detail) to "network_unreachable"
        }
        logger.warn(event = "$actionName.io_error", errorCode = errCode)
        return ApiCallResult.Failure(apiErr)
    }

    private data class ResponseRange(val length: Int, val total: Long)

    private class InvalidAudioRange(detail: String = "后台返回的音频字节范围不完整，请重试") : Exception(detail)

    private fun validateContentRange(connection: HttpURLConnection, requestedStart: Long, requestedEnd: Long): ResponseRange {
        val match = CONTENT_RANGE.matchEntire(connection.getHeaderField("Content-Range").orEmpty().trim())
            ?: throw InvalidAudioRange()
        val (rawStart, rawEnd, rawTotal) = match.destructured
        val start = rawStart.toLongOrNull() ?: throw InvalidAudioRange()
        val end = rawEnd.toLongOrNull() ?: throw InvalidAudioRange()
        val total = if (rawTotal == "*") -1L else rawTotal.toLongOrNull() ?: throw InvalidAudioRange()
        val expectedEnd = if (total >= 0) minOf(requestedEnd, total - 1) else requestedEnd
        if (start != requestedStart || end < start || end != expectedEnd) throw InvalidAudioRange()
        val length = end - start + 1
        val contentLength = readContentLength(connection)
        if (contentLength >= 0 && contentLength != length) throw InvalidAudioRange()
        return ResponseRange(length.toInt(), total)
    }

    private fun validateFullResponse(connection: HttpURLConnection): Long {
        if (connection.getHeaderField("Content-Range") != null) throw InvalidAudioRange()
        return readContentLength(connection)
    }

    private fun readContentLength(connection: HttpURLConnection): Long =
        connection.getHeaderField("Content-Length")?.trim()?.let { raw ->
            raw.toLongOrNull()?.takeIf { it >= 0 } ?: throw InvalidAudioRange()
        } ?: -1L

    private fun readExactRange(input: InputStream, length: Int, requireEof: Boolean): ByteArray {
        val bytes = ByteArray(length)
        var offset = 0
        while (offset < length) {
            val count = input.read(bytes, offset, length - offset)
            if (count <= 0) throw InvalidAudioRange()
            offset += count
        }
        if (requireEof && input.read() != -1) throw InvalidAudioRange()
        return bytes
    }

    private fun skipRangePrefix(input: InputStream, size: Long) {
        var remaining = size
        while (remaining > 0) {
            val skipped = input.skip(remaining)
            if (skipped > 0) remaining -= skipped
            else if (input.read() == -1) throw InvalidAudioRange()
            else remaining--
        }
    }

    private fun isStrongEtag(etag: String?): Boolean =
        etag != null && etag.length >= 2 && etag.first() == '"' && etag.last() == '"'

    private fun isDownloadValidator(etag: String): Boolean =
        isStrongEtag(etag) && etag.substring(1, etag.lastIndex).all { it == '!' || it in '#'..'~' || it in '\u0080'..'\u00ff' }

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
        const val DOWNLOAD_CHUNK_BYTES = 512 * 1024L
        const val MAX_COVER_BYTES = 4 * 1024 * 1024
        val CONTENT_RANGE = Regex("bytes ([0-9]+)-([0-9]+)/(\\*|[0-9]+)", RegexOption.IGNORE_CASE)
        const val MAX_FALLBACK_FILE_BYTES = 128L * 1024L * 1024L
    }
}
