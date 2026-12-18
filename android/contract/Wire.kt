// 由 scripts/contract/generate.py 生成，请勿手改。
import java.time.Instant
import org.json.JSONArray
import org.json.JSONObject

private val ISO_UTC = Regex("""^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(\.\d{1,9})?Z$""")

private fun readString(
    v: Any?,
    minLen: Int?,
    maxLen: Int?,
    allowed: Set<String>?,
    constVal: String?,
    isoUtc: Boolean,
): String {
    val s = v as String
    if (minLen != null && s.length < minLen) throw IllegalArgumentException("字符串过短")
    if (maxLen != null && s.length > maxLen) throw IllegalArgumentException("字符串过长")
    if (allowed != null && s !in allowed) throw IllegalArgumentException("非法枚举值: $s")
    if (constVal != null && s != constVal) throw IllegalArgumentException("常量值不匹配: $s")
    if (isoUtc) {
        if (!ISO_UTC.matches(s)) throw IllegalArgumentException("非法 UTC 时间: $s")
        try {
            Instant.parse(s)
        } catch (e: Exception) {
            throw IllegalArgumentException("非法 UTC 日期时间: $s", e)
        }
    }
    return s
}

private fun readInt(v: Any?, minVal: Int?, maxVal: Int?): Int {
    val n = v as Int
    if (minVal != null && n < minVal) throw IllegalArgumentException("整数过小")
    if (maxVal != null && n > maxVal) throw IllegalArgumentException("整数过大")
    return n
}

private inline fun <T> readList(v: Any?, minItems: Int?, maxItems: Int?, parse: (Any?) -> T): List<T> {
    val arr = v as JSONArray
    if (minItems != null && arr.length() < minItems) throw IllegalArgumentException("数组元素过少")
    if (maxItems != null && arr.length() > maxItems) throw IllegalArgumentException("数组元素过多")
    return List(arr.length()) { i -> parse(arr.get(i)) }
}

data class BootstrapStatus(
    val initialized: Boolean,
)
fun readBootstrapStatus(o: JSONObject) = BootstrapStatus(
    o.get("initialized") as Boolean
)

data class BootstrapAdminRequest(
    val setupToken: String,
    val username: String,
    val password: String,
    val displayName: String?,
    val transport: String?,
    val deviceName: String?,
)
fun readBootstrapAdminRequest(o: JSONObject) = BootstrapAdminRequest(
    readString(o.get("setupToken"), 16, 256, null, null, false),
    readString(o.get("username"), 3, 32, null, null, false),
    readString(o.get("password"), 10, 128, null, null, false),
    if (o.has("displayName")) readString(o.get("displayName"), 1, 64, null, null, false) else null,
    if (o.has("transport")) readString(o.get("transport"), null, null, setOf("cookie", "bearer"), null, false) else null,
    if (o.has("deviceName")) readString(o.get("deviceName"), 1, 64, null, null, false) else null
)

data class LoginRequest(
    val username: String,
    val password: String,
    val transport: String?,
    val deviceName: String?,
)
fun readLoginRequest(o: JSONObject) = LoginRequest(
    readString(o.get("username"), 1, 64, null, null, false),
    readString(o.get("password"), 1, 128, null, null, false),
    if (o.has("transport")) readString(o.get("transport"), null, null, setOf("cookie", "bearer"), null, false) else null,
    if (o.has("deviceName")) readString(o.get("deviceName"), 1, 64, null, null, false) else null
)

data class RefreshRequest(
    val refreshToken: String?,
)
fun readRefreshRequest(o: JSONObject) = RefreshRequest(
    if (o.has("refreshToken")) readString(o.get("refreshToken"), 16, 256, null, null, false) else null
)

data class AuthUser(
    val id: String,
    val username: String,
    val displayName: String,
    val role: String,
    val status: String,
    val lastLoginAt: String?,
)
fun readAuthUser(o: JSONObject) = AuthUser(
    readString(o.get("id"), 1, null, null, null, false),
    readString(o.get("username"), 1, null, null, null, false),
    readString(o.get("displayName"), 1, null, null, null, false),
    readString(o.get("role"), null, null, setOf("admin", "member"), null, false),
    readString(o.get("status"), null, null, setOf("active", "disabled"), null, false),
    if (o.has("lastLoginAt")) readString(o.get("lastLoginAt"), null, null, null, null, true) else null
)

data class SessionMeta(
    val id: String,
    val transport: String,
    val deviceName: String?,
    val accessExpiresAt: String,
    val refreshExpiresAt: String,
    val absoluteExpiresAt: String,
)
fun readSessionMeta(o: JSONObject) = SessionMeta(
    readString(o.get("id"), 1, null, null, null, false),
    readString(o.get("transport"), null, null, setOf("cookie", "bearer"), null, false),
    if (o.has("deviceName")) readString(o.get("deviceName"), 1, 64, null, null, false) else null,
    readString(o.get("accessExpiresAt"), null, null, null, null, true),
    readString(o.get("refreshExpiresAt"), null, null, null, null, true),
    readString(o.get("absoluteExpiresAt"), null, null, null, null, true)
)

data class AuthSessionResponse(
    val user: AuthUser,
    val session: SessionMeta,
    val accessToken: String?,
    val refreshToken: String?,
    val csrfToken: String?,
)
fun readAuthSessionResponse(o: JSONObject) = AuthSessionResponse(
    readAuthUser(o.get("user") as JSONObject),
    readSessionMeta(o.get("session") as JSONObject),
    if (o.has("accessToken")) readString(o.get("accessToken"), 16, null, null, null, false) else null,
    if (o.has("refreshToken")) readString(o.get("refreshToken"), 16, null, null, null, false) else null,
    if (o.has("csrfToken")) readString(o.get("csrfToken"), 16, null, null, null, false) else null
)

data class CurrentAuthResponse(
    val user: AuthUser,
    val session: SessionMeta,
)
fun readCurrentAuthResponse(o: JSONObject) = CurrentAuthResponse(
    readAuthUser(o.get("user") as JSONObject),
    readSessionMeta(o.get("session") as JSONObject)
)

data class AdminStatus(
    val initialized: Boolean,
    val activeUsers: Int,
    val activeAdmins: Int,
)
fun readAdminStatus(o: JSONObject) = AdminStatus(
    o.get("initialized") as Boolean,
    readInt(o.get("activeUsers"), 0, null),
    readInt(o.get("activeAdmins"), 0, null)
)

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

data class CreateMemberRequest(
    val username: String,
    val password: String,
    val displayName: String?,
    val role: String,
)
fun readCreateMemberRequest(o: JSONObject) = CreateMemberRequest(
    readString(o.get("username"), 3, 32, null, null, false),
    readString(o.get("password"), 10, 128, null, null, false),
    if (o.has("displayName")) readString(o.get("displayName"), 1, 64, null, null, false) else null,
    readString(o.get("role"), null, null, setOf("admin", "member"), null, false)
)

data class MemberStatusRequest(
    val status: String,
)
fun readMemberStatusRequest(o: JSONObject) = MemberStatusRequest(
    readString(o.get("status"), null, null, setOf("active", "disabled"), null, false)
)

data class ResetPasswordRequest(
    val password: String,
)
fun readResetPasswordRequest(o: JSONObject) = ResetPasswordRequest(
    readString(o.get("password"), 10, 128, null, null, false)
)

data class ChangePasswordRequest(
    val currentPassword: String,
    val newPassword: String,
)
fun readChangePasswordRequest(o: JSONObject) = ChangePasswordRequest(
    readString(o.get("currentPassword"), 1, 128, null, null, false),
    readString(o.get("newPassword"), 10, 128, null, null, false)
)

data class AuditSummary(
    val occurredAt: String,
    val action: String,
    val outcome: String,
    val code: String,
    val requestId: String,
)
fun readAuditSummary(o: JSONObject) = AuditSummary(
    readString(o.get("occurredAt"), null, null, null, null, true),
    readString(o.get("action"), 1, null, null, null, false),
    readString(o.get("outcome"), null, null, setOf("success", "failure", "denied"), null, false),
    o.get("code") as String,
    o.get("requestId") as String
)

data class MemberPage(
    val items: List<AuthUser>,
    val nextCursor: String?,
)
fun readMemberPage(o: JSONObject) = MemberPage(
    readList(o.get("items"), null, null) { v0 -> readAuthUser(v0 as JSONObject) },
    if (o.has("nextCursor")) readString(o.get("nextCursor"), 22, 22, null, null, false) else null
)

data class SessionPage(
    val items: List<SessionMeta>,
    val nextCursor: String?,
)
fun readSessionPage(o: JSONObject) = SessionPage(
    readList(o.get("items"), null, null) { v0 -> readSessionMeta(v0 as JSONObject) },
    if (o.has("nextCursor")) readString(o.get("nextCursor"), 22, 22, null, null, false) else null
)

data class AuditPage(
    val items: List<AuditSummary>,
    val nextCursor: String?,
)
fun readAuditPage(o: JSONObject) = AuditPage(
    readList(o.get("items"), null, null) { v0 -> readAuditSummary(v0 as JSONObject) },
    if (o.has("nextCursor")) readString(o.get("nextCursor"), 1, 19, null, null, false) else null
)
