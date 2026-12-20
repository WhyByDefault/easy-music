import app.easymusic.android.catalog.CatalogBrowser
import app.easymusic.android.catalog.CatalogGroupKind
import app.easymusic.android.catalog.CatalogPageOutcome
import app.easymusic.android.catalog.HttpCatalogApiClient
import app.easymusic.android.catalog.TrackFilter
import app.easymusic.android.partition.PartitionStorage
import app.easymusic.android.playback.AndroidMediaPlayerEngine
import app.easymusic.android.playback.AudioQuality
import app.easymusic.android.playback.HttpAudioStreamApiClient
import app.easymusic.android.playback.NetworkRoute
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
import app.easymusic.android.server.HttpServerProber
import app.easymusic.android.server.ServerAddress
import app.easymusic.android.server.ServerAddressResult
import app.easymusic.android.server.ServerProbeResult
import app.easymusic.android.session.HttpSessionApiClient
import app.easymusic.android.session.LoginOutcome
import app.easymusic.android.session.SessionCoordinator
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.Collections

private class RuntimeTestCipher : ByteCipher {
    override fun encrypt(plaintext: ByteArray): ByteArray =
        ByteArray(plaintext.size) { i -> (plaintext[i].toInt() xor 0x6B).toByte() }

    override fun decrypt(ciphertext: ByteArray): ByteArray =
        ByteArray(ciphertext.size) { i -> (ciphertext[i].toInt() xor 0x6B).toByte() }
}

private class RuntimeLogSink : LogSink {
    val lines: MutableList<String> = Collections.synchronizedList(ArrayList())
    override fun log(level: LogLevel, tag: String, message: String) {
        lines.add("[$level/$tag] $message")
    }
}

private fun waitUntil(timeoutMs: Long, predicate: () -> Boolean): Boolean {
    val deadline = System.currentTimeMillis() + timeoutMs
    while (System.currentTimeMillis() < deadline) {
        if (predicate()) return true
        Thread.sleep(80)
    }
    return predicate()
}

/**
 * P2-05 Android 15 模拟器（dalvikvm）端到端真实双后台实测入口：
 * 参数：
 * 0: storeDir
 * 1: urlServerA（开启真实 FFmpeg 转码）
 * 2: urlServerB（关闭转码）
 * 3: triggerUrl（测试编排脚本提供的本地控制端点，用于在翻页中途对 Server A 触发真实曲库变更以制造真实 400 stale_cursor）
 * 4: aliceUser
 * 5: alicePass
 * 6: bobUser
 * 7: bobPass
 */
fun main(args: Array<String>) {
    require(args.size >= 8) { "需要 8 个参数" }
    val storeDir = File(args[0]).apply { mkdirs() }
    val urlA = args[1]
    val urlB = args[2]
    val triggerUrl = args[3]
    val aliceUser = args[4]
    val alicePass = args[5]
    val bobUser = args[6]
    val bobPass = args[7]

    val logSink = RuntimeLogSink()
    val logger = SanitizedLogger(sink = logSink)
    val prober = HttpServerProber()
    val sessionApi = HttpSessionApiClient(logger = logger)
    val catalogApi = HttpCatalogApiClient(logger = logger)
    val streamApi = HttpAudioStreamApiClient(logger = logger)
    val credStore = CredentialStore(storeDir, RuntimeTestCipher(), logger)
    val partitionStorage = PartitionStorage(storeDir)
    val coordinator = SessionCoordinator(storeDir, sessionApi, credStore, partitionStorage, logger)
    val browser = CatalogBrowser(coordinator, catalogApi, logger)
    val prefStore = QualityPreferenceStore(storeDir, logger)
    val engine = AndroidMediaPlayerEngine(coordinator, streamApi, logger)
    val playback = PlaybackController(coordinator, streamApi, prefStore, engine, logger)

    try {
        // 1. 探测并登录双真实后台（A 开启转码、B 关闭转码）
        val addrA = (ServerAddress.parse(urlA) as ServerAddressResult.Valid).address
        val probeA = prober.probe(addrA, addrA.cleartextOriginKey)
        check(probeA is ServerProbeResult.Compatible && probeA.server.transcode) {
            "后台 A 应兼容且开启转码: $probeA"
        }
        val loginA = coordinator.loginAndSaveServer(
            server = probeA.server,
            cleartextConfirmedOrigin = addrA.cleartextOriginKey,
            username = aliceUser,
            password = alicePass,
            deviceName = "EmuP205-A",
        ) as LoginOutcome.Success
        val snapA = loginA.snapshot
        val profA = snapA.activeServer!!

        val addrB = (ServerAddress.parse(urlB) as ServerAddressResult.Valid).address
        val probeB = prober.probe(addrB, addrB.cleartextOriginKey)
        check(probeB is ServerProbeResult.Compatible && !probeB.server.transcode) {
            "后台 B 应兼容且关闭转码: $probeB"
        }
        val loginB = coordinator.loginAndSaveServer(
            server = probeB.server,
            cleartextConfirmedOrigin = addrB.cleartextOriginKey,
            username = bobUser,
            password = bobPass,
            deviceName = "EmuP205-B",
        ) as LoginOutcome.Success
        val snapB = loginB.snapshot
        val profB = snapB.activeServer!!

        // 在后台 B 执行搜索并记录历史（用于后续验证清空后台 A 不影响后台 B）
        val searchB = browser.searchTracksPage(snapB.epoch, profB, "星辰", fuzzy = false, limit = 10, cursor = null)
        check(searchB is CatalogPageOutcome.Loaded && searchB.items.isNotEmpty()) { "后台 B 搜索应命中: $searchB" }
        check(coordinator.currentSnapshot().searchHistory == listOf("星辰"))

        // 2. 切回后台 A：验证分类浏览（艺人、专辑、流派、文件夹层级）
        val switchedA = coordinator.switchServer(profA.instanceId)
        val actA = switchedA.activeServer!!
        val artists = browser.loadGroupsPage(switchedA.epoch, actA, CatalogGroupKind.ARTIST, null, limit = 10, cursor = null)
        check(artists is CatalogPageOutcome.Loaded && artists.items.size >= 2) { "艺人列表应返回多位艺人: $artists" }
        val albums = browser.loadGroupsPage(switchedA.epoch, actA, CatalogGroupKind.ALBUM, null, limit = 10, cursor = null)
        check(albums is CatalogPageOutcome.Loaded && albums.items.size >= 2) { "专辑列表应返回多张专辑: $albums" }
        val genres = browser.loadGroupsPage(switchedA.epoch, actA, CatalogGroupKind.GENRE, null, limit = 10, cursor = null)
        check(genres is CatalogPageOutcome.Loaded && genres.items.isNotEmpty()) { "流派列表不应为空: $genres" }
        val rootFolders = browser.loadGroupsPage(switchedA.epoch, actA, CatalogGroupKind.FOLDER, null, limit = 20, cursor = null)
        check(rootFolders is CatalogPageOutcome.Loaded && rootFolders.items.isNotEmpty()) { "文件夹列表不应为空: $rootFolders" }
        val rootFolder = rootFolders.items.firstOrNull { it.parentId == null }
        check(rootFolder != null) { "应存在根目录分组（parentId == null）: ${rootFolders.items}" }
        val subFolders = browser.loadGroupsPage(switchedA.epoch, actA, CatalogGroupKind.FOLDER, rootFolder.id, limit = 10, cursor = null)
        check(subFolders is CatalogPageOutcome.Loaded && subFolders.items.isNotEmpty()) { "根目录子文件夹不应为空: $subFolders" }
        println("STEP_1_GROUPS_OK: artists=${artists.items.size} albums=${albums.items.size} subFolders=${subFolders.items.size}")

        // 3. 多词检索 + 拼音检索 + 完整游标分页回读（limit=1）
        val multiP1 = browser.searchTracksPage(switchedA.epoch, actA, "周杰伦 重庆", fuzzy = false, limit = 1, cursor = null)
        check(multiP1 is CatalogPageOutcome.Loaded && multiP1.items.size == 1 && !multiP1.nextCursor.isNullOrBlank()) {
            "多词检索第 1 页应命中并带游标: $multiP1"
        }
        val multiP2 = browser.searchTracksPage(switchedA.epoch, actA, "周杰伦 重庆", fuzzy = false, limit = 1, cursor = multiP1.nextCursor)
        check(multiP2 is CatalogPageOutcome.Loaded && multiP2.items.size == 1 && multiP2.nextCursor == null) {
            "多词检索第 2 页应命中末页: $multiP2"
        }
        val searchIds = (multiP1.items + multiP2.items).map { it.id }
        check(searchIds.distinct().size == 2) { "多词分页不应重复或遗漏: $searchIds" }

        val pinyinRes = browser.searchTracksPage(switchedA.epoch, actA, "chongqing", fuzzy = false, limit = 10, cursor = null)
        check(pinyinRes is CatalogPageOutcome.Loaded && pinyinRes.items.size >= 2) {
            "拼音检索应命中重庆相关曲目: $pinyinRes"
        }
        println("STEP_2_MULTIWORD_PINYIN_PAGINATION_OK: ids=${searchIds.size} pinyinHits=${pinyinRes.items.size}")

        // 4. 真实过期游标自动重读：先读曲目第 1 页（limit=2）获取真实 cursor -> 通知编排器在 Server A 真实下架一首曲目推进 projection revision -> 用旧 cursor 翻页触发 400 stale_cursor -> 自动从第 1 页重读！
        val browseP1 = browser.loadTracksPage(switchedA.epoch, actA, TrackFilter(), limit = 2, cursor = null)
        check(browseP1 is CatalogPageOutcome.Loaded && browseP1.items.size == 2 && !browseP1.nextCursor.isNullOrBlank()) {
            "曲目第 1 页应返回 2 条与游标: $browseP1"
        }
        val totalBefore = browseP1.total ?: 0L
        // 触发真实曲库投影变更
        val conn = (URL(triggerUrl).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 5_000
            readTimeout = 10_000
        }
        val triggerStatus = conn.responseCode
        conn.disconnect()
        check(triggerStatus == 200) { "触发真实曲库变更失败: HTTP $triggerStatus" }

        val staleReloaded = browser.loadTracksPage(switchedA.epoch, actA, TrackFilter(), limit = 2, cursor = browseP1.nextCursor)
        check(staleReloaded is CatalogPageOutcome.Loaded && staleReloaded.staleReloaded) {
            "曲库变更后用过期游标翻页必须自动从第 1 页重读: $staleReloaded"
        }
        check((staleReloaded.total ?: 0L) == totalBefore - 1L) {
            "重读后的曲目总数应反映最新曲库（变更前=$totalBefore 变更后=${staleReloaded.total}）"
        }
        println("STEP_3_REAL_STALE_CURSOR_RELOAD_OK: before=$totalBefore after=${staleReloaded.total}")

        // 5. 清空后台 A 搜索历史，确认后台 B 历史完好无损
        check(coordinator.currentSnapshot().searchHistory.contains("周杰伦 重庆"))
        val clearedA = coordinator.clearActiveSearchHistory()
        check(clearedA.searchHistory.isEmpty()) { "清空后后台 A 搜索历史必须为空" }
        val checkB = coordinator.switchServer(profB.instanceId)
        check(checkB.searchHistory == listOf("星辰")) {
            "清空后台 A 历史不得影响后台 B 历史: ${checkB.searchHistory}"
        }
        println("STEP_4_CLEAR_HISTORY_ISOLATION_OK")

        // 6. 真实音频播放（Server A：开启转码）
        val backA = coordinator.switchServer(profA.instanceId)
        val backProfA = backA.activeServer!!
        val allA = browser.loadTracksPage(backA.epoch, backProfA, TrackFilter(), limit = 20, cursor = null) as CatalogPageOutcome.Loaded
        val flacTrack = allA.items.first { it.metadata.title.value.contains("晴天") }
        val passthroughTrack = allA.items.first { it.metadata.title.value.contains("轻音乐") }

        // 6a) 蜂窝偏好 AAC_128 播放 FLAC -> 真实 FFmpeg 转码 -> X-Quality == aac_128 -> 真实 Android MediaPlayer 播放并推进进度！
        playback.updateQualityPreferences(QualityPreferences(wifi = AudioQuality.ORIGINAL, cellular = AudioQuality.AAC_128, download = AudioQuality.ORIGINAL))
        playback.setNetworkRoute(NetworkRoute.CELLULAR)
        playback.playTrack(backA.epoch, backProfA, PlaybackTrack.fromMemberTrack(flacTrack))
        check(waitUntil(15_000L) { playback.currentState().status == PlaybackStatus.PLAYING }) {
            "Server A 转码 AAC_128 应进入真实播放态: ${playback.currentState()}"
        }
        val playingTranscoded = playback.currentState()
        check(playingTranscoded.actualQuality == AudioQuality.AAC_128 && !playingTranscoded.isPassthrough) {
            "实际交付档位应为 AAC_128: $playingTranscoded"
        }
        check(playingTranscoded.durationMs >= 2_500L) { "真实音频时长应 >= 2.5s: ${playingTranscoded.durationMs}" }
        check(waitUntil(4_000L) { playback.currentState().positionMs > 0L }) {
            "MediaPlayer 播放位置应实际推进: ${playback.currentState()}"
        }
        playback.pause()
        check(playback.currentState().status == PlaybackStatus.PAUSED)
        playback.seekTo(1_500L)
        playback.resume()
        check(playback.currentState().status == PlaybackStatus.PLAYING)
        println("STEP_5A_REAL_TRANSCODE_PLAY_OK: quality=${playingTranscoded.actualQuality} dur=${playingTranscoded.durationMs} pos=${playback.currentState().positionMs}")

        // 6b) 兼容 AAC 零编码直传：请求 AAC_128 播放 96k M4A -> 服务端返回 X-Quality: original（isPassthrough=true），直接播放！
        playback.playTrack(backA.epoch, backProfA, PlaybackTrack.fromMemberTrack(passthroughTrack))
        check(waitUntil(10_000L) { playback.currentState().status == PlaybackStatus.PLAYING }) {
            "兼容 AAC 直传应直接进入播放态: ${playback.currentState()}"
        }
        val playingPassthrough = playback.currentState()
        check(playingPassthrough.actualQuality == AudioQuality.ORIGINAL && playingPassthrough.isPassthrough) {
            "兼容 AAC 直传实际档位应展示原音直传: $playingPassthrough"
        }
        println("STEP_5B_REAL_PASSTHROUGH_PLAY_OK: display=${playingPassthrough.actualQualityDisplay()} dur=${playingPassthrough.durationMs}")

        // 7. 切到后台 B（关闭转码）-> 先验证切后台自动停止旧播放，再验证超预算回退先确认，再确认后真实播放原音！
        val backB = coordinator.switchServer(profB.instanceId)
        check(playback.currentState().status == PlaybackStatus.IDLE && playback.currentState().track == null) {
            "切换后台后必须立即停止旧播放: ${playback.currentState()}"
        }
        val backProfB = backB.activeServer!!
        val allB = browser.loadTracksPage(backB.epoch, backProfB, TrackFilter(), limit = 20, cursor = null) as CatalogPageOutcome.Loaded
        val flacB = allB.items.first()

        // 偏好 AAC_64 -> 后台 B 关闭转码返回真实 409 transcode_disabled -> 必须停在 AWAITING_FALLBACK_CONFIRM 且探测到原音大小
        playback.updateQualityPreferences(QualityPreferences(wifi = AudioQuality.AAC_64, cellular = AudioQuality.AAC_64, download = AudioQuality.ORIGINAL))
        playback.setNetworkRoute(NetworkRoute.WIFI)
        playback.playTrack(backB.epoch, backProfB, PlaybackTrack.fromMemberTrack(flacB))
        val awaiting = playback.currentState()
        check(awaiting.status == PlaybackStatus.AWAITING_FALLBACK_CONFIRM && awaiting.pendingFallback != null) {
            "无转码后台请求 AAC_64 播放 FLAC 必须在回退原音前等待用户确认: $awaiting"
        }
        val fb = awaiting.pendingFallback!!
        check(fb.reasonCode == "transcode_disabled" && fb.fallbackQuality == AudioQuality.ORIGINAL && fb.fallbackBytes > 10_000L) {
            "回退确认信息应包含真实 409 原因与探测到的原音字节大小: $fb"
        }

        // 先取消一次，确认不启动播放
        playback.cancelFallback()
        check(playback.currentState().status == PlaybackStatus.IDLE)

        // 再触发并确认回退 -> 真实 MediaPlayer 播放原音 FLAC！
        playback.playTrack(backB.epoch, backProfB, PlaybackTrack.fromMemberTrack(flacB))
        check(playback.currentState().status == PlaybackStatus.AWAITING_FALLBACK_CONFIRM)
        playback.confirmFallback()
        check(waitUntil(12_000L) { playback.currentState().status == PlaybackStatus.PLAYING }) {
            "确认回退后应以原音启动真实 MediaPlayer 播放: ${playback.currentState()}"
        }
        val playingOrig = playback.currentState()
        check(playingOrig.actualQuality == AudioQuality.ORIGINAL && playingOrig.durationMs >= 2_500L) {
            "确认回退后实际档位应为原音且时长有效: $playingOrig"
        }
        check(waitUntil(4_000L) { playback.currentState().positionMs > 0L }) {
            "原音 FLAC 播放进度应实际推进: ${playback.currentState()}"
        }
        println("STEP_6_REAL_FALLBACK_CONFIRM_AND_FLAC_PLAY_OK: bytes=${fb.fallbackBytes} dur=${playingOrig.durationMs} pos=${playback.currentState().positionMs}")

        playback.stop()

        checkPlatformPlaybackFailures(File(storeDir, "player-failure-check"), logger)

        // 8. 客户端日志脱敏复核
        for (line in logSink.lines) {
            check(!line.contains(alicePass) && !line.contains(bobPass) && !line.contains("周杰伦")) {
                "客户端日志泄露敏感凭据或搜索词: $line"
            }
        }
        println("ALL_P2_05_RUNTIME_CHECKS_PASSED")
    } finally {
        playback.release()
    }
}
