import app.easymusic.android.partition.PartitionStorage
import app.easymusic.android.partition.QueueRepeatMode
import app.easymusic.android.partition.QueueSnapshot
import app.easymusic.android.playback.AndroidMediaPlayerEngine
import app.easymusic.android.playback.AudioPlayerEngine
import app.easymusic.android.playback.AudioQuality
import app.easymusic.android.playback.AudioRangeChunk
import app.easymusic.android.playback.AudioStreamApiClient
import app.easymusic.android.playback.AudioStreamMeta
import app.easymusic.android.playback.HttpAudioStreamApiClient
import app.easymusic.android.playback.LocalAudio
import app.easymusic.android.playback.NetworkRoute
import app.easymusic.android.playback.PlayableAudioSource
import app.easymusic.android.playback.PlaybackController
import app.easymusic.android.playback.PlaybackFailure
import app.easymusic.android.playback.PlaybackState
import app.easymusic.android.playback.PlaybackStatus
import app.easymusic.android.playback.PlaybackTrack
import app.easymusic.android.playback.QualityPreferenceStore
import app.easymusic.android.playback.QualityPreferences
import app.easymusic.android.security.ByteCipher
import app.easymusic.android.security.CredentialStore
import app.easymusic.android.security.LogLevel
import app.easymusic.android.security.LogSink
import app.easymusic.android.security.SanitizedLogger
import app.easymusic.android.server.DetectedServer
import app.easymusic.android.server.ServerAddress
import app.easymusic.android.server.ServerAddressResult
import app.easymusic.android.session.ApiCallResult
import app.easymusic.android.session.ApiError
import app.easymusic.android.session.LoginOutcome
import app.easymusic.android.session.SessionApiClient
import app.easymusic.android.session.SessionCoordinator
import app.easymusic.android.session.SessionStopReason
import com.sun.net.httpserver.HttpServer
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

private class PlaybackTestCipher : ByteCipher {
    override fun encrypt(plaintext: ByteArray): ByteArray =
        ByteArray(plaintext.size) { i -> (plaintext[i].toInt() xor 0x4D).toByte() }

    override fun decrypt(ciphertext: ByteArray): ByteArray =
        ByteArray(ciphertext.size) { i -> (ciphertext[i].toInt() xor 0x4D).toByte() }
}

private class PlaybackLogSink : LogSink {
    val lines = java.util.Collections.synchronizedList(ArrayList<String>())
    override fun log(level: LogLevel, tag: String, message: String) {
        lines.add("[$level/$tag] $message")
    }
}

private fun pbAddr(raw: String): ServerAddress =
    (ServerAddress.parse(raw) as ServerAddressResult.Valid).address

private fun pbServer(url: String, instanceId: String, transcode: Boolean): DetectedServer = DetectedServer(
    address = pbAddr(url),
    apiVersion = "v1",
    serverVersion = "0.1.0-test",
    audio = true,
    transcode = transcode,
    relay = false,
    instanceId = instanceId,
)

private class PlaybackAuthClient : SessionApiClient {
    override fun login(
        address: ServerAddress,
        cleartextConfirmedOrigin: String?,
        username: String,
        password: String,
        deviceName: String,
    ): ApiCallResult<AuthSessionResponse> {
        val uid = if (address.host.contains("alpha")) "u_a_$username" else "u_b_$username"
        return ApiCallResult.Success(
            AuthSessionResponse(
                user = AuthUser(uid, username, username, "member", "active", null),
                session = SessionMeta("sess_$uid", "bearer", deviceName, "2026-12-20T00:00:00Z", "2027-01-20T00:00:00Z", "2027-06-20T00:00:00Z"),
                accessToken = "pb_access_${uid}_1234567890",
                refreshToken = "pb_refresh_${uid}_1234567890",
                csrfToken = null,
            )
        )
    }

    override fun refresh(address: ServerAddress, cleartextConfirmedOrigin: String?, refreshToken: String): ApiCallResult<AuthSessionResponse> =
        ApiCallResult.Failure(ApiError.Unauthorized("invalid_refresh", "unused"))

    override fun me(address: ServerAddress, cleartextConfirmedOrigin: String?, accessToken: String): ApiCallResult<CurrentAuthResponse> =
        ApiCallResult.Failure(ApiError.HttpFailure(501, "unused", "unused"))

    override fun listTracks(address: ServerAddress, cleartextConfirmedOrigin: String?, accessToken: String, limit: Int): ApiCallResult<MemberTrackPage> =
        ApiCallResult.Success(MemberTrackPage(emptyList(), null, 0L))

    override fun searchTracks(address: ServerAddress, cleartextConfirmedOrigin: String?, accessToken: String, query: String, limit: Int): ApiCallResult<MemberSearchPage> =
        ApiCallResult.Success(MemberSearchPage(emptyList(), null, false))

    override fun logout(address: ServerAddress, cleartextConfirmedOrigin: String?, accessToken: String): ApiCallResult<Unit> =
        ApiCallResult.Success(Unit)

    override fun listSessions(address: ServerAddress, cleartextConfirmedOrigin: String?, accessToken: String, limit: Int, cursor: String?): ApiCallResult<SessionPage> =
        ApiCallResult.Success(SessionPage(emptyList(), null))

    override fun revokeSession(address: ServerAddress, cleartextConfirmedOrigin: String?, accessToken: String, sessionId: String): ApiCallResult<Unit> =
        ApiCallResult.Success(Unit)

    override fun changePassword(address: ServerAddress, cleartextConfirmedOrigin: String?, accessToken: String, currentPassword: String, newPassword: String): ApiCallResult<AuthSessionResponse> =
        ApiCallResult.Failure(ApiError.HttpFailure(501, "unused", "unused"))
}

private class FakeAudioStreamClient : AudioStreamApiClient {
    val probeCalls = AtomicInteger(0)
    var transcodeEnabledForAlpha = true
    var passthroughTrackId: String? = null
    var passthroughMime = "audio/mp4"
    var slowProbeTrackId: String? = null
    var slowProbeEntered: CountDownLatch? = null
    var slowProbeGate: CountDownLatch? = null
    var unreachable = false

    override fun probeAudio(
        address: ServerAddress,
        cleartextConfirmedOrigin: String?,
        accessToken: String,
        trackId: String,
        quality: AudioQuality,
    ): ApiCallResult<AudioStreamMeta> {
        probeCalls.incrementAndGet()
        if (unreachable) return ApiCallResult.Failure(ApiError.Unreachable("后台无法连接"))
        if (trackId == slowProbeTrackId) {
            slowProbeEntered?.countDown()
            slowProbeGate?.await(5, TimeUnit.SECONDS)
        }
        if (trackId == passthroughTrackId && quality != AudioQuality.ORIGINAL) {
            // 兼容 AAC 直传：请求 aac_128，服务端实际返回 X-Quality: original（零编码直传且不超预算）
            return ApiCallResult.Success(
                AudioStreamMeta(
                    actualQuality = AudioQuality.ORIGINAL,
                    contentType = passthroughMime,
                    contentLength = 1_200_000L,
                    etag = "\"etag_passthrough\"",
                    acceptsRanges = true,
                    requestId = "req-pt",
                )
            )
        }
        val canTranscode = if (address.host.contains("alpha")) transcodeEnabledForAlpha else false
        if (quality != AudioQuality.ORIGINAL && !canTranscode) {
            return ApiCallResult.Failure(
                ApiError.HttpFailure(409, "transcode_disabled", "转码已关闭，请选择原音", "req-409")
            )
        }
        val (mime, size) = when (quality) {
            AudioQuality.ORIGINAL -> "audio/flac" to 18_500_000L
            AudioQuality.AAC_256 -> "audio/mp4" to 4_200_000L
            AudioQuality.AAC_128 -> "audio/mp4" to 2_100_000L
            AudioQuality.AAC_64 -> "audio/mp4" to 1_050_000L
        }
        return ApiCallResult.Success(
            AudioStreamMeta(
                actualQuality = quality,
                contentType = mime,
                contentLength = size,
                etag = "\"etag_${trackId}_${quality.wireValue}\"",
                acceptsRanges = true,
                requestId = "req-ok",
            )
        )
    }

    override fun readAudioRange(
        address: ServerAddress,
        cleartextConfirmedOrigin: String?,
        accessToken: String,
        trackId: String,
        quality: AudioQuality,
        startByte: Long,
        endByteInclusive: Long,
        ifRangeEtag: String?,
    ): ApiCallResult<AudioRangeChunk> = ApiCallResult.Success(
        AudioRangeChunk(ByteArray(0), 206, quality, 0L, ifRangeEtag)
    )

    override fun downloadAudioToFile(
        address: ServerAddress,
        cleartextConfirmedOrigin: String?,
        accessToken: String,
        trackId: String,
        quality: AudioQuality,
        destinationFile: File,
        isCancelled: () -> Boolean,
    ): ApiCallResult<AudioStreamMeta> = probeAudio(address, cleartextConfirmedOrigin, accessToken, trackId, quality)
}

private class FakePlayerEngine : AudioPlayerEngine {
    val preparedSources = java.util.Collections.synchronizedList(ArrayList<PlayableAudioSource>())
    val stopCalls = AtomicInteger(0)
    var paused = false
    var seekedToMs = -1L
    var complete: () -> Unit = {}
    var fail: (PlaybackFailure) -> Unit = {}
    var progress: (Long, Long) -> Unit = { _, _ -> }

    override fun prepareAndPlay(
        source: PlayableAudioSource,
        onPrepared: (durationMs: Long) -> Unit,
        onProgress: (positionMs: Long, durationMs: Long) -> Unit,
        onCompleted: () -> Unit,
        onError: (PlaybackFailure) -> Unit,
    ) {
        preparedSources.add(source)
        paused = !source.playWhenReady
        complete = onCompleted
        fail = onError
        progress = onProgress
        onPrepared(210_000L)
    }

    override fun pause() {
        paused = true
    }

    override fun resume() {
        paused = false
    }

    override fun seekTo(positionMs: Long) {
        seekedToMs = positionMs
    }

    override fun stop() {
        stopCalls.incrementAndGet()
        paused = false
    }

    override fun release() {
        stop()
    }
}

fun main() {
    val rootDir = Files.createTempDirectory("em-p205-playback-check-").toFile()
    try {
        val logSink = PlaybackLogSink()
        val logger = SanitizedLogger(sink = logSink)

        // 1. 音质预算比较与每设备三种偏好（Wi-Fi / 蜂窝 / 下载）持久化
        check(AudioQuality.ORIGINAL.exceedsBudgetOf(AudioQuality.AAC_256))
        check(AudioQuality.ORIGINAL.exceedsBudgetOf(AudioQuality.AAC_128))
        check(AudioQuality.AAC_256.exceedsBudgetOf(AudioQuality.AAC_64))
        check(!AudioQuality.AAC_128.exceedsBudgetOf(AudioQuality.AAC_128))
        check(!AudioQuality.AAC_64.exceedsBudgetOf(AudioQuality.ORIGINAL))

        val prefStore = QualityPreferenceStore(rootDir, logger)
        val defaults = prefStore.load()
        check(defaults.wifi == AudioQuality.ORIGINAL && defaults.cellular == AudioQuality.AAC_128 && defaults.download == AudioQuality.ORIGINAL) {
            "默认偏好不符合预期: $defaults"
        }
        prefStore.save(QualityPreferences(wifi = AudioQuality.AAC_256, cellular = AudioQuality.AAC_64, download = AudioQuality.AAC_128))
        val reloadedPrefs = QualityPreferenceStore(rootDir, logger).load()
        check(reloadedPrefs.wifi == AudioQuality.AAC_256 && reloadedPrefs.cellular == AudioQuality.AAC_64 && reloadedPrefs.download == AudioQuality.AAC_128) {
            "三种独立音质偏好应持久回读: $reloadedPrefs"
        }

        // 初始化协调器与播放控制器
        val coordinator = SessionCoordinator(
            rootDir = rootDir,
            apiClient = PlaybackAuthClient(),
            credentialStore = CredentialStore(rootDir, PlaybackTestCipher(), logger),
            partitionStorage = PartitionStorage(rootDir),
            logger = logger,
            backendIdentity = { _, _ -> true },
        )
        val streamApi = FakeAudioStreamClient()
        val engine = FakePlayerEngine()
        val controller = PlaybackController(
            coordinator = coordinator,
            streamApiClient = streamApi,
            preferenceStore = prefStore,
            engine = engine,
            logger = logger,
        )

        val loginAlpha = coordinator.loginAndSaveServer(
            server = pbServer("https://alpha.example", "inst_pb_alpha", transcode = true),
            cleartextConfirmedOrigin = null,
            username = "alice",
            password = "PasswordAlpha!1",
        ) as LoginOutcome.Success
        val snapAlpha = loginAlpha.snapshot
        val profAlpha = snapAlpha.activeServer!!

        val track1 = PlaybackTrack("1".repeat(64), "夜曲", "周杰伦", "十一月的萧邦", null)
        val track2 = PlaybackTrack("2".repeat(64), "晴天", "周杰伦", "叶惠美", null)
        val trackPassthrough = PlaybackTrack("3".repeat(64), "轻音乐 AAC", "独立艺人", "单曲", null)

        // 2. Wi-Fi 偏好 AAC_256 -> 服务端转码成功，实际档位显示 AAC_256，队列重建为选中曲目
        controller.setNetworkRoute(NetworkRoute.WIFI)
        controller.playTrack(snapAlpha.epoch, profAlpha, track1)
        val st1 = controller.currentState()
        check(st1.status == PlaybackStatus.PLAYING && st1.actualQuality == AudioQuality.AAC_256 && !st1.isPassthrough) {
            "应以实际档位 AAC_256 播放: $st1"
        }
        check(engine.preparedSources.size == 1 && engine.preparedSources.last().actualQuality == AudioQuality.AAC_256)
        check(coordinator.currentSnapshot().queue.items.single().trackId == track1.trackId) {
            "播放应重建当前分区队列"
        }

        // 3. 兼容 AAC 直传：蜂窝偏好 AAC_64，服务端返回 X-Quality: original（不弹回退确认，实际档位显示原音直传）
        streamApi.passthroughTrackId = trackPassthrough.trackId
        controller.setNetworkRoute(NetworkRoute.CELLULAR)
        controller.playTrack(snapAlpha.epoch, profAlpha, trackPassthrough)
        val stPt = controller.currentState()
        check(stPt.status == PlaybackStatus.PLAYING && stPt.actualQuality == AudioQuality.ORIGINAL && stPt.isPassthrough) {
            "兼容 AAC 直传应直接播放并显示实际档位原音（直传）: $stPt"
        }

        check(stPt.selectedQuality == AudioQuality.ORIGINAL) { "直传时应选中实际原音档" }

        // 4. 超预算回退前先确认：关闭转码，在蜂窝 AAC_64 下播放 FLAC，必须停在 AWAITING_FALLBACK_CONFIRM 且绝不自动播放原音
        streamApi.transcodeEnabledForAlpha = false
        val preparedBeforeFallback = engine.preparedSources.size
        controller.playTrack(snapAlpha.epoch, profAlpha, track2)
        val stPending = controller.currentState()
        check(stPending.status == PlaybackStatus.AWAITING_FALLBACK_CONFIRM) {
            "转码不可用且回退原音超出流量预算时，必须先等待用户确认: $stPending"
        }
        check(engine.preparedSources.size == preparedBeforeFallback) {
            "用户确认前绝不能启动原音播放"
        }
        val fb = stPending.pendingFallback!!
        check(fb.requestedQuality == AudioQuality.AAC_64 && fb.fallbackQuality == AudioQuality.ORIGINAL && fb.fallbackBytes == 18_500_000L && fb.reasonCode == "transcode_disabled") {
            "回退确认信息不完整: $fb"
        }

        // 取消回退 -> 保持停止不播放
        controller.cancelFallback()
        check(controller.currentState().status == PlaybackStatus.IDLE && controller.currentState().pendingFallback == null)
        check(engine.preparedSources.size == preparedBeforeFallback)
        check(controller.currentState().track == null) { "取消回退后应隐藏迷你条并清除曲目高亮" }

        // 再次触发并确认回退 -> 播放原音并显示实际档位 ORIGINAL
        controller.playTrack(snapAlpha.epoch, profAlpha, track2)
        check(controller.currentState().status == PlaybackStatus.AWAITING_FALLBACK_CONFIRM)
        controller.confirmFallback()
        val stConfirmed = controller.currentState()
        check(stConfirmed.status == PlaybackStatus.PLAYING && stConfirmed.actualQuality == AudioQuality.ORIGINAL && stConfirmed.pendingFallback == null) {
            "用户确认回退后应以原音播放并展示实际档位 ORIGINAL: $stConfirmed"
        }
        check(engine.preparedSources.size == preparedBeforeFallback + 1 && engine.preparedSources.last().actualQuality == AudioQuality.ORIGINAL)

        // 5. 暂停、继续与拖动定位
        controller.pause()
        check(controller.currentState().status == PlaybackStatus.PAUSED && engine.paused)
        controller.seekTo(45_000L)
        check(engine.seekedToMs == 45_000L && controller.currentState().positionMs == 45_000L)
        controller.resume()
        check(controller.currentState().status == PlaybackStatus.PLAYING && !engine.paused)

        // 6. 过期响应不得覆盖新选择：先发慢请求 track1，再发快请求 track2（ORIGINAL），慢响应放行后不得覆盖 track2
        streamApi.transcodeEnabledForAlpha = true
        val slowEntered = CountDownLatch(1)
        val slowGate = CountDownLatch(1)
        streamApi.slowProbeTrackId = track1.trackId
        streamApi.slowProbeEntered = slowEntered
        streamApi.slowProbeGate = slowGate

        val pool = Executors.newSingleThreadExecutor()
        try {
            val slowFuture = pool.submit(Callable {
                controller.playTrack(snapAlpha.epoch, profAlpha, track1, overrideQuality = AudioQuality.AAC_128)
            })
            check(slowEntered.await(3, TimeUnit.SECONDS))

            // 用户立刻改选 track2 原音
            controller.playTrack(snapAlpha.epoch, profAlpha, track2, overrideQuality = AudioQuality.ORIGINAL)
            val afterNewPick = controller.currentState()
            check(afterNewPick.track?.trackId == track2.trackId && afterNewPick.actualQuality == AudioQuality.ORIGINAL)

            // 放行旧的慢请求
            slowGate.countDown()
            slowFuture.get(5, TimeUnit.SECONDS)

            val finalState = controller.currentState()
            check(finalState.track?.trackId == track2.trackId && finalState.actualQuality == AudioQuality.ORIGINAL) {
                "过期播放响应不得覆盖用户新选择: $finalState"
            }
        } finally {
            streamApi.slowProbeTrackId = null
            streamApi.slowProbeEntered = null
            streamApi.slowProbeGate = null
            pool.shutdownNow()
        }

        // 7. 切换后台 / 退出登录自动触发停止播放
        val stopsBeforeSwitch = engine.stopCalls.get()
        val loginBeta = coordinator.loginAndSaveServer(
            server = pbServer("https://beta.example", "inst_pb_beta", transcode = false),
            cleartextConfirmedOrigin = null,
            username = "bob",
            password = "PasswordBeta!2",
        ) as LoginOutcome.Success
        check(loginBeta.snapshot.activeServer?.instanceId == "inst_pb_beta")
        check(controller.currentState().status == PlaybackStatus.IDLE && controller.currentState().track == null) {
            "切换后台后必须停止旧播放并清空当前曲目: ${controller.currentState()}"
        }
        check(engine.stopCalls.get() > stopsBeforeSwitch) { "切换后台必须停止底层播放引擎" }

        val regressions = mutableListOf<String>()
        fun regression(name: String, verify: () -> Unit) {
            try {
                verify()
                println("PASS $name")
            } catch (error: Exception) {
                println("FAIL $name — ${error.message}")
                regressions.add(name)
            }
        }
        val beta = loginBeta.snapshot.activeServer!!
        val epoch = loginBeta.snapshot.epoch

        regression("1 新曲目替换旧曲目后，旧探测不能再启动引擎") {
            var replaced = false
            val listener: (PlaybackState) -> Unit = {
                if (!replaced && it.track == track1 && it.status == PlaybackStatus.LOADING && it.actualQuality != null) {
                    replaced = true
                    controller.playTrack(epoch, beta, track2, overrideQuality = AudioQuality.ORIGINAL)
                }
            }
            controller.addStateListener(listener)
            try {
                controller.playTrack(epoch, beta, track1, overrideQuality = AudioQuality.ORIGINAL)
                check(replaced && engine.preparedSources.last().track == track2)
            } finally {
                controller.removeStateListener(listener)
            }
        }
        regression("2 非当前后台的撤销事件不能停止播放") {
            controller.playTrack(epoch, beta, track2, overrideQuality = AudioQuality.ORIGINAL)
            val before = engine.stopCalls.get()
            // 模拟后台 A 的会话检查在切换到 B 后才报告撤销。
            val notify = SessionCoordinator::class.java.getDeclaredMethod(
                "notifySessionStopped", profAlpha.partitionKey.javaClass,
                SessionStopReason::class.java,
            ).apply { isAccessible = true }
            notify.invoke(coordinator, profAlpha.partitionKey, SessionStopReason.REVOKED)
            check(controller.currentState().status == PlaybackStatus.PLAYING && engine.stopCalls.get() == before)
        }
        regression("3 切换后台后拒绝旧 epoch 保存队列") {
            val before = coordinator.currentSnapshot().queue
            val result = coordinator.saveActiveQueue(snapAlpha.epoch, profAlpha, QueueSnapshot())
            check(result == null && coordinator.currentSnapshot().queue == before)
        }
        regression("4 播放引擎释放后忽略已排队的播放请求") {
            val platform = AndroidMediaPlayerEngine(coordinator, streamApi, logger)
            platform.release()
            platform.prepareAndPlay(engine.preparedSources.last(), {}, { _, _ -> }, {}, { _ -> })
            platform.stop()
            platform.release()
        }
        regression("5 Range 元数据和正文完整性，200 回落读取超过 16 MiB 的偏移") {
            checkAudioRanges()
        }
        regression("6 切音质保留队列条目标识和当前位置") {
            controller.playTrack(epoch, beta, track2, listOf(track1, track2), startIndex = 1, overrideQuality = AudioQuality.ORIGINAL)
            val before = coordinator.currentSnapshot().queue
            controller.switchQualityForCurrentTrack(epoch, beta, AudioQuality.AAC_128)
            check(coordinator.currentSnapshot().queue == before)
            controller.retryCurrentTrack(epoch, beta)
            check(coordinator.currentSnapshot().queue == before)
        }
        regression("7 FLAC 原音响应超预算时仍然要求确认") {
            streamApi.passthroughMime = "audio/flac"
            val before = engine.preparedSources.size
            controller.playTrack(epoch, beta, trackPassthrough, overrideQuality = AudioQuality.AAC_128)
            check(controller.currentState().status == PlaybackStatus.AWAITING_FALLBACK_CONFIRM)
            check(engine.preparedSources.size == before)
            controller.cancelFallback()
        }
        regression("迟到的回退操作不能批准或取消另一个确认框") {
            controller.playTrack(epoch, beta, track1, overrideQuality = AudioQuality.AAC_128)
            val previous = checkNotNull(controller.currentState().pendingFallback)
            controller.playTrack(epoch, beta, track2, overrideQuality = AudioQuality.AAC_128)
            val next = checkNotNull(controller.currentState().pendingFallback)
            val before = engine.preparedSources.size
            controller.confirmFallback(previous)
            controller.cancelFallback(previous)
            check(controller.currentState().pendingFallback === next && engine.preparedSources.size == before)
            controller.confirmFallback(next)
            controller.confirmFallback(next)
            check(engine.preparedSources.size == before + 1)
        }
        regression("停止后清除迷你条和曲目高亮") {
            controller.playTrack(epoch, beta, track2, overrideQuality = AudioQuality.ORIGINAL)
            controller.seekTo(19_000L)
            val queue = controller.currentState().queue
            controller.stop()
            check(controller.currentState().track == null)
            controller.updateQualityPreferences(QualityPreferences(wifi = AudioQuality.ORIGINAL, cellular = AudioQuality.ORIGINAL))
            controller.resume(expectedSeq = controller.currentState().playbackSeq)
            controller.awaitStatus(PlaybackStatus.PLAYING)
            check(controller.currentState().queue.currentItem == queue.currentItem)
            check(engine.preparedSources.last().startPositionMs == 19_000L)
        }
        regression("重复项可独立插入、移动、撤销、移除，当前项和位置不变") {
            controller.playTrack(epoch, beta, track1, listOf(track1, track2), overrideQuality = AudioQuality.ORIGINAL)
            controller.seekTo(23_000L)
            val activeId = checkNotNull(controller.currentState().queue.currentItem).itemId
            check(controller.enqueueNext(epoch, beta, track1))
            check(controller.appendToQueue(epoch, beta, track2))
            val initial = controller.currentState().queue
            val duplicate = initial.items[1]
            check(initial.items.map { it.trackId } == listOf(track1.trackId, track1.trackId, track2.trackId, track2.trackId))
            check(duplicate.itemId != activeId)
            controller.moveQueueItem(duplicate.itemId, 3)
            check(controller.currentState().queue.items.last() == duplicate)
            check(controller.currentState().canUndoQueueMove)
            controller.undoQueueMove()
            check(controller.currentState().queue == initial)
            controller.removeQueueItem(duplicate.itemId)
            val after = controller.currentState().queue
            check(after.currentItem?.itemId == activeId && after.positionMs == 23_000L)
            check(after.items.none { it.itemId == duplicate.itemId })
            check(coordinator.currentSnapshot().queue == after)
        }
        regression("强停后的恢复选择同一重复项、暂停且不探测，手动继续从原位置开始") {
            controller.setNetworkRoute(NetworkRoute.WIFI)
            prefStore.save(QualityPreferences(wifi = AudioQuality.ORIGINAL))
            controller.playTrack(epoch, beta, track1, listOf(track1, track1), 1, AudioQuality.ORIGINAL)
            controller.seekTo(31_000L)
            controller.pause()
            val expected = controller.currentState().queue
            val recreatedCoordinator = SessionCoordinator(
                rootDir, PlaybackAuthClient(), CredentialStore(rootDir, PlaybackTestCipher(), logger),
                PartitionStorage(rootDir), logger,
                backendIdentity = { _, _ -> true },
            )
            val freshEngine = FakePlayerEngine()
            val restored = PlaybackController(recreatedCoordinator, streamApi, prefStore, freshEngine, logger)
            try {
                val coldSnapshot = recreatedCoordinator.currentSnapshot()
                restored.restoreQueue(coldSnapshot)
                check(restored.currentState().status == PlaybackStatus.PAUSED)
                check(restored.currentState().queue == expected && restored.currentState().positionMs == 31_000L)
                check(freshEngine.preparedSources.isEmpty())
                restored.resume()
                restored.awaitStatus(PlaybackStatus.PLAYING)
                check(freshEngine.preparedSources.single().startPositionMs == 31_000L)
                restored.restoreQueue(coldSnapshot)
                check(restored.currentState().status == PlaybackStatus.PLAYING && freshEngine.preparedSources.size == 1)
            } finally {
                restored.release()
            }
        }
        regression("随机遍历不重复，列表循环回绕，单曲循环可手动切换") {
            controller.updateQualityPreferences(QualityPreferences(wifi = AudioQuality.ORIGINAL))
            controller.playTrack(epoch, beta, track1, listOf(track1, track1, track2), overrideQuality = AudioQuality.ORIGINAL)
            controller.setRepeatMode(QueueRepeatMode.OFF)
            controller.setShuffle(true)
            val visited = mutableSetOf(checkNotNull(controller.currentState().queue.currentItem).itemId)
            repeat(2) {
                engine.complete()
                controller.awaitStatus(PlaybackStatus.PLAYING)
                check(visited.add(checkNotNull(controller.currentState().queue.currentItem).itemId))
            }
            check(!controller.currentState().canSkipNext)
            controller.setRepeatMode(QueueRepeatMode.ALL)
            engine.complete()
            controller.awaitStatus(PlaybackStatus.PLAYING)
            check(controller.currentState().queue.currentItem?.itemId in visited)
            controller.setRepeatMode(QueueRepeatMode.ONE)
            val itemId = controller.currentState().queue.currentItem?.itemId
            engine.complete()
            controller.awaitStatus(PlaybackStatus.PLAYING)
            check(controller.currentState().queue.currentItem?.itemId == itemId)
            if (!controller.currentState().canSkipNext) controller.skipPrevious() else controller.skipNext()
            controller.awaitStatus(PlaybackStatus.PLAYING)
            check(controller.currentState().queue.currentItem?.itemId != itemId)
        }
        regression("队列自然结束后浮岛重播从头起播") {
            controller.playTrack(epoch, beta, track1, overrideQuality = AudioQuality.ORIGINAL)
            controller.setRepeatMode(QueueRepeatMode.OFF)
            val item = controller.currentState().queue.currentItem
            engine.complete()
            controller.awaitStatus(PlaybackStatus.COMPLETED)
            check(!controller.currentState().playWhenReady)
            controller.retryCurrentTrack(epoch, beta)
            controller.awaitStatus(PlaybackStatus.PLAYING)
            check(controller.currentState().queue.currentItem == item)
            check(engine.preparedSources.last().startPositionMs == 0L)
        }
        regression("播完当前后暂停，定时停止可取消，清空后旧回调无效") {
            controller.stopAfterCurrentTrack()
            check(controller.currentState().sleepTimer?.minutes == null && controller.currentState().sleepTimer != null)
            val item = controller.currentState().queue.currentItem
            engine.complete()
            controller.awaitStatus(PlaybackStatus.PAUSED)
            check(controller.currentState().queue.currentItem == item && controller.currentState().sleepTimer == null)
            controller.setSleepTimer(15)
            check(controller.currentState().sleepTimer?.minutes == 15)
            controller.setSleepTimer(null)
            check(controller.currentState().sleepTimer == null)
            val oldCompletion = engine.complete
            controller.clearQueue()
            oldCompletion()
            check(controller.currentState().queue.items.isEmpty() && controller.currentState().status == PlaybackStatus.IDLE)
            check(coordinator.currentSnapshot().queue.items.isEmpty())
        }
        regression("临时失败从原位置重试一次，手动暂停后不自动续播") {
            controller.playTrack(epoch, beta, track1, overrideQuality = AudioQuality.ORIGINAL)
            controller.seekTo(42_000L)
            val before = engine.preparedSources.size
            engine.fail(PlaybackFailure("模拟临时网络中断", retryable = true))
            controller.awaitStatus(PlaybackStatus.PLAYING)
            check(engine.preparedSources.size == before + 1 && engine.preparedSources.last().startPositionMs == 42_000L)
            engine.fail(PlaybackFailure("模拟再次中断", retryable = true))
            check(!controller.waitForStatus(PlaybackStatus.PLAYING, 1200L))
            check(engine.preparedSources.size == before + 1)
            controller.retryCurrentTrack(epoch, beta)
            controller.pause()
            val paused = engine.preparedSources.size
            engine.fail(PlaybackFailure("模拟暂停期间的读取失败", retryable = true))
            check(!controller.waitForStatus(PlaybackStatus.PLAYING, 1200L))
            check(engine.preparedSources.size == paused)
            controller.retryCurrentTrack(epoch, beta)
            check(controller.currentState().status == PlaybackStatus.PAUSED && !engine.preparedSources.last().playWhenReady)
        }
        regression("加载期间暂停或拖动，准备时采用最新意图") {
            val entered = CountDownLatch(1)
            val continueProbe = CountDownLatch(1)
            streamApi.slowProbeTrackId = track2.trackId
            streamApi.slowProbeEntered = entered
            streamApi.slowProbeGate = continueProbe
            val pool = Executors.newSingleThreadExecutor()
            try {
                val pending = pool.submit {
                    controller.playTrack(epoch, beta, track2, overrideQuality = AudioQuality.ORIGINAL)
                }
                check(entered.await(3, TimeUnit.SECONDS))
                controller.pause()
                controller.seekTo(17_000L)
                continueProbe.countDown()
                pending.get(5, TimeUnit.SECONDS)
                val source = engine.preparedSources.last()
                check(source.startPositionMs == 17_000L && !source.playWhenReady)
                check(controller.currentState().status == PlaybackStatus.PAUSED && engine.paused)
            } finally {
                streamApi.slowProbeTrackId = null
                streamApi.slowProbeEntered = null
                streamApi.slowProbeGate = null
                continueProbe.countDown()
                pool.shutdownNow()
            }
        }
        regression("旧快照中缺少新字段仍可恢复，迟到的编辑和回调不能改新分区") {
            val oldSnapshot = coordinator.switchServer(profAlpha.instanceId)
            val oldQueueFile = coordinator.partitionStorage.partitionDir(profAlpha.partitionKey).resolve("queue.json")
            val partition = profAlpha.partitionKey
            oldQueueFile.writeText(
                """{"instanceId":"${partition.instanceId}","userId":"${partition.userId}","currentIndex":0,"items":[{"itemId":"previous","trackId":"track1","title":"示例","artist":"歌手"}]}""",
            )
            val current = coordinator.currentSnapshot()
            controller.restoreQueue(current)
            check(controller.currentState().status == PlaybackStatus.PAUSED)
            check(controller.currentState().queue.currentItem?.itemId == "previous")
            check(controller.currentState().positionMs == 0L)
            val staleCompletion = engine.complete
            val staleSeq = controller.currentState().playbackSeq
            val nextSnapshot = coordinator.switchServer(beta.instanceId)
            controller.restoreQueue(nextSnapshot)
            controller.clearQueue(oldSnapshot.epoch)
            controller.setShuffle(true, oldSnapshot.epoch)
            staleCompletion()
            controller.seekTo(49_000L, expectedSeq = staleSeq)
            controller.resume(expectedSeq = staleSeq)
            controller.pause(expectedSeq = staleSeq)
            controller.skipNext(expectedSeq = staleSeq)
            controller.stop(expectedSeq = staleSeq)
            check(controller.currentState().status == PlaybackStatus.PAUSED)
            check(controller.currentState().queue == nextSnapshot.queue)
            check(coordinator.currentSnapshot().queue == nextSnapshot.queue)
        }
        regression("下载入口与断网恢复只读当前完整副本，在线入口仍按其音质播放") {
            val snapshot = coordinator.currentSnapshot()
            val active = checkNotNull(snapshot.activeServer)
            val localTrack = track1.copy(trackId = "track-local")
            val remoteOnly = track2.copy(trackId = "track-remote")
            val media = coordinator.partitionStorage.writeDownloadPayload(active.partitionKey, localTrack.trackId, byteArrayOf(42))
            val local = LocalAudio(media, AudioQuality.AAC_64, "audio/mp4", totalBytes = 1L)
            val localEngine = FakePlayerEngine()
            val localApi = FakeAudioStreamClient()
            val localController = PlaybackController(coordinator, localApi, prefStore, localEngine, logger) { epoch, account, id ->
                local.takeIf {
                    coordinator.isCurrent(epoch, account.partitionKey) &&
                        account.partitionKey == active.partitionKey && id == localTrack.trackId
                }
            }
            try {
                localController.updateQualityPreferences(QualityPreferences(wifi = AudioQuality.ORIGINAL))
                localController.playTrack(snapshot.epoch, active, localTrack)
                check(localApi.probeCalls.get() == 1 && localEngine.preparedSources.last().localAudio == null)
                localController.playTrack(snapshot.epoch, active, localTrack, localOnly = true)
                check(localController.currentState().isLocal)
                check(localController.currentState().actualQualityDisplay() == "AAC 64k · 离线")
                check(localEngine.preparedSources.last().actualQuality == AudioQuality.AAC_64)
                check(localEngine.preparedSources.last().localAudio == local && localApi.probeCalls.get() == 1)
                check(localController.enqueueNext(snapshot.epoch, active, localTrack, localOnly = true))
                check(localController.appendToQueue(snapshot.epoch, active, remoteOnly))
                val restored = coordinator.currentSnapshot()
                check(restored.queue.items.map { it.localOnly } == listOf(true, true, false))
                localController.skipNext()
                localController.awaitStatus(PlaybackStatus.PLAYING)
                check(localController.currentState().isLocal && localApi.probeCalls.get() == 1)
                localController.setNetworkAvailable(false)
                localController.pause()
                localController.seekTo(7_000L)
                val before = localController.currentState()
                localController.skipNext()
                localController.playQueueItem(before.queue.items.last().itemId)
                check(localController.currentState() == before)
                check(coordinator.currentSnapshot().queue == before.queue)
                check(localApi.probeCalls.get() == 1)
                // 模拟进程终止和再启动。普通曲库条目的队列快照同样使用可用本机副本。
                localController.playTrack(snapshot.epoch, active, localTrack)
                localController.seekTo(19_000L)
                val resumedEngine = FakePlayerEngine()
                val resumed = PlaybackController(coordinator, localApi, prefStore, resumedEngine, logger) { _, account, id ->
                    local.takeIf { account.partitionKey == active.partitionKey && id == localTrack.trackId }
                }
                try {
                    resumed.setNetworkAvailable(false)
                    resumed.restoreQueue(coordinator.currentSnapshot())
                    check(resumed.currentState().status == PlaybackStatus.PAUSED && resumedEngine.preparedSources.isEmpty())
                    resumed.resume()
                    resumed.awaitStatus(PlaybackStatus.PLAYING)
                    check(resumedEngine.preparedSources.single().startPositionMs == 19_000L && localApi.probeCalls.get() == 1)
                    val staleCompletion = resumedEngine.complete
                    val other = profAlpha.takeUnless { it.partitionKey == active.partitionKey } ?: beta
                    val otherSnapshot = coordinator.switchServer(other.instanceId)
                    resumed.restoreQueue(otherSnapshot)
                    staleCompletion()
                    val otherProfile = checkNotNull(otherSnapshot.activeServer)
                    val beforeUnavailable = resumed.currentState()
                    resumed.playTrack(otherSnapshot.epoch, otherProfile, localTrack, localOnly = true)
                    check(resumed.currentState() == beforeUnavailable)
                    check(resumedEngine.preparedSources.size == 1 && localApi.probeCalls.get() == 1)
                } finally {
                    resumed.release()
                }
            } finally {
                localController.release()
            }
        }
        regression("网络仍连接但后台不可达时，读取已完成的本机副本并显示实际档位") {
            val snapshot = coordinator.currentSnapshot()
            val active = checkNotNull(snapshot.activeServer)
            val track = track2.copy(trackId = "track-unreachable")
            val file = coordinator.partitionStorage.writeDownloadPayload(active.partitionKey, track.trackId, byteArrayOf(1))
            val audio = LocalAudio(file, AudioQuality.ORIGINAL, "audio/flac", 1L)
            val unreachableApi = FakeAudioStreamClient().apply { unreachable = true }
            val player = FakePlayerEngine()
            val playback = PlaybackController(coordinator, unreachableApi, prefStore, player, logger) { _, account, id ->
                audio.takeIf { account.partitionKey == active.partitionKey && id == track.trackId }
            }
            try {
                playback.playTrack(snapshot.epoch, active, track)
                check(playback.currentState().status == PlaybackStatus.PLAYING && playback.currentState().isLocal)
                check(unreachableApi.probeCalls.get() == 1)
                check(player.preparedSources.single().localAudio == audio)
            } finally {
                playback.release()
            }
        }
        regression("慢探测不阻塞后续播放和入队，队列按界面提交顺序保存") {
            val snapshot = coordinator.currentSnapshot()
            val active = checkNotNull(snapshot.activeServer)
            val slowTrack = track1.copy(trackId = "slow-probe")
            val audioApi = FakeAudioStreamClient().apply {
                slowProbeTrackId = slowTrack.trackId
                slowProbeEntered = CountDownLatch(1)
                slowProbeGate = CountDownLatch(1)
            }
            val player = FakePlayerEngine()
            val playback = PlaybackController(coordinator, audioApi, prefStore, player, logger)
            try {
                playback.playTrack(snapshot.epoch, active, slowTrack, asynchronous = true)
                check(audioApi.slowProbeEntered!!.await(2, TimeUnit.SECONDS))
                playback.playTrack(snapshot.epoch, active, track2, asynchronous = true)
                check(playback.appendToQueue(snapshot.epoch, active, track1))
                check(coordinator.currentSnapshot().queue.items.map { it.trackId } == listOf(track2.trackId, track1.trackId))
                playback.awaitStatus(PlaybackStatus.PLAYING)
                audioApi.slowProbeGate!!.countDown()
                check(playback.currentState().track == track2)
                check(player.preparedSources.single().track == track2)
            } finally {
                audioApi.slowProbeGate!!.countDown()
                playback.release()
            }
        }
        regression("未知 401 后仍用本机副本，退出后停止且不可看旧账号队列") {
            val snapshot = coordinator.currentSnapshot()
            val active = checkNotNull(snapshot.activeServer)
            val track = track2.copy(trackId = "track-401")
            val local = LocalAudio(
                coordinator.partitionStorage.writeDownloadPayload(active.partitionKey, track.trackId, byteArrayOf(17)),
                AudioQuality.ORIGINAL, "audio/flac", 1L,
            )
            val result = coordinator.executeProtected(snapshot.epoch, active) {
                ApiCallResult.Failure(ApiError.Unauthorized("token_expired", "模拟认证已过期"))
            }
            check(result is app.easymusic.android.session.ScopedCallResult.Failure && result.reauthRequired)
            val engineOffline = FakePlayerEngine()
            val offlineApi = FakeAudioStreamClient()
            val controllerOffline = PlaybackController(coordinator, offlineApi, prefStore, engineOffline, logger) { _, _, _ -> local }
            try {
                // 传入变化前的活动档案，仍须以会话当前状态为准且不进入网络调用。
                controllerOffline.playTrack(snapshot.epoch, active, track)
                check(controllerOffline.currentState().status == PlaybackStatus.PLAYING && controllerOffline.currentState().isLocal)
                check(controllerOffline.currentState().reauthRequired)
                check(offlineApi.probeCalls.get() == 0)
                coordinator.logoutServer(active.instanceId)
                check(controllerOffline.currentState().status == PlaybackStatus.IDLE && controllerOffline.currentState().track == null)
                controllerOffline.playTrack(snapshot.epoch, active, track, localOnly = true)
                check(engineOffline.preparedSources.size == 1)
            } finally {
                controllerOffline.release()
            }
        }
        check(regressions.isEmpty()) { "回归失败 $regressions" }

        // 8. 脱敏核验
        for (line in logSink.lines) {
            check(!line.contains("pb_access_") && !line.contains("PasswordAlpha")) {
                "播放日志泄露敏感信息: $line"
            }
        }

        controller.release()
        println("PlaybackQualityCheck PASSED")
    } finally {
        rootDir.deleteRecursively()
    }
}

private fun PlaybackController.awaitStatus(expected: PlaybackStatus) {
    check(waitForStatus(expected, 3000L)) { "预期播放状态 $expected，实际为 ${currentState().status}" }
}

private fun PlaybackController.waitForStatus(expected: PlaybackStatus, timeoutMs: Long): Boolean {
    val changed = CountDownLatch(1)
    val listener: (PlaybackState) -> Unit = { state ->
        if (state.status == expected) changed.countDown()
    }
    addStateListener(listener)
    try {
        return changed.await(timeoutMs, TimeUnit.MILLISECONDS)
    } finally {
        removeStateListener(listener)
    }
}

private fun checkAudioRanges() {
    val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    val largeOffset = 17 * 1024 * 1024L
    server.createContext("/v1/audio/") { exchange ->
        exchange.use {
            it.responseHeaders.add("Content-Type", "audio/flac")
            when (it.requestURI.path.last()) {
                '1' -> {
                    it.responseHeaders.add("Content-Range", "bytes 0-0/*")
                    it.sendResponseHeaders(206, 1)
                    it.responseBody.write(7)
                }
                '2' -> {
                    it.responseHeaders.add("Content-Range", "bytes 1-1/2")
                    it.sendResponseHeaders(206, 1)
                    it.responseBody.write(7)
                }
                '3' -> {
                    it.responseHeaders.add("Content-Range", "bytes 0-1/2")
                    it.sendResponseHeaders(206, 0)
                    it.responseBody.write(7)
                }
                '4' -> {
                    check(it.requestHeaders.getFirst("If-Range") == "\"test-etag\"")
                    it.responseHeaders.add("ETag", "\"test-etag\"")
                    it.sendResponseHeaders(200, largeOffset + 2)
                    val zeros = ByteArray(8192)
                    repeat((largeOffset / zeros.size).toInt()) { _ -> it.responseBody.write(zeros) }
                    it.responseBody.write(byteArrayOf(7, 8))
                }
                '5' -> {
                    it.responseHeaders.add("ETag", "\"new-etag\"")
                    it.sendResponseHeaders(200, 1)
                    it.responseBody.write(7)
                }
                '6' -> {
                    it.responseHeaders.add("Content-Range", "bytes 0-1/2")
                    it.sendResponseHeaders(206, 1)
                    it.responseBody.write(7)
                }
            }
        }
    }
    server.start()
    try {
        val address = pbAddr("http://127.0.0.1:${server.address.port}")
        val client = HttpAudioStreamApiClient(SanitizedLogger(sink = PlaybackLogSink()))
        val probe = client.probeAudio(address, address.cleartextOriginKey, "test", "1".repeat(64), AudioQuality.ORIGINAL)
        val wrongStart = client.probeAudio(address, address.cleartextOriginKey, "test", "2".repeat(64), AudioQuality.ORIGINAL)
        val truncated = client.readAudioRange(address, address.cleartextOriginKey, "test", "3".repeat(64), AudioQuality.ORIGINAL, 0, 1, null)
        val full = client.readAudioRange(address, address.cleartextOriginKey, "test", "4".repeat(64), AudioQuality.ORIGINAL, largeOffset, largeOffset + 1, "\"test-etag\"")
        val changed = client.readAudioRange(address, address.cleartextOriginKey, "test", "5".repeat(64), AudioQuality.ORIGINAL, 0, 0, "\"old-etag\"")
        val wrongLength = client.readAudioRange(address, address.cleartextOriginKey, "test", "6".repeat(64), AudioQuality.ORIGINAL, 0, 1, null)
        val failures = listOfNotNull(
            "未知总长被当作分块长度".takeUnless { probe is ApiCallResult.Success && probe.value.contentLength == -1L },
            "错误的范围起点被接受".takeUnless { wrongStart is ApiCallResult.Failure },
            "截断的 206 被接受".takeUnless { truncated is ApiCallResult.Failure },
            "200 回落截断大文件".takeUnless { full is ApiCallResult.Success && full.value.bytes.contentEquals(byteArrayOf(7, 8)) },
            "200 回落接受变更后的文件".takeUnless { changed is ApiCallResult.Failure },
            "Content-Length 与 Content-Range 不一致被接受".takeUnless { wrongLength is ApiCallResult.Failure },
        )
        check(failures.isEmpty()) { failures.joinToString() }
    } finally {
        server.stop(0)
    }
}

/** 模拟器使用真实播放器验证后台准备、失败回收和 Range 错误传播。 */
fun checkPlatformPlaybackFailures(rootDir: File, logger: SanitizedLogger) {
    val coordinator = SessionCoordinator(
        rootDir, PlaybackAuthClient(), CredentialStore(rootDir, PlaybackTestCipher(), logger),
        PartitionStorage(rootDir), logger,
        backendIdentity = { _, _ -> true },
    )
    val login = coordinator.loginAndSaveServer(
        server = pbServer("https://alpha.example", "inst_pb_alpha", transcode = true),
        cleartextConfirmedOrigin = null,
        username = "audio-test",
        password = "fixture",
    ) as LoginOutcome.Success
    val snapshot = login.snapshot
    val profile = checkNotNull(snapshot.activeServer)
    val slowDownloadEntered = CountDownLatch(1)
    val slowDownloadGate = CountDownLatch(1)
    val cacheDir = coordinator.partitionStorage.cacheDir(profile.partitionKey)
    val transport = object : AudioStreamApiClient by FakeAudioStreamClient() {
        override fun downloadAudioToFile(
            address: ServerAddress, cleartextConfirmedOrigin: String?, accessToken: String, trackId: String,
            quality: AudioQuality, destinationFile: File, isCancelled: () -> Boolean,
        ): ApiCallResult<AudioStreamMeta> {
            if (trackId.startsWith("1")) {
                slowDownloadEntered.countDown()
                check(slowDownloadGate.await(10, TimeUnit.SECONDS))
            }
            destinationFile.writeBytes(ByteArray(32))
            return ApiCallResult.Success(AudioStreamMeta(quality, "audio/flac", 32, null, false))
        }

        override fun readAudioRange(
            address: ServerAddress, cleartextConfirmedOrigin: String?, accessToken: String, trackId: String,
            quality: AudioQuality, startByte: Long, endByteInclusive: Long, ifRangeEtag: String?,
        ): ApiCallResult<AudioRangeChunk> = ApiCallResult.Failure(
            when (trackId.first()) {
                '3' -> ApiError.HttpFailure(410, "track_unavailable", "曲目已下架")
                '4' -> ApiError.HttpFailure(503, "stream_unavailable", "音频服务暂不可用")
                else -> ApiError.Unauthorized("access_expired", "会话已过期")
            }
        )
    }
    val engine = AndroidMediaPlayerEngine(coordinator, transport, logger)
    fun prepare(id: String, ranges: Boolean): LinkedBlockingQueue<PlaybackFailure> {
        val errors = LinkedBlockingQueue<PlaybackFailure>()
        val source = PlayableAudioSource(
            1L, snapshot.epoch, profile, PlaybackTrack(id.repeat(64), "测试音频", "测试"),
            AudioQuality.ORIGINAL, AudioQuality.ORIGINAL, "audio/flac",
            if (ranges) 256_000L else 32L, null, ranges,
        )
        engine.prepareAndPlay(
            source, { error("故障音频不应进入播放态") }, { _, _ -> }, {},
            onError = { errors.add(it) },
        )
        return errors
    }

    try {
        val staleErrors = prepare("1", ranges = false)
        check(slowDownloadEntered.await(3, TimeUnit.SECONDS))
        val broken = prepare("2", ranges = false)
        check(broken.poll(5, TimeUnit.SECONDS) != null) { "旧下载仍在等待时，新曲目应独立完成准备" }
        check(cacheDir.listFiles().orEmpty().size == 1) { "失败曲目的临时文件应已释放" }
        slowDownloadGate.countDown()

        for ((id, detail) in listOf("3" to "曲目已下架", "4" to "音频服务暂不可用")) {
            val failure = prepare(id, ranges = true).poll(5, TimeUnit.SECONDS)
            check(failure?.detail == detail && !failure.reauthRequired) { "应保留 Range 失败原因: $failure" }
        }
        val expired = prepare("5", ranges = true).poll(5, TimeUnit.SECONDS)
        check(expired?.reauthRequired == true) { "Range 401 后续期失败应保留重登标志: $expired" }
        check(staleErrors.isEmpty() && cacheDir.listFiles().orEmpty().isEmpty()) { "取消的旧下载应清理其文件且不回调错误" }
        println("STEP_7_PLAYER_FAILURE_CLEANUP_AND_RANGE_ERRORS_OK")
    } finally {
        slowDownloadGate.countDown()
        engine.release()
    }
}
