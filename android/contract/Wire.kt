// 由 scripts/contract/generate.py 生成，请勿手改。
import org.json.JSONArray
import org.json.JSONObject

private inline fun <T> readList(v: Any?, minItems: Int?, maxItems: Int?, parse: (Any?) -> T): List<T> {
    val arr = v as JSONArray
    if (minItems != null && arr.length() < minItems) throw IllegalArgumentException("数组元素过少")
    if (maxItems != null && arr.length() > maxItems) throw IllegalArgumentException("数组元素过多")
    return List(arr.length()) { i -> parse(arr.get(i)) }
}

data class HealthStatus(
    val ready: Boolean,
)
fun readHealthStatus(o: JSONObject) = HealthStatus(
    o.get("ready") as Boolean
)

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

data class FieldError(
    val field: String,
    val code: String,
    val detail: String,
)
fun readFieldError(o: JSONObject) = FieldError(
    o.get("field") as String,
    o.get("code") as String,
    o.get("detail") as String
)

data class Problem(
    val status: Int,
    val code: String,
    val detail: String,
    val requestId: String,
    val errors: List<FieldError>?,
)
fun readProblem(o: JSONObject) = Problem(
    o.get("status") as Int,
    o.get("code") as String,
    o.get("detail") as String,
    o.get("requestId") as String,
    if (o.has("errors")) readList(o.get("errors"), null, null) { v0 -> readFieldError(v0 as JSONObject) } else null
)

data class HealthProblem(
    val ready: Boolean,
    val status: Int,
    val code: String,
    val detail: String,
    val requestId: String,
    val errors: List<FieldError>?,
)
fun readHealthProblem(o: JSONObject) = HealthProblem(
    o.get("ready") as Boolean,
    o.get("status") as Int,
    o.get("code") as String,
    o.get("detail") as String,
    o.get("requestId") as String,
    if (o.has("errors")) readList(o.get("errors"), null, null) { v0 -> readFieldError(v0 as JSONObject) } else null
)
