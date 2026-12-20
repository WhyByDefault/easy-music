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

private fun readLong(v: Any?, minVal: Long?, maxVal: Long?): Long {
    val n = when (v) {
        is Int -> v.toLong()
        is Long -> v
        else -> throw ClassCastException("预期整数")
    }
    if (minVal != null && n < minVal) throw IllegalArgumentException("整数过小")
    if (maxVal != null && n > maxVal) throw IllegalArgumentException("整数过大")
    return n
}

private fun readDouble(v: Any?, minVal: Double?, maxVal: Double?): Double {
    val n = when (v) {
        is Int -> v.toDouble()
        is Long -> v.toDouble()
        is Double -> v
        else -> throw ClassCastException("预期数值")
    }
    if (!n.isFinite()) throw IllegalArgumentException("非有限数值")
    if (minVal != null && n < minVal) throw IllegalArgumentException("数值过小")
    if (maxVal != null && n > maxVal) throw IllegalArgumentException("数值过大")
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
    val instanceId: String?,
    val favorites: Boolean?,
    val playlists: Boolean?,
    val playlistSubscriptions: Boolean?,
    val playlistCopy: Boolean?,
)
fun readServiceInfo(o: JSONObject) = ServiceInfo(
    o.get("apiVersion") as String,
    o.get("version") as String,
    o.get("audio") as Boolean,
    if (o.has("transcode")) o.get("transcode") as Boolean else null,
    if (o.has("relay")) o.get("relay") as Boolean else null,
    if (o.has("instanceId")) readString(o.get("instanceId"), 8, 64, null, null, false) else null,
    if (o.has("favorites")) o.get("favorites") as Boolean else null,
    if (o.has("playlists")) o.get("playlists") as Boolean else null,
    if (o.has("playlistSubscriptions")) o.get("playlistSubscriptions") as Boolean else null,
    if (o.has("playlistCopy")) o.get("playlistCopy") as Boolean else null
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

data class CreateCatalogSourceRequest(
    val path: String,
    val probe: String?,
)
fun readCreateCatalogSourceRequest(o: JSONObject) = CreateCatalogSourceRequest(
    readString(o.get("path"), null, 4096, null, null, false),
    if (o.has("probe")) readString(o.get("probe"), null, 1024, null, null, false) else null
)

data class CatalogSource(
    val id: String,
    val latestScanId: String?,
    val status: String?,
)
fun readCatalogSource(o: JSONObject) = CatalogSource(
    readString(o.get("id"), null, 64, null, null, false),
    if (o.has("latestScanId")) readString(o.get("latestScanId"), null, 64, null, null, false) else null,
    if (o.has("status")) readString(o.get("status"), null, null, setOf("degraded", "suspected_empty"), null, false) else null
)

data class CatalogSourcePage(
    val items: List<CatalogSource>,
    val nextCursor: String?,
)
fun readCatalogSourcePage(o: JSONObject) = CatalogSourcePage(
    readList(o.get("items"), null, 100) { v0 -> readCatalogSource(v0 as JSONObject) },
    if (o.has("nextCursor")) readString(o.get("nextCursor"), null, 64, null, null, false) else null
)

data class StartCatalogScanRequest(
    val mode: String,
)
fun readStartCatalogScanRequest(o: JSONObject) = StartCatalogScanRequest(
    readString(o.get("mode"), null, null, setOf("full", "incremental"), null, false)
)

data class CatalogScanFinding(
    val code: String,
    val fileKey: String,
)
fun readCatalogScanFinding(o: JSONObject) = CatalogScanFinding(
    readString(o.get("code"), null, 32, null, null, false),
    readString(o.get("fileKey"), null, 64, null, null, false)
)

data class CatalogScan(
    val id: String,
    val sourceId: String,
    val mode: String,
    val state: String,
    val reason: String?,
    val checkpoint: String?,
    val files: Long,
    val unique: Long,
    val duplicates: Long,
    val parsed: Long,
    val unsupported: Long,
    val errors: Long,
    val lyricsWarnings: Long,
    val findings: List<CatalogScanFinding>,
    val emptyImpact: CatalogEmptyImpact?,
)
fun readCatalogScan(o: JSONObject) = CatalogScan(
    readString(o.get("id"), null, 64, null, null, false),
    readString(o.get("sourceId"), null, 64, null, null, false),
    readString(o.get("mode"), null, null, setOf("full", "incremental"), null, false),
    readString(o.get("state"), null, null, setOf("queued", "running", "canceling", "canceled", "failed", "completed"), null, false),
    if (o.has("reason")) readString(o.get("reason"), null, 32, null, null, false) else null,
    if (o.has("checkpoint")) readString(o.get("checkpoint"), null, 64, null, null, false) else null,
    readLong(o.get("files"), 0L, null),
    readLong(o.get("unique"), 0L, null),
    readLong(o.get("duplicates"), 0L, null),
    readLong(o.get("parsed"), 0L, null),
    readLong(o.get("unsupported"), 0L, null),
    readLong(o.get("errors"), 0L, null),
    readLong(o.get("lyricsWarnings"), 0L, null),
    readList(o.get("findings"), null, 100) { v0 -> readCatalogScanFinding(v0 as JSONObject) },
    if (o.has("emptyImpact")) readCatalogEmptyImpact(o.get("emptyImpact") as JSONObject) else null
)

data class CatalogText(
    val value: String,
    val source: String,
)
fun readCatalogText(o: JSONObject) = CatalogText(
    readString(o.get("value"), null, 65536, null, null, false),
    readString(o.get("source"), null, null, setOf("embedded", "sidecar", "filename"), null, false)
)

data class CatalogNames(
    val value: List<String>,
    val source: String,
)
fun readCatalogNames(o: JSONObject) = CatalogNames(
    readList(o.get("value"), null, 64) { v0 -> readString(v0, null, 512, null, null, false) },
    readString(o.get("source"), null, null, setOf("embedded", "sidecar", "filename"), null, false)
)

data class CatalogNumber(
    val value: Long,
    val source: String,
)
fun readCatalogNumber(o: JSONObject) = CatalogNumber(
    readLong(o.get("value"), 0L, null),
    readString(o.get("source"), null, null, setOf("embedded", "sidecar", "filename"), null, false)
)

data class CatalogMetadata(
    val title: CatalogText,
    val artists: CatalogNames?,
    val album: CatalogText?,
    val albumArtists: CatalogNames?,
    val disc: CatalogNumber?,
    val track: CatalogNumber?,
    val genre: CatalogText?,
    val lyrics: CatalogLyrics?,
    val cover: CatalogText?,
)
fun readCatalogMetadata(o: JSONObject) = CatalogMetadata(
    readCatalogText(o.get("title") as JSONObject),
    if (o.has("artists")) readCatalogNames(o.get("artists") as JSONObject) else null,
    if (o.has("album")) readCatalogText(o.get("album") as JSONObject) else null,
    if (o.has("albumArtists")) readCatalogNames(o.get("albumArtists") as JSONObject) else null,
    if (o.has("disc")) readCatalogNumber(o.get("disc") as JSONObject) else null,
    if (o.has("track")) readCatalogNumber(o.get("track") as JSONObject) else null,
    if (o.has("genre")) readCatalogText(o.get("genre") as JSONObject) else null,
    if (o.has("lyrics")) readCatalogLyrics(o.get("lyrics") as JSONObject) else null,
    if (o.has("cover")) readCatalogText(o.get("cover") as JSONObject) else null
)

data class CatalogTrack(
    val id: String,
    val copies: Long,
    val metadata: CatalogMetadata,
)
fun readCatalogTrack(o: JSONObject) = CatalogTrack(
    readString(o.get("id"), null, 64, null, null, false),
    readLong(o.get("copies"), 0L, null),
    readCatalogMetadata(o.get("metadata") as JSONObject)
)

data class CatalogTrackPage(
    val items: List<CatalogTrack>,
    val nextCursor: String?,
)
fun readCatalogTrackPage(o: JSONObject) = CatalogTrackPage(
    readList(o.get("items"), null, 100) { v0 -> readCatalogTrack(v0 as JSONObject) },
    if (o.has("nextCursor")) readString(o.get("nextCursor"), null, 64, null, null, false) else null
)

data class CatalogCopy(
    val sourceId: String,
    val fileKey: String,
    val metadata: CatalogMetadata,
)
fun readCatalogCopy(o: JSONObject) = CatalogCopy(
    readString(o.get("sourceId"), null, 64, null, null, false),
    readString(o.get("fileKey"), null, 64, null, null, false),
    readCatalogMetadata(o.get("metadata") as JSONObject)
)

data class CatalogCopyPage(
    val items: List<CatalogCopy>,
    val nextCursor: String?,
)
fun readCatalogCopyPage(o: JSONObject) = CatalogCopyPage(
    readList(o.get("items"), null, 100) { v0 -> readCatalogCopy(v0 as JSONObject) },
    if (o.has("nextCursor")) readString(o.get("nextCursor"), null, 64, null, null, false) else null
)

data class CatalogLyricWord(
    val atMs: Long,
    val text: String,
)
fun readCatalogLyricWord(o: JSONObject) = CatalogLyricWord(
    readLong(o.get("atMs"), 0L, null),
    readString(o.get("text"), null, 65536, null, null, false)
)

data class CatalogLyricLine(
    val atMs: Long,
    val text: String,
    val words: List<CatalogLyricWord>?,
)
fun readCatalogLyricLine(o: JSONObject) = CatalogLyricLine(
    readLong(o.get("atMs"), 0L, null),
    readString(o.get("text"), null, 65536, null, null, false),
    if (o.has("words")) readList(o.get("words"), null, 12000) { v0 -> readCatalogLyricWord(v0 as JSONObject) } else null
)

data class CatalogLyrics(
    val value: String,
    val source: String,
    val lines: List<CatalogLyricLine>?,
)
fun readCatalogLyrics(o: JSONObject) = CatalogLyrics(
    readString(o.get("value"), null, 65536, null, null, false),
    readString(o.get("source"), null, null, setOf("embedded", "sidecar", "filename"), null, false),
    if (o.has("lines")) readList(o.get("lines"), null, 12000) { v0 -> readCatalogLyricLine(v0 as JSONObject) } else null
)

data class CatalogFindingPage(
    val items: List<CatalogScanFinding>,
    val nextCursor: String?,
)
fun readCatalogFindingPage(o: JSONObject) = CatalogFindingPage(
    readList(o.get("items"), null, 100) { v0 -> readCatalogScanFinding(v0 as JSONObject) },
    if (o.has("nextCursor")) readString(o.get("nextCursor"), null, 64, null, null, false) else null
)

data class CatalogEmptyImpact(
    val copies: Long,
    val tracks: Long,
    val tracksWithoutOtherCopies: Long,
    val expiresAt: String,
)
fun readCatalogEmptyImpact(o: JSONObject) = CatalogEmptyImpact(
    readLong(o.get("copies"), 0L, null),
    readLong(o.get("tracks"), 0L, null),
    readLong(o.get("tracksWithoutOtherCopies"), 0L, null),
    readString(o.get("expiresAt"), null, null, null, null, true)
)

data class CatalogTrackAvailability(
    val id: String,
    val status: String,
    val copies: Long,
    val delistedAt: String?,
    val restoredAt: String?,
)
fun readCatalogTrackAvailability(o: JSONObject) = CatalogTrackAvailability(
    readString(o.get("id"), null, 64, null, null, false),
    readString(o.get("status"), null, null, setOf("active", "missing", "unavailable", "manual"), null, false),
    readLong(o.get("copies"), 0L, null),
    if (o.has("delistedAt")) readString(o.get("delistedAt"), null, null, null, null, true) else null,
    if (o.has("restoredAt")) readString(o.get("restoredAt"), null, null, null, null, true) else null
)

data class CatalogUploadItem(
    val itemId: String,
    val status: String,
    val trackId: String?,
    val code: String?,
)
fun readCatalogUploadItem(o: JSONObject) = CatalogUploadItem(
    readString(o.get("itemId"), 1, 64, null, null, false),
    readString(o.get("status"), null, null, setOf("pending", "created", "duplicate", "failed"), null, false),
    if (o.has("trackId")) readString(o.get("trackId"), 1, 64, null, null, false) else null,
    if (o.has("code")) readString(o.get("code"), null, null, setOf("invalid_filename", "unsupported_format", "item_too_large", "invalid_audio", "item_unavailable", "processing_timeout", "interrupted"), null, false) else null
)

data class CatalogUploadBatch(
    val batchId: String,
    val items: List<CatalogUploadItem>,
)
fun readCatalogUploadBatch(o: JSONObject) = CatalogUploadBatch(
    readString(o.get("batchId"), 1, 64, null, null, false),
    readList(o.get("items"), 1, 8) { v0 -> readCatalogUploadItem(v0 as JSONObject) }
)

data class MemberTrack(
    val id: String,
    val copies: Long,
    val status: String,
    val metadata: CatalogMetadata,
)
fun readMemberTrack(o: JSONObject) = MemberTrack(
    readString(o.get("id"), null, 64, null, null, false),
    readLong(o.get("copies"), 0L, null),
    readString(o.get("status"), null, null, setOf("active", "unavailable"), null, false),
    readCatalogMetadata(o.get("metadata") as JSONObject)
)

data class MemberTrackPage(
    val items: List<MemberTrack>,
    val nextCursor: String?,
    val total: Long,
)
fun readMemberTrackPage(o: JSONObject) = MemberTrackPage(
    readList(o.get("items"), null, 100) { v0 -> readMemberTrack(v0 as JSONObject) },
    if (o.has("nextCursor")) readString(o.get("nextCursor"), null, 512, null, null, false) else null,
    readLong(o.get("total"), 0L, null)
)

data class MemberCatalogGroup(
    val id: String,
    val name: String,
    val trackCount: Long,
    val albumArtists: List<String>?,
    val sourceAlias: String?,
    val relativePath: String?,
    val parentId: String?,
)
fun readMemberCatalogGroup(o: JSONObject) = MemberCatalogGroup(
    readString(o.get("id"), null, 64, null, null, false),
    readString(o.get("name"), null, 4096, null, null, false),
    readLong(o.get("trackCount"), 0L, null),
    if (o.has("albumArtists")) readList(o.get("albumArtists"), null, 64) { v0 -> readString(v0, null, 512, null, null, false) } else null,
    if (o.has("sourceAlias")) readString(o.get("sourceAlias"), null, 64, null, null, false) else null,
    if (o.has("relativePath")) readString(o.get("relativePath"), null, 4096, null, null, false) else null,
    if (o.has("parentId")) readString(o.get("parentId"), null, 64, null, null, false) else null
)

data class MemberCatalogGroupPage(
    val items: List<MemberCatalogGroup>,
    val nextCursor: String?,
    val total: Long,
)
fun readMemberCatalogGroupPage(o: JSONObject) = MemberCatalogGroupPage(
    readList(o.get("items"), null, 100) { v0 -> readMemberCatalogGroup(v0 as JSONObject) },
    if (o.has("nextCursor")) readString(o.get("nextCursor"), null, 512, null, null, false) else null,
    readLong(o.get("total"), 0L, null)
)

data class MemberSearchPage(
    val items: List<MemberTrack>,
    val nextCursor: String?,
    val truncated: Boolean,
)
fun readMemberSearchPage(o: JSONObject) = MemberSearchPage(
    readList(o.get("items"), null, 100) { v0 -> readMemberTrack(v0 as JSONObject) },
    if (o.has("nextCursor")) readString(o.get("nextCursor"), null, 512, null, null, false) else null,
    o.get("truncated") as Boolean
)

data class MemberSearchRebuild(
    val indexed: Long,
)
fun readMemberSearchRebuild(o: JSONObject) = MemberSearchRebuild(
    readLong(o.get("indexed"), 0L, null)
)

data class PlayEventInput(
    val eventId: String,
    val trackId: String,
    val playedAt: String,
)
fun readPlayEventInput(o: JSONObject) = PlayEventInput(
    readString(o.get("eventId"), 1, 64, null, null, false),
    readString(o.get("trackId"), 64, 64, null, null, false),
    readString(o.get("playedAt"), null, null, null, null, true)
)

data class PlayEventBatchRequest(
    val events: List<PlayEventInput>,
)
fun readPlayEventBatchRequest(o: JSONObject) = PlayEventBatchRequest(
    readList(o.get("events"), 1, 100) { v0 -> readPlayEventInput(v0 as JSONObject) }
)

data class PlayEventBatchResult(
    val accepted: Int,
    val deduplicated: Int,
)
fun readPlayEventBatchResult(o: JSONObject) = PlayEventBatchResult(
    readInt(o.get("accepted"), 0, null),
    readInt(o.get("deduplicated"), 0, null)
)

data class PlayEventRecord(
    val eventId: String,
    val trackId: String,
    val playedAt: String,
    val receivedAt: String,
)
fun readPlayEventRecord(o: JSONObject) = PlayEventRecord(
    readString(o.get("eventId"), 1, 64, null, null, false),
    readString(o.get("trackId"), 64, 64, null, null, false),
    readString(o.get("playedAt"), null, null, null, null, true),
    readString(o.get("receivedAt"), null, null, null, null, true)
)

data class PlayEventPage(
    val items: List<PlayEventRecord>,
    val nextCursor: String?,
    val total: Long,
)
fun readPlayEventPage(o: JSONObject) = PlayEventPage(
    readList(o.get("items"), null, 100) { v0 -> readPlayEventRecord(v0 as JSONObject) },
    if (o.has("nextCursor")) readString(o.get("nextCursor"), 1, 128, null, null, false) else null,
    readLong(o.get("total"), 0L, null)
)

data class AdminTranscodeStatus(
    val enabled: Boolean,
    val configuredMaxJobs: Int,
    val effectiveMaxJobs: Int,
    val activeJobs: Int,
    val waitingRequests: Int,
    val maxWaitingQueue: Int,
    val cacheMaxBytes: Long,
    val cacheUsedBytes: Long,
    val cacheEntryCount: Int,
    val cleanupScope: String,
    val supportedQualities: List<String>,
    val profileVersion: String,
)
fun readAdminTranscodeStatus(o: JSONObject) = AdminTranscodeStatus(
    o.get("enabled") as Boolean,
    readInt(o.get("configuredMaxJobs"), 0, 8),
    readInt(o.get("effectiveMaxJobs"), 0, 8),
    readInt(o.get("activeJobs"), 0, null),
    readInt(o.get("waitingRequests"), 0, null),
    readInt(o.get("maxWaitingQueue"), 0, null),
    readLong(o.get("cacheMaxBytes"), 0L, null),
    readLong(o.get("cacheUsedBytes"), 0L, null),
    readInt(o.get("cacheEntryCount"), 0, null),
    readString(o.get("cleanupScope"), 1, null, null, null, false),
    readList(o.get("supportedQualities"), null, null) { v0 -> readString(v0, null, null, setOf("original", "aac_256", "aac_128", "aac_64"), null, false) },
    readString(o.get("profileVersion"), 1, null, null, null, false)
)

data class AdminDegradedSource(
    val id: String,
    val status: String,
    val latestScanId: String,
)
fun readAdminDegradedSource(o: JSONObject) = AdminDegradedSource(
    readString(o.get("id"), 1, null, null, null, false),
    readString(o.get("status"), null, null, setOf("degraded", "suspected_empty"), null, false),
    readString(o.get("latestScanId"), 1, null, null, null, false)
)

data class AdminOverview(
    val sampledAt: String,
    val totalTracks: Long,
    val activeTracks: Long,
    val delistedTracks: Long,
    val unavailableTracks: Long,
    val missingTracks: Long,
    val sourceCount: Long,
    val degradedSources: List<AdminDegradedSource>,
    val transcode: AdminTranscodeStatus,
)
fun readAdminOverview(o: JSONObject) = AdminOverview(
    readString(o.get("sampledAt"), null, null, null, null, true),
    readLong(o.get("totalTracks"), 0L, null),
    readLong(o.get("activeTracks"), 0L, null),
    readLong(o.get("delistedTracks"), 0L, null),
    readLong(o.get("unavailableTracks"), 0L, null),
    readLong(o.get("missingTracks"), 0L, null),
    readLong(o.get("sourceCount"), 0L, null),
    readList(o.get("degradedSources"), null, null) { v0 -> readAdminDegradedSource(v0 as JSONObject) },
    readAdminTranscodeStatus(o.get("transcode") as JSONObject)
)

data class AdminConfigEntry(
    val key: String,
    val value: String,
    val source: String,
    val locked: Boolean,
    val sensitive: Boolean,
)
fun readAdminConfigEntry(o: JSONObject) = AdminConfigEntry(
    readString(o.get("key"), 1, null, null, null, false),
    o.get("value") as String,
    readString(o.get("source"), null, null, setOf("default", "db", "file", "env"), null, false),
    o.get("locked") as Boolean,
    o.get("sensitive") as Boolean
)

data class AdminDiagnosticError(
    val at: String,
    val requestId: String,
    val route: String,
    val status: Int,
    val code: String,
    val latencyMs: Double,
)
fun readAdminDiagnosticError(o: JSONObject) = AdminDiagnosticError(
    readString(o.get("at"), null, null, null, null, true),
    o.get("requestId") as String,
    o.get("route") as String,
    readInt(o.get("status"), 400, 599),
    o.get("code") as String,
    readDouble(o.get("latencyMs"), 0.0, null)
)

data class AdminDiagnostics(
    val sampledAt: String,
    val config: List<AdminConfigEntry>,
    val degradedSources: List<AdminDegradedSource>,
    val recentErrors: List<AdminDiagnosticError>,
)
fun readAdminDiagnostics(o: JSONObject) = AdminDiagnostics(
    readString(o.get("sampledAt"), null, null, null, null, true),
    readList(o.get("config"), null, null) { v0 -> readAdminConfigEntry(v0 as JSONObject) },
    readList(o.get("degradedSources"), null, null) { v0 -> readAdminDegradedSource(v0 as JSONObject) },
    readList(o.get("recentErrors"), null, null) { v0 -> readAdminDiagnosticError(v0 as JSONObject) }
)

data class AssetTrack(
    val trackId: String,
    val title: String,
    val artist: String,
    val status: String,
)
fun readAssetTrack(o: JSONObject) = AssetTrack(
    readString(o.get("trackId"), 64, 64, null, null, false),
    readString(o.get("title"), null, 65536, null, null, false),
    readString(o.get("artist"), null, 65536, null, null, false),
    readString(o.get("status"), null, null, setOf("active", "unavailable", "delisted", "missing"), null, false)
)

data class FavoritePage(
    val items: List<AssetTrack>,
    val nextCursor: String?,
)
fun readFavoritePage(o: JSONObject) = FavoritePage(
    readList(o.get("items"), null, 100) { v0 -> readAssetTrack(v0 as JSONObject) },
    if (o.has("nextCursor")) readString(o.get("nextCursor"), null, 128, null, null, false) else null
)

data class PlaylistSummary(
    val id: String,
    val title: String,
    val description: String,
    val public: Boolean,
    val version: Long,
    val owned: Boolean,
    val subscribed: Boolean,
    val hasCover: Boolean,
)
fun readPlaylistSummary(o: JSONObject) = PlaylistSummary(
    readString(o.get("id"), 1, 64, null, null, false),
    readString(o.get("title"), 1, 200, null, null, false),
    readString(o.get("description"), null, 2000, null, null, false),
    o.get("public") as Boolean,
    readLong(o.get("version"), 1L, null),
    o.get("owned") as Boolean,
    o.get("subscribed") as Boolean,
    o.get("hasCover") as Boolean
)

data class PlaylistPage(
    val items: List<PlaylistSummary>,
    val nextCursor: String?,
)
fun readPlaylistPage(o: JSONObject) = PlaylistPage(
    readList(o.get("items"), null, 100) { v0 -> readPlaylistSummary(v0 as JSONObject) },
    if (o.has("nextCursor")) readString(o.get("nextCursor"), null, 128, null, null, false) else null
)

data class PlaylistDetail(
    val playlist: PlaylistSummary,
    val tracks: List<AssetTrack>,
)
fun readPlaylistDetail(o: JSONObject) = PlaylistDetail(
    readPlaylistSummary(o.get("playlist") as JSONObject),
    readList(o.get("tracks"), null, 1000) { v0 -> readAssetTrack(v0 as JSONObject) }
)

data class PlaylistCreate(
    val title: String,
    val description: String,
)
fun readPlaylistCreate(o: JSONObject) = PlaylistCreate(
    readString(o.get("title"), 1, 200, null, null, false),
    readString(o.get("description"), null, 2000, null, null, false)
)

data class PlaylistUpdate(
    val version: Long,
    val title: String,
    val description: String,
    val public: Boolean,
    val trackIds: List<String>,
)
fun readPlaylistUpdate(o: JSONObject) = PlaylistUpdate(
    readLong(o.get("version"), 1L, null),
    readString(o.get("title"), 1, 200, null, null, false),
    readString(o.get("description"), null, 2000, null, null, false),
    o.get("public") as Boolean,
    readList(o.get("trackIds"), null, 1000) { v0 -> readString(v0, 64, 64, null, null, false) }
)
