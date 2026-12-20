import app.easymusic.android.catalog.CatalogApiClient
import app.easymusic.android.catalog.CatalogBrowser
import app.easymusic.android.catalog.CatalogGroupKind
import app.easymusic.android.catalog.TrackFilter
import app.easymusic.android.downloads.DownloadCoordinator
import app.easymusic.android.downloads.DownloadDisplayState
import app.easymusic.android.downloads.DownloadEntry
import app.easymusic.android.downloads.DownloadErrorCode
import app.easymusic.android.downloads.DownloadStartResult
import app.easymusic.android.downloads.DownloadStatus
import app.easymusic.android.downloads.resolveDownloadDisplayState
import app.easymusic.android.partition.PartitionStorage
import app.easymusic.android.playback.AudioQuality
import app.easymusic.android.playback.HttpAudioStreamApiClient
import app.easymusic.android.playback.PlaybackTrack
import app.easymusic.android.security.ByteCipher
import app.easymusic.android.security.CredentialStore
import app.easymusic.android.security.LogLevel
import app.easymusic.android.security.LogSink
import app.easymusic.android.security.SanitizedLogger
import app.easymusic.android.server.DetectedServer
import app.easymusic.android.server.ServerAddress
import app.easymusic.android.server.ServerAddressResult
import app.easymusic.android.session.ApiCallResult
import app.easymusic.android.session.LoginOutcome
import app.easymusic.android.session.SavedServerProfile
import app.easymusic.android.session.SessionApiClient
import app.easymusic.android.session.SessionCoordinator
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

private fun syntheticId(number: Int) = number.toString().repeat(64)
private const val CHUNK = 512 * 1024
private val cover = byteArrayOf(0xff.toByte(), 0xd8.toByte(), 0xff.toByte(), 0xd9.toByte())
private val lyrics = CatalogLyrics("合成歌词", "sidecar", listOf(CatalogLyricLine(1500, "合成歌词", null)))
private val log = SanitizedLogger(sink = object : LogSink {
    override fun log(level: LogLevel, tag: String, message: String) = Unit
})
private val cipher = object : ByteCipher {
    override fun encrypt(plaintext: ByteArray) = plaintext.map { (it.toInt() xor 21).toByte() }.toByteArray()
    override fun decrypt(ciphertext: ByteArray) = encrypt(ciphertext)
}

private class DownloadAuth : SessionApiClient {
    override fun login(address: ServerAddress, cleartextConfirmedOrigin: String?, username: String, password: String, deviceName: String) =
        ApiCallResult.Success(AuthSessionResponse(
            AuthUser("user-$username", username, username, "member", "active", null),
            SessionMeta("session-$username", "bearer", deviceName, "2026-12-20T00:00:00Z", "2027-01-20T00:00:00Z", "2027-06-20T00:00:00Z"),
            "fixture-download-token-$username", "fixture-download-refresh-$username", null,
        ))
    override fun refresh(address: ServerAddress, cleartextConfirmedOrigin: String?, refreshToken: String): ApiCallResult<AuthSessionResponse> = error("意外续期")
    override fun me(address: ServerAddress, cleartextConfirmedOrigin: String?, accessToken: String): ApiCallResult<CurrentAuthResponse> = error("意外身份请求")
    override fun listTracks(address: ServerAddress, cleartextConfirmedOrigin: String?, accessToken: String, limit: Int): ApiCallResult<MemberTrackPage> = error("意外曲目请求")
    override fun searchTracks(address: ServerAddress, cleartextConfirmedOrigin: String?, accessToken: String, query: String, limit: Int): ApiCallResult<MemberSearchPage> = error("意外搜索")
    override fun logout(address: ServerAddress, cleartextConfirmedOrigin: String?, accessToken: String) = ApiCallResult.Success(Unit)
    override fun listSessions(address: ServerAddress, cleartextConfirmedOrigin: String?, accessToken: String, limit: Int, cursor: String?): ApiCallResult<SessionPage> = error("意外会话请求")
    override fun revokeSession(address: ServerAddress, cleartextConfirmedOrigin: String?, accessToken: String, sessionId: String): ApiCallResult<Unit> = error("意外撤销")
    override fun changePassword(address: ServerAddress, cleartextConfirmedOrigin: String?, accessToken: String, currentPassword: String, newPassword: String): ApiCallResult<AuthSessionResponse> = error("意外改密")
}

private class DownloadCatalog : CatalogApiClient {
    override fun listTracks(address: ServerAddress, cleartextConfirmedOrigin: String?, accessToken: String, limit: Int, cursor: String?, filter: TrackFilter): ApiCallResult<MemberTrackPage> = error("意外曲目分页")
    override fun searchTracks(address: ServerAddress, cleartextConfirmedOrigin: String?, accessToken: String, query: String, limit: Int, cursor: String?, fuzzy: Boolean): ApiCallResult<MemberSearchPage> = error("意外搜索")
    override fun listGroups(address: ServerAddress, cleartextConfirmedOrigin: String?, accessToken: String, kind: CatalogGroupKind, limit: Int, cursor: String?, parentId: String?): ApiCallResult<MemberCatalogGroupPage> = error("意外分类")
    override fun getTrackDetail(address: ServerAddress, cleartextConfirmedOrigin: String?, accessToken: String, trackId: String) =
        ApiCallResult.Success(MemberTrack(trackId, 1, "active", CatalogMetadata(
            CatalogText("曲目 ${trackId.first()}", "embedded"), CatalogNames(listOf("合成作者"), "embedded"),
            null, null, null, null, null, lyrics, CatalogText(syntheticId(9), "embedded"),
        )))
}

private class DownloadServer : AutoCloseable {
    private val executor = Executors.newCachedThreadPool()
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    val first = ByteArray(CHUNK * 2 + 53) { (it % 251).toByte() }
    val replacement = ByteArray(CHUNK + 7) { ((it * 3 + 31) % 251).toByte() }
    val requests = Collections.synchronizedList(mutableListOf<Pair<Long, String?>>())
    val running = AtomicInteger()
    val peak = AtomicInteger()
    @Volatile var mode = "partial"
    @Volatile var gate = CountDownLatch(0)
    @Volatile var entered = CountDownLatch(0)
    val info: DetectedServer
        get() = DetectedServer(
            (ServerAddress.parse("http://127.0.0.1:${server.address.port}") as ServerAddressResult.Valid).address,
            "v1", "test", true, true, false, "downloads-test",
        )

    init {
        server.executor = executor
        server.createContext("/v1/audio/") { exchange ->
            val current = running.incrementAndGet()
            peak.accumulateAndGet(current, ::maxOf)
            try {
                exchange.use { respond(it) }
            } finally {
                running.decrementAndGet()
            }
        }
        server.createContext("/v1/catalog/covers/") { exchange ->
            exchange.use {
                check(it.requestHeaders.getFirst("Authorization").startsWith("Bearer fixture-download-token-"))
                it.responseHeaders.add("Content-Type", "image/jpeg")
                it.sendResponseHeaders(200, cover.size.toLong())
                it.responseBody.write(cover)
            }
        }
        server.start()
    }

    private fun respond(exchange: HttpExchange) {
        check(exchange.requestHeaders.getFirst("Authorization").startsWith("Bearer fixture-download-token-"))
        val range = checkNotNull(exchange.requestHeaders.getFirst("Range")).removePrefix("bytes=").split('-')
        val offset = range[0].toLong()
        val requestedEnd = range[1].toLong()
        requests.add(offset to exchange.requestHeaders.getFirst("If-Range"))
        val currentMode = mode
        if (currentMode == "blocked" || currentMode == "cancel" && offset > 0) {
            entered.countDown()
            gate.await(5, TimeUnit.SECONDS)
        }
        if (currentMode == "partial" && offset > 0) {
            exchange.sendResponseHeaders(503, -1)
            return
        }
        exchange.responseHeaders.add("Content-Type", "audio/flac")
        exchange.responseHeaders.add("X-Quality", if (currentMode == "quality") "aac_64" else "original")
        exchange.responseHeaders.add("ETag", when (currentMode) {
            "weak" -> "W/\"song-v1\""
            "replace", "changed" -> "\"song-v2\""
            else -> "\"song-v1\""
        })
        if (currentMode == "replace") {
            exchange.sendResponseHeaders(200, replacement.size.toLong())
            exchange.responseBody.write(replacement)
            return
        }
        val end = minOf(requestedEnd, first.lastIndex.toLong())
        val start = if (currentMode == "wrong-range") offset + 1 else offset
        exchange.responseHeaders.add("Content-Range", "bytes $start-$end/${first.size}")
        val count = (end - offset + 1).toInt()
        exchange.sendResponseHeaders(206, if (currentMode == "truncated") 0L else count.toLong())
        exchange.responseBody.write(first, offset.toInt(), if (currentMode == "truncated") count - 1 else count)
    }

    override fun close() {
        gate.countDown()
        server.stop(0)
        executor.shutdownNow()
    }
}

private fun await(message: String, condition: () -> Boolean) {
    val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8)
    while (!condition()) {
        check(System.nanoTime() < deadline) { message }
        Thread.sleep(20)
    }
}

private fun newSession(root: File): SessionCoordinator =
    SessionCoordinator(root, DownloadAuth(), CredentialStore(root, cipher, log), PartitionStorage(root), log, backendIdentity = { _, _ -> true })

private fun scope(session: SessionCoordinator): Pair<Long, SavedServerProfile> =
    session.currentSnapshot().let { it.epoch to checkNotNull(it.activeServer) }

private fun newDownloads(session: SessionCoordinator): DownloadCoordinator = DownloadCoordinator(
    session, HttpAudioStreamApiClient(log), CatalogBrowser(session, DownloadCatalog(), log), log,
)

fun main() {
    val root = Files.createTempDirectory("downloads-check-").toFile()
    try {
        DownloadServer().use { server ->
            var session = newSession(root)
            val alpha = server.info
            check(session.loginAndSaveServer(alpha, alpha.address.cleartextOriginKey, "alpha", "fixture") is LoginOutcome.Success)
            var (epoch, profile) = scope(session)
            var downloads = newDownloads(session)
            try {
                val track = PlaybackTrack(syntheticId(1), "合成测试曲目", "合成作者")
                fun entry(id: String = track.trackId): DownloadEntry? = downloads.entries(epoch, profile).firstOrNull { it.track.trackId == id }
                fun start() = check(downloads.start(epoch, profile, track, AudioQuality.ORIGINAL))
                fun paused() = await("任务未暂停") { entry()?.status == DownloadStatus.PAUSED }
                fun complete() = await("任务未完成") { entry()?.status == DownloadStatus.COMPLETED }

                start(); paused()
                check(entry()?.downloadedBytes == CHUNK.toLong() && entry()?.file == null)
                check(entry()?.errorDetail?.contains("保留") == true)
                check(entry()?.errorCode == DownloadErrorCode.BACKEND_UNAVAILABLE)
                check(!entry()!!.wasCanceled)
                check(downloads.findCompleted(epoch, profile, track.trackId) == null)
                println("PASS 503 后保留已验证片段")

                // 模拟进程重启，继续使用持久化分区的强 ETag 和检查点。
                downloads.close()
                session = newSession(root)
                val restored = scope(session)
                epoch = restored.first
                profile = restored.second
                downloads = newDownloads(session)
                check(entry()?.downloadedBytes == CHUNK.toLong())
                for (mode in listOf("changed", "weak", "wrong-range", "truncated", "quality")) {
                    server.mode = mode
                    start(); paused()
                    check(entry()?.downloadedBytes == CHUNK.toLong() && entry()?.file == null) { "错误响应破坏旧片段 $mode" }
                }
                check(server.requests.all { (offset, validator) -> offset == 0L || validator == "\"song-v1\"" })
                println("PASS 重启后续传拒绝变化 ETag、弱 ETag、错误范围、截断正文和错档")

                server.mode = "replace"
                start(); complete()
                val replaced = checkNotNull(downloads.findCompleted(epoch, profile, track.trackId))
                check(downloads.startWithResult(epoch, profile, track, AudioQuality.ORIGINAL) == DownloadStartResult.ALREADY_COMPLETED)
                check(replaced.file!!.readBytes().contentEquals(server.replacement))
                check(replaced.coverFile!!.readBytes().contentEquals(cover) && replaced.lyrics == lyrics)
                val cache = session.partitionStorage.cacheDir(profile.partitionKey)
                cache.mkdirs(); File(cache, "temp").writeText("cache")
                check(downloads.clearPlaybackCache(epoch, profile))
                check(!cache.exists() && replaced.file!!.isFile)
                check(session.inspectAccountStorage(profile.instanceId, profile.account.userId).downloadFileCount == 1)
                println("PASS 完整 200 原子替换，保存歌词封面，清缓存保留下载")

                val second = PlaybackTrack(syntheticId(2), "第二首", "合成作者")
                server.mode = "cancel"
                server.entered = CountDownLatch(1); server.gate = CountDownLatch(1)
                check(downloads.start(epoch, profile, second, AudioQuality.ORIGINAL))
                check(server.entered.await(5, TimeUnit.SECONDS))
                check(downloads.cancel(epoch, profile, second.trackId))
                check(!downloads.cancel(epoch, profile, second.trackId))
                server.gate.countDown()
                await("取消后片段未恢复") { entry(second.trackId)?.status == DownloadStatus.PAUSED }
                check(entry(second.trackId)?.wasCanceled == true)
                check(entry(second.trackId)?.errorCode == null && entry(second.trackId)?.errorDetail == null)
                check(entry(second.trackId)?.downloadedBytes == CHUNK.toLong())
                server.mode = "resume"
                check(downloads.start(epoch, profile, second, AudioQuality.ORIGINAL))
                await("206 续传未完成") { entry(second.trackId)?.status == DownloadStatus.COMPLETED }
                check(entry(second.trackId)?.wasCanceled == false)
                check(downloads.findCompleted(epoch, profile, second.trackId)!!.file!!.readBytes().contentEquals(server.first))
                println("PASS 取消保留片段，206 续传完整回读")

                server.mode = "blocked"; server.gate = CountDownLatch(1); server.entered = CountDownLatch(2)
                server.peak.set(0)
                val oldEpoch = epoch
                val oldProfile = profile
                for (n in 3..5) check(downloads.start(epoch, profile, PlaybackTrack(syntheticId(n), "曲目$n", "作者"), AudioQuality.ORIGINAL))
                check(server.entered.await(5, TimeUnit.SECONDS))
                check(entry(syntheticId(5))?.status == DownloadStatus.QUEUED && server.peak.get() == 2)
                check(downloads.startWithResult(epoch, profile, PlaybackTrack(syntheticId(5), "曲目5", "作者"), AudioQuality.ORIGINAL) == DownloadStartResult.ALREADY_ACTIVE)
                check(downloads.cancel(epoch, profile, syntheticId(5)))
                check(entry(syntheticId(5))?.wasCanceled == true)
                check(entry(syntheticId(3))?.status == DownloadStatus.DOWNLOADING)
                check(entry(syntheticId(4))?.status == DownloadStatus.DOWNLOADING)
                val beta = alpha.copy(instanceId = "downloads-other")
                check(session.loginAndSaveServer(beta, beta.address.cleartextOriginKey, "beta", "fixture") is LoginOutcome.Success)
                val next = scope(session)
                server.gate.countDown()
                check(downloads.entries(oldEpoch, oldProfile).isEmpty())
                check(downloads.findCompleted(next.first, next.second, track.trackId) == null)
                check(!downloads.remove(oldEpoch, oldProfile, track.trackId))
                check(downloads.startWithResult(oldEpoch, oldProfile, track, AudioQuality.ORIGINAL) == DownloadStartResult.INVALID_OR_STALE)
                check(session.switchServer(oldProfile.instanceId).activeServer?.partitionKey == oldProfile.partitionKey)
                val back = scope(session); epoch = back.first; profile = back.second
                check(downloads.findCompleted(epoch, profile, track.trackId)?.file?.isFile == true)
                check(entry(syntheticId(5))?.wasCanceled == true)
                check(entry(syntheticId(3))?.downloadedBytes == 0L && entry(syntheticId(4))?.downloadedBytes == 0L)
                check(downloads.remove(epoch, profile, track.trackId))
                check(downloads.findCompleted(epoch, profile, track.trackId) == null && !replaced.file!!.exists())

                // 退出登录应清理当前分区的瞬时取消/失败标记（切换后台时保留）。
                check(session.logoutServer(profile.instanceId).remoteRevoked)
                check(session.loginAndSaveServer(alpha, alpha.address.cleartextOriginKey, "alpha", "fixture") is LoginOutcome.Success)
                val relog = scope(session); epoch = relog.first; profile = relog.second
                check(entry(syntheticId(5))?.wasCanceled == false)
                check(entry(syntheticId(5))?.errorCode == null)
                println("PASS 两路并发上限、切换隔离迟到请求、退出清理瞬时状态和选中曲目删除")

                // 纯领域展示状态推导检查（覆盖全部 7 种状态与离线回退）。
                val sample = PlaybackTrack(syntheticId(6), "状态曲目", "作者")
                check(resolveDownloadDisplayState(DownloadEntry(sample, AudioQuality.ORIGINAL, DownloadStatus.COMPLETED), false) == DownloadDisplayState.COMPLETED)
                check(resolveDownloadDisplayState(DownloadEntry(sample, AudioQuality.ORIGINAL, DownloadStatus.QUEUED), true) == DownloadDisplayState.QUEUED)
                check(resolveDownloadDisplayState(DownloadEntry(sample, AudioQuality.ORIGINAL, DownloadStatus.QUEUED), false) == DownloadDisplayState.WAITING_FOR_NETWORK)
                check(resolveDownloadDisplayState(DownloadEntry(sample, AudioQuality.ORIGINAL, DownloadStatus.DOWNLOADING), true) == DownloadDisplayState.DOWNLOADING)
                check(resolveDownloadDisplayState(DownloadEntry(sample, AudioQuality.ORIGINAL, DownloadStatus.PAUSED), true) == DownloadDisplayState.PAUSED)
                check(resolveDownloadDisplayState(DownloadEntry(sample, AudioQuality.ORIGINAL, DownloadStatus.PAUSED, wasCanceled = true), true) == DownloadDisplayState.CANCELED)
                check(resolveDownloadDisplayState(DownloadEntry(sample, AudioQuality.ORIGINAL, DownloadStatus.PAUSED, errorCode = DownloadErrorCode.BACKEND_UNAVAILABLE), true) == DownloadDisplayState.FAILED)
                check(resolveDownloadDisplayState(DownloadEntry(sample, AudioQuality.ORIGINAL, DownloadStatus.PAUSED, errorCode = DownloadErrorCode.BACKEND_UNAVAILABLE), false) == DownloadDisplayState.WAITING_FOR_NETWORK)
                println("PASS 下载展示状态推导覆盖全部 7 种状态及离线场景")
            } finally {
                downloads.close()
            }
        }
    } finally {
        root.deleteRecursively()
    }
    println("DownloadCheck PASSED")
}
