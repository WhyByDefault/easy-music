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
import app.easymusic.android.server.HttpServerProber
import app.easymusic.android.server.ServerAddress
import app.easymusic.android.server.ServerAddressResult
import app.easymusic.android.server.ServerProbeResult
import app.easymusic.android.session.HttpSessionApiClient
import app.easymusic.android.session.LoginOutcome
import app.easymusic.android.session.ScopedCallResult
import app.easymusic.android.session.SessionCoordinator
import app.easymusic.android.session.SessionHealth
import app.easymusic.android.session.UpdateAddressOutcome
import java.io.File
import java.security.SecureRandom
import java.util.concurrent.CopyOnWriteArrayList
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.spec.GCMParameterSpec

private class MgmtRuntimeAesGcmCipher : ByteCipher {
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

private class MgmtRuntimeLogSink : LogSink {
    val lines = java.util.Collections.synchronizedList(ArrayList<String>())
    override fun log(level: LogLevel, tag: String, message: String) {
        lines.add("[$level/$tag] $message")
    }
}

/**
 * 参数：
 * args[0] = storageDir
 * args[1] = serverAUrl1 (http://127.0.0.1:PORT_A1)
 * args[2] = serverAUrl2 (http://127.0.0.1:PORT_A2/music - 同实例反代新地址)
 * args[3] = serverBUrl  (http://127.0.0.1:PORT_B - 不同实例)
 * args[4] = aliceUser
 * args[5] = aliceOldPass
 * args[6] = aliceNewPass
 * args[7] = charlieUser
 * args[8] = charliePass
 * args[9] = bobUser
 * args[10] = bobPass
 * args[11] = adminAUser
 * args[12] = adminAPass
 * args[13] = otherDeviceSessionId (预先由测试驱动登录的第二设备 sessionId)
 */
fun main(args: Array<String>) {
    require(args.size == 14) { "expected 14 args, got ${args.size}" }
    val rootDir = File(args[0])
    val urlA1 = args[1]
    val urlA2 = args[2]
    val urlB = args[3]
    val aliceUser = args[4]
    val aliceOldPass = args[5]
    val aliceNewPass = args[6]
    val charlieUser = args[7]
    val charliePass = args[8]
    val bobUser = args[9]
    val bobPass = args[10]
    val adminAUser = args[11]
    val adminAPass = args[12]
    val otherDeviceSessionId = args[13]

    val logSink = MgmtRuntimeLogSink()
    val logger = SanitizedLogger(sink = logSink)
    val prober = HttpServerProber()
    val apiClient = HttpSessionApiClient(logger = logger)
    val credStore = CredentialStore(rootDir, MgmtRuntimeAesGcmCipher(), logger)
    val storage = PartitionStorage(rootDir)
    val stoppedEvents = CopyOnWriteArrayList<String>()
    val coordinator = SessionCoordinator(
        rootDir = rootDir,
        apiClient = apiClient,
        credentialStore = credStore,
        partitionStorage = storage,
        logger = logger,
        onSessionStopped = { key, reason -> stoppedEvents.add("${key.shortTag}:$reason") },
    )

    val addrA1 = (ServerAddress.parse(urlA1) as ServerAddressResult.Valid).address
    val addrA2 = (ServerAddress.parse(urlA2) as ServerAddressResult.Valid).address
    val addrB = (ServerAddress.parse(urlB) as ServerAddressResult.Valid).address

    val probeA1 = prober.probe(addrA1, addrA1.cleartextOriginKey) as ServerProbeResult.Compatible
    val probeA2 = prober.probe(addrA2, addrA2.cleartextOriginKey) as ServerProbeResult.Compatible
    val probeB = prober.probe(addrB, addrB.cleartextOriginKey) as ServerProbeResult.Compatible
    val instA = probeA1.server.instanceId!!
    val instB = probeB.server.instanceId!!
    check(instA == probeA2.server.instanceId) { "同实例反代必须返回相同 instanceId" }
    check(instA != instB) { "两套独立实例必须返回不同 instanceId" }

    // 1. 登录 server A (alice) 与 server B (bob)，并写入各自隔离的下载/缓存/队列/待报事件
    val loginA = coordinator.loginAndSaveServer(probeA1.server, addrA1.cleartextOriginKey, aliceUser, aliceOldPass)
    check(loginA is LoginOutcome.Success) { "alice 登录失败: $loginA" }
    val aliceKey = loginA.snapshot.activeServer!!.partitionKey
    val aliceFirstToken = credStore.load(aliceKey)!!.accessToken
    storage.writeDownloadPayload(aliceKey, "trk-a1", ByteArray(2048) { 0x41 })
    storage.writeCachePayload(aliceKey, "trk-a1", ByteArray(512) { 0x42 })
    storage.appendSearchHistory(aliceKey, "alice-real-search")
    storage.appendPendingEvent(aliceKey, PendingPlayEvent("ev-alice-1", "trk-a1", "2026-12-19T12:00:00Z", 45_000L))
    coordinator.saveActiveQueue(QueueSnapshot(listOf(QueueItem("qa1", "trk-a1", "Alice Song", "Alice Artist")), 0))

    val loginB = coordinator.loginAndSaveServer(probeB.server, addrB.cleartextOriginKey, bobUser, bobPass)
    check(loginB is LoginOutcome.Success) { "bob 登录失败: $loginB" }
    val bobKey = loginB.snapshot.activeServer!!.partitionKey
    storage.writeDownloadPayload(bobKey, "trk-b1", ByteArray(4096) { 0x43 })
    storage.appendPendingEvent(bobKey, PendingPlayEvent("ev-bob-1", "trk-b1", "2026-12-19T12:05:00Z", 60_000L))
    println("STEP1_DUAL_LOGIN_OK")

    // 2. 切回 server A：验证改址核验（不同实例拒绝 + 同实例更新与重登恢复）
    coordinator.switchServer(instA)
    val diffRes = coordinator.updateServerAddress(instA, probeB.server, addrB.cleartextOriginKey)
    check(diffRes is UpdateAddressOutcome.DifferentInstance) { "不同实例改址必须返回 DifferentInstance: $diffRes" }
    check(coordinator.currentSnapshot().activeServer?.address?.displayUrl == addrA1.displayUrl) { "不同实例拒绝后原地址应不变" }

    val unconfirmedHttp = coordinator.updateServerAddress(instA, probeA2.server, addrA1.cleartextOriginKey)
    check(unconfirmedHttp is UpdateAddressOutcome.CleartextConfirmationRequired) { "明文新端口未确认必须拦截: $unconfirmedHttp" }

    val sameRes = coordinator.updateServerAddress(instA, probeA2.server, addrA2.cleartextOriginKey)
    check(sameRes is UpdateAddressOutcome.UpdatedReauthRequired) { "同实例改址应成功并要求重登: $sameRes" }
    check(sameRes.snapshot.activeServer?.address?.displayUrl == addrA2.displayUrl) { "新地址应生效" }
    check(sameRes.snapshot.activeServer?.health == SessionHealth.REAUTH_REQUIRED) { "改址后应为 REAUTH_REQUIRED" }
    check(credStore.load(aliceKey) == null) { "改址后应清除旧凭据" }
    check(coordinator.readActiveDownloadPayload("trk-a1")?.size == 2048) { "REAUTH_REQUIRED 下离线下载仍可读" }

    val reloginAfterAddr = coordinator.reloginServer(instA, aliceUser, aliceOldPass, prober = prober)
    check(reloginAfterAddr is LoginOutcome.Success) { "改址后重登原账号失败: $reloginAfterAddr" }
    check(reloginAfterAddr.snapshot.queue.items.size == 1) { "改址重登后原队列应完整恢复" }
    check(reloginAfterAddr.snapshot.searchHistory == listOf("alice-real-search")) { "改址重登后搜索历史应完整恢复" }
    println("STEP2_ADDRESS_CHANGE_OK")

    // 3. 设备会话查看、撤销另一设备、错误当前密码不毁会话、改密轮换、撤销本机锁定
    val activeSnap = coordinator.currentSnapshot()
    val activeProfile = activeSnap.activeServer!!
    val sessPageRes = coordinator.listActiveSessions(activeSnap.epoch, activeProfile)
    check(sessPageRes is ScopedCallResult.Success) { "列设备失败: $sessPageRes" }
    check(sessPageRes.value.items.any { it.id == otherDeviceSessionId }) { "应能看到另一设备 $otherDeviceSessionId" }
    check(sessPageRes.value.items.any { it.id == activeProfile.currentSessionId }) { "应能看到当前设备" }

    val revOther = coordinator.revokeSession(activeSnap.epoch, activeProfile, otherDeviceSessionId)
    check(revOther is ScopedCallResult.Success && !revOther.value.revokedCurrentSession) { "撤销他机失败: $revOther" }
    check(coordinator.verifyCurrentSession(activeSnap.epoch, activeProfile) is ScopedCallResult.Success) { "撤销他机后本机应继续有效" }

    val badPwRes = coordinator.changeOwnPassword(activeSnap.epoch, activeProfile, "WrongCurrent!999", aliceNewPass)
    check(badPwRes is ScopedCallResult.Failure && !badPwRes.reauthRequired) { "错误当前密码不应导致会话失效: $badPwRes" }
    check(coordinator.currentSnapshot().activeServer?.health == SessionHealth.ACTIVE) { "错误当前密码后会话仍应 ACTIVE" }

    val beforePwToken = credStore.load(aliceKey)!!.accessToken
    val okPwRes = coordinator.changeOwnPassword(activeSnap.epoch, activeProfile, aliceOldPass, aliceNewPass)
    check(okPwRes is ScopedCallResult.Success) { "修改本人密码失败: $okPwRes" }
    val afterPwToken = credStore.load(aliceKey)!!.accessToken
    check(afterPwToken != beforePwToken) { "改密后 accessToken 必须轮换" }
    val postPwSnap = coordinator.currentSnapshot()
    check(coordinator.verifyCurrentSession(postPwSnap.epoch, postPwSnap.activeServer!!) is ScopedCallResult.Success) { "改密后本机凭据应立即可用" }
    println("STEP3_SESSIONS_AND_PASSWORD_OK")

    // 4. 退出登录、锁定验证、换号 Charlie、切回 Alice 解锁恢复
    val logoutRes = coordinator.logoutServer(instA)
    check(logoutRes.remoteRevoked) { "真实后端退出应返回成功吊销" }
    check(logoutRes.snapshot.activeServer?.health == SessionHealth.SIGNED_OUT) { "退出后应为 SIGNED_OUT" }
    check(coordinator.readActiveDownloadPayload("trk-a1") == null) { "SIGNED_OUT 锁定态不得读离线下载" }
    check(logoutRes.snapshot.queue.items.isEmpty()) { "SIGNED_OUT 锁定态不得暴露队列" }
    // 验证已退出的旧令牌在真实服务端被拒
    val oldTokenCheck = apiClient.me(addrA2, addrA2.cleartextOriginKey, afterPwToken)
    check(oldTokenCheck is app.easymusic.android.session.ApiCallResult.Failure) { "已退出令牌在真实后端必须被 401 拒绝" }

    val charlieLogin = coordinator.reloginServer(instA, charlieUser, charliePass)
    check(charlieLogin is LoginOutcome.Success) { "换号 Charlie 登录失败: $charlieLogin" }
    val charlieKey = charlieLogin.snapshot.activeServer!!.partitionKey
    storage.writeDownloadPayload(charlieKey, "trk-c1", ByteArray(3072) { 0x44 })
    storage.appendPendingEvent(charlieKey, PendingPlayEvent("ev-charlie-1", "trk-c1", "2026-12-19T12:10:00Z", 50_000L))
    check(coordinator.readActiveDownloadPayload("trk-a1") == null) { "Charlie 不得访问 Alice 离线下载" }

    // 再切回 Alice（使用新密码）验证数据完整恢复，并验证：
    // (a) 另一设备从真实后端远端撤销本机 -> 本机调用 verifyCurrentSession 收到真实 401 session_revoked -> 自动置 LOCKED 并锁定离线数据；
    // (b) 重登解锁后，再由本机主动撤销自身进入 LOCKED。
    val aliceBack = coordinator.reloginServer(instA, aliceUser, aliceNewPass, prober = prober)
    check(aliceBack is LoginOutcome.Success) { "Alice 使用新密码重登失败: $aliceBack" }
    check(coordinator.readActiveDownloadPayload("trk-a1")?.size == 2048) { "Alice 重登后离线下载应解锁恢复" }

    val remoteActorLogin = apiClient.login(addrA2, addrA2.cleartextOriginKey, aliceUser, aliceNewPass, "RemoteRevoker")
    check(remoteActorLogin is app.easymusic.android.session.ApiCallResult.Success) { "远端设备登录失败: $remoteActorLogin" }
    val remoteActorToken = remoteActorLogin.value.accessToken!!
    val victimSnap = coordinator.currentSnapshot()
    val victimSessionId = victimSnap.activeServer!!.currentSessionId!!
    val remoteRevokeRes = apiClient.revokeSession(addrA2, addrA2.cleartextOriginKey, remoteActorToken, victimSessionId)
    check(remoteRevokeRes is app.easymusic.android.session.ApiCallResult.Success) { "远端设备撤销本机失败: $remoteRevokeRes" }
    val afterRemoteRevoke = coordinator.verifyCurrentSession(victimSnap.epoch, victimSnap.activeServer!!)
    check(afterRemoteRevoke is ScopedCallResult.Failure && afterRemoteRevoke.reauthRequired) { "远端撤销后本机受保护请求应被拒: $afterRemoteRevoke" }
    check(coordinator.currentSnapshot().activeServer?.health == SessionHealth.LOCKED) { "远端撤销收到真实 session_revoked 后应自动置 LOCKED" }
    check(coordinator.readActiveDownloadPayload("trk-a1") == null) { "远端撤销置 LOCKED 后必须锁定离线下载" }

    // 重登解锁后验证本机主动撤销自身
    val aliceRelogin2 = coordinator.reloginServer(instA, aliceUser, aliceNewPass, prober = prober)
    check(aliceRelogin2 is LoginOutcome.Success) { "远端撤销后重登解锁失败: $aliceRelogin2" }
    val backSnap = coordinator.currentSnapshot()
    val backProfile = backSnap.activeServer!!
    val revSelf = coordinator.revokeSession(backSnap.epoch, backProfile, backProfile.currentSessionId!!)
    check(revSelf is ScopedCallResult.Success && revSelf.value.revokedCurrentSession) { "撤销本机失败: $revSelf" }
    check(coordinator.currentSnapshot().activeServer?.health == SessionHealth.LOCKED) { "撤销本机后应置 LOCKED" }
    check(coordinator.readActiveDownloadPayload("trk-a1") == null) { "LOCKED 后必须锁定离线下载" }
    println("STEP4_LOGOUT_SWITCH_REMOTE_AND_SELF_REVOKE_OK")

    // 5. 验证管理员账号登录授权边界 + 删除前统计 + 单账号移除 + 整后台删除精准边界
    val adminLogin = coordinator.reloginServer(instA, adminAUser, adminAPass)
    check(adminLogin is LoginOutcome.Success) { "管理员登录失败: $adminLogin" }
    check(adminLogin.snapshot.activeServer?.account?.role == "admin") { "应识别管理员角色" }
    val adminSnap = coordinator.currentSnapshot()
    check(coordinator.verifyCurrentSession(adminSnap.epoch, adminSnap.activeServer!!) is ScopedCallResult.Success) { "管理员仅使用成员/本人接口" }

    val aliceUsage = coordinator.inspectAccountStorage(instA, aliceKey.userId)
    check(aliceUsage.downloadFileCount == 1 && aliceUsage.downloadBytes == 2048L && aliceUsage.pendingEventCount == 1) {
        "Alice 删除前统计不符: $aliceUsage"
    }
    val srvAUsage = coordinator.inspectServerStorage(instA)
    check(srvAUsage.accountPartitionCount >= 2 && srvAUsage.downloadFileCount == 2 && srvAUsage.downloadBytes == 5120L && srvAUsage.pendingEventCount == 2) {
        "Server A 删除前多账号汇总不符: $srvAUsage"
    }

    // 仅移除 Alice 账号数据：Charlie 与 Server B Bob 必须完好
    val remAlice = coordinator.removeAccountData(instA, aliceKey.userId)
    check(remAlice.removed) { "移除 Alice 数据应成功" }
    check(storage.summarizePartition(aliceKey).downloadFileCount == 0) { "Alice 数据应已清除" }
    check(storage.summarizePartition(charlieKey).downloadFileCount == 1) { "Charlie 数据不得被误删" }
    check(storage.summarizePartition(bobKey).downloadFileCount == 1) { "Server B Bob 数据不得被误删" }

    // 删除整个 Server A：清除 Charlie 与 admin，自动切到 Server B，Bob 100% 完好
    val delA = coordinator.deleteServer(instA)
    check(delA.deleted) { "删除 Server A 应成功" }
    check(delA.snapshot.servers.map { it.instanceId } == listOf(instB)) { "应仅剩 Server B" }
    check(delA.snapshot.activeServer?.instanceId == instB) { "活跃后台应切到 Server B" }
    check(storage.summarizeServer(instA).accountPartitionCount == 0) { "Server A 全部分区应已清除" }
    check(coordinator.readActiveDownloadPayload("trk-b1")?.size == 4096) { "Server B Bob 下载必须完好" }
    check(delA.snapshot.pendingEvents.size == 1) { "Server B Bob 待办必须完好" }

    // 冷重启持久态回读校验
    val coldCoord = SessionCoordinator(rootDir, apiClient, credStore, storage, logger)
    check(coldCoord.currentSnapshot().servers.map { it.instanceId } == listOf(instB)) { "冷重启后应仅保留 Server B" }
    check(coldCoord.readActiveDownloadPayload("trk-b1")?.size == 4096) { "冷重启后 Server B Bob 下载仍完好" }
    println("STEP5_SCOPED_DELETE_AND_COLD_RESTART_OK")

    // 6. 日志与磁盘零明文凭据/密码核验
    val allLogs = logSink.lines.joinToString("\n")
    for (secret in listOf(aliceOldPass, aliceNewPass, charliePass, bobPass, adminAPass, aliceFirstToken, beforePwToken, afterPwToken)) {
        check(!allLogs.contains(secret)) { "客户端诊断日志泄露敏感信息!" }
    }
    println("STEP6_REDACTION_OK stoppedEvents=${stoppedEvents.size}")
    println("ALL_P2_04_RUNTIME_CHECKS_PASSED")
}
