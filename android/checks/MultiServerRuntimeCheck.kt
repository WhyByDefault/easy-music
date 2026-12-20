import app.easymusic.android.partition.PartitionStorage
import app.easymusic.android.partition.PendingPlayEvent
import app.easymusic.android.partition.QueueItem
import app.easymusic.android.partition.QueueSnapshot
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
import app.easymusic.android.session.ScopedCallResult
import app.easymusic.android.session.SessionCoordinator
import java.io.File
import java.security.SecureRandom
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.spec.GCMParameterSpec

/**
 * 运行在 Android 运行时（dalvikvm）的真实加密器（AES-256-GCM），
 * 因 dalvikvm 命令行无应用 UID Keystore 守护进程上下文，使用同等 AES/GCM/NoPadding 256-bit 校验密文落盘。
 */
private class RuntimeAesGcmCipher : ByteCipher {
    private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private val rng = SecureRandom()

    override fun encrypt(plaintext: ByteArray): ByteArray {
        val iv = ByteArray(12).also { rng.nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, iv))
        val enc = cipher.doFinal(plaintext)
        val out = ByteArray(1 + iv.size + enc.size)
        out[0] = iv.size.toByte()
        System.arraycopy(iv, 0, out, 1, iv.size)
        System.arraycopy(enc, 0, out, 1 + iv.size, enc.size)
        return out
    }

    override fun decrypt(ciphertext: ByteArray): ByteArray {
        val ivLen = ciphertext[0].toInt() and 0xFF
        val iv = ciphertext.copyOfRange(1, 1 + ivLen)
        val body = ciphertext.copyOfRange(1 + ivLen, ciphertext.size)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
        return cipher.doFinal(body)
    }
}

private class MemoryLogSink : LogSink {
    val lines = java.util.Collections.synchronizedList(ArrayList<String>())
    override fun log(level: LogLevel, tag: String, message: String) {
        lines.add("[$level/$tag] $message")
    }
}

/**
 * 参数：
 * args[0] = storageDir
 * args[1] = serverAUrl (e.g. http://127.0.0.1:PORT_A)
 * args[2] = serverBUrl (e.g. http://127.0.0.1:PORT_B)
 * args[3] = aliceUser
 * args[4] = alicePass
 * args[5] = bobUser
 * args[6] = bobPass
 * args[7] = charlieUser
 * args[8] = charliePass
 */
fun main(args: Array<String>) {
    require(args.size == 9) { "expected 9 args, got ${args.size}" }
    val rootDir = File(args[0])
    val urlA = args[1]
    val urlB = args[2]
    val aliceUser = args[3]
    val alicePass = args[4]
    val bobUser = args[5]
    val bobPass = args[6]
    val charlieUser = args[7]
    val charliePass = args[8]

    val logSink = MemoryLogSink()
    val logger = SanitizedLogger(sink = logSink)
    val prober = HttpServerProber()
    val apiClient = HttpSessionApiClient(logger = logger)
    val credStore = CredentialStore(rootDir, RuntimeAesGcmCipher(), logger)
    val storage = PartitionStorage(rootDir)
    val coordinator = SessionCoordinator(rootDir, apiClient, credStore, storage, logger)

    val addrA = (ServerAddress.parse(urlA) as ServerAddressResult.Valid).address
    val addrB = (ServerAddress.parse(urlB) as ServerAddressResult.Valid).address

    // 1. 匿名探测两套真实服务，核对各自独立的稳定 instanceId
    val probeA = prober.probe(addrA, addrA.cleartextOriginKey)
    check(probeA is ServerProbeResult.Compatible) { "probeA failed: $probeA" }
    val probeB = prober.probe(addrB, addrB.cleartextOriginKey)
    check(probeB is ServerProbeResult.Compatible) { "probeB failed: $probeB" }
    check(!probeA.server.instanceId.isNullOrBlank()) { "server A missing instanceId" }
    check(!probeB.server.instanceId.isNullOrBlank()) { "server B missing instanceId" }
    check(probeA.server.instanceId != probeB.server.instanceId) {
        "distinct servers must have distinct instanceIds: ${probeA.server.instanceId}"
    }
    println("STEP1_PROBE_OK instanceA=${probeA.server.instanceId} instanceB=${probeB.server.instanceId}")

    // 2. 分别登录两套真实服务（transport=bearer），核对凭据加密落盘
    val loginA = coordinator.loginAndSaveServer(
        server = probeA.server,
        cleartextConfirmedOrigin = addrA.cleartextOriginKey,
        username = aliceUser,
        password = alicePass,
    )
    check(loginA is LoginOutcome.Success) { "loginA failed: $loginA" }
    val profileA = loginA.snapshot.activeServer!!
    val partA = profileA.partitionKey
    val credsA1 = credStore.load(partA)
    check(credsA1 != null) { "credsA1 missing after login" }

    val encFileA = credStore.credentialFile(partA).readText(Charsets.UTF_8)
    check(!encFileA.contains(credsA1.accessToken) && !encFileA.contains(credsA1.refreshToken)) {
        "encrypted credential file leaked plaintext tokens"
    }

    // 写入 A 分区的同曲目 ID 本地数据
    val tracksA = coordinator.loadTracks(loginA.snapshot.epoch, profileA)
    check(tracksA is ScopedCallResult.Success && tracksA.value.items.single().id == "same_track_001") {
        "tracksA mismatch: $tracksA"
    }
    check(tracksA.value.items.single().metadata.title.value == "Alpha-Server-Song") {
        "tracksA title mismatch: ${tracksA.value.items.single().metadata.title.value}"
    }
    coordinator.saveActiveQueue(
        QueueSnapshot(
            items = listOf(QueueItem("q-a-1", "same_track_001", "Alpha-Server-Song", "Alpha-Artist")),
            currentIndex = 0,
        )
    )
    storage.writeCachePayload(partA, "same_track_001", "ALPHA_CACHE_BYTES".toByteArray())
    storage.writeDownloadPayload(partA, "same_track_001", "ALPHA_DL_BYTES".toByteArray())
    storage.appendPendingEvent(partA, PendingPlayEvent("evt-alpha-1", "same_track_001", "2026-12-19T14:00:00Z", 35000L))
    val searchA = coordinator.searchTracks(loginA.snapshot.epoch, profileA, "AlphaQuery")
    check(searchA is ScopedCallResult.Success) { "searchA failed: $searchA" }
    check(storage.readSearchHistory(partA) == listOf("AlphaQuery"))

    val loginB = coordinator.loginAndSaveServer(
        server = probeB.server,
        cleartextConfirmedOrigin = addrB.cleartextOriginKey,
        username = bobUser,
        password = bobPass,
    )
    check(loginB is LoginOutcome.Success) { "loginB failed: $loginB" }
    val profileB = loginB.snapshot.activeServer!!
    val partB = profileB.partitionKey
    val credsB = credStore.load(partB)!!

    val tracksB = coordinator.loadTracks(loginB.snapshot.epoch, profileB)
    check(tracksB is ScopedCallResult.Success && tracksB.value.items.single().id == "same_track_001") {
        "tracksB mismatch: $tracksB"
    }
    check(tracksB.value.items.single().metadata.title.value == "Beta-Server-Song") {
        "tracksB title mismatch: ${tracksB.value.items.single().metadata.title.value}"
    }
    check(loginB.snapshot.queue.items.isEmpty()) { "B must not see A queue" }
    check(loginB.snapshot.searchHistory.isEmpty()) { "B must not see A searchHistory" }
    check(storage.readCachePayload(partB, "same_track_001") == null) { "B must not see A cache" }
    check(storage.readDownloadPayload(partB, "same_track_001") == null) { "B must not see A download" }
    check(storage.readPendingEvents(partB).isEmpty()) { "B must not see A events" }

    storage.writeCachePayload(partB, "same_track_001", "BETA_CACHE_BYTES".toByteArray())
    storage.writeDownloadPayload(partB, "same_track_001", "BETA_DL_BYTES".toByteArray())
    val searchB = coordinator.searchTracks(loginB.snapshot.epoch, profileB, "BetaQuery")
    check(searchB is ScopedCallResult.Success) { "searchB failed: $searchB" }
    println("STEP2_DUAL_LOGIN_ISOLATION_OK")

    // 3. 切回后台 A，发起慢搜索（代理对 query=SLOW_QUERY 延迟 1.2s），期间立即切到后台 B，验证迟到响应丢弃
    val backA = coordinator.switchServer(profileA.instanceId)
    val pool = Executors.newFixedThreadPool(4)
    try {
        val slowFuture = pool.submit(Callable {
            coordinator.searchTracks(backA.epoch, backA.activeServer!!, "SLOW_QUERY")
        })
        Thread.sleep(250) // 等待慢请求发出
        val switchedB = coordinator.switchServer(profileB.instanceId)
        check(switchedB.activeServer?.instanceId == profileB.instanceId)

        val slowOutcome = slowFuture.get(10, TimeUnit.SECONDS)
        check(slowOutcome is ScopedCallResult.StaleDiscarded) { "stale slow response must be discarded: $slowOutcome" }
        check(storage.readSearchHistory(partB) == listOf("BetaQuery")) { "B searchHistory polluted" }
        check(storage.readSearchHistory(partA) == listOf("AlphaQuery")) { "A searchHistory polluted by discarded call" }
        println("STEP3_STALE_RESPONSE_DISCARDED_OK")

        // 4. 切回后台 A，触发并发 401 -> 真实 POST /v1/auth/refresh 合并续期与凭据轮换
        val snapForRefresh = coordinator.switchServer(profileA.instanceId)
        val barrier = CountDownLatch(1)
        val concurrentTasks = (1..3).map {
            pool.submit(Callable {
                barrier.await(3, TimeUnit.SECONDS)
                coordinator.searchTracks(snapForRefresh.epoch, snapForRefresh.activeServer!!, "FORCE_EXPIRE_ONCE")
            })
        }
        barrier.countDown()
        val refreshResults = concurrentTasks.map { it.get(10, TimeUnit.SECONDS) }
        check(refreshResults.all { it is ScopedCallResult.Success }) {
            "concurrent refresh tasks failed: $refreshResults"
        }
        val credsA2 = credStore.load(partA)!!
        check(credsA2.accessToken != credsA1.accessToken && credsA2.refreshToken != credsA1.refreshToken) {
            "credentials must rotate after real refresh"
        }
        val meAfterRotate = coordinator.verifyCurrentSession(snapForRefresh.epoch, snapForRefresh.activeServer!!)
        check(meAfterRotate is ScopedCallResult.Success && meAfterRotate.value.user.username == aliceUser) {
            "me after rotated token failed: $meAfterRotate"
        }
        println("STEP4_CONCURRENT_REFRESH_ROTATION_OK")
    } finally {
        pool.shutdownNow()
    }

    // 5. 同一后台 A 换号登录 charlie，验证同后台账号隔离
    val loginCharlie = coordinator.loginAndSaveServer(
        server = probeA.server,
        cleartextConfirmedOrigin = addrA.cleartextOriginKey,
        username = charlieUser,
        password = charliePass,
    )
    check(loginCharlie is LoginOutcome.Success) { "loginCharlie failed: $loginCharlie" }
    val partCharlie = loginCharlie.snapshot.activeServer!!.partitionKey
    check(partCharlie != partA)
    check(loginCharlie.snapshot.queue.items.isEmpty())
    check(loginCharlie.snapshot.searchHistory.isEmpty())
    check(storage.readCachePayload(partCharlie, "same_track_001") == null)
    check(storage.readDownloadPayload(partCharlie, "same_track_001") == null)
    check(credStore.load(partA) == null) { "old account alice credentials must be cleared on account switch" }
    check(String(storage.readDownloadPayload(partA, "same_track_001")!!) == "ALPHA_DL_BYTES") {
        "old account alice isolated downloads must be preserved"
    }
    println("STEP5_SAME_SERVER_ACCOUNT_SWITCH_OK")

    // 6. 全程日志零凭据泄露复检
    val secrets = listOf(alicePass, bobPass, charliePass, credsA1.accessToken, credsA1.refreshToken, credsB.accessToken, credsB.refreshToken)
    for (line in logSink.lines) {
        for (secret in secrets) {
            check(!line.contains(secret)) { "log leaked secret: $line" }
        }
    }
    println("STEP6_LOG_REDACTION_OK logCount=${logSink.lines.size}")
    println("ALL_P2_03_RUNTIME_CHECKS_PASSED")
}
