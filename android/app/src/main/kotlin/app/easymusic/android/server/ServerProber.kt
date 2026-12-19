package app.easymusic.android.server

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL

interface ServerProber {
    fun probe(address: ServerAddress): ServerProbeResult
}

/**
 * 匿名检测兼容后台的 HTTP/HTTPS 探测器：
 * - 不携带任何凭据或 Cookie；
 * - 禁止自动跟随重定向，避免协议降级或跨主机转发；
 * - 使用系统默认 TLS 校验，绝不跳过证书验证。
 */
class HttpServerProber(
    private val connectTimeoutMs: Int = 8_000,
    private val readTimeoutMs: Int = 8_000,
) : ServerProber {

    override fun probe(address: ServerAddress): ServerProbeResult {
        var connection: HttpURLConnection? = null
        return try {
            val url = URL(address.infoEndpoint())
            connection = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = connectTimeoutMs
                readTimeout = readTimeoutMs
                instanceFollowRedirects = false
                useCaches = false
                setRequestProperty("Accept", "application/json")
            }

            val status = connection.responseCode
            val requestId = connection.getHeaderField("X-Request-Id")
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            val body = if (stream != null) readBoundedUtf8(stream) else ""

            evaluateInfoResponse(
                address = address,
                httpStatus = status,
                body = body,
                requestIdHeader = requestId,
            )
        } catch (error: Exception) {
            ServerProbeResult.Failure(classifyProbeException(error))
        } finally {
            connection?.disconnect()
        }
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
        const val MAX_RESPONSE_BYTES = 64 * 1024
    }
}
