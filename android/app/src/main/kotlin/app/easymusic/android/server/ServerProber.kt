package app.easymusic.android.server

import app.easymusic.android.security.CleartextBlockedException
import app.easymusic.android.security.CleartextHostEvaluator
import app.easymusic.android.security.HttpConnectionFactory
import app.easymusic.android.security.VariantCleartextPolicy
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.InetAddress

interface ServerProber {
    fun probe(address: ServerAddress, cleartextConfirmedOrigin: String? = null): ServerProbeResult
}

/**
 * 匿名检测兼容后台的 HTTP/HTTPS 探测器：
 * - 不携带任何凭据或 Cookie；
 * - 所有连接经 HttpConnectionFactory 单点门禁（明文策略校验、localhost 回环核验、明文 Proxy.NO_PROXY、禁止重定向）；
 * - 使用系统默认 TLS 校验，绝不跳过证书验证。
 */
class HttpServerProber(
    private val connectTimeoutMs: Int = 8_000,
    private val readTimeoutMs: Int = 8_000,
    private val cleartextEvaluator: CleartextHostEvaluator = VariantCleartextPolicy::evaluateHost,
    private val hostResolver: (String) -> Array<InetAddress> = InetAddress::getAllByName,
) : ServerProber {

    override fun probe(address: ServerAddress, cleartextConfirmedOrigin: String?): ServerProbeResult {
        var connection: HttpURLConnection? = null
        return try {
            connection = HttpConnectionFactory.open(
                address = address,
                pathAndQuery = "/v1/info",
                cleartextConfirmedOrigin = cleartextConfirmedOrigin,
                method = "GET",
                connectTimeoutMs = connectTimeoutMs,
                readTimeoutMs = readTimeoutMs,
                evaluator = cleartextEvaluator,
                hostResolver = hostResolver,
            ).apply {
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
        } catch (blocked: CleartextBlockedException) {
            ServerProbeResult.Failure(ServerProbeError.InvalidAddress(blocked.detail))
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
