import app.easymusic.android.catalog.CatalogBrowser
import app.easymusic.android.catalog.HttpCatalogApiClient
import app.easymusic.android.downloads.DownloadCoordinator
import app.easymusic.android.downloads.DownloadRecord
import app.easymusic.android.downloads.DownloadStorage
import app.easymusic.android.partition.PartitionStorage
import app.easymusic.android.partition.PendingPlayEvent
import app.easymusic.android.partition.PlayEventStatus
import app.easymusic.android.playback.AudioDownloadVersion
import app.easymusic.android.playback.AudioPlayerEngine
import app.easymusic.android.playback.AudioQuality
import app.easymusic.android.playback.AudioStreamApiClient
import app.easymusic.android.playback.AudioStreamMeta
import app.easymusic.android.playback.HttpAudioStreamApiClient
import app.easymusic.android.playback.PlayableAudioSource
import app.easymusic.android.playback.PlaybackController
import app.easymusic.android.playback.PlaybackFailure
import app.easymusic.android.playback.PlaybackStatus
import app.easymusic.android.playback.PlaybackTrack
import app.easymusic.android.playback.QualityPreferenceStore
import app.easymusic.android.reconnect.ReconnectCoordinator
import app.easymusic.android.reconnect.ReconnectResult
import app.easymusic.android.playhistory.PlayEventApiClient
import app.easymusic.android.playhistory.HttpPlayEventApiClient
import app.easymusic.android.playhistory.PlayEventCoordinator
import app.easymusic.android.playhistory.PlayEventSubmission
import app.easymusic.android.security.ByteCipher
import app.easymusic.android.security.CredentialStore
import app.easymusic.android.security.LogLevel
import app.easymusic.android.security.LogSink
import app.easymusic.android.security.SanitizedLogger
import app.easymusic.android.server.DetectedServer
import app.easymusic.android.server.ServerAddress
import app.easymusic.android.server.ServerAddressResult
import app.easymusic.android.server.ServerProbeResult
import app.easymusic.android.server.ServerProber
import app.easymusic.android.session.ActiveSessionSnapshot
import app.easymusic.android.session.ApiCallResult
import app.easymusic.android.session.ApiError
import app.easymusic.android.session.HttpSessionApiClient
import app.easymusic.android.session.LoginOutcome
import app.easymusic.android.session.SessionApiClient
import app.easymusic.android.session.SessionCoordinator
import app.easymusic.android.session.SessionHealth
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicBoolean

private val log = SanitizedLogger(sink = object : LogSink {
    override fun log(level: LogLevel, tag: String, message: String) = Unit
})
private val cipher = object : ByteCipher {
    override fun encrypt(plaintext: ByteArray) = plaintext.map { (it.toInt() xor 37).toByte() }.toByteArray()
    override fun decrypt(ciphertext: ByteArray) = encrypt(ciphertext)
}
private val target = PlaybackTrack("1".repeat(64), "下架测试", "合成")
private val keep = PlaybackTrack("2".repeat(64), "仍可用", "合成")
private val cacheOnly = "3".repeat(64)
private val payload = byteArrayOf(1, 2, 3)

private class ReconnectAuth : SessionApiClient by HttpSessionApiClient(log) {
    val meCalls = AtomicInteger()
    @Volatile var meError: ApiError? = null
    @Volatile var otherUser = false

    private fun user(username: String) = AuthUser("user-$username", username, username, "member", "active", null)
    private fun session(username: String) = SessionMeta(
        "session-$username", "bearer", "合成终端", "2026-12-20T00:00:00Z", "2027-01-20T00:00:00Z",
        "2027-06-20T00:00:00Z",
    )
    override fun login(address: ServerAddress, cleartextConfirmedOrigin: String?, username: String, password: String, deviceName: String) =
        ApiCallResult.Success(AuthSessionResponse(user(username), session(username), "fixture_access_$username",
            "fixture_refresh_$username", null))

    override fun me(address: ServerAddress, cleartextConfirmedOrigin: String?, accessToken: String): ApiCallResult<CurrentAuthResponse> {
        meCalls.incrementAndGet()
        meError?.let { return ApiCallResult.Failure(it) }
        val username = accessToken.removePrefix("fixture_access_")
        return ApiCallResult.Success(CurrentAuthResponse(user(if (otherUser) "unrelated" else username), session(username)))
    }

    override fun refresh(address: ServerAddress, cleartextConfirmedOrigin: String?, refreshToken: String): ApiCallResult<AuthSessionResponse> =
        ApiCallResult.Failure(ApiError.Unauthorized("invalid_refresh", "本次测试要求重新登录"))
}

private class ReconnectStream : AudioStreamApiClient by HttpAudioStreamApiClient(log) {
    val called = AtomicInteger()
    @Volatile var targetError: ApiError? = null
    @Volatile var gate: CountDownLatch? = null
    @Volatile var entered: CountDownLatch? = null

    override fun probeAudio(address: ServerAddress, cleartextConfirmedOrigin: String?, accessToken: String, trackId: String,
        quality: AudioQuality): ApiCallResult<AudioStreamMeta> {
        check(quality == AudioQuality.ORIGINAL)
        called.incrementAndGet()
        if (trackId == target.trackId) {
            entered?.countDown()
            gate?.let { check(it.await(5, TimeUnit.SECONDS)) }
            targetError?.let { return ApiCallResult.Failure(it) }
        }
        if (trackId == cacheOnly) return ApiCallResult.Failure(ApiError.HttpFailure(410, "track_delisted", "已下架"))
        return ApiCallResult.Success(AudioStreamMeta(quality, "audio/flac", 3, "\"original\"", true))
    }
}

private class ReconnectAudioEngine : AudioPlayerEngine {
    var playing = false
    var stopCount = 0
    override fun prepareAndPlay(source: PlayableAudioSource, onPrepared: (Long) -> Unit, onProgress: (Long, Long) -> Unit,
        onCompleted: () -> Unit, onError: (PlaybackFailure) -> Unit) {
        playing = source.playWhenReady
        onPrepared(20_000L)
    }
    override fun pause() { playing = false }
    override fun resume() { playing = true }
    override fun seekTo(positionMs: Long) = Unit
    override fun stop() { stopCount++; playing = false }
    override fun release() = Unit
}

private class ReconnectFixture : AutoCloseable {
    private val root = Files.createTempDirectory("em-reconnect").toFile()
    val auth = ReconnectAuth()
    val stream = ReconnectStream()
    val storage = PartitionStorage(root)
    val session = SessionCoordinator(root, auth, CredentialStore(root, cipher, log), storage, log)
    val engine = ReconnectAudioEngine()
    val player = PlaybackController(session, stream, QualityPreferenceStore(root, log), engine, log)
    val downloads = DownloadCoordinator(session, HttpAudioStreamApiClient(log),
        CatalogBrowser(session, HttpCatalogApiClient(log), log), log)
    private val downloadStorage = DownloadStorage(storage)
    val serverA = server("alpha.example", "reconnect-alpha")
    val serverB = server("beta.example", "reconnect-beta")
    @Volatile var probedInstanceId: String? = serverA.instanceId
    val prober = object : ServerProber {
        override fun probe(address: ServerAddress) = ServerProbeResult.Compatible(serverA.copy(address = address, instanceId = probedInstanceId))
    }
    val reconnect = ReconnectCoordinator(session, prober, stream, downloads, player, log)

    private fun server(host: String, instance: String): DetectedServer {
        val address = (ServerAddress.parse("https://$host") as ServerAddressResult.Valid).address
        return DetectedServer(address, "v1", "test", true, false, false, instance)
    }

    fun login(server: DetectedServer, name: String): ActiveSessionSnapshot =
        (session.loginAndSaveServer(server, null, name, "synthetic") as LoginOutcome.Success).snapshot

    fun seed(snapshot: ActiveSessionSnapshot, track: PlaybackTrack) {
        val key = checkNotNull(snapshot.activeServer).partitionKey
        val path = downloadStorage.directory(key, track.trackId)
        val audioFile = downloadStorage.newAudioFile(path)
        check(path.mkdirs())
        audioFile.writeBytes(payload)
        downloadStorage.write(path, DownloadRecord(track, AudioQuality.ORIGINAL,
            AudioDownloadVersion(AudioQuality.ORIGINAL, "audio/flac", payload.size.toLong(), "\"original\""),
            payload.size.toLong(), audioFile.name))
        storage.writeCachePayload(key, track.trackId, payload)
        storage.writeDownloadPayload(key, track.trackId, payload)
        seedStream(snapshot, track.trackId)
    }

    fun seedStream(snapshot: ActiveSessionSnapshot, trackId: String) {
        val streamDir = storage.streamCacheDir(checkNotNull(snapshot.activeServer).partitionKey, trackId)
        check(streamDir.mkdirs())
        File(streamDir, "fixture.tmp").writeBytes(payload)
    }

    fun check(snapshot: ActiveSessionSnapshot): ReconnectResult {
        val outcome = LinkedBlockingQueue<ReconnectResult>()
        reconnect.requestCheck(snapshot.epoch, checkNotNull(snapshot.activeServer), outcome::add)
        return checkNotNull(outcome.poll(8, TimeUnit.SECONDS)) { "重连检查未完成" }
    }

    fun assertBytes(snapshot: ActiveSessionSnapshot, track: PlaybackTrack, present: Boolean) {
        val key = checkNotNull(snapshot.activeServer).partitionKey
        check((downloadStorage.read(key, track.trackId)?.complete == true) == present)
        check((storage.readCachePayload(key, track.trackId)?.contentEquals(payload) == true) == present)
        check((storage.readDownloadPayload(key, track.trackId)?.contentEquals(payload) == true) == present)
        check(storage.streamCacheDir(key, track.trackId).exists() == present)
    }

    override fun close() {
        stream.gate?.countDown()
        reconnect.close()
        downloads.close()
        player.release()
        root.deleteRecursively()
    }
}

fun main() {
    ReconnectFixture().use { fixture ->
        val other = fixture.login(fixture.serverB, "bob")
        fixture.seed(other, target)
        val active = fixture.login(fixture.serverA, "alice")
        fixture.seed(active, target)
        fixture.seed(active, keep)
        fixture.seedStream(active, cacheOnly)
        val profile = checkNotNull(active.activeServer)
        fixture.player.playTrack(active.epoch, profile, target, listOf(target, target, keep))
        check(fixture.engine.playing && fixture.engine.stopCount > 0)

        val previousCalls = fixture.stream.called.get()
        val wrongAddress = profile.copy(address = fixture.serverB.address)
        check(!fixture.check(active.copy(activeServer = wrongAddress)).identityVerified)
        fixture.probedInstanceId = fixture.serverB.instanceId
        check(!fixture.check(active).identityVerified)
        check(fixture.stream.called.get() == previousCalls && fixture.auth.meCalls.get() == 0)
        fixture.probedInstanceId = fixture.serverA.instanceId
        fixture.auth.otherUser = true
        check(!fixture.check(active).identityVerified)
        check(fixture.stream.called.get() == previousCalls)
        fixture.auth.otherUser = false

        for (error in listOf(ApiError.Unreachable("暂不可达"),
            ApiError.HttpFailure(404, "unknown_track", "未知"),
            ApiError.HttpFailure(503, "audio_unavailable", "来源失联"),
            ApiError.HttpFailure(410, "track_missing", "未确认下架"),
            ApiError.HttpFailure(404, "track_delisted", "状态码不匹配"))) {
            fixture.stream.targetError = error
            check(target.trackId !in fixture.check(active).removedTrackIds)
            fixture.assertBytes(active, target, true)
        }
        fixture.stream.targetError = ApiError.HttpFailure(410, "track_delisted", "已下架")
        val confirmed = fixture.check(active)
        check(confirmed.identityVerified && !confirmed.cleanupIncomplete && target.trackId in confirmed.removedTrackIds)
        fixture.assertBytes(active, target, false)
        fixture.assertBytes(active, keep, true)
        fixture.assertBytes(other, target, true)
        val remaining = fixture.session.currentSnapshot().queue
        check(remaining.items.map { it.trackId } == listOf(keep.trackId))
        check(fixture.player.currentState().status == PlaybackStatus.PAUSED && !fixture.engine.playing)
        check(!fixture.storage.streamCacheDir(profile.partitionKey, cacheOnly).exists())
        println("PASS 实例与成员核对，只有 410 明确下架才清理，停止当前曲目并移除重复队列项")
    }

    for ((code, expectedHealth) in listOf("unknown_401" to SessionHealth.REAUTH_REQUIRED, "session_revoked" to SessionHealth.LOCKED)) {
        ReconnectFixture().use { fixture ->
            val active = fixture.login(fixture.serverA, "alice")
            fixture.seed(active, target)
            fixture.auth.meError = ApiError.Unauthorized(code, "拒绝")
            check(!fixture.check(active).identityVerified)
            check(fixture.session.currentSnapshot().activeServer?.health == expectedHealth)
            check(fixture.stream.called.get() == 0)
            fixture.assertBytes(active, target, true)
            check((fixture.downloads.findCompleted(fixture.session.currentEpoch(), checkNotNull(active.activeServer), target.trackId) != null) ==
                expectedHealth.allowsOfflineDataAccess)
        }
    }
    println("PASS 未知 401 保留本地可读，明确撤销锁定本地数据")

    ReconnectFixture().use { fixture ->
        val other = fixture.login(fixture.serverB, "bob")
        fixture.seed(other, target)
        val active = fixture.login(fixture.serverA, "alice")
        fixture.seed(active, target)
        fixture.stream.targetError = ApiError.HttpFailure(410, "track_delisted", "已下架")
        val entered = CountDownLatch(1)
        val gate = CountDownLatch(1)
        fixture.stream.entered = entered
        fixture.stream.gate = gate
        val outcome = LinkedBlockingQueue<ReconnectResult>()
        fixture.reconnect.requestCheck(active.epoch, checkNotNull(active.activeServer), outcome::add)
        check(entered.await(5, TimeUnit.SECONDS))
        fixture.session.switchServer(checkNotNull(fixture.serverB.instanceId))
        gate.countDown()
        check(checkNotNull(outcome.poll(8, TimeUnit.SECONDS)).removedTrackIds.isEmpty())
        fixture.assertBytes(active, target, true)
        fixture.assertBytes(other, target, true)
    }
    println("PASS 切换后台期间迟到的 410 不清理任一账号")

    ReconnectFixture().use { fixture ->
        val active = fixture.login(fixture.serverA, "alice")
        val profile = checkNotNull(active.activeServer)
        val verified = AtomicBoolean(false)
        val sent = CountDownLatch(1)
        val submitted = AtomicInteger()
        val transport = object : PlayEventApiClient by HttpPlayEventApiClient() {
            override fun submit(address: ServerAddress, confirmedOrigin: String?, token: String, events: List<PlayEventInput>): ApiCallResult<PlayEventSubmission> {
                submitted.incrementAndGet()
                sent.countDown()
                return ApiCallResult.Success(PlayEventSubmission.Received(PlayEventBatchResult(events.size, 0)))
            }
        }
        PlayEventCoordinator(fixture.session, fixture.prober, transport, log, syncAllowed = { _, _ -> verified.get() }).use { events ->
            val event = PendingPlayEvent("gated-event", target.trackId, "2026-12-20T00:00:00Z", 30_000L)
            check(events.record(active.epoch, profile, event))
            check(!events.requestSync(active.epoch, profile))
            check(submitted.get() == 0 && fixture.auth.meCalls.get() == 0)
            check(events.entries(active.epoch, profile).single().status == PlayEventStatus.PENDING)
            check(fixture.check(active).identityVerified)
            verified.set(true)
            check(events.requestSync(active.epoch, profile))
            check(sent.await(5, TimeUnit.SECONDS))
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while (events.isSyncing(active.epoch, profile) && System.nanoTime() < deadline) Thread.sleep(10)
            check(events.entries(active.epoch, profile).single().status == PlayEventStatus.CONFIRMED)
            check(submitted.get() == 1)
        }
    }
    println("PASS 自动与手动补报均等待重连身份核对后才发送")
}
