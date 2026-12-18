// 由 scripts/contract/generate.py 生成，请勿手改。
import org.json.JSONObject

data class ServiceInfo(
    val apiVersion: String,
    val version: String,
    val audio: Boolean,
    val transcode: Boolean?,
    val relay: Boolean?,
)
fun readServiceInfo(o: JSONObject) = ServiceInfo(
    o.get("apiVersion") as String,
    o.get("version") as String,
    o.get("audio") as Boolean,
    if (o.has("transcode")) o.get("transcode") as Boolean else null,
    if (o.has("relay")) o.get("relay") as Boolean else null
)

data class Problem(
    val status: Int,
    val code: String,
    val detail: String,
    val requestId: String,
)
fun readProblem(o: JSONObject) = Problem(
    o.get("status") as Int,
    o.get("code") as String,
    o.get("detail") as String,
    o.get("requestId") as String
)
