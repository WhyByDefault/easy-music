package app.easymusic.android.session

import AuthSessionResponse
import CurrentAuthResponse
import MemberSearchPage
import MemberTrackPage
import Problem
import SessionPage
import app.easymusic.android.security.CleartextBlockedException
import app.easymusic.android.security.CleartextHostEvaluator
import app.easymusic.android.security.HttpConnectionFactory
import app.easymusic.android.security.SanitizedLogger
import app.easymusic.android.security.VariantCleartextPolicy
import app.easymusic.android.server.ServerAddress
import app.easymusic.android.server.ServerProbeError
import app.easymusic.android.server.classifyProbeException
import org.json.JSONException
import org.json.JSONObject
import readAuthSessionResponse
import readCurrentAuthResponse
import readMemberSearchPage
import readMemberTrackPage
import readProblem
import readSessionPage
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URLEncoder

sealed interface ApiError {
    val detail: String
    val requestId: String?
        get() = null
    val code: String?
        get() = null

    data class TransportBlocked(override val detail: String) : ApiError

    data class CertificateError(override val detail: String) : ApiError

    data class Unreachable(
        override val detail: String,
        override val requestId: String? = null,
    ) : ApiError

    data class Unauthorized(
        override val code: String?,
        override val detail: String,
        override val requestId: String? = null,
    ) : ApiError

    data class HttpFailure(
        val status: Int,
        override val code: String?,
        override val detail: String,
        override val requestId: String? = null,
    ) : ApiError
}

sealed interface ApiCallResult<out T> {
    data class Success<T>(val value: T, val requestId: String? = null) : ApiCallResult<T>
    data class Failure(val error: ApiError) : ApiCallResult<Nothing>
}

interface SessionApiClient {
    fun login(
        address: ServerAddress,
        cleartextConfirmedOrigin: String?,
        username: String,
        password: String,
        deviceName: String,
    ): ApiCallResult<AuthSessionResponse>

    fun refresh(
        address: ServerAddress,
        cleartextConfirmedOrigin: String?,
        refreshToken: String,
    ): ApiCallResult<AuthSessionResponse>

    fun me(
        address: ServerAddress,
        cleartextConfirmedOrigin: String?,
        accessToken: String,
    ): ApiCallResult<CurrentAuthResponse>

    fun listTracks(
        address: ServerAddress,
        cleartextConfirmedOrigin: String?,
        accessToken: String,
        limit: Int = 20,
    ): ApiCallResult<MemberTrackPage>

    fun searchTracks(
        address: ServerAddress,
        cleartextConfirmedOrigin: String?,
        accessToken: String,
        query: String,
        limit: Int = 20,
    ): ApiCallResult<MemberSearchPage>

    fun logout(
        address: ServerAddress,
        cleartextConfirmedOrigin: String?,
        accessToken: String,
    ): ApiCallResult<Unit>

    fun listSessions(
        address: ServerAddress,
        cleartextConfirmedOrigin: String?,
        accessToken: String,
        limit: Int = 20,
        cursor: String? = null,
    ): ApiCallResult<SessionPage>

    fun revokeSession(
        address: ServerAddress,
        cleartextConfirmedOrigin: String?,
        accessToken: String,
        sessionId: String,
    ): ApiCallResult<Unit>

    fun changePassword(
        address: ServerAddress,
        cleartextConfirmedOrigin: String?,
        accessToken: String,
        currentPassword: String,
        newPassword: String,
    ): ApiCallResult<AuthSessionResponse>
}

/**
 * 正式受保护 HTTP 客户端：
 * - 强制校验明文 HTTP 源确认，未确认时本地拒绝发包；
 * - 强制 instanceFollowRedirects = false，绝不自动跟随重定向或跨源转发 Authorization；
 * - 使用系统默认 TLS 证书校验；
 * - 所有诊断日志经 SanitizedLogger 脱敏，不输出密码与令牌。
 */
class HttpSessionApiClient(
    private val logger: SanitizedLogger = SanitizedLogger(),
    private val connectTimeoutMs: Int = 8_000,
    private val readTimeoutMs: Int = 10_000,
    private val cleartextEvaluator: CleartextHostEvaluator = VariantCleartextPolicy::evaluateHost,
    private val hostResolver: (String) -> Array<InetAddress> = InetAddress::getAllByName,
) : SessionApiClient {

    override fun login(
        address: ServerAddress,
        cleartextConfirmedOrigin: String?,
        username: String,
        password: String,
        deviceName: String,
    ): ApiCallResult<AuthSessionResponse> {
        val body = JSONObject()
            .put("username", username)
            .put("password", password)
            .put("transport", "bearer")
            .apply {
                if (deviceName.isNotBlank()) put("deviceName", deviceName.take(64))
            }
            .toString()
        return executeJson(
            address = address,
            cleartextConfirmedOrigin = cleartextConfirmedOrigin,
            method = "POST",
            pathAndQuery = "/v1/auth/login",
            accessToken = null,
            requestBody = body,
            actionName = "auth.login",
            parser = ::readAuthSessionResponse,
        )
    }

    override fun refresh(
        address: ServerAddress,
        cleartextConfirmedOrigin: String?,
        refreshToken: String,
    ): ApiCallResult<AuthSessionResponse> {
        val body = JSONObject()
            .put("refreshToken", refreshToken)
            .toString()
        return executeJson(
            address = address,
            cleartextConfirmedOrigin = cleartextConfirmedOrigin,
            method = "POST",
            pathAndQuery = "/v1/auth/refresh",
            accessToken = null,
            requestBody = body,
            actionName = "auth.refresh",
            parser = ::readAuthSessionResponse,
        )
    }

    override fun me(
        address: ServerAddress,
        cleartextConfirmedOrigin: String?,
        accessToken: String,
    ): ApiCallResult<CurrentAuthResponse> = executeJson(
        address = address,
        cleartextConfirmedOrigin = cleartextConfirmedOrigin,
        method = "GET",
        pathAndQuery = "/v1/auth/me",
        accessToken = accessToken,
        requestBody = null,
        actionName = "auth.me",
        parser = ::readCurrentAuthResponse,
    )

    override fun listTracks(
        address: ServerAddress,
        cleartextConfirmedOrigin: String?,
        accessToken: String,
        limit: Int,
    ): ApiCallResult<MemberTrackPage> = executeJson(
        address = address,
        cleartextConfirmedOrigin = cleartextConfirmedOrigin,
        method = "GET",
        pathAndQuery = "/v1/catalog/tracks?limit=$limit",
        accessToken = accessToken,
        requestBody = null,
        actionName = "catalog.tracks",
        parser = ::readMemberTrackPage,
    )

    override fun searchTracks(
        address: ServerAddress,
        cleartextConfirmedOrigin: String?,
        accessToken: String,
        query: String,
        limit: Int,
    ): ApiCallResult<MemberSearchPage> {
        val encoded = URLEncoder.encode(query, Charsets.UTF_8.name())
        return executeJson(
            address = address,
            cleartextConfirmedOrigin = cleartextConfirmedOrigin,
            method = "GET",
            pathAndQuery = "/v1/catalog/search?q=$encoded&limit=$limit",
            accessToken = accessToken,
            requestBody = null,
            actionName = "catalog.search",
            parser = ::readMemberSearchPage,
        )
    }

    override fun logout(
        address: ServerAddress,
        cleartextConfirmedOrigin: String?,
        accessToken: String,
    ): ApiCallResult<Unit> = executeNoContent(
        address = address,
        cleartextConfirmedOrigin = cleartextConfirmedOrigin,
        method = "POST",
        pathAndQuery = "/v1/auth/logout",
        accessToken = accessToken,
        actionName = "auth.logout",
    )

    override fun listSessions(
        address: ServerAddress,
        cleartextConfirmedOrigin: String?,
        accessToken: String,
        limit: Int,
        cursor: String?,
    ): ApiCallResult<SessionPage> {
        val safeLimit = limit.coerceIn(1, 100)
        val cursorPart = if (!cursor.isNullOrBlank()) {
            "&cursor=${URLEncoder.encode(cursor, Charsets.UTF_8.name())}"
        } else {
            ""
        }
        return executeJson(
            address = address,
            cleartextConfirmedOrigin = cleartextConfirmedOrigin,
            method = "GET",
            pathAndQuery = "/v1/auth/sessions?limit=$safeLimit$cursorPart",
            accessToken = accessToken,
            requestBody = null,
            actionName = "auth.sessions",
            parser = ::readSessionPage,
        )
    }

    override fun revokeSession(
        address: ServerAddress,
        cleartextConfirmedOrigin: String?,
        accessToken: String,
        sessionId: String,
    ): ApiCallResult<Unit> {
        if (!SAFE_SESSION_ID.matches(sessionId)) {
            logger.warn(event = "auth.revoke_invalid_session_id", errorCode = "validation_error")
            return ApiCallResult.Failure(
                ApiError.HttpFailure(
                    status = 400,
                    code = "validation_error",
                    detail = "会话标识格式无效",
                )
            )
        }
        return executeNoContent(
            address = address,
            cleartextConfirmedOrigin = cleartextConfirmedOrigin,
            method = "DELETE",
            pathAndQuery = "/v1/auth/sessions/$sessionId",
            accessToken = accessToken,
            actionName = "auth.revoke_session",
        )
    }

    override fun changePassword(
        address: ServerAddress,
        cleartextConfirmedOrigin: String?,
        accessToken: String,
        currentPassword: String,
        newPassword: String,
    ): ApiCallResult<AuthSessionResponse> {
        val body = JSONObject()
            .put("currentPassword", currentPassword)
            .put("newPassword", newPassword)
            .toString()
        return executeJson(
            address = address,
            cleartextConfirmedOrigin = cleartextConfirmedOrigin,
            method = "POST",
            pathAndQuery = "/v1/auth/password",
            accessToken = accessToken,
            requestBody = body,
            actionName = "auth.change_password",
            parser = ::readAuthSessionResponse,
        )
    }

    private data class RawHttpResponse(
        val status: Int,
        val body: String,
        val requestId: String?,
        val rawRequestId: String?,
    )

    private fun executeNoContent(
        address: ServerAddress,
        cleartextConfirmedOrigin: String?,
        method: String,
        pathAndQuery: String,
        accessToken: String?,
        actionName: String,
    ): ApiCallResult<Unit> = when (
        val raw = executeHttp(
            address = address,
            cleartextConfirmedOrigin = cleartextConfirmedOrigin,
            method = method,
            pathAndQuery = pathAndQuery,
            accessToken = accessToken,
            requestBody = null,
            actionName = actionName,
        )
    ) {
        is ApiCallResult.Failure -> raw
        is ApiCallResult.Success -> {
            logger.info(event = "$actionName.ok", httpStatus = raw.value.status, requestId = raw.value.rawRequestId)
            ApiCallResult.Success(Unit, raw.value.requestId)
        }
    }

    private fun <T> executeJson(
        address: ServerAddress,
        cleartextConfirmedOrigin: String?,
        method: String,
        pathAndQuery: String,
        accessToken: String?,
        requestBody: String?,
        actionName: String,
        parser: (JSONObject) -> T,
    ): ApiCallResult<T> {
        val raw = when (
            val res = executeHttp(
                address = address,
                cleartextConfirmedOrigin = cleartextConfirmedOrigin,
                method = method,
                pathAndQuery = pathAndQuery,
                accessToken = accessToken,
                requestBody = requestBody,
                actionName = actionName,
            )
        ) {
            is ApiCallResult.Failure -> return res
            is ApiCallResult.Success -> res.value
        }
        val status = raw.status
        val requestId = raw.requestId
        val rawRequestId = raw.rawRequestId
        val parsed = try {
            parser(JSONObject(raw.body))
        } catch (_: JSONException) {
            logger.warn(
                event = "$actionName.invalid_json",
                httpStatus = status,
                errorCode = "invalid_response_schema",
                requestId = rawRequestId,
            )
            return ApiCallResult.Failure(
                ApiError.HttpFailure(
                    status = status,
                    code = "invalid_response_schema",
                    detail = "后台返回内容不是有效的 EasyMusic JSON 数据",
                    requestId = requestId,
                )
            )
        } catch (_: ClassCastException) {
            logger.warn(
                event = "$actionName.schema_mismatch",
                httpStatus = status,
                errorCode = "invalid_response_schema",
                requestId = rawRequestId,
            )
            return ApiCallResult.Failure(
                ApiError.HttpFailure(
                    status = status,
                    code = "invalid_response_schema",
                    detail = "后台返回字段类型不符合 EasyMusic v1 契约",
                    requestId = requestId,
                )
            )
        } catch (_: IllegalArgumentException) {
            logger.warn(
                event = "$actionName.schema_mismatch",
                httpStatus = status,
                errorCode = "invalid_response_schema",
                requestId = rawRequestId,
            )
            return ApiCallResult.Failure(
                ApiError.HttpFailure(
                    status = status,
                    code = "invalid_response_schema",
                    detail = "后台返回字段内容不符合 EasyMusic v1 契约",
                    requestId = requestId,
                )
            )
        }
        logger.info(event = "$actionName.ok", httpStatus = status, requestId = rawRequestId)
        return ApiCallResult.Success(parsed, requestId)
    }

    private fun executeHttp(
        address: ServerAddress,
        cleartextConfirmedOrigin: String?,
        method: String,
        pathAndQuery: String,
        accessToken: String?,
        requestBody: String?,
        actionName: String,
    ): ApiCallResult<RawHttpResponse> {
        var connection: HttpURLConnection? = null
        return try {
            connection = HttpConnectionFactory.open(
                address = address,
                pathAndQuery = pathAndQuery,
                cleartextConfirmedOrigin = cleartextConfirmedOrigin,
                method = method,
                connectTimeoutMs = connectTimeoutMs,
                readTimeoutMs = readTimeoutMs,
                evaluator = cleartextEvaluator,
                hostResolver = hostResolver,
            ).apply {
                setRequestProperty("Accept", "application/json")
                if (!accessToken.isNullOrBlank()) {
                    setRequestProperty("Authorization", "Bearer $accessToken")
                }
                if (requestBody != null) {
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json; charset=utf-8")
                }
            }
            if (requestBody != null) {
                connection.outputStream.use { out ->
                    out.write(requestBody.toByteArray(Charsets.UTF_8))
                }
            }

            val status = connection.responseCode
            val rawHeaderRequestId = connection.getHeaderField("X-Request-Id")
            val safeHeaderRequestId = SanitizedLogger.sanitizeRequestIdOrNull(rawHeaderRequestId)
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            val body = if (stream != null) readBoundedUtf8(stream) else ""

            if (status in 200..299) {
                return ApiCallResult.Success(
                    RawHttpResponse(status, body, safeHeaderRequestId, rawHeaderRequestId),
                    safeHeaderRequestId,
                )
            }

            val problem = tryParseProblem(body)
            val rawEffectiveRequestId = problem?.requestId?.takeIf { it.isNotBlank() } ?: rawHeaderRequestId
            val safeEffectiveRequestId = SanitizedLogger.sanitizeRequestIdOrNull(problem?.requestId) ?: safeHeaderRequestId
            val err = mapHttpError(status, problem, safeEffectiveRequestId)
            logger.warn(
                event = "$actionName.http_error",
                httpStatus = status,
                errorCode = err.code,
                requestId = rawEffectiveRequestId,
            )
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
            val detail = problem?.detail?.takeIf { it.isNotBlank() } ?: "账号凭据无效或会话已过期，请重新登录"
            return ApiError.Unauthorized(
                code = problem?.code?.takeIf { it.isNotBlank() } ?: "unauthorized",
                detail = detail,
                requestId = requestId,
            )
        }
        if (status == 502 || status == 503 || status == 504) {
            val detail = problem?.detail?.takeIf { it.isNotBlank() } ?: "服务器暂时不可用（HTTP $status），请稍后重试"
            return ApiError.Unreachable(detail = detail, requestId = requestId)
        }
        val detail = problem?.detail?.takeIf { it.isNotBlank() } ?: "请求失败（HTTP $status）"
        return ApiError.HttpFailure(
            status = status,
            code = problem?.code?.takeIf { it.isNotBlank() },
            detail = detail,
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

    private companion object {
        const val MAX_RESPONSE_BYTES = 512 * 1024
        val SAFE_SESSION_ID = Regex("^[A-Za-z0-9_-]{1,64}$")
    }
}
