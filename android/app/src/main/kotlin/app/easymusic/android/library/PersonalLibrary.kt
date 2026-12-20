package app.easymusic.android.library

import FavoritePage
import PlaylistDetail
import PlaylistPage
import PlaylistUpdate
import app.easymusic.android.security.SimpleJson
import app.easymusic.android.session.ApiCallResult
import app.easymusic.android.session.ApiError
import app.easymusic.android.session.SavedServerProfile
import app.easymusic.android.session.SessionCoordinator
import org.json.JSONObject
import readFavoritePage
import readPlaylistDetail
import readPlaylistPage
import readProblem
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/** 个人资产使用当前活跃账号的受保护请求和正式契约。 */
class PersonalLibrary(private val coordinator: SessionCoordinator) {
    fun favorites(epoch: Long, profile: SavedServerProfile, cursor: String?) =
        json<FavoritePage>(epoch, profile, "GET", "/favorites" + pageQuery(cursor), decode = ::readFavoritePage)

    fun setFavorite(epoch: Long, profile: SavedServerProfile, trackId: String, favorite: Boolean) =
        empty(epoch, profile, if (favorite) "PUT" else "DELETE", "/favorites/${id(trackId)}")

    fun playlists(epoch: Long, profile: SavedServerProfile, public: Boolean, cursor: String?) =
        json<PlaylistPage>(epoch, profile, "GET", (if (public) "/public-playlists" else "/playlists") + pageQuery(cursor), decode = ::readPlaylistPage)

    fun playlist(epoch: Long, profile: SavedServerProfile, playlistId: String) =
        json(epoch, profile, "GET", playlistPath(playlistId), decode = ::readPlaylistDetail)

    fun create(epoch: Long, profile: SavedServerProfile, title: String, description: String) =
        json(epoch, profile, "POST", "/playlists", mapOf("title" to title, "description" to description), 201, ::readPlaylistDetail)

    fun update(epoch: Long, profile: SavedServerProfile, playlistId: String, draft: PlaylistUpdate) =
        json(epoch, profile, "PUT", playlistPath(playlistId), mapOf(
            "version" to draft.version, "title" to draft.title, "description" to draft.description,
            "public" to draft.public, "trackIds" to draft.trackIds,
        ), decode = ::readPlaylistDetail)

    fun delete(epoch: Long, profile: SavedServerProfile, playlistId: String, version: Long) =
        empty(epoch, profile, "DELETE", playlistPath(playlistId) + "?version=$version")

    fun subscribe(epoch: Long, profile: SavedServerProfile, playlistId: String, subscribe: Boolean) =
        empty(epoch, profile, if (subscribe) "PUT" else "DELETE", playlistPath(playlistId) + "/subscription")

    fun copy(epoch: Long, profile: SavedServerProfile, playlistId: String) =
        json(epoch, profile, "POST", playlistPath(playlistId) + "/copy", expected = 201, decode = ::readPlaylistDetail)

    fun cover(epoch: Long, profile: SavedServerProfile, playlistId: String) =
        request(epoch, profile, "GET", playlistPath(playlistId) + "/cover", expected = 200, limit = MAX_COVER_BYTES) { it }

    fun setCover(epoch: Long, profile: SavedServerProfile, playlistId: String, version: Long, mime: String, bytes: ByteArray) =
        request(epoch, profile, "PUT", playlistPath(playlistId) + "/cover?version=$version", bytes, mime, 200, MAX_JSON_BYTES) {
            readPlaylistDetail(JSONObject(it.toString(Charsets.UTF_8)))
        }

    fun removeCover(epoch: Long, profile: SavedServerProfile, playlistId: String, version: Long) =
        json(epoch, profile, "DELETE", playlistPath(playlistId) + "/cover?version=$version", decode = ::readPlaylistDetail)

    private fun playlistPath(id: String) = "/playlists/${id(id)}"

    private fun id(value: String): String = URLEncoder.encode(value, Charsets.UTF_8.name()).replace("+", "%20")

    private fun pageQuery(cursor: String?): String = "?limit=50" +
        (cursor?.let { "&cursor=${URLEncoder.encode(it, Charsets.UTF_8.name())}" } ?: "")

    private fun <T> json(
        epoch: Long, profile: SavedServerProfile, method: String, path: String,
        data: Map<String, Any>? = null, expected: Int = 200, decode: (JSONObject) -> T,
    ) = request(epoch, profile, method, path, data?.let { SimpleJson.encode(it).toByteArray(Charsets.UTF_8) },
        "application/json", expected, MAX_JSON_BYTES,
    ) { decode(JSONObject(it.toString(Charsets.UTF_8))) }

    private fun empty(epoch: Long, profile: SavedServerProfile, method: String, path: String) =
        request(epoch, profile, method, path, if (method == "PUT") byteArrayOf() else null,
            "application/json", expected = 204, limit = 0) { Unit }

    private fun <T> request(
        epoch: Long,
        profile: SavedServerProfile,
        method: String,
        path: String,
        body: ByteArray? = null,
        mime: String = "application/json",
        expected: Int,
        limit: Int,
        decode: (ByteArray) -> T,
    ) = coordinator.executeProtected(epoch, profile) { token ->
        val address = profile.address
        if (address.isCleartext && profile.cleartextConfirmedOrigin != address.cleartextOriginKey) {
            return@executeProtected ApiCallResult.Failure(ApiError.TransportBlocked("请先确认当前地址的明文连接"))
        }
        var connection: HttpURLConnection? = null
        try {
            connection = (URL("${address.displayUrl}/v1/library$path").openConnection() as HttpURLConnection).apply {
                requestMethod = method
                instanceFollowRedirects = false
                connectTimeout = 8_000
                readTimeout = 15_000
                useCaches = false
                setRequestProperty("Authorization", "Bearer $token")
                if (method != "GET") setRequestProperty("Content-Type", mime)
                if (body != null) {
                    doOutput = true
                    setFixedLengthStreamingMode(body.size)
                }
            }
            if (body != null) connection.outputStream.use { it.write(body) }
            val status = connection.responseCode
            val requestId = connection.getHeaderField("X-Request-Id")
            if (status == expected) {
                val bytes = if (limit == 0) byteArrayOf() else connection.inputStream.use { readBounded(it, limit) }
                ApiCallResult.Success(decode(bytes), requestId)
            } else {
                val problem = runCatching {
                    connection.errorStream?.use { readProblem(JSONObject(readBounded(it, 16384).toString(Charsets.UTF_8))) }
                }.getOrNull()?.takeIf { it.status == status }
                val code = problem?.code ?: "asset_request_failed"
                val detail = "个人资产操作未完成（$status）"
                ApiCallResult.Failure(if (status == 401) ApiError.Unauthorized(code, detail, requestId)
                    else ApiError.HttpFailure(status, code, detail, requestId))
            }
        } catch (_: Exception) {
            ApiCallResult.Failure(ApiError.Unreachable("暂时无法读取个人资产，请重试"))
        } finally {
            connection?.disconnect()
        }
    }

    companion object {
        const val MAX_COVER_BYTES = 4 * 1024 * 1024
        private const val MAX_JSON_BYTES = 16 * 1024 * 1024

        fun readBounded(input: java.io.InputStream, limit: Int): ByteArray {
            val content = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) {
                val size = input.read(buffer)
                if (size < 0) break
                require(size <= limit - content.size())
                content.write(buffer, 0, size)
            }
            return content.toByteArray()
        }
    }
}
