package app.easymusic.android.server

import java.net.URI
import java.net.URISyntaxException

sealed interface ServerAddressResult {
    data class Valid(val address: ServerAddress) : ServerAddressResult
    data class Invalid(val detail: String) : ServerAddressResult
}

/**
 * 规范化后的兼容后台基础地址，支持显式端口与反向代理子路径。
 */
data class ServerAddress(
    val scheme: String,
    val host: String,
    val port: Int?,
    val basePath: String,
) {
    val isCleartext: Boolean
        get() = scheme == "http"

    val effectivePort: Int
        get() = port ?: if (scheme == "https") 443 else 80

    /**
     * 用于明文 HTTP 风险确认的源标识；修改协议、主机或端口均会改变此键。
     */
    val cleartextOriginKey: String?
        get() = if (isCleartext) "$scheme://$host:$effectivePort" else null

    val displayUrl: String
        get() {
            val portSuffix = if (port != null) ":$port" else ""
            return "$scheme://$host$portSuffix$basePath"
        }

    fun infoEndpoint(): String = "$displayUrl/v1/info"

    companion object {
        fun parse(rawInput: String): ServerAddressResult {
            val trimmed = rawInput.trim()
            if (trimmed.isEmpty()) {
                return ServerAddressResult.Invalid("请输入后台地址")
            }

            val schemeSep = trimmed.indexOf("://")
            if (schemeSep <= 0) {
                return ServerAddressResult.Invalid("地址需以 https:// 或 http:// 开头")
            }

            val scheme = trimmed.substring(0, schemeSep).lowercase()
            if (scheme != "https" && scheme != "http") {
                return ServerAddressResult.Invalid("仅支持 https:// 或 http:// 协议")
            }

            val uri = try {
                URI(trimmed)
            } catch (_: URISyntaxException) {
                return ServerAddressResult.Invalid("后台地址格式无效，请检查主机、端口和路径")
            }

            if (uri.rawUserInfo != null) {
                return ServerAddressResult.Invalid("后台地址不能包含用户名或密码")
            }
            if (uri.rawQuery != null || uri.rawFragment != null) {
                return ServerAddressResult.Invalid("后台地址不能包含查询参数或锚点")
            }

            val host = uri.host?.lowercase()
            if (host.isNullOrBlank()) {
                return ServerAddressResult.Invalid("后台地址缺少有效主机名或 IP")
            }

            // URI.port 在未显式指定端口时为 -1；若原始 authority 中含非法端口，URI.host 会为 null 并已在上方拦截。
            val rawAuthority = uri.rawAuthority.orEmpty()
            val explicitPort = parseExplicitPort(rawAuthority, uri.port)
                ?: return ServerAddressResult.Invalid("端口号须为 1–65535 之间的整数")

            val rawPath = uri.rawPath.orEmpty()
            val normalizedPath = normalizeBasePath(rawPath)

            return ServerAddressResult.Valid(
                ServerAddress(
                    scheme = scheme,
                    host = host,
                    port = explicitPort.value,
                    basePath = normalizedPath,
                )
            )
        }

        private data class ParsedPort(val value: Int?)

        private fun parseExplicitPort(rawAuthority: String, uriPort: Int): ParsedPort? {
            val hostEnd = if (rawAuthority.startsWith("[")) {
                val closeBracket = rawAuthority.indexOf(']')
                if (closeBracket < 0) return null
                closeBracket + 1
            } else {
                rawAuthority.indexOf(':').let { if (it < 0) rawAuthority.length else it }
            }
            if (hostEnd == rawAuthority.length) {
                return ParsedPort(null)
            }
            if (rawAuthority[hostEnd] != ':') {
                return null
            }
            val portStr = rawAuthority.substring(hostEnd + 1)
            val parsed = portStr.toIntOrNull() ?: return null
            if (parsed !in 1..65535 || (uriPort != -1 && uriPort != parsed)) {
                return null
            }
            return ParsedPort(parsed)
        }

        private fun normalizeBasePath(rawPath: String): String {
            if (rawPath.isEmpty() || rawPath == "/") return ""
            val trimmedEnd = rawPath.trimEnd('/')
            if (trimmedEnd.isEmpty()) return ""
            return if (trimmedEnd.startsWith("/")) trimmedEnd else "/$trimmedEnd"
        }
    }
}
