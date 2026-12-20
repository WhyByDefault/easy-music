package app.easymusic.android.catalog

import MemberCatalogGroupPage
import MemberSearchPage
import MemberTrack
import MemberTrackPage
import Problem
import app.easymusic.android.security.CleartextBlockedException
import app.easymusic.android.security.CleartextHostEvaluator
import app.easymusic.android.security.HttpConnectionFactory
import app.easymusic.android.security.SanitizedLogger
import app.easymusic.android.security.VariantCleartextPolicy
import app.easymusic.android.server.ServerAddress
import app.easymusic.android.server.ServerProbeError
import app.easymusic.android.server.classifyProbeException
import app.easymusic.android.session.ApiCallResult
import app.easymusic.android.session.ApiError
import org.json.JSONException
import org.json.JSONObject
import readMemberCatalogGroupPage
import readMemberSearchPage
import readMemberTrack
import readMemberTrackPage
import readProblem
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URLEncoder

interface CatalogApiClient {
    fun listTracks(
        address: ServerAddress,
        cleartextConfirmedOrigin: String?,
        accessToken: String,
        limit: Int = 20,
        cursor: String? = null,
        filter: TrackFilter = TrackFilter(),
    ): ApiCallResult<MemberTrackPage>

    fun searchTracks(
        address: ServerAddress,
        cleartextConfirmedOrigin: String?,
        accessToken: String,
        query: String,
        limit: Int = 20,
        cursor: String? = null,
        fuzzy: Boolean = false,
    ): ApiCallResult<MemberSearchPage>

    fun listGroups(
        address: ServerAddress,
        cleartextConfirmedOrigin: String?,
        accessToken: String,
        kind: CatalogGroupKind,
        limit: Int = 20,
        cursor: String? = null,
        parentId: String? = null,
    ): ApiCallResult<MemberCatalogGroupPage>

    fun getTrackDetail(
        address: ServerAddress,
        cleartextConfirmedOrigin: String?,
        accessToken: String,
        trackId: String,
    ): ApiCallResult<MemberTrack>
}

/**
 * 正式成员曲库浏览与检索 HTTP 客户端：
 * - 复用明文源确认校验、禁止重定向、系统 TLS 校验与脱敏日志；
 * - 透传精确服务端业务码（如 stale_cursor、invalid_request、search_timeout）供领域层恢复；
 * - 绝不在诊断日志中记录搜索词或访问令牌。
 */
class HttpCatalogApiClient(
    private val logger: SanitizedLogger = SanitizedLogger(),
    private val connectTimeoutMs: Int = 8_000,
    private val readTimeoutMs: Int = 10_000,
    private val cleartextEvaluator: CleartextHostEvaluator = VariantCleartextPolicy::evaluateHost,
    private val hostResolver: (String) -> Array<InetAddress> = InetAddress::getAllByName,
) : CatalogApiClient {

    override fun listTracks(
        address: ServerAddress,
        cleartextConfirmedOrigin: String?,
        accessToken: String,
        limit: Int,
        cursor: String?,
        filter: TrackFilter,
    ): ApiCallResult<MemberTrackPage> {
        val params = ArrayList<String>(6)
        params.add("limit=${limit.coerceIn(1, 100)}")
        if (!cursor.isNullOrBlank()) {
            params.add("cursor=${encodeParam(cursor)}")
        }
        appendOptionalIdParam(params, "artistId", filter.artistId)?.let { return it }
        appendOptionalIdParam(params, "albumId", filter.albumId)?.let { return it }
        appendOptionalIdParam(params, "genreId", filter.genreId)?.let { return it }
        appendOptionalIdParam(params, "folderId", filter.folderId)?.let { return it }

        return executeJson(
            address = address,
            cleartextConfirmedOrigin = cleartextConfirmedOrigin,
            pathAndQuery = "/v1/catalog/tracks?${params.joinToString("&")}",
            accessToken = accessToken,
            actionName = "catalog.tracks",
            parser = ::readMemberTrackPage,
        )
    }

    override fun searchTracks(
        address: ServerAddress,
        cleartextConfirmedOrigin: String?,
        accessToken: String,
        query: String,
        limit: Int,
        cursor: String?,
        fuzzy: Boolean,
    ): ApiCallResult<MemberSearchPage> {
        val params = ArrayList<String>(4)
        params.add("q=${encodeParam(query)}")
        params.add("limit=${limit.coerceIn(1, 100)}")
        if (fuzzy) {
            params.add("fuzzy=1")
        }
        if (!cursor.isNullOrBlank()) {
            params.add("cursor=${encodeParam(cursor)}")
        }
        return executeJson(
            address = address,
            cleartextConfirmedOrigin = cleartextConfirmedOrigin,
            pathAndQuery = "/v1/catalog/search?${params.joinToString("&")}",
            accessToken = accessToken,
            actionName = "catalog.search",
            parser = ::readMemberSearchPage,
        )
    }

    override fun listGroups(
        address: ServerAddress,
        cleartextConfirmedOrigin: String?,
        accessToken: String,
        kind: CatalogGroupKind,
        limit: Int,
        cursor: String?,
        parentId: String?,
    ): ApiCallResult<MemberCatalogGroupPage> {
        val params = ArrayList<String>(3)
        params.add("limit=${limit.coerceIn(1, 100)}")
        if (!cursor.isNullOrBlank()) {
            params.add("cursor=${encodeParam(cursor)}")
        }
        if (kind == CatalogGroupKind.FOLDER && !parentId.isNullOrBlank()) {
            appendOptionalIdParam(params, "parentId", parentId)?.let { return it }
        }
        return executeJson(
            address = address,
            cleartextConfirmedOrigin = cleartextConfirmedOrigin,
            pathAndQuery = "/v1/catalog/${kind.pathSegment}?${params.joinToString("&")}",
            accessToken = accessToken,
            actionName = "catalog.${kind.pathSegment}",
            parser = ::readMemberCatalogGroupPage,
        )
    }

    override fun getTrackDetail(
        address: ServerAddress,
        cleartextConfirmedOrigin: String?,
        accessToken: String,
        trackId: String,
    ): ApiCallResult<MemberTrack> {
        if (!SAFE_ID.matches(trackId)) {
            return ApiCallResult.Failure(
                ApiError.HttpFailure(400, "invalid_request", "曲目标识格式无效")
            )
        }
        return executeJson(
            address = address,
            cleartextConfirmedOrigin = cleartextConfirmedOrigin,
            pathAndQuery = "/v1/catalog/tracks/$trackId",
            accessToken = accessToken,
            actionName = "catalog.track_detail",
            parser = ::readMemberTrack,
        )
    }

    private fun appendOptionalIdParam(
        params: MutableList<String>,
        key: String,
        value: String?,
    ): ApiCallResult.Failure? {
        if (value.isNullOrBlank()) return null
        if (!SAFE_ID.matches(value)) {
            return ApiCallResult.Failure(
                ApiError.HttpFailure(400, "invalid_request", "分组标识格式无效")
            )
        }
        params.add("$key=${encodeParam(value)}")
        return null
    }

    private fun <T> executeJson(
        address: ServerAddress,
        cleartextConfirmedOrigin: String?,
        pathAndQuery: String,
        accessToken: String,
        actionName: String,
        parser: (JSONObject) -> T,
    ): ApiCallResult<T> {
        var connection: HttpURLConnection? = null
        return try {
            connection = HttpConnectionFactory.open(
                address = address,
                pathAndQuery = pathAndQuery,
                cleartextConfirmedOrigin = cleartextConfirmedOrigin,
                method = "GET",
                connectTimeoutMs = connectTimeoutMs,
                readTimeoutMs = readTimeoutMs,
                evaluator = cleartextEvaluator,
                hostResolver = hostResolver,
            ).apply {
                setRequestProperty("Accept", "application/json")
                setRequestProperty("Authorization", "Bearer $accessToken")
            }

            val status = connection.responseCode
            val rawHeaderRequestId = connection.getHeaderField("X-Request-Id")
            val safeHeaderRequestId = SanitizedLogger.sanitizeRequestIdOrNull(rawHeaderRequestId)
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            val body = if (stream != null) readBoundedUtf8(stream) else ""

            if (status in 200..299) {
                val parsed = try {
                    parser(JSONObject(body))
                } catch (_: JSONException) {
                    logger.warn(event = "$actionName.invalid_json", httpStatus = status, errorCode = "invalid_response_schema", requestId = rawHeaderRequestId)
                    return ApiCallResult.Failure(
                        ApiError.HttpFailure(status, "invalid_response_schema", "后台返回内容不是有效的 EasyMusic JSON 数据", safeHeaderRequestId)
                    )
                } catch (_: ClassCastException) {
                    logger.warn(event = "$actionName.schema_mismatch", httpStatus = status, errorCode = "invalid_response_schema", requestId = rawHeaderRequestId)
                    return ApiCallResult.Failure(
                        ApiError.HttpFailure(status, "invalid_response_schema", "后台返回字段类型不符合 EasyMusic v1 契约", safeHeaderRequestId)
                    )
                } catch (_: IllegalArgumentException) {
                    logger.warn(event = "$actionName.schema_mismatch", httpStatus = status, errorCode = "invalid_response_schema", requestId = rawHeaderRequestId)
                    return ApiCallResult.Failure(
                        ApiError.HttpFailure(status, "invalid_response_schema", "后台返回字段内容不符合 EasyMusic v1 契约", safeHeaderRequestId)
                    )
                }
                logger.info(event = "$actionName.ok", httpStatus = status, requestId = rawHeaderRequestId)
                return ApiCallResult.Success(parsed, safeHeaderRequestId)
            }

            val problem = tryParseProblem(body)
            val rawEffectiveRequestId = problem?.requestId?.takeIf { it.isNotBlank() } ?: rawHeaderRequestId
            val safeEffectiveRequestId = SanitizedLogger.sanitizeRequestIdOrNull(problem?.requestId) ?: safeHeaderRequestId
            val err = mapHttpError(status, problem, safeEffectiveRequestId)
            logger.warn(event = "$actionName.http_error", httpStatus = status, errorCode = err.code, requestId = rawEffectiveRequestId)
            ApiCallResult.Failure(err)
        } catch (blocked: CleartextBlockedException) {
            logger.warn(event = "$actionName.cleartext_blocked", errorCode = blocked.errorCode)
            ApiCallResult.Failure(ApiError.TransportBlocked(blocked.detail))
        } catch (error: Exception) {
            val classified = classifyProbeException(error)
            val (apiErr, errCode) = when (classified) {
                is ServerProbeError.CertificateError -> ApiError.CertificateError(classified.detail) to "cert_error"
                else -> ApiError.Unreachable(classified.detail) to "network_unreachable"
            }
            logger.warn(event = "$actionName.io_error", errorCode = errCode)
            ApiCallResult.Failure(apiErr)
        } finally {
            connection?.disconnect()
        }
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
                detail = problem?.detail?.takeIf { it.isNotBlank() } ?: "账号凭据无效或会话已过期，请重新登录",
                requestId = requestId,
            )
        }
        val code = problem?.code?.takeIf { it.isNotBlank() }
        if ((status == 502 || status == 503 || status == 504) && code == null) {
            return ApiError.Unreachable(
                detail = problem?.detail?.takeIf { it.isNotBlank() } ?: "服务器暂时不可用（HTTP $status），请稍后重试",
                requestId = requestId,
            )
        }
        return ApiError.HttpFailure(
            status = status,
            code = code,
            detail = problem?.detail?.takeIf { it.isNotBlank() } ?: "请求失败（HTTP $status）",
            requestId = requestId,
        )
    }

    private fun tryParseProblem(body: String): Problem? = try {
        if (body.isBlank()) null else readProblem(JSONObject(body))
    } catch (_: Exception) {
        null
    }

    private fun readBoundedUtf8(stream: InputStream): String {
        stream.use { input ->
            val out = ByteArrayOutputStream()
            val buf = ByteArray(4096)
            var total = 0
            while (total < MAX_RESPONSE_BYTES) {
                val read = input.read(buf, 0, minOf(buf.size, MAX_RESPONSE_BYTES - total))
                if (read <= 0) break
                out.write(buf, 0, read)
                total += read
            }
            return out.toString(Charsets.UTF_8.name())
        }
    }

    private fun encodeParam(raw: String): String = URLEncoder.encode(raw, Charsets.UTF_8.name())

    private companion object {
        const val MAX_RESPONSE_BYTES = 2 * 1024 * 1024
        val SAFE_ID = Regex("^[A-Za-z0-9_-]{1,64}$")
    }
}
