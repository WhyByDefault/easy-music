package app.easymusic.android.server

import ServiceInfo
import app.easymusic.android.security.SanitizedLogger
import readProblem
import readServiceInfo
import java.io.EOFException
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.security.cert.CertPathValidatorException
import java.security.cert.CertificateException
import javax.net.ssl.SSLException
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException
import org.json.JSONException
import org.json.JSONObject

const val SUPPORTED_API_VERSION = "v1"

/**
 * 匿名检测通过后的兼容后台信息与基础能力摘要。
 */
data class DetectedServer(
    val address: ServerAddress,
    val apiVersion: String,
    val serverVersion: String,
    val audio: Boolean,
    val transcode: Boolean,
    val relay: Boolean,
    val instanceId: String? = null,
    val favorites: Boolean = false,
    val playlists: Boolean = false,
    val playlistSubscriptions: Boolean = false,
    val playlistCopy: Boolean = false,
)

sealed interface ServerProbeError {
    val title: String
    val detail: String
    val requestId: String?
        get() = null

    data class InvalidAddress(
        override val detail: String,
    ) : ServerProbeError {
        override val title: String = "地址无效"
    }

    data class CertificateError(
        override val detail: String,
    ) : ServerProbeError {
        override val title: String = "证书校验失败"
    }

    data class Unreachable(
        override val detail: String,
        override val requestId: String? = null,
    ) : ServerProbeError {
        override val title: String = "服务器不可达"
    }

    data class Incompatible(
        override val detail: String,
        override val requestId: String? = null,
    ) : ServerProbeError {
        override val title: String = "后台不兼容"
    }
}

sealed interface ServerProbeResult {
    data class Compatible(val server: DetectedServer) : ServerProbeResult
    data class Failure(val error: ServerProbeError) : ServerProbeResult
}

fun evaluateServiceInfo(
    address: ServerAddress,
    info: ServiceInfo,
    requestIdHeader: String? = null,
): ServerProbeResult {
    val safeRequestId = SanitizedLogger.sanitizeRequestIdOrNull(requestIdHeader)
    if (info.apiVersion != SUPPORTED_API_VERSION) {
        return ServerProbeResult.Failure(
            ServerProbeError.Incompatible(
                "后台 API 版本不受支持（收到 ${info.apiVersion}，需要 $SUPPORTED_API_VERSION）",
                safeRequestId,
            )
        )
    }
    if (!info.audio) {
        return ServerProbeResult.Failure(
            ServerProbeError.Incompatible("后台未提供基础音频播放能力", safeRequestId)
        )
    }
    return ServerProbeResult.Compatible(
        DetectedServer(
            address = address,
            apiVersion = info.apiVersion,
            serverVersion = info.version,
            audio = info.audio,
            transcode = info.transcode ?: false,
            relay = info.relay ?: false,
            instanceId = info.instanceId?.takeIf { it.isNotBlank() },
            favorites = info.favorites ?: false,
            playlists = info.playlists ?: false,
            playlistSubscriptions = info.playlistSubscriptions ?: false,
            playlistCopy = info.playlistCopy ?: false,
        )
    )
}

fun evaluateInfoResponse(
    address: ServerAddress,
    httpStatus: Int,
    body: String,
    requestIdHeader: String? = null,
): ServerProbeResult {
    val safeHeaderRequestId = SanitizedLogger.sanitizeRequestIdOrNull(requestIdHeader)
    if (httpStatus == 200) {
        val info = try {
            readServiceInfo(JSONObject(body))
        } catch (_: JSONException) {
            return ServerProbeResult.Failure(
                ServerProbeError.Incompatible("返回内容不是有效的 EasyMusic 服务信息", safeHeaderRequestId)
            )
        } catch (_: ClassCastException) {
            return ServerProbeResult.Failure(
                ServerProbeError.Incompatible("服务信息字段类型不符合 EasyMusic v1 契约", safeHeaderRequestId)
            )
        } catch (_: IllegalArgumentException) {
            return ServerProbeResult.Failure(
                ServerProbeError.Incompatible("服务信息内容不符合 EasyMusic v1 契约", safeHeaderRequestId)
            )
        }
        return evaluateServiceInfo(address, info, safeHeaderRequestId)
    }

    val problem = tryParseProblem(body)
    val effectiveRequestId = SanitizedLogger.sanitizeRequestIdOrNull(problem?.requestId) ?: safeHeaderRequestId

    if (httpStatus in 300..399) {
        return ServerProbeResult.Failure(
            ServerProbeError.Incompatible("服务器返回重定向（HTTP $httpStatus），请填写最终可访问的地址", effectiveRequestId)
        )
    }

    if (httpStatus == 502 || httpStatus == 503 || httpStatus == 504) {
        val detail = problem?.detail?.takeIf { it.isNotBlank() }
            ?: "服务器暂时不可用（HTTP $httpStatus），请稍后重试"
        return ServerProbeResult.Failure(ServerProbeError.Unreachable(detail, effectiveRequestId))
    }

    val detail = problem?.detail?.takeIf { it.isNotBlank() }
        ?: "该地址未返回兼容的 EasyMusic v1 接口（HTTP $httpStatus）"
    return ServerProbeResult.Failure(ServerProbeError.Incompatible(detail, effectiveRequestId))
}

private fun tryParseProblem(body: String) = try {
    if (body.isBlank()) null else readProblem(JSONObject(body))
} catch (_: Exception) {
    null
}

fun classifyProbeException(error: Throwable): ServerProbeError {
    val chain = causeChain(error)

    val hasExplicitCertFailure = chain.any {
        it is SSLPeerUnverifiedException || it is CertificateException || it is CertPathValidatorException
    }
    val transportCause = chain.firstOrNull {
        it is UnknownHostException ||
            it is ConnectException ||
            it is SocketTimeoutException ||
            it is NoRouteToHostException ||
            it is SocketException ||
            it is EOFException
    }
    val sslCause = chain.firstOrNull { it is SSLException }

    if (hasExplicitCertFailure || (sslCause != null && transportCause == null)) {
        val detail = when {
            chain.any { it is SSLPeerUnverifiedException } -> "服务器证书与地址主机名不匹配，已拒绝连接"
            chain.any { it is SSLHandshakeException } -> "TLS 证书校验未通过，客户端不会跳过证书验证"
            else -> "HTTPS 证书无效或不受系统信任，已拒绝连接"
        }
        return ServerProbeError.CertificateError(detail)
    }

    val detail = when (transportCause ?: error) {
        is UnknownHostException -> "无法解析服务器域名，请检查地址与网络连接"
        is ConnectException -> "无法连接到服务器端口，请确认服务已启动"
        is SocketTimeoutException -> "连接服务器超时，请检查网络或地址是否正确"
        is NoRouteToHostException -> "当前网络无法路由到该服务器"
        is IOException -> "网络连接失败，请检查网络后重试"
        else -> "无法访问服务器，请稍后重试"
    }
    return ServerProbeError.Unreachable(detail)
}

private fun causeChain(error: Throwable): List<Throwable> {
    val list = ArrayList<Throwable>()
    var cur: Throwable? = error
    val seen = HashSet<Throwable>()
    while (cur != null && seen.add(cur)) {
        list.add(cur)
        cur = cur.cause
    }
    return list
}
