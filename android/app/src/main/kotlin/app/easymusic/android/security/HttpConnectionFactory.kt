package app.easymusic.android.security

import app.easymusic.android.server.ServerAddress
import java.io.IOException
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.Proxy
import java.net.URL

class CleartextBlockedException(
    val errorCode: String,
    val detail: String,
) : IOException(detail)

/**
 * 全应用唯一允许调用 URL.openConnection 的统一 HTTP/HTTPS 连接工厂：
 * 1. 发包前强制通过 CleartextPolicy 校验（Release 严禁公网与非 localhost 域名明文；允许类别必须按源显式确认）；
 * 2. localhost 明文发包前强制校验所有 DNS 解析结果均为回环地址（127/8 或 ::1）；
 * 3. 所有明文 HTTP 强制使用 Proxy.NO_PROXY 直连，防止系统 HTTP 代理泄露凭据至外部代理；
 * 4. 强制关闭自动重定向（instanceFollowRedirects = false）与连接缓存。
 */
object HttpConnectionFactory {
    fun open(
        address: ServerAddress,
        pathAndQuery: String,
        cleartextConfirmedOrigin: String?,
        method: String,
        connectTimeoutMs: Int,
        readTimeoutMs: Int,
        evaluator: CleartextHostEvaluator = VariantCleartextPolicy::evaluateHost,
        hostResolver: (String) -> Array<InetAddress> = InetAddress::getAllByName,
    ): HttpURLConnection {
        val blocked = CleartextPolicy.checkRequestAllowed(address, cleartextConfirmedOrigin, evaluator)
        if (blocked != null) {
            throw CleartextBlockedException(blocked.errorCode, blocked.detail)
        }

        if (address.isCleartext && address.host == "localhost") {
            val resolved = try {
                hostResolver("localhost")
            } catch (_: Exception) {
                throw CleartextBlockedException(
                    errorCode = CleartextPolicy.CODE_PUBLIC_BLOCKED,
                    detail = "无法验证 localhost 的回环解析结果，已阻止明文 HTTP 连接",
                )
            }
            if (resolved.isEmpty() || !resolved.all(CleartextPolicy::isStrictLoopbackInetAddress)) {
                throw CleartextBlockedException(
                    errorCode = CleartextPolicy.CODE_PUBLIC_BLOCKED,
                    detail = "检测到 localhost 解析至非回环地址，已阻止明文 HTTP 连接",
                )
            }
        }

        val url = URL("${address.displayUrl}$pathAndQuery")
        val rawConnection = if (address.isCleartext) {
            url.openConnection(Proxy.NO_PROXY)
        } else {
            url.openConnection()
        }
        return (rawConnection as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = connectTimeoutMs
            readTimeout = readTimeoutMs
            instanceFollowRedirects = false
            useCaches = false
        }
    }
}
