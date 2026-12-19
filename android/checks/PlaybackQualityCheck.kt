import app.easymusic.android.partition.PartitionStorage
import app.easymusic.android.playback.AudioPlayerEngine
import app.easymusic.android.playback.AudioQuality
import app.easymusic.android.playback.AudioRangeChunk
import app.easymusic.android.playback.AudioStreamApiClient
import app.easymusic.android.playback.AudioStreamMeta
import app.easymusic.android.playback.NetworkRoute
import app.easymusic.android.playback.PlayableAudioSource
import app.easymusic.android.playback.PlaybackController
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
import java.io.File
import java.nio.file.Files
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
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
    var transcodeEnabledForAlpha = true
    var passthroughTrackId: String? = null
    var slowProbeTrackId: String? = null
    var slowProbeEntered: CountDownLatch? = null
    var slowProbeGate: CountDownLatch? = null

    override fun probeAudio(
        address: ServerAddress,
        cleartextConfirmedOrigin: String?,
        accessToken: String,
        trackId: String,
        quality: AudioQuality,
    ): ApiCallResult<AudioStreamMeta> {
        if (trackId == slowProbeTrackId) {
            slowProbeEntered?.countDown()
            slowProbeGate?.await(5, TimeUnit.SECONDS)
        }
        if (trackId == passthroughTrackId && quality != AudioQuality.ORIGINAL) {
            // 兼容 AAC 直传：请求 aac_128，服务端实际返回 X-Quality: original（零编码直传且不超预算）
            return ApiCallResult.Success(
                AudioStreamMeta(
                    actualQuality = AudioQuality.ORIGINAL,
                    contentType = "audio/mp4",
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

    override fun prepareAndPlay(
        source: PlayableAudioSource,
        onPrepared: (durationMs: Long) -> Unit,
        onProgress: (positionMs: Long, durationMs: Long) -> Unit,
        onCompleted: () -> Unit,
        onError: (detail: String) -> Unit,
    ) {
        preparedSources.add(source)
        paused = false
        onPrepared(210_000L)
        onProgress(1_000L, 210_000L)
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

        // 8. 脱敏核验
        for (line in logSink.lines) {
            check(!line.contains("pb_access_") && !line.contains("PasswordAlpha")) {
                "播放日志泄露敏感信息: $line"
            }
        }

        println("PlaybackQualityCheck PASSED (8 scenarios)")
    } finally {
        rootDir.deleteRecursively()
    }
}
