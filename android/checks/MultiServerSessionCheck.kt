import app.easymusic.android.partition.PartitionKey
import app.easymusic.android.partition.PartitionStorage
import app.easymusic.android.partition.PendingPlayEvent
import app.easymusic.android.partition.QueueItem
import app.easymusic.android.partition.QueueSnapshot
import app.easymusic.android.security.ByteCipher
import app.easymusic.android.security.CredentialStore
import app.easymusic.android.security.LogLevel
import app.easymusic.android.security.LogSink
import app.easymusic.android.security.SanitizedLogger
import app.easymusic.android.security.StoredCredentials
import app.easymusic.android.server.DetectedServer
import app.easymusic.android.server.ServerAddress
import app.easymusic.android.server.ServerAddressResult
import app.easymusic.android.session.ApiCallResult
import app.easymusic.android.session.ApiError
import app.easymusic.android.session.LoginOutcome
import app.easymusic.android.session.ScopedCallResult
import app.easymusic.android.session.SessionApiClient
import app.easymusic.android.session.SessionCoordinator
import app.easymusic.android.session.SessionHealth
import java.io.File
import java.nio.file.Files
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

private class TestXorCipher : ByteCipher {
    override fun encrypt(plaintext: ByteArray): ByteArray =
        ByteArray(plaintext.size) { i -> (plaintext[i].toInt() xor 0x5A).toByte() }

    override fun decrypt(ciphertext: ByteArray): ByteArray =
        ByteArray(ciphertext.size) { i -> (ciphertext[i].toInt() xor 0x5A).toByte() }
}

private class RecordingLogSink : LogSink {
    val lines = java.util.Collections.synchronizedList(ArrayList<String>())
    override fun log(level: LogLevel, tag: String, message: String) {
        lines.add("[$level/$tag] $message")
    }
}

private fun addr(raw: String): ServerAddress =
    (ServerAddress.parse(raw) as ServerAddressResult.Valid).address

private fun serverInfo(url: String, instanceId: String?): DetectedServer = DetectedServer(
    address = addr(url),
    apiVersion = "v1",
    serverVersion = "0.1.0-test",
    audio = true,
    transcode = false,
    relay = false,
    instanceId = instanceId,
)

private fun fakeTrack(id: String, title: String): MemberTrack = MemberTrack(
    id = id,
    copies = 1L,
    status = "active",
    metadata = CatalogMetadata(
        title = CatalogText(value = title, source = "embedded"),
        artists = CatalogNames(value = listOf("Artist-$title"), source = "embedded"),
        album = null,
        albumArtists = null,
        disc = null,
        track = null,
        genre = null,
        lyrics = null,
        cover = null,
    ),
)

private fun fakeAuthResponse(
    userId: String,
    username: String,
    accessToken: String,
    refreshToken: String,
    sessionId: String = "sess-1",
): AuthSessionResponse = AuthSessionResponse(
    user = AuthUser(
        id = userId,
        username = username,
        displayName = username,
        role = "member",
        status = "active",
        lastLoginAt = null,
    ),
    session = SessionMeta(
        id = sessionId,
        transport = "bearer",
        deviceName = "TestDevice",
        accessExpiresAt = "2026-12-20T00:00:00Z",
        refreshExpiresAt = "2027-01-20T00:00:00Z",
        absoluteExpiresAt = "2027-06-20T00:00:00Z",
    ),
    accessToken = accessToken,
    refreshToken = refreshToken,
    csrfToken = null,
)

private class StubSessionApiClient : SessionApiClient {
    val refreshCalls = AtomicInteger(0)
    var validAccessForA: String = "access_token_a_initial_123456"
    var validRefreshForA: String = "refresh_token_a_initial_123456"
    var rotatedAccessForA: String = "access_token_a_rotated_654321"
    var rotatedRefreshForA: String = "refresh_token_a_rotated_654321"
    var expireAccessForA: Boolean = false
    var failRefreshWithUnauthorized: Boolean = false
    var slowSearchGate: CountDownLatch? = null
    var slowSearchEntered: CountDownLatch? = null
    var refreshEntered: CountDownLatch? = null
    var refreshGate: CountDownLatch? = null

    override fun login(
        address: ServerAddress,
        cleartextConfirmedOrigin: String?,
        username: String,
        password: String,
        deviceName: String,
    ): ApiCallResult<AuthSessionResponse> {
        return when {
            address.host == "server-a.example" && username == "alice" ->
                ApiCallResult.Success(fakeAuthResponse("u_alice", "alice", validAccessForA, validRefreshForA, "sess_a1"))
            address.host == "server-a.example" && username == "charlie" ->
                ApiCallResult.Success(fakeAuthResponse("u_charlie", "charlie", "access_token_charlie_123456", "refresh_token_charlie_123456", "sess_a2"))
            address.host == "server-b.example" && username == "bob" ->
                ApiCallResult.Success(fakeAuthResponse("u_bob", "bob", "access_token_b_initial_123456", "refresh_token_b_initial_123456", "sess_b1"))
            else -> ApiCallResult.Failure(ApiError.Unauthorized("invalid_credentials", "账号或密码错误"))
        }
    }

    override fun refresh(
        address: ServerAddress,
        cleartextConfirmedOrigin: String?,
        refreshToken: String,
    ): ApiCallResult<AuthSessionResponse> {
        refreshCalls.incrementAndGet()
        refreshEntered?.countDown()
        val gate = refreshGate
        if (gate != null) {
            gate.await(5, TimeUnit.SECONDS)
        } else {
            Thread.sleep(60) // 模拟网络耗时，确保并发续期能够命中 single-flight
        }
        if (failRefreshWithUnauthorized) {
            return ApiCallResult.Failure(ApiError.Unauthorized("session_revoked", "会话已被撤销"))
        }
        if (refreshToken == validRefreshForA) {
            validAccessForA = rotatedAccessForA
            validRefreshForA = rotatedRefreshForA
            expireAccessForA = false
            return ApiCallResult.Success(fakeAuthResponse("u_alice", "alice", rotatedAccessForA, rotatedRefreshForA, "sess_a1"))
        }
        return ApiCallResult.Failure(ApiError.Unauthorized("invalid_refresh", "续期令牌无效"))
    }

    override fun me(
        address: ServerAddress,
        cleartextConfirmedOrigin: String?,
        accessToken: String,
    ): ApiCallResult<CurrentAuthResponse> {
        val resp = fakeAuthResponse("u_alice", "alice", accessToken, validRefreshForA)
        return ApiCallResult.Success(CurrentAuthResponse(resp.user, resp.session))
    }

    override fun listTracks(
        address: ServerAddress,
        cleartextConfirmedOrigin: String?,
        accessToken: String,
        limit: Int,
    ): ApiCallResult<MemberTrackPage> {
        if (address.host == "server-a.example") {
            if (expireAccessForA && accessToken != rotatedAccessForA) {
                return ApiCallResult.Failure(ApiError.Unauthorized("token_expired", "访问令牌已过期"))
            }
            return ApiCallResult.Success(
                MemberTrackPage(
                    items = listOf(fakeTrack("shared_track_001", "Server-A-Song")),
                    nextCursor = null,
                    total = 1L,
                )
            )
        }
        return ApiCallResult.Success(
            MemberTrackPage(
                items = listOf(fakeTrack("shared_track_001", "Server-B-Song")),
                nextCursor = null,
                total = 1L,
            )
        )
    }

    override fun searchTracks(
        address: ServerAddress,
        cleartextConfirmedOrigin: String?,
        accessToken: String,
        query: String,
        limit: Int,
    ): ApiCallResult<MemberSearchPage> {
        if (address.host == "server-a.example") {
            slowSearchEntered?.countDown()
            slowSearchGate?.await(5, TimeUnit.SECONDS)
            return ApiCallResult.Success(
                MemberSearchPage(
                    items = listOf(fakeTrack("shared_track_001", "Server-A-Slow-$query")),
                    nextCursor = null,
                    truncated = false,
                )
            )
        }
        return ApiCallResult.Success(
            MemberSearchPage(
                items = listOf(fakeTrack("shared_track_001", "Server-B-Search-$query")),
                nextCursor = null,
                truncated = false,
            )
        )
    }

    override fun logout(
        address: ServerAddress,
        cleartextConfirmedOrigin: String?,
        accessToken: String,
    ): ApiCallResult<Unit> = ApiCallResult.Success(Unit)

    override fun listSessions(
        address: ServerAddress,
        cleartextConfirmedOrigin: String?,
        accessToken: String,
        limit: Int,
        cursor: String?,
    ): ApiCallResult<SessionPage> = ApiCallResult.Success(SessionPage(items = emptyList(), nextCursor = null))

    override fun revokeSession(
        address: ServerAddress,
        cleartextConfirmedOrigin: String?,
        accessToken: String,
        sessionId: String,
    ): ApiCallResult<Unit> = ApiCallResult.Success(Unit)

    override fun changePassword(
        address: ServerAddress,
        cleartextConfirmedOrigin: String?,
        accessToken: String,
        currentPassword: String,
        newPassword: String,
    ): ApiCallResult<AuthSessionResponse> = ApiCallResult.Failure(ApiError.HttpFailure(501, "not_stubbed", "unused"))
}

fun main() {
    val rootDir = Files.createTempDirectory("em-p203-check-").toFile()
    try {
        val logSink = RecordingLogSink()
        val logger = SanitizedLogger(sink = logSink)

        // 1. 日志脱敏断言（含引号内空格密码、多段分号 Cookie 头及禁止未知文本直记）
        val secretAccess = "access_token_a_initial_123456"
        val secretRefresh = "refresh_token_a_initial_123456"
        val secretPassword = "Super Secret Password!99"
        val redacted = SanitizedLogger.redactSensitive(
            "Authorization: Bearer $secretAccess accessToken=\"$secretAccess\" refreshToken=$secretRefresh password=\"$secretPassword\" Cookie: a=1; sid=secretCookie123; theme=dark"
        )
        check(!redacted.contains(secretAccess)) { "脱敏泄露 accessToken: $redacted" }
        check(!redacted.contains(secretRefresh)) { "脱敏泄露 refreshToken: $redacted" }
        check(!redacted.contains("Secret") && !redacted.contains("Password!99")) { "脱敏泄露含空格密码: $redacted" }
        check(!redacted.contains("secretCookie123")) { "脱敏泄露多段 Cookie: $redacted" }
        logger.warn(
            event = "diag.test",
            errorCode = "Bearer $secretAccess",
            requestId = "password=$secretPassword",
        )
        val loggedLine = logSink.lines.last()
        check(loggedLine.contains("code=unknown_error_code") && loggedLine.contains("requestId=invalid_request_id")) {
            "未知错误码与非法 requestId 必须降级: $loggedLine"
        }
        check(!loggedLine.contains(secretAccess) && !loggedLine.contains("Secret")) {
            "日志不得泄露敏感原文: $loggedLine"
        }

        val credObj = StoredCredentials(secretAccess, secretRefresh, "sess-1", "", "", "")
        check(!credObj.toString().contains(secretAccess) && !credObj.toString().contains(secretRefresh)) {
            "StoredCredentials.toString 不得暴露明文令牌"
        }

        val cipher = TestXorCipher()
        val credStore = CredentialStore(rootDir, cipher, logger)
        val partitionStorage = PartitionStorage(rootDir)
        val api = StubSessionApiClient()
        val coordinator = SessionCoordinator(rootDir, api, credStore, partitionStorage, logger, backendIdentity = { _, _ -> true })

        // 2. 缺失 instanceId 的后台不得建立持久化登录分区
        val noIdOutcome = coordinator.loginAndSaveServer(
            server = serverInfo("https://server-a.example", instanceId = null),
            cleartextConfirmedOrigin = null,
            username = "alice",
            password = secretPassword,
        )
        check(noIdOutcome is LoginOutcome.Failure) { "缺少 instanceId 必须拒绝登录" }

        // 3. 登录后台 A 与后台 B（各保存一个个人账号）
        val loginA = coordinator.loginAndSaveServer(
            server = serverInfo("https://server-a.example", instanceId = "em_instance_aaaa1111"),
            cleartextConfirmedOrigin = null,
            username = "alice",
            password = secretPassword,
        )
        check(loginA is LoginOutcome.Success) { "后台 A 登录应成功: $loginA" }
        val profileA = loginA.snapshot.activeServer!!
        val partA = profileA.partitionKey

        // 核验磁盘上的凭据文件与 profiles.json 均不含明文令牌与密码
        val encBytes = credStore.credentialFile(partA).readBytes()
        val encText = String(encBytes, Charsets.UTF_8)
        check(!encText.contains(secretAccess) && !encText.contains(secretRefresh)) { "加密凭据文件不得包含明文令牌" }
        val profilesText = File(rootDir, "profiles.json").readText(Charsets.UTF_8)
        check(!profilesText.contains(secretAccess) && !profilesText.contains(secretRefresh) && !profilesText.contains(secretPassword)) {
            "profiles.json 不得包含明文令牌或密码"
        }

        // 在后台 A 分区写入与共享曲目 ID 相关的全部 5 类本地数据
        coordinator.saveActiveQueue(
            QueueSnapshot(
                items = listOf(QueueItem("item-a", "shared_track_001", "Server-A-Song", "Artist-A")),
                currentIndex = 0,
            )
        )
        partitionStorage.appendSearchHistory(partA, "A专属关键词")
        partitionStorage.writeCachePayload(partA, "shared_track_001", "CACHE_FROM_A".toByteArray())
        partitionStorage.writeDownloadPayload(partA, "shared_track_001", "DOWNLOAD_FROM_A".toByteArray())
        partitionStorage.appendPendingEvent(partA, PendingPlayEvent("evt-a-1", "shared_track_001", "2026-12-19T12:00:00Z", 35_000L))

        val loginB = coordinator.loginAndSaveServer(
            server = serverInfo("https://server-b.example", instanceId = "em_instance_bbbb2222"),
            cleartextConfirmedOrigin = null,
            username = "bob",
            password = secretPassword,
        )
        check(loginB is LoginOutcome.Success) { "后台 B 登录应成功: $loginB" }
        val profileB = loginB.snapshot.activeServer!!
        val partB = profileB.partitionKey

        // 切换到 B 后，A 的数据完全不可见；向 B 写入同 trackId 数据也不覆盖 A
        check(loginB.snapshot.queue.items.isEmpty()) { "后台 B 不应看到后台 A 的队列" }
        check(loginB.snapshot.searchHistory.isEmpty()) { "后台 B 不应看到后台 A 的搜索历史" }
        check(loginB.snapshot.pendingEvents.isEmpty()) { "后台 B 不应看到后台 A 的待报事件" }
        check(partitionStorage.readCachePayload(partB, "shared_track_001") == null) { "后台 B 不应读到后台 A 的同 ID 缓存" }
        check(partitionStorage.readDownloadPayload(partB, "shared_track_001") == null) { "后台 B 不应读到后台 A 的同 ID 下载" }

        coordinator.saveActiveQueue(
            QueueSnapshot(
                items = listOf(QueueItem("item-b", "shared_track_001", "Server-B-Song", "Artist-B")),
                currentIndex = 0,
            )
        )
        partitionStorage.appendSearchHistory(partB, "B专属关键词")
        partitionStorage.writeCachePayload(partB, "shared_track_001", "CACHE_FROM_B".toByteArray())
        partitionStorage.writeDownloadPayload(partB, "shared_track_001", "DOWNLOAD_FROM_B".toByteArray())
        partitionStorage.appendPendingEvent(partB, PendingPlayEvent("evt-b-1", "shared_track_001", "2026-12-19T12:05:00Z", 40_000L))

        // 验证 A 的同 trackId 数据完好无损
        check(String(partitionStorage.readCachePayload(partA, "shared_track_001")!!) == "CACHE_FROM_A")
        check(String(partitionStorage.readDownloadPayload(partA, "shared_track_001")!!) == "DOWNLOAD_FROM_A")
        check(String(partitionStorage.readCachePayload(partB, "shared_track_001")!!) == "CACHE_FROM_B")
        check(String(partitionStorage.readDownloadPayload(partB, "shared_track_001")!!) == "DOWNLOAD_FROM_B")

        // 4. 迟到响应隔离：在后台 A 发起慢搜索 -> 切到后台 B -> 放行慢响应 -> 丢弃且不污染 B
        val snapBackToA = coordinator.switchServer(profileA.instanceId)
        check(snapBackToA.queue.items.single().title == "Server-A-Song")
        check(snapBackToA.searchHistory == listOf("A专属关键词"))

        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        api.slowSearchEntered = entered
        api.slowSearchGate = release

        val pool = Executors.newFixedThreadPool(4)
        try {
            val staleFuture = pool.submit(Callable {
                coordinator.searchTracks(snapBackToA.epoch, snapBackToA.activeServer!!, "迟到关键词")
            })
            check(entered.await(3, TimeUnit.SECONDS)) { "慢搜索未进入服务端" }

            // 切换到后台 B
            val snapB = coordinator.switchServer(profileB.instanceId)
            check(snapB.activeServer?.instanceId == profileB.instanceId)

            // 放行后台 A 的迟到响应
            release.countDown()
            val staleResult = staleFuture.get(5, TimeUnit.SECONDS)
            check(staleResult is ScopedCallResult.StaleDiscarded) { "切换后台后的迟到响应必须丢弃: $staleResult" }
            check(partitionStorage.readSearchHistory(partB) == listOf("B专属关键词")) { "迟到响应不得污染后台 B 搜索历史" }
            check(partitionStorage.readSearchHistory(partA) == listOf("A专属关键词")) { "已丢弃的迟到搜索不应写入后台 A 历史" }
            api.slowSearchEntered = null
            api.slowSearchGate = null

            // 5. 同会话并发 401 续期合并（single-flight）+ 原子保存轮换凭据
            val snapAForRefresh = coordinator.switchServer(profileA.instanceId)
            api.expireAccessForA = true
            api.refreshCalls.set(0)

            val startBarrier = CountDownLatch(1)
            val tasks = (1..4).map {
                pool.submit(Callable {
                    startBarrier.await(3, TimeUnit.SECONDS)
                    coordinator.loadTracks(snapAForRefresh.epoch, snapAForRefresh.activeServer!!)
                })
            }
            startBarrier.countDown()
            val results = tasks.map { it.get(5, TimeUnit.SECONDS) }
            check(results.all { it is ScopedCallResult.Success && it.value.items.single().metadata.title.value == "Server-A-Song" }) {
                "并发续期后 4 个请求都应成功: $results"
            }
            check(api.refreshCalls.get() == 1) { "同会话并发续期必须合并为 1 次 refresh，实际=${api.refreshCalls.get()}" }
            val rotatedCreds = credStore.load(partA)
            check(rotatedCreds != null && rotatedCreds.accessToken == api.rotatedAccessForA && rotatedCreds.refreshToken == api.rotatedRefreshForA) {
                "轮换后的新凭据应原子保存"
            }

            // 6. 续期返回 401（会话撤销）时清除凭据、锁定状态并保留本地下载数据
            api.expireAccessForA = true
            api.rotatedAccessForA = "never_match_token"
            api.failRefreshWithUnauthorized = true
            val revokedRes = coordinator.loadTracks(snapAForRefresh.epoch, snapAForRefresh.activeServer!!)
            check(revokedRes is ScopedCallResult.Failure && revokedRes.reauthRequired) { "续期被拒应要求重新登录: $revokedRes" }
            check(credStore.load(partA) == null) { "续期被拒后必须清除失效凭据" }
            check(coordinator.currentSnapshot().activeServer?.health == SessionHealth.LOCKED) { "撤销后应标记锁定态" }
            check(String(partitionStorage.readDownloadPayload(partA, "shared_track_001")!!) == "DOWNLOAD_FROM_A") {
                "凭据清除不应误删原分区下载文件"
            }

            // 7. 同后台换号与并发 refreshSingleFlight 竞态回归：
            //    alice 续期中途换号登录 charlie，alice 续期返回后绝不写回旧凭据，也不污染 charlie 的 ACTIVE 状态
            val reloginAlice = coordinator.loginAndSaveServer(
                server = serverInfo("https://server-a.example", instanceId = "em_instance_aaaa1111"),
                cleartextConfirmedOrigin = null,
                username = "alice",
                password = secretPassword,
            )
            check(reloginAlice is LoginOutcome.Success)
            api.expireAccessForA = true
            api.rotatedAccessForA = "access_token_a_raced_999999"
            api.rotatedRefreshForA = "refresh_token_a_raced_999999"
            api.failRefreshWithUnauthorized = false
            val rEntered = CountDownLatch(1)
            val rGate = CountDownLatch(1)
            api.refreshEntered = rEntered
            api.refreshGate = rGate

            val racedRefreshFuture = pool.submit(Callable {
                coordinator.loadTracks(reloginAlice.snapshot.epoch, reloginAlice.snapshot.activeServer!!)
            })
            check(rEntered.await(3, TimeUnit.SECONDS)) { "alice 续期未进入" }

            // 续期进行中，同一后台换号为 charlie
            val reloginCharlie = coordinator.loginAndSaveServer(
                server = serverInfo("https://server-a.example", instanceId = "em_instance_aaaa1111"),
                cleartextConfirmedOrigin = null,
                username = "charlie",
                password = secretPassword,
            )
            check(reloginCharlie is LoginOutcome.Success)
            rGate.countDown()
            val racedOutcome = racedRefreshFuture.get(5, TimeUnit.SECONDS)
            check(racedOutcome is ScopedCallResult.StaleDiscarded) { "换号后的迟到续期应被丢弃: $racedOutcome" }
            check(credStore.load(partA) == null) { "换号后的旧账号 alice 凭据不得被迟到续期写回磁盘" }
            check(coordinator.currentSnapshot().activeServer?.account?.username == "charlie")
            check(coordinator.currentSnapshot().activeServer?.health == SessionHealth.ACTIVE) {
                "新账号 charlie 的健康态不得被旧账号续期污染"
            }
            api.refreshEntered = null
            api.refreshGate = null

            val partCharlie = reloginCharlie.snapshot.activeServer!!.partitionKey
            check(reloginCharlie.snapshot.queue.items.isEmpty()) { "同后台换号后不应看到前账号队列" }
            check(reloginCharlie.snapshot.searchHistory.isEmpty()) { "同后台换号后不应看到前账号搜索历史" }
            check(partitionStorage.readDownloadPayload(partCharlie, "shared_track_001") == null) { "同后台换号后不应看到前账号下载" }
            check(String(partitionStorage.readDownloadPayload(partA, "shared_track_001")!!) == "DOWNLOAD_FROM_A") {
                "原账号 alice 的隔离数据应保留待重登恢复"
            }

            // 8. 进程重启恢复：重新实例化 SessionCoordinator，核对 profiles.json 与加密凭据完整回读
            val restarted = SessionCoordinator(rootDir, api, credStore, partitionStorage, logger, backendIdentity = { _, _ -> true })
            val recoveredSnap = restarted.currentSnapshot()
            check(recoveredSnap.servers.size == 2) { "重启后应恢复 2 个已登录后台" }
            check(recoveredSnap.activeServer?.account?.username == "charlie") { "重启后应恢复上次活跃账号 charlie" }
            check(credStore.load(partCharlie) != null) { "重启后应能解密回读 charlie 凭据" }
        } finally {
            pool.shutdownNow()
        }

        // 9. 全流程日志零凭据泄露复检
        for (line in logSink.lines) {
            check(!line.contains(secretAccess) && !line.contains(secretRefresh) && !line.contains(secretPassword) && !line.contains("access_token_")) {
                "诊断日志发现凭据泄露: $line"
            }
        }

        println("MultiServerSessionCheck PASSED (9 scenarios)")
    } finally {
        rootDir.deleteRecursively()
    }
}
