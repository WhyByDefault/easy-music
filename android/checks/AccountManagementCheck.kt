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
import app.easymusic.android.server.ServerProbeResult
import app.easymusic.android.server.ServerProber
import app.easymusic.android.session.ApiCallResult
import app.easymusic.android.session.ApiError
import app.easymusic.android.session.LoginOutcome
import app.easymusic.android.session.ScopedCallResult
import app.easymusic.android.session.SessionApiClient
import app.easymusic.android.session.SessionCoordinator
import app.easymusic.android.session.SessionHealth
import app.easymusic.android.session.SessionStopReason
import app.easymusic.android.session.UpdateAddressOutcome
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

private class MgmtXorCipher : ByteCipher {
    override fun encrypt(plaintext: ByteArray): ByteArray =
        ByteArray(plaintext.size) { i -> (plaintext[i].toInt() xor 0x3C).toByte() }

    override fun decrypt(ciphertext: ByteArray): ByteArray =
        ByteArray(ciphertext.size) { i -> (ciphertext[i].toInt() xor 0x3C).toByte() }
}

private class MgmtLogSink : LogSink {
    val lines = java.util.Collections.synchronizedList(ArrayList<String>())
    override fun log(level: LogLevel, tag: String, message: String) {
        lines.add("[$level/$tag] $message")
    }
}

private fun assertEq(actual: Any?, expected: Any?, message: String) {
    if (actual != expected) {
        error("$message: expected=<$expected>, actual=<$actual>")
    }
}

private fun assertTrue(cond: Boolean, message: String) {
    if (!cond) error(message)
}

private fun mgmtAddr(raw: String): ServerAddress =
    (ServerAddress.parse(raw) as ServerAddressResult.Valid).address

private fun mgmtServerInfo(url: String, instanceId: String?): DetectedServer = DetectedServer(
    address = mgmtAddr(url),
    apiVersion = "v1",
    serverVersion = "0.1.0-test",
    audio = true,
    transcode = false,
    relay = false,
    instanceId = instanceId,
)

private fun mgmtSessionMeta(id: String, deviceName: String): SessionMeta = SessionMeta(
    id = id,
    transport = "bearer",
    deviceName = deviceName,
    accessExpiresAt = "2026-12-20T00:00:00Z",
    refreshExpiresAt = "2027-01-20T00:00:00Z",
    absoluteExpiresAt = "2027-06-20T00:00:00Z",
)

private fun mgmtAuthResponse(
    userId: String,
    username: String,
    role: String = "member",
    sessionId: String,
    accessToken: String,
    refreshToken: String,
): AuthSessionResponse = AuthSessionResponse(
    user = AuthUser(
        id = userId,
        username = username,
        displayName = username,
        role = role,
        status = "active",
        lastLoginAt = null,
    ),
    session = mgmtSessionMeta(sessionId, "EasyMusic Android"),
    accessToken = accessToken,
    refreshToken = refreshToken,
    csrfToken = null,
)

private class MgmtStubApiClient : SessionApiClient {
    val calledPaths = CopyOnWriteArrayList<String>()
    val loggedOutTokens = CopyOnWriteArrayList<String>()
    val revokedSessionIds = CopyOnWriteArrayList<String>()
    var loginSeq = 0
    var nextTracksError: ApiError? = null
    var nextRefreshError: ApiError? = null
    var logoutError: ApiError? = null
    var sessionsList: MutableList<SessionMeta> = mutableListOf(
        mgmtSessionMeta("sess_cur_11111111111111", "Pixel Phone"),
        mgmtSessionMeta("sess_oth_22222222222222", "Tablet Device"),
    )
    var expectedCurrentPassword: String = "OldPassword!123"
    var rotatedPasswordAccess: String = "acc_after_pw_change_999999"
    var rotatedPasswordRefresh: String = "ref_after_pw_change_999999"
    var refreshEntered: CountDownLatch? = null
    var refreshGate: CountDownLatch? = null

    override fun login(
        address: ServerAddress,
        cleartextConfirmedOrigin: String?,
        username: String,
        password: String,
        deviceName: String,
    ): ApiCallResult<AuthSessionResponse> {
        calledPaths.add("POST ${address.displayUrl}/v1/auth/login")
        loginSeq += 1
        val role = if (username == "admin") "admin" else "member"
        val userId = "uid_$username"
        val sessionId = if (username == "alice" && loginSeq == 1) {
            "sess_cur_11111111111111"
        } else {
            "sess_${username}_$loginSeq"
        }
        return ApiCallResult.Success(
            mgmtAuthResponse(
                userId = userId,
                username = username,
                role = role,
                sessionId = sessionId,
                accessToken = "acc_${username}_${loginSeq}_secret",
                refreshToken = "ref_${username}_${loginSeq}_secret",
            )
        )
    }

    override fun refresh(
        address: ServerAddress,
        cleartextConfirmedOrigin: String?,
        refreshToken: String,
    ): ApiCallResult<AuthSessionResponse> {
        calledPaths.add("POST ${address.displayUrl}/v1/auth/refresh")
        refreshEntered?.countDown()
        refreshGate?.await(5, TimeUnit.SECONDS)
        nextRefreshError?.let { return ApiCallResult.Failure(it) }
        return ApiCallResult.Success(
            mgmtAuthResponse(
                userId = "uid_alice",
                username = "alice",
                sessionId = "sess_cur_11111111111111",
                accessToken = "acc_refreshed_777777",
                refreshToken = "ref_refreshed_777777",
            )
        )
    }

    override fun me(
        address: ServerAddress,
        cleartextConfirmedOrigin: String?,
        accessToken: String,
    ): ApiCallResult<CurrentAuthResponse> {
        calledPaths.add("GET ${address.displayUrl}/v1/auth/me")
        return ApiCallResult.Success(
            CurrentAuthResponse(
                user = AuthUser("uid_alice", "alice", "alice", "member", "active", null),
                session = mgmtSessionMeta("sess_cur_11111111111111", "Pixel Phone"),
            )
        )
    }

    override fun listTracks(
        address: ServerAddress,
        cleartextConfirmedOrigin: String?,
        accessToken: String,
        limit: Int,
    ): ApiCallResult<MemberTrackPage> {
        calledPaths.add("GET ${address.displayUrl}/v1/catalog/tracks")
        nextTracksError?.let { return ApiCallResult.Failure(it) }
        return ApiCallResult.Success(MemberTrackPage(items = emptyList(), nextCursor = null, total = 0L))
    }

    override fun searchTracks(
        address: ServerAddress,
        cleartextConfirmedOrigin: String?,
        accessToken: String,
        query: String,
        limit: Int,
    ): ApiCallResult<MemberSearchPage> {
        calledPaths.add("GET ${address.displayUrl}/v1/catalog/search")
        return ApiCallResult.Success(MemberSearchPage(items = emptyList(), nextCursor = null, truncated = false))
    }

    override fun logout(
        address: ServerAddress,
        cleartextConfirmedOrigin: String?,
        accessToken: String,
    ): ApiCallResult<Unit> {
        calledPaths.add("POST ${address.displayUrl}/v1/auth/logout")
        logoutError?.let { return ApiCallResult.Failure(it) }
        loggedOutTokens.add(accessToken)
        return ApiCallResult.Success(Unit)
    }

    override fun listSessions(
        address: ServerAddress,
        cleartextConfirmedOrigin: String?,
        accessToken: String,
        limit: Int,
        cursor: String?,
    ): ApiCallResult<SessionPage> {
        calledPaths.add("GET ${address.displayUrl}/v1/auth/sessions")
        return ApiCallResult.Success(SessionPage(items = sessionsList.toList(), nextCursor = null))
    }

    override fun revokeSession(
        address: ServerAddress,
        cleartextConfirmedOrigin: String?,
        accessToken: String,
        sessionId: String,
    ): ApiCallResult<Unit> {
        calledPaths.add("DELETE ${address.displayUrl}/v1/auth/sessions/$sessionId")
        revokedSessionIds.add(sessionId)
        sessionsList.removeAll { it.id == sessionId }
        return ApiCallResult.Success(Unit)
    }

    override fun changePassword(
        address: ServerAddress,
        cleartextConfirmedOrigin: String?,
        accessToken: String,
        currentPassword: String,
        newPassword: String,
    ): ApiCallResult<AuthSessionResponse> {
        calledPaths.add("POST ${address.displayUrl}/v1/auth/password")
        if (currentPassword != expectedCurrentPassword) {
            return ApiCallResult.Failure(
                ApiError.Unauthorized(code = "invalid_credentials", detail = "当前密码不正确")
            )
        }
        expectedCurrentPassword = newPassword
        return ApiCallResult.Success(
            mgmtAuthResponse(
                userId = "uid_alice",
                username = "alice",
                sessionId = "sess_cur_11111111111111",
                accessToken = rotatedPasswordAccess,
                refreshToken = rotatedPasswordRefresh,
            )
        )
    }
}

private fun testSanitizedLoggerPasswordAndQueryRedaction() {
    val raw = "currentPassword=\"OldSecret#1234\" newPassword=\"New\\\"Escaped#9876\" current_password=OldRaw99 new_password=NewRaw88 sessionId=sess_secret_77 url=https://h.test/v1/auth/me?access_token=tok_q_123&refresh_token=ref_q_456&k=v jwt=eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiJ1c2VyIn0.signature123"
    val redacted = SanitizedLogger.redactSensitive(raw)
    for (secret in listOf("OldSecret#1234", "Escaped#9876", "OldRaw99", "NewRaw88", "sess_secret_77", "tok_q_123", "ref_q_456", "eyJhbGciOiJIUzI1NiJ9")) {
        assertTrue(!redacted.contains(secret), "脱敏函数不得泄露 $secret: $redacted")
    }
    // 验证 SanitizedLogger 禁止未知错误码与非法 requestId 直记
    val sink = MgmtLogSink()
    val logger = SanitizedLogger(sink = sink)
    logger.warn(
        event = "auth.password_change",
        errorCode = "password=OldSecret#1234",
        requestId = "req=tok_q_123 status=200",
    )
    val joined = sink.lines.joinToString("\n")
    assertTrue(joined.contains("code=unknown_error_code"), "未知错误码必须降级: $joined")
    assertTrue(joined.contains("requestId=invalid_request_id"), "非法 requestId 必须降级: $joined")
    assertTrue(!joined.contains("OldSecret#1234") && !joined.contains("tok_q_123"), "日志不得泄露敏感原文: $joined")
}

private fun testPartitionUsageSummaryAndScopedDeletion() {
    val tmp = Files.createTempDirectory("em_p2_04_storage_").toFile()
    try {
        val storage = PartitionStorage(tmp)
        val creds = CredentialStore(tmp, MgmtXorCipher(), SanitizedLogger(MgmtLogSink()))

        val srv1Alice = PartitionKey("inst_srv_1", "user_alice")
        val srv1Bob = PartitionKey("inst_srv_1", "user_bob")
        val srv2Carol = PartitionKey("inst_srv_2", "user_carol")

        storage.writeDownloadPayload(srv1Alice, "t1", ByteArray(1024) { 1 })
        storage.writeDownloadPayload(srv1Alice, "t2", ByteArray(2048) { 2 })
        storage.writeCachePayload(srv1Alice, "t1", ByteArray(512) { 3 })
        storage.writeQueue(
            srv1Alice,
            QueueSnapshot(listOf(QueueItem("q1", "t1", "Song A", "Artist A")), currentIndex = 0),
        )
        storage.appendSearchHistory(srv1Alice, "alice-query")
        storage.appendPendingEvent(srv1Alice, PendingPlayEvent("ev-a1", "t1", "2026-12-19T10:00:00Z", 45_000L))
        storage.appendPendingEvent(srv1Alice, PendingPlayEvent("ev-a2", "t2", "2026-12-19T10:05:00Z", 60_000L))
        creds.save(srv1Alice, StoredCredentials("acc_a", "ref_a", "sess_a", "2026-12-20T00:00:00Z", "2027-01-20T00:00:00Z", "2027-06-20T00:00:00Z"))

        storage.writeDownloadPayload(srv1Bob, "t1", ByteArray(4096) { 4 })
        storage.writeCachePayload(srv1Bob, "t1", ByteArray(256) { 5 })
        storage.appendSearchHistory(srv1Bob, "bob-query")
        storage.appendPendingEvent(srv1Bob, PendingPlayEvent("ev-b1", "t1", "2026-12-19T11:00:00Z", 35_000L))
        creds.save(srv1Bob, StoredCredentials("acc_b", "ref_b", "sess_b", "2026-12-20T00:00:00Z", "2027-01-20T00:00:00Z", "2027-06-20T00:00:00Z"))

        storage.writeDownloadPayload(srv2Carol, "t1", ByteArray(8192) { 6 })
        storage.appendPendingEvent(srv2Carol, PendingPlayEvent("ev-c1", "t1", "2026-12-19T12:00:00Z", 50_000L))
        creds.save(srv2Carol, StoredCredentials("acc_c", "ref_c", "sess_c", "2026-12-20T00:00:00Z", "2027-01-20T00:00:00Z", "2027-06-20T00:00:00Z"))

        val aliceSummary = storage.summarizePartition(srv1Alice)
        assertEq(aliceSummary.downloadFileCount, 2, "Alice 下载数量")
        assertEq(aliceSummary.downloadBytes, 3072L, "Alice 下载字节")
        assertEq(aliceSummary.cacheBytes, 512L, "Alice 缓存字节")
        assertEq(aliceSummary.pendingEventCount, 2, "Alice 待报事件数")
        assertEq(aliceSummary.queueItemCount, 1, "Alice 队列曲目数")
        assertEq(aliceSummary.searchHistoryCount, 1, "Alice 搜索历史数")

        val srv1Summary = storage.summarizeServer("inst_srv_1")
        assertEq(srv1Summary.accountPartitionCount, 2, "srv1 应汇总两个历史账号分区")
        assertEq(srv1Summary.downloadFileCount, 3, "srv1 合计下载数量")
        assertEq(srv1Summary.downloadBytes, 7168L, "srv1 合计下载字节")
        assertEq(srv1Summary.cacheBytes, 768L, "srv1 合计缓存字节")
        assertEq(srv1Summary.pendingEventCount, 3, "srv1 合计待报事件数")

        assertTrue(storage.deletePartition(srv1Alice), "删除 Alice 分区应成功")
        creds.clear(srv1Alice)

        assertEq(storage.summarizePartition(srv1Alice).downloadFileCount, 0, "Alice 删除后下载数归零")
        assertEq(storage.readPendingEvents(srv1Alice).size, 0, "Alice 删除后待办归零")
        assertEq(creds.load(srv1Alice), null, "Alice 凭据应已清除")

        assertEq(storage.readDownloadPayload(srv1Bob, "t1")?.size, 4096, "同后台 Bob 下载应完好")
        assertEq(storage.readPendingEvents(srv1Bob).size, 1, "同后台 Bob 待办应完好")
        assertTrue(creds.load(srv1Bob) != null, "同后台 Bob 凭据应完好")
        assertEq(storage.readDownloadPayload(srv2Carol, "t1")?.size, 8192, "他后台 Carol 下载应完好")

        assertTrue(storage.deleteServerPartitions("inst_srv_1"), "删除 srv1 所有分区应成功")
        creds.clearServer("inst_srv_1")

        assertEq(storage.summarizeServer("inst_srv_1").accountPartitionCount, 0, "srv1 删除后分区数归零")
        assertEq(storage.readDownloadPayload(srv1Bob, "t1"), null, "srv1 删除后 Bob 下载应清除")
        assertEq(creds.load(srv1Bob), null, "srv1 删除后 Bob 凭据应清除")

        assertEq(storage.readDownloadPayload(srv2Carol, "t1")?.size, 8192, "删除 srv1 不得影响 srv2 Carol 下载")
        assertEq(storage.readPendingEvents(srv2Carol).size, 1, "删除 srv1 不得影响 srv2 Carol 待办")
        assertTrue(creds.load(srv2Carol) != null, "删除 srv1 不得影响 srv2 Carol 凭据")
    } finally {
        tmp.deleteRecursively()
    }
}

private fun testAddressChangeSameInstanceAndDifferentInstance() {
    val tmp = Files.createTempDirectory("em_p2_04_addr_").toFile()
    try {
        val sink = MgmtLogSink()
        val logger = SanitizedLogger(sink)
        val api = MgmtStubApiClient()
        val creds = CredentialStore(tmp, MgmtXorCipher(), logger)
        val storage = PartitionStorage(tmp)
        val stopped = CopyOnWriteArrayList<Pair<PartitionKey, SessionStopReason>>()
        val coord = SessionCoordinator(
            rootDir = tmp,
            apiClient = api,
            credentialStore = creds,
            partitionStorage = storage,
            logger = logger,
            onSessionStopped = { key, reason -> stopped.add(key to reason) },
            backendIdentity = { _, _ -> true },
        )

        val srv1Old = mgmtServerInfo("https://old.example:8443", "inst_same_1")
        val login = coord.loginAndSaveServer(srv1Old, null, "alice", "OldPassword!123")
        assertTrue(login is LoginOutcome.Success, "初始登录应成功")
        val aliceKey = PartitionKey("inst_same_1", "uid_alice")
        storage.writeDownloadPayload(aliceKey, "trk1", "offline-audio".toByteArray())
        coord.saveActiveQueue(QueueSnapshot(listOf(QueueItem("i1", "trk1", "Track 1", "A")), 0))

        // 1. 不同实例必须拒绝，原后台与凭据纹丝不动
        val diffRes = coord.updateServerAddress(
            instanceId = "inst_same_1",
            detected = mgmtServerInfo("https://other.example:8443", "inst_other_999"),
            cleartextConfirmedOrigin = null,
        )
        assertTrue(diffRes is UpdateAddressOutcome.DifferentInstance, "不同实例改址必须返回 DifferentInstance")
        assertEq(coord.currentSnapshot().activeServer?.address?.displayUrl, "https://old.example:8443", "不同实例不得覆盖原地址")
        assertEq(coord.currentSnapshot().activeServer?.health, SessionHealth.ACTIVE, "不同实例拒绝后原会话保持 ACTIVE")
        assertTrue(creds.load(aliceKey) != null, "不同实例拒绝后原凭据保持完整")

        // 2. 缺少 instanceId 拒绝
        val missingIdRes = coord.updateServerAddress(
            instanceId = "inst_same_1",
            detected = mgmtServerInfo("https://new.example:9443", null),
            cleartextConfirmedOrigin = null,
        )
        assertTrue(missingIdRes is UpdateAddressOutcome.Rejected, "缺少 instanceId 必须拒绝改址")

        // 3. 同实例改用 HTTP 但未确认新源必须拦截
        val httpUnconfirmed = coord.updateServerAddress(
            instanceId = "inst_same_1",
            detected = mgmtServerInfo("http://192.168.1.50:8080", "inst_same_1"),
            cleartextConfirmedOrigin = null,
        )
        assertTrue(httpUnconfirmed is UpdateAddressOutcome.CleartextConfirmationRequired, "明文新源未确认必须拒绝")

        // 4. 同实例确认新地址：更新地址、清旧凭据、置 REAUTH_REQUIRED、保留离线数据，重登原账号恢复
        val beforeEpoch = coord.currentEpoch()
        val sameRes = coord.updateServerAddress(
            instanceId = "inst_same_1",
            detected = mgmtServerInfo("http://192.168.1.50:8080/music", "inst_same_1"),
            cleartextConfirmedOrigin = "http://192.168.1.50:8080",
        )
        assertTrue(sameRes is UpdateAddressOutcome.UpdatedReauthRequired, "同实例改址应返回 UpdatedReauthRequired")
        val updatedSnap = (sameRes as UpdateAddressOutcome.UpdatedReauthRequired).snapshot
        assertEq(updatedSnap.activeServer?.address?.displayUrl, "http://192.168.1.50:8080/music", "地址应更新为新址")
        assertEq(updatedSnap.activeServer?.health, SessionHealth.REAUTH_REQUIRED, "改址后应要求重新登录")
        assertEq(creds.load(aliceKey), null, "改址后应清除旧凭据，避免向新址发送旧令牌")
        assertTrue(coord.currentEpoch() > beforeEpoch, "改址应递增 epoch")
        assertTrue(stopped.any { it.first == aliceKey && it.second == SessionStopReason.ADDRESS_CHANGED }, "改址应触发停止回调")
        // REAUTH_REQUIRED 保留离线数据可读
        assertEq(coord.readActiveDownloadPayload("trk1")?.decodeToString(), "offline-audio", "REAUTH_REQUIRED 期间离线下载仍可读")

        // 4b. 冷重启回读：新地址与 REAUTH_REQUIRED 应持久保留
        val coldAfterAddr = SessionCoordinator(tmp, api, creds, storage, logger, backendIdentity = { _, _ -> true })
        assertEq(coldAfterAddr.currentSnapshot().activeServer?.address?.displayUrl, "http://192.168.1.50:8080/music", "冷重启后应回读新地址")
        assertEq(coldAfterAddr.currentSnapshot().activeServer?.health, SessionHealth.REAUTH_REQUIRED, "冷重启后应回读 REAUTH_REQUIRED")

        // 5. 重登前核验实例防地址复用：若原地址被异实例占用，必须拒绝发凭据
        val hijackedProber = object : ServerProber {
            override fun probe(address: ServerAddress, cleartextConfirmedOrigin: String?) =
                ServerProbeResult.Compatible(mgmtServerInfo(address.displayUrl, "inst_hijacked_other"))
        }
        val loginCallsBefore = api.calledPaths.count { it.contains("/v1/auth/login") }
        val hijackedRelogin = coord.reloginServer("inst_same_1", "alice", "OldPassword!123", prober = hijackedProber)
        assertTrue(hijackedRelogin is LoginOutcome.Failure, "原地址被异实例复用时重登必须拒绝")
        assertEq(api.calledPaths.count { it.contains("/v1/auth/login") }, loginCallsBefore, "异实例复用时绝不得发送凭据")

        // 使用新地址重新登录原账号（同实例探测通过），恢复 ACTIVE 与原分区数据
        val matchingProber = object : ServerProber {
            override fun probe(address: ServerAddress, cleartextConfirmedOrigin: String?) =
                ServerProbeResult.Compatible(mgmtServerInfo(address.displayUrl, "inst_same_1"))
        }
        val relogin = coord.reloginServer("inst_same_1", "alice", "OldPassword!123", prober = matchingProber)
        assertTrue(relogin is LoginOutcome.Success, "改址后重登原账号应成功")
        val restored = (relogin as LoginOutcome.Success).snapshot
        assertEq(restored.activeServer?.health, SessionHealth.ACTIVE, "重登后应恢复 ACTIVE")
        assertEq(restored.queue.items.size, 1, "重登原账号应恢复原队列")
        assertEq(coord.readActiveDownloadPayload("trk1")?.decodeToString(), "offline-audio", "重登原账号应恢复原下载")

        // 6. 安全回归：SIGNED_OUT 锁定态下执行同实例改址，绝不得降级解锁为 REAUTH_REQUIRED！
        coord.logoutServer("inst_same_1")
        assertEq(coord.currentSnapshot().activeServer?.health, SessionHealth.SIGNED_OUT, "退出后应为 SIGNED_OUT")
        val addrWhileLocked = coord.updateServerAddress(
            instanceId = "inst_same_1",
            detected = mgmtServerInfo("http://192.168.1.50:8080/music", "inst_same_1"),
            cleartextConfirmedOrigin = "http://192.168.1.50:8080",
        )
        assertTrue(addrWhileLocked is UpdateAddressOutcome.UpdatedReauthRequired, "改址本身应允许更新地址")
        assertEq(coord.currentSnapshot().activeServer?.health, SessionHealth.SIGNED_OUT, "锁定态改址严禁免密解锁为 REAUTH_REQUIRED")
        assertEq(coord.readActiveDownloadPayload("trk1"), null, "锁定态改址后离线数据必须继续锁定")
    } finally {
        tmp.deleteRecursively()
    }
}

private fun testLogoutSwitchAccountAndReloginLocking() {
    val tmp = Files.createTempDirectory("em_p2_04_logout_").toFile()
    try {
        val sink = MgmtLogSink()
        val logger = SanitizedLogger(sink)
        val api = MgmtStubApiClient()
        val creds = CredentialStore(tmp, MgmtXorCipher(), logger)
        val storage = PartitionStorage(tmp)
        val stopped = CopyOnWriteArrayList<Pair<PartitionKey, SessionStopReason>>()
        val coord = SessionCoordinator(
            rootDir = tmp,
            apiClient = api,
            credentialStore = creds,
            partitionStorage = storage,
            logger = logger,
            onSessionStopped = { key, reason -> stopped.add(key to reason) },
            backendIdentity = { _, _ -> true },
        )

        val srv = mgmtServerInfo("https://srv.example", "inst_1")
        assertTrue(coord.loginAndSaveServer(srv, null, "alice", "OldPassword!123") is LoginOutcome.Success, "Alice 登录应成功")
        val aliceKey = PartitionKey("inst_1", "uid_alice")
        storage.writeDownloadPayload(aliceKey, "t1", "alice-dl".toByteArray())
        storage.appendSearchHistory(aliceKey, "alice-term")
        storage.appendPendingEvent(aliceKey, PendingPlayEvent("ev1", "t1", "2026-12-19T10:00:00Z", 40_000L))
        coord.saveActiveQueue(QueueSnapshot(listOf(QueueItem("qa", "t1", "Alice Track", "A")), 0))

        // 退出登录：调用远程 logout，清除凭据，锁定本机数据但不删文件
        val logout = coord.logoutServer("inst_1")
        assertTrue(logout.remoteRevoked, "在线退出应调用服务端 logout")
        assertEq(api.loggedOutTokens.size, 1, "服务端应收到一次 logout")
        assertEq(creds.load(aliceKey), null, "退出后本地加密凭据必须清除")
        assertEq(logout.snapshot.activeServer?.health, SessionHealth.SIGNED_OUT, "退出后状态应为 SIGNED_OUT")
        assertTrue(logout.snapshot.queue.items.isEmpty(), "SIGNED_OUT 锁定态快照不得暴露原账号队列")
        assertTrue(logout.snapshot.searchHistory.isEmpty(), "SIGNED_OUT 锁定态快照不得暴露原账号搜索历史")
        assertTrue(logout.snapshot.pendingEvents.isEmpty(), "SIGNED_OUT 锁定态快照不得暴露原账号待办")
        assertEq(coord.readActiveDownloadPayload("t1"), null, "SIGNED_OUT 锁定态不得读取原账号离线下载")
        assertTrue(stopped.any { it.first == aliceKey && it.second == SessionStopReason.LOGOUT }, "退出应触发停止回调")
        // 磁盘文件仍完整保留且冷重启后维持 SIGNED_OUT 锁定
        assertEq(storage.summarizePartition(aliceKey).downloadFileCount, 1, "退出不删本地分区文件")
        val coldSignedOut = SessionCoordinator(tmp, api, creds, storage, logger, backendIdentity = { _, _ -> true })
        assertEq(coldSignedOut.currentSnapshot().activeServer?.health, SessionHealth.SIGNED_OUT, "冷重启后退出锁定必须保持")
        assertEq(coldSignedOut.readActiveDownloadPayload("t1"), null, "冷重启后退出锁定态不得读离线下载")

        // 同后台换号登录 Bob
        val bobLogin = coord.reloginServer("inst_1", "bob", "BobPass!1234")
        assertTrue(bobLogin is LoginOutcome.Success, "同后台换号 Bob 应成功")
        val bobSnap = (bobLogin as LoginOutcome.Success).snapshot
        assertEq(bobSnap.activeServer?.account?.username, "bob", "当前账号应切换为 bob")
        assertTrue(bobSnap.queue.items.isEmpty(), "Bob 不得看到 Alice 队列")
        assertEq(coord.readActiveDownloadPayload("t1"), null, "Bob 不得读到 Alice 下载")
        storage.appendSearchHistory(PartitionKey("inst_1", "uid_bob"), "bob-term")

        // 再次登录回 Alice：恢复 Alice 分区且不混入 Bob 数据
        val aliceBack = coord.reloginServer("inst_1", "alice", "OldPassword!123")
        assertTrue(aliceBack is LoginOutcome.Success, "原账号 Alice 重登应成功")
        val aliceRestored = (aliceBack as LoginOutcome.Success).snapshot
        assertEq(aliceRestored.activeServer?.health, SessionHealth.ACTIVE, "Alice 重登后应解锁为 ACTIVE")
        assertEq(aliceRestored.queue.items.map { it.title }, listOf("Alice Track"), "Alice 队列应完整恢复")
        assertEq(aliceRestored.searchHistory, listOf("alice-term"), "Alice 搜索历史应完整恢复且不含 bob-term")
        assertEq(aliceRestored.pendingEvents.size, 1, "Alice 待报事件应完整恢复")
        assertEq(coord.readActiveDownloadPayload("t1")?.decodeToString(), "alice-dl", "Alice 离线下载应完整恢复")
    } finally {
        tmp.deleteRecursively()
    }
}

private fun testExpired401VsExplicitRevocationOfflinePolicy() {
    val tmp = Files.createTempDirectory("em_p2_04_401_").toFile()
    try {
        val logger = SanitizedLogger(MgmtLogSink())
        val api = MgmtStubApiClient()
        val creds = CredentialStore(tmp, MgmtXorCipher(), logger)
        val storage = PartitionStorage(tmp)
        val stopped = CopyOnWriteArrayList<Pair<PartitionKey, SessionStopReason>>()
        val coord = SessionCoordinator(
            rootDir = tmp,
            apiClient = api,
            credentialStore = creds,
            partitionStorage = storage,
            logger = logger,
            onSessionStopped = { key, reason -> stopped.add(key to reason) },
            backendIdentity = { _, _ -> true },
        )

        val srv = mgmtServerInfo("https://srv.example", "inst_401")
        assertTrue(coord.loginAndSaveServer(srv, null, "alice", "OldPassword!123") is LoginOutcome.Success, "登录应成功")
        val key = PartitionKey("inst_401", "uid_alice")
        storage.writeDownloadPayload(key, "t1", "my-offline".toByteArray())

        // 1. 原因不明 401（续期也返回 unauthorized）-> REAUTH_REQUIRED，停联网但保留离线下载可读
        api.nextTracksError = ApiError.Unauthorized("unauthorized", "未知 401")
        api.nextRefreshError = ApiError.Unauthorized("unauthorized", "续期未知 401")
        val snap1 = coord.currentSnapshot()
        val res1 = coord.loadTracks(snap1.epoch, snap1.activeServer!!)
        assertTrue(res1 is ScopedCallResult.Failure && res1.reauthRequired, "未知 401 应要求重新登录")
        assertEq(coord.currentSnapshot().activeServer?.health, SessionHealth.REAUTH_REQUIRED, "未知 401 应置 REAUTH_REQUIRED")
        assertEq(coord.readActiveDownloadPayload("t1")?.decodeToString(), "my-offline", "REAUTH_REQUIRED 时已有下载仍可播放")

        // 重新登录恢复 ACTIVE
        api.nextTracksError = null
        api.nextRefreshError = null
        assertTrue(coord.reloginServer("inst_401", "alice", "OldPassword!123") is LoginOutcome.Success, "重登应成功")

        // 2. 明确撤销（session_revoked）-> LOCKED，触发停止回调并锁定离线数据
        api.nextTracksError = ApiError.Unauthorized("session_revoked", "会话已撤销")
        val snap2 = coord.currentSnapshot()
        val res2 = coord.loadTracks(snap2.epoch, snap2.activeServer!!)
        assertTrue(res2 is ScopedCallResult.Failure && res2.reauthRequired, "明确撤销应拒绝")
        assertEq(coord.currentSnapshot().activeServer?.health, SessionHealth.LOCKED, "明确撤销应置 LOCKED")
        assertEq(coord.readActiveDownloadPayload("t1"), null, "明确撤销后必须锁定本机离线数据")
        assertTrue(stopped.any { it.first == key && it.second == SessionStopReason.REVOKED }, "明确撤销应触发停止回调")
        // 磁盘文件未被误删，重登原账号可解锁恢复
        assertEq(storage.summarizePartition(key).downloadFileCount, 1, "明确撤销只锁定不误删磁盘下载")
    } finally {
        tmp.deleteRecursively()
    }
}

private fun testSessionListingRevocationAndPasswordChange() {
    val tmp = Files.createTempDirectory("em_p2_04_sess_").toFile()
    try {
        val sink = MgmtLogSink()
        val logger = SanitizedLogger(sink)
        val api = MgmtStubApiClient()
        val creds = CredentialStore(tmp, MgmtXorCipher(), logger)
        val storage = PartitionStorage(tmp)
        val stopped = CopyOnWriteArrayList<Pair<PartitionKey, SessionStopReason>>()
        val coord = SessionCoordinator(
            rootDir = tmp,
            apiClient = api,
            credentialStore = creds,
            partitionStorage = storage,
            logger = logger,
            onSessionStopped = { key, reason -> stopped.add(key to reason) },
            backendIdentity = { _, _ -> true },
        )

        val srv = mgmtServerInfo("https://srv.example", "inst_sess")
        assertTrue(coord.loginAndSaveServer(srv, null, "alice", "OldPassword!123") is LoginOutcome.Success, "登录应成功")
        val key = PartitionKey("inst_sess", "uid_alice")

        // 1. 列出设备会话
        val snap = coord.currentSnapshot()
        assertEq(snap.activeServer?.currentSessionId, "sess_cur_11111111111111", "应记录当前非敏感 sessionId")
        val listRes = coord.listActiveSessions(snap.epoch, snap.activeServer!!)
        assertTrue(listRes is ScopedCallResult.Success, "列出设备应成功")
        assertEq((listRes as ScopedCallResult.Success).value.items.size, 2, "应返回 2 个设备会话")

        // 2. 撤销其他设备：当前设备保持 ACTIVE
        val revOther = coord.revokeSession(snap.epoch, snap.activeServer!!, "sess_oth_22222222222222")
        assertTrue(revOther is ScopedCallResult.Success, "撤销其他设备应成功")
        assertEq((revOther as ScopedCallResult.Success).value.revokedCurrentSession, false, "撤销他机不应标记撤销本机")
        assertEq(coord.currentSnapshot().activeServer?.health, SessionHealth.ACTIVE, "撤销他机后本机保持 ACTIVE")

        // 3. 改密输入错误当前密码（401 invalid_credentials）：不得清除或锁定当前会话！
        val badPw = coord.changeOwnPassword(snap.epoch, snap.activeServer!!, "WrongCurrent!999", "NewStrongPass!456")
        assertTrue(badPw is ScopedCallResult.Failure && !badPw.reauthRequired, "当前密码错误不应触发会话失效")
        assertEq(coord.currentSnapshot().activeServer?.health, SessionHealth.ACTIVE, "当前密码错误后会话保持 ACTIVE")
        assertTrue(creds.load(key) != null, "当前密码错误不得删除本地凭据")

        // 4. 改密成功：原子轮换凭据，当前设备继续可用
        val okPw = coord.changeOwnPassword(snap.epoch, snap.activeServer!!, "OldPassword!123", "NewStrongPass!456")
        assertTrue(okPw is ScopedCallResult.Success, "正确当前密码改密应成功")
        val rotated = creds.load(key)
        assertEq(rotated?.accessToken, api.rotatedPasswordAccess, "改密后应原子保存新 accessToken")
        assertEq(rotated?.refreshToken, api.rotatedPasswordRefresh, "改密后应原子保存新 refreshToken")
        assertEq(coord.currentSnapshot().activeServer?.health, SessionHealth.ACTIVE, "改密后当前设备保持 ACTIVE")

        // 5. 撤销当前设备：清除凭据、置 LOCKED、触发停止回调
        val curSnap = coord.currentSnapshot()
        val revCur = coord.revokeSession(curSnap.epoch, curSnap.activeServer!!, "sess_cur_11111111111111")
        assertTrue(revCur is ScopedCallResult.Success, "撤销当前设备应成功")
        assertEq((revCur as ScopedCallResult.Success).value.revokedCurrentSession, true, "应识别撤销了当前设备")
        assertEq(coord.currentSnapshot().activeServer?.health, SessionHealth.LOCKED, "撤销当前设备应置 LOCKED")
        assertEq(creds.load(key), null, "撤销当前设备后本地凭据应清除")
        assertTrue(stopped.any { it.first == key && it.second == SessionStopReason.REVOKED }, "撤销当前设备应触发停止回调")

        // 验证日志零凭据/零密码泄漏
        val allLogs = sink.lines.joinToString("\n")
        for (secret in listOf("OldPassword!123", "NewStrongPass!456", "WrongCurrent!999", api.rotatedPasswordAccess, api.rotatedPasswordRefresh)) {
            assertTrue(!allLogs.contains(secret), "日志不得包含敏感值 $secret")
        }
    } finally {
        tmp.deleteRecursively()
    }
}

private fun testRemoveAccountDataDeleteServerAndAdminBoundary() {
    val tmp = Files.createTempDirectory("em_p2_04_del_").toFile()
    try {
        val logger = SanitizedLogger(MgmtLogSink())
        val api = MgmtStubApiClient()
        val creds = CredentialStore(tmp, MgmtXorCipher(), logger)
        val storage = PartitionStorage(tmp)
        val stopped = CopyOnWriteArrayList<Pair<PartitionKey, SessionStopReason>>()
        val coord = SessionCoordinator(
            rootDir = tmp,
            apiClient = api,
            credentialStore = creds,
            partitionStorage = storage,
            logger = logger,
            onSessionStopped = { key, reason -> stopped.add(key to reason) },
            backendIdentity = { _, _ -> true },
        )

        val srv1 = mgmtServerInfo("https://srv1.example", "inst_d1")
        val srv2 = mgmtServerInfo("https://srv2.example", "inst_d2")

        // 在 srv1 登录 admin（同时验证管理员授权边界）并写入本地数据
        assertTrue(coord.loginAndSaveServer(srv1, null, "admin", "OldPassword!123") is LoginOutcome.Success, "srv1 admin 登录")
        val srv1Admin = PartitionKey("inst_d1", "uid_admin")
        storage.writeDownloadPayload(srv1Admin, "t1", ByteArray(1500) { 1 })
        storage.appendPendingEvent(srv1Admin, PendingPlayEvent("e-admin", "t1", "2026-12-19T08:00:00Z", 31_000L))

        // 在 srv1 换号为 bob 并写入本地数据
        assertTrue(coord.reloginServer("inst_d1", "bob", "BobPass!1234") is LoginOutcome.Success, "srv1 bob 登录")
        val srv1Bob = PartitionKey("inst_d1", "uid_bob")
        storage.writeDownloadPayload(srv1Bob, "t2", ByteArray(2500) { 2 })
        storage.appendPendingEvent(srv1Bob, PendingPlayEvent("e-bob", "t2", "2026-12-19T09:00:00Z", 42_000L))

        // 在 srv2 登录 carol 并写入本地数据
        assertTrue(coord.loginAndSaveServer(srv2, null, "carol", "CarolPass!123") is LoginOutcome.Success, "srv2 carol 登录")
        val srv2Carol = PartitionKey("inst_d2", "uid_carol")
        storage.writeDownloadPayload(srv2Carol, "t1", ByteArray(3500) { 3 })
        storage.appendPendingEvent(srv2Carol, PendingPlayEvent("e-carol", "t1", "2026-12-19T10:00:00Z", 55_000L))

        // 切回 srv1（当前账号 bob），验证删除前统计
        coord.switchServer("inst_d1")
        val bobUsage = coord.inspectAccountStorage("inst_d1", "uid_bob")
        assertEq(bobUsage.downloadFileCount, 1, "Bob 单账号下载数")
        assertEq(bobUsage.downloadBytes, 2500L, "Bob 单账号下载字节")
        assertEq(bobUsage.pendingEventCount, 1, "Bob 单账号待办数")

        val srv1Usage = coord.inspectServerStorage("inst_d1")
        assertEq(srv1Usage.accountPartitionCount, 2, "srv1 汇总 2 个历史账号分区")
        assertEq(srv1Usage.downloadFileCount, 2, "srv1 汇总 2 个下载文件")
        assertEq(srv1Usage.downloadBytes, 4000L, "srv1 汇总 4000 字节下载")
        assertEq(srv1Usage.pendingEventCount, 2, "srv1 汇总 2 条待报事件")

        // 1. 仅移除 srv1 上 bob 的账号数据：admin 分区与 srv2 carol 均保留
        val remBob = coord.removeAccountData("inst_d1", "uid_bob")
        assertTrue(remBob.removed, "移除 bob 账号数据应成功")
        assertEq(remBob.snapshot.activeServer?.health, SessionHealth.SIGNED_OUT, "移除当前账号数据后后台置 SIGNED_OUT")
        assertEq(storage.summarizePartition(srv1Bob).downloadFileCount, 0, "bob 下载应已清除")
        assertEq(storage.summarizePartition(srv1Admin).downloadFileCount, 1, "同后台 admin 分区不得被误删")
        assertEq(storage.summarizePartition(srv2Carol).downloadFileCount, 1, "他后台 carol 分区不得被误删")
        assertTrue(stopped.any { it.first == srv1Bob && it.second == SessionStopReason.ACCOUNT_REMOVED }, "移除当前账号数据应触发停止回调")

        // 2. 删除整个 srv1 后台：清除 srv1 下所有账号（含残留的 admin 分区），切到 srv2，srv2 carol 完好
        val delSrv1 = coord.deleteServer("inst_d1")
        assertTrue(delSrv1.deleted, "删除 srv1 后台应成功")
        assertEq(delSrv1.snapshot.servers.map { it.instanceId }, listOf("inst_d2"), "剩余后台应只有 srv2")
        assertEq(delSrv1.snapshot.activeServer?.instanceId, "inst_d2", "活跃后台应自动切到 srv2")
        assertEq(storage.summarizeServer("inst_d1").accountPartitionCount, 0, "srv1 全部分区应已清除")
        assertEq(storage.readDownloadPayload(srv2Carol, "t1")?.size, 3500, "srv2 carol 下载必须完好")
        assertEq(storage.readPendingEvents(srv2Carol).size, 1, "srv2 carol 待办必须完好")
        assertTrue(creds.load(srv2Carol) != null, "srv2 carol 凭据必须完好")

        // 3. 验证管理员授权边界：客户端全程零 /v1/admin/ 请求
        assertTrue(api.calledPaths.none { it.contains("/v1/admin") }, "Android 客户端绝不得调用 /v1/admin/* 接口: ${api.calledPaths}")

        // 4. 冷重启回读：删除 srv1 后重启仅剩 srv2 且数据完好
        val coldAfterDelete = SessionCoordinator(tmp, api, creds, storage, logger, backendIdentity = { _, _ -> true })
        assertEq(coldAfterDelete.currentSnapshot().servers.map { it.instanceId }, listOf("inst_d2"), "冷重启后应仅剩 srv2")
        assertEq(coldAfterDelete.readActiveDownloadPayload("t1")?.size, 3500, "冷重启后 srv2 carol 下载仍完好")
    } finally {
        tmp.deleteRecursively()
    }
}

private fun testConcurrentLogoutDuringInFlightRefreshCannotReviveSession() {
    val tmp = Files.createTempDirectory("em_p2_04_race_").toFile()
    val pool = Executors.newSingleThreadExecutor()
    try {
        val logger = SanitizedLogger(MgmtLogSink())
        val api = MgmtStubApiClient()
        val creds = CredentialStore(tmp, MgmtXorCipher(), logger)
        val storage = PartitionStorage(tmp)
        val coord = SessionCoordinator(tmp, api, creds, storage, logger, backendIdentity = { _, _ -> true })

        val srv = mgmtServerInfo("https://race.example", "inst_race")
        assertTrue(coord.loginAndSaveServer(srv, null, "alice", "OldPassword!123") is LoginOutcome.Success, "登录应成功")
        val aliceKey = PartitionKey("inst_race", "uid_alice")

        // 触发 401 -> 进入 refresh 并阻塞在 refreshGate
        api.nextTracksError = ApiError.Unauthorized("session_expired", "访问令牌已过期")
        api.refreshEntered = CountDownLatch(1)
        api.refreshGate = CountDownLatch(1)
        val snap = coord.currentSnapshot()
        val fut = pool.submit<ScopedCallResult<MemberTrackPage>> {
            coord.loadTracks(snap.epoch, snap.activeServer!!)
        }
        assertTrue(api.refreshEntered!!.await(5, TimeUnit.SECONDS), "应进入 refreshSingleFlight")

        // 在续期挂起期间用户主动退出登录
        coord.logoutServer("inst_race")
        assertEq(coord.currentSnapshot().activeServer?.health, SessionHealth.SIGNED_OUT, "退出后应立即置 SIGNED_OUT")
        assertEq(creds.load(aliceKey), null, "退出后凭据应已清除")

        // 放行迟到的 refresh 成功响应：绝不得将旧凭据写回或把 SIGNED_OUT 复活为 ACTIVE！
        api.refreshGate!!.countDown()
        val res = fut.get(5, TimeUnit.SECONDS)
        assertTrue(res !is ScopedCallResult.Success, "并发退出后迟到续期不得成功")
        assertEq(coord.currentSnapshot().activeServer?.health, SessionHealth.SIGNED_OUT, "迟到续期严禁复活 SIGNED_OUT 会话")
        assertEq(creds.load(aliceKey), null, "迟到续期严禁把凭据重新写回磁盘")
    } finally {
        pool.shutdownNow()
        tmp.deleteRecursively()
    }
}

fun main() {
    testSanitizedLoggerPasswordAndQueryRedaction()
    testPartitionUsageSummaryAndScopedDeletion()
    testAddressChangeSameInstanceAndDifferentInstance()
    testLogoutSwitchAccountAndReloginLocking()
    testExpired401VsExplicitRevocationOfflinePolicy()
    testSessionListingRevocationAndPasswordChange()
    testRemoveAccountDataDeleteServerAndAdminBoundary()
    testConcurrentLogoutDuringInFlightRefreshCannotReviveSession()
    println("AccountManagementCheck: all 8 scenarios passed")
}
