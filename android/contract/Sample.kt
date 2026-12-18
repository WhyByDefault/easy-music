import java.net.HttpURLConnection
import java.net.URL
import org.json.JSONObject

fun main(args: Array<String>) {
    val connection = URL(args.single()).openConnection() as HttpURLConnection
    try {
        connection.connectTimeout = 5000
        connection.readTimeout = 5000
        connection.instanceFollowRedirects = false
        val status = connection.responseCode
        val stream = if (status == 200) connection.inputStream else connection.errorStream
        val body = JSONObject(stream.bufferedReader().use { it.readText() })
        if (status == 200) {
            val info = readServiceInfo(body)
            println("${info.apiVersion} ${info.version} ${info.audio} ${info.transcode ?: false} ${info.relay ?: false}")
        } else {
            val problem = readProblem(body)
            check(problem.status == status && problem.detail.isNotEmpty() && problem.requestId.isNotEmpty())
            check(problem.requestId == connection.getHeaderField("X-Request-Id"))
            println("${problem.status} ${problem.code}")
        }
    } finally {
        connection.disconnect()
    }
}
