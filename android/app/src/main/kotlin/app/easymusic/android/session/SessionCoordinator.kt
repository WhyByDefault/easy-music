package app.easymusic.android.session

import AuthSessionResponse
import CurrentAuthResponse
import MemberSearchPage
import MemberTrackPage
import SessionPage
import app.easymusic.android.partition.PartitionKey
import app.easymusic.android.partition.PartitionStorage
import app.easymusic.android.partition.PartitionUsageSummary
import app.easymusic.android.partition.PendingPlayEvent
import app.easymusic.android.partition.QueueSnapshot
import app.easymusic.android.partition.ServerStorageSummary
import app.easymusic.android.security.CleartextHostEvaluator
import app.easymusic.android.security.CleartextHostPolicy
import app.easymusic.android.security.CleartextPolicy
import app.easymusic.android.security.CredentialStore
import app.easymusic.android.security.SanitizedLogger
import app.easymusic.android.security.SimpleJson
import app.easymusic.android.security.StoredCredentials
import app.easymusic.android.security.VariantCleartextPolicy
import app.easymusic.android.security.writeAtomicBytes
import app.easymusic.android.server.DetectedServer
import app.easymusic.android.server.HttpServerProber
import app.easymusic.android.server.ServerAddress
import app.easymusic.android.server.ServerAddressResult
import app.easymusic.android.server.ServerProbeResult
import app.easymusic.android.server.ServerProber
import java.io.File
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicBoolean

enum class SessionHealth {
    /** 正常登录：允许受保护联网请求、同步与离线读取。 */
    ACTIVE,

    /** 过期/未知 401 或改址待重登：停止受保护联网与同步，已有离线下载仍可读可播。 */
    REAUTH_REQUIRED,

    /** 主动退出登录：已清凭据，锁定本机数据，重登同一账号后恢复。 */
    SIGNED_OUT,

    /** 公开契约明确撤销或禁用：停止播放/下载/同步，已清凭据并锁定本机数据。 */
    LOCKED,
    ;

    val allowsProtectedNetwork: Boolean
        get() = this == ACTIVE

    val allowsOfflineDataAccess: Boolean
        get() = this == ACTIVE || this == REAUTH_REQUIRED

    val isLocalDataLocked: Boolean
        get() = this == SIGNED_OUT || this == LOCKED
}

data class SavedAccountSummary(
    val userId: String,
    val username: String,
    val displayName: String,
    val role: String,
)

/**
 * 单个兼容后台的持久化档案（仅含非敏感元数据，绝不保存令牌或密码）。
 * 每个后台（按 instanceId 唯一识别）保存一个当前登录的个人账号。
 */
data class SavedServerProfile(
    val instanceId: String,
    val address: ServerAddress,
    val cleartextConfirmedOrigin: String?,
    val serverVersion: String,
    val audio: Boolean,
    val transcode: Boolean,
    val relay: Boolean,
    val account: SavedAccountSummary,
    val health: SessionHealth = SessionHealth.ACTIVE,
    val currentSessionId: String? = null,
    val favorites: Boolean = false,
    val playlists: Boolean = false,
    val playlistSubscriptions: Boolean = false,
    val playlistCopy: Boolean = false,
    val credentialCleanupFailed: Boolean = false,
) {
    val partitionKey: PartitionKey
        get() = PartitionKey(instanceId = instanceId, userId = account.userId)
}

data class ActiveSessionSnapshot(
    val epoch: Long,
    val activeServer: SavedServerProfile?,
    val servers: List<SavedServerProfile>,
    val queue: QueueSnapshot = QueueSnapshot(),
    val searchHistory: List<String> = emptyList(),
    val pendingEvents: List<PendingPlayEvent> = emptyList(),
)

sealed interface ScopedCallResult<out T> {
    data class Success<T>(val value: T) : ScopedCallResult<T>
    data class Failure(val error: ApiError, val reauthRequired: Boolean = false) : ScopedCallResult<Nothing>
    data object StaleDiscarded : ScopedCallResult<Nothing>
}

sealed interface LoginOutcome {
    data class Success(val snapshot: ActiveSessionSnapshot) : LoginOutcome
    data class Failure(val detail: String, val requestId: String? = null) : LoginOutcome
}

sealed interface UpdateAddressOutcome {
    data class UpdatedReauthRequired(val snapshot: ActiveSessionSnapshot) : UpdateAddressOutcome
    data class DifferentInstance(val detected: DetectedServer, val expectedInstanceId: String) : UpdateAddressOutcome
    data class CleartextConfirmationRequired(val address: ServerAddress) : UpdateAddressOutcome
    data class Rejected(val detail: String) : UpdateAddressOutcome
}

data class LogoutOutcome(
    val remoteRevoked: Boolean,
    val snapshot: ActiveSessionSnapshot,
    val note: String? = null,
)

data class RevokeSessionOutcome(
    val revokedCurrentSession: Boolean,
    val snapshot: ActiveSessionSnapshot,
)

data class RemoveAccountDataOutcome(
    val removed: Boolean,
    val snapshot: ActiveSessionSnapshot,
)

data class DeleteServerOutcome(
    val deleted: Boolean,
    val remoteLogoutAttempted: Boolean,
    val snapshot: ActiveSessionSnapshot,
)

enum class SessionStopReason {
    SWITCH,
    ADDRESS_CHANGED,
    LOGOUT,
    REVOKED,
    ACCOUNT_REMOVED,
    SERVER_DELETED,
}

/**
 * 多后台会话、并发续期（single-flight）、改址核验、退出/撤销锁定与精准清理协调器：
 * - 每个后台以服务端 instanceId 为主键保存一个个人账号；
 * - 切换/退出/撤销/删除时递增单调 epoch，所有迟到响应在写入状态或本地存储前核验 epoch 与分区键，不匹配即丢弃；
 * - 同会话并发 401 续期合并为一次 refresh，原子落盘轮换凭据，续期失败按规则停止受保护请求；
 * - 原因不明 401 仅置 REAUTH_REQUIRED 保留离线可读；退出（SIGNED_OUT）与明确撤销/禁用（LOCKED）清凭据并锁定本机数据。
 */
class SessionCoordinator(
    private val rootDir: File,
    private val apiClient: SessionApiClient,
    private val credentialStore: CredentialStore,
    val partitionStorage: PartitionStorage,
    private val logger: SanitizedLogger = SanitizedLogger(),
    private val onBeforeSwitch: ((PartitionKey) -> Unit)? = null,
    private val onSessionStopped: ((PartitionKey, SessionStopReason) -> Unit)? = null,
    private val backendIdentity: ((ServerAddress, String) -> Boolean)? = null,
    private val cleartextEvaluator: CleartextHostEvaluator = VariantCleartextPolicy::evaluateHost,
) {
    private val stateLock = Any()
    private val epochCounter = AtomicLong(1L)
    private val networkGeneration = AtomicLong()
    private val loginInProgress = AtomicBoolean()
    private val loginListeners = CopyOnWriteArrayList<() -> Unit>()
    private val profiles = LinkedHashMap<String, SavedServerProfile>()
    private var activeInstanceId: String? = null

    private val refreshLock = Any()
    private val inFlightRefreshes = ConcurrentHashMap<PartitionKey, CompletableFuture<RefreshOutcome>>()
    private val stopListeners = CopyOnWriteArrayList<(PartitionKey, SessionStopReason) -> Unit>()

    init {
        loadProfilesFromDisk()
    }

    fun addSessionStopListener(listener: (PartitionKey, SessionStopReason) -> Unit) {
        stopListeners.addIfAbsent(listener)
    }

    fun removeSessionStopListener(listener: (PartitionKey, SessionStopReason) -> Unit) {
        stopListeners.remove(listener)
    }

    private fun notifySessionStopped(partition: PartitionKey, reason: SessionStopReason) {
        onSessionStopped?.invoke(partition, reason)
        for (listener in stopListeners) {
            try {
                listener.invoke(partition, reason)
            } catch (_: Exception) {
                logger.warn(event = "session.stop_listener_error", partitionTag = partition.shortTag)
            }
        }
    }

    fun currentEpoch(): Long = epochCounter.get()

    fun networkChanged() { networkGeneration.incrementAndGet() }

    fun currentNetworkGeneration(): Long = networkGeneration.get()

    // 每次发送凭据前匿名核对当前地址，不复用上一次网络或实例的核验结果。
    private fun verifyBackend(
        address: ServerAddress,
        instanceId: String,
        cleartextConfirmedOrigin: String?,
        generation: Long,
    ): Boolean {
        if (CleartextPolicy.checkRequestAllowed(address, cleartextConfirmedOrigin, cleartextEvaluator) != null) {
            return false
        }
        if (generation != networkGeneration.get()) return false
        val verified = backendIdentity?.invoke(address, instanceId) ?: run {
            val detected = (
                HttpServerProber(cleartextEvaluator = cleartextEvaluator)
                    .probe(address, cleartextConfirmedOrigin) as? ServerProbeResult.Compatible
                )?.server
            detected != null && detected.instanceId == instanceId && detected.address == address
        }
        return verified && generation == networkGeneration.get()
    }

    private fun verifyBackend(profile: SavedServerProfile, generation: Long): Boolean =
        verifyBackend(profile.address, profile.instanceId, profile.cleartextConfirmedOrigin, generation)

    private fun backendUnavailable() = ApiError.Unreachable("后台实例或网络尚未核验，已阻止发送凭据，请重试")

    fun currentSnapshot(): ActiveSessionSnapshot = synchronized(stateLock) {
        buildSnapshotLocked()
    }

    fun isCurrent(epoch: Long, partition: PartitionKey): Boolean = synchronized(stateLock) {
        if (epochCounter.get() != epoch) return false
        val active = activeInstanceId?.let { profiles[it] } ?: return false
        active.partitionKey == partition
    }

    fun loginAndSaveServer(
        server: DetectedServer,
        cleartextConfirmedOrigin: String?,
        username: String,
        password: String,
        deviceName: String = "EasyMusic Android",
    ): LoginOutcome {
        if (!loginInProgress.compareAndSet(false, true)) return LoginOutcome.Failure("正在核验账号，请稍后重试")
        try {
            return performLogin(server, cleartextConfirmedOrigin, username, password, deviceName)
        } finally {
            loginInProgress.set(false)
            loginListeners.forEach { listener -> runCatching { listener() } }
        }
    }

    fun isLoginInProgress(): Boolean = loginInProgress.get()

    fun addLoginListener(listener: () -> Unit) { loginListeners.addIfAbsent(listener) }

    fun removeLoginListener(listener: () -> Unit) { loginListeners.remove(listener) }

    private fun performLogin(
        server: DetectedServer,
        cleartextConfirmedOrigin: String?,
        username: String,
        password: String,
        deviceName: String,
    ): LoginOutcome {
        val instanceId = server.instanceId?.trim().orEmpty()
        if (instanceId.isEmpty()) {
            logger.warn(event = "session.login_rejected_no_instance_id")
            return LoginOutcome.Failure("该后台未返回实例标识（instanceId），无法安全隔离多后台数据，请升级后台后重试")
        }

        val trimmedUser = username.trim()
        if (trimmedUser.isEmpty() || password.isEmpty()) {
            return LoginOutcome.Failure("请填写账号和密码")
        }

        val cleartextBlocked = CleartextPolicy.checkRequestAllowed(server.address, cleartextConfirmedOrigin, cleartextEvaluator)
        if (cleartextBlocked != null) {
            return LoginOutcome.Failure(cleartextBlocked.detail)
        }

        val generation = currentNetworkGeneration()
        if (!verifyBackend(server.address, instanceId, cleartextConfirmedOrigin, generation)) {
            return LoginOutcome.Failure(backendUnavailable().detail)
        }
        val result = apiClient.login(
            address = server.address,
            cleartextConfirmedOrigin = cleartextConfirmedOrigin,
            username = trimmedUser,
            password = password,
            deviceName = deviceName,
        )
        return when (result) {
            is ApiCallResult.Failure -> LoginOutcome.Failure(
                detail = result.error.detail,
                requestId = result.error.requestId,
            )
            is ApiCallResult.Success -> {
                if (generation != currentNetworkGeneration()) return LoginOutcome.Failure(backendUnavailable().detail)
                val payload = result.value
                if (payload.user.status != "active" || payload.session.transport != "bearer" || payload.session.id.isBlank()) {
                    return LoginOutcome.Failure("后台返回的登录会话身份无效")
                }
                val access = payload.accessToken
                val refresh = payload.refreshToken
                if (access.isNullOrBlank() || refresh.isNullOrBlank()) {
                    return LoginOutcome.Failure("后台未返回 Bearer 会话令牌，请检查后台认证配置", result.requestId)
                }

                val newProfile = SavedServerProfile(
                    instanceId = instanceId,
                    address = server.address,
                    cleartextConfirmedOrigin = cleartextConfirmedOrigin,
                    serverVersion = server.serverVersion,
                    audio = server.audio,
                    transcode = server.transcode,
                    relay = server.relay,
                    favorites = server.favorites,
                    playlists = server.playlists,
                    playlistSubscriptions = server.playlistSubscriptions,
                    playlistCopy = server.playlistCopy,
                    account = SavedAccountSummary(
                        userId = payload.user.id,
                        username = payload.user.username,
                        displayName = payload.user.displayName,
                        role = payload.user.role,
                    ),
                    health = SessionHealth.ACTIVE,
                    currentSessionId = payload.session.id,
                )

                val partition = newProfile.partitionKey
                var clearFailed = false
                val previousActive = synchronized(stateLock) {
                    if (generation != currentNetworkGeneration()) return LoginOutcome.Failure(backendUnavailable().detail)
                    val prev = activeInstanceId?.let { profiles[it] }
                    // 若同一后台之前登录了其他账号，清除旧账号凭据（保留其隔离数据待原账号重登恢复）
                    val existing = profiles[instanceId]
                    if (existing != null && existing.account.userId != newProfile.account.userId) {
                        // 先持久化锁定，再尝试删除；强杀或删除失败后旧凭据也不能恢复为可用会话。
                        profiles[instanceId] = existing.copy(health = SessionHealth.LOCKED, currentSessionId = null, credentialCleanupFailed = true)
                        if (activeInstanceId == instanceId) epochCounter.incrementAndGet()
                        saveProfilesLocked()
                        if (!credentialStore.clear(existing.partitionKey)) {
                            clearFailed = true
                            return@synchronized existing.partitionKey
                        }
                    }
                    credentialStore.save(
                        partition = partition,
                        credentials = payload.toStoredCredentials(access, refresh),
                    )
                    profiles[instanceId] = newProfile
                    activeInstanceId = instanceId
                    epochCounter.incrementAndGet()
                    saveProfilesLocked()
                    logger.info(event = "session.logged_in", partitionTag = partition.shortTag)
                    prev?.partitionKey?.takeIf { it != partition }
                }
                if (previousActive != null) {
                    onBeforeSwitch?.invoke(previousActive)
                    notifySessionStopped(previousActive, SessionStopReason.SWITCH)
                }
                if (clearFailed) return LoginOutcome.Failure("旧账号凭据清除失败，本机数据已锁定，请重试登录")
                val snapshot = synchronized(stateLock) { buildSnapshotLocked() }
                LoginOutcome.Success(snapshot)
            }
        }
    }

    /**
     * 使用已有后台的地址与已确认明文源重新登录原账号或换号登录。
     * 提供 prober 时先匿名核验 /v1/info 的 instanceId 仍与原后台一致，防止地址复用导致向异实例发送凭据或静默合并数据。
     */
    fun reloginServer(
        instanceId: String,
        username: String,
        password: String,
        prober: ServerProber? = null,
        deviceName: String = "EasyMusic Android",
    ): LoginOutcome {
        val existing = synchronized(stateLock) { profiles[instanceId] }
            ?: return LoginOutcome.Failure("目标后台不存在")
        val cleartextBlocked = CleartextPolicy.checkRequestAllowed(
            existing.address,
            existing.cleartextConfirmedOrigin,
            cleartextEvaluator,
        )
        if (cleartextBlocked != null) {
            return LoginOutcome.Failure(cleartextBlocked.detail)
        }
        val detected = if (prober != null) {
            when (val probeRes = prober.probe(existing.address, existing.cleartextConfirmedOrigin)) {
                is ServerProbeResult.Failure -> {
                    return LoginOutcome.Failure(
                        detail = "${probeRes.error.title}：${probeRes.error.detail}",
                        requestId = probeRes.error.requestId,
                    )
                }
                is ServerProbeResult.Compatible -> {
                    val liveId = probeRes.server.instanceId?.trim().orEmpty()
                    if (liveId.isEmpty()) {
                        logger.warn(event = "session.relogin_no_instance_id", partitionTag = existing.partitionKey.shortTag)
                        return LoginOutcome.Failure("后台未返回实例标识（instanceId），已阻止发送凭据以防数据混淆")
                    }
                    if (liveId != existing.instanceId) {
                        logger.warn(event = "session.relogin_instance_mismatch", partitionTag = existing.partitionKey.shortTag)
                        return LoginOutcome.Failure(
                            "该地址当前指向另一台独立服务器实例（${liveId.take(12)}），与已保存实例不符；已阻止发送凭据，请核对地址或独立添加新后台"
                        )
                    }
                    probeRes.server
                }
            }
        } else {
            DetectedServer(
                address = existing.address,
                apiVersion = "v1",
                serverVersion = existing.serverVersion,
                audio = existing.audio,
                transcode = existing.transcode,
                relay = existing.relay,
                favorites = existing.favorites,
                playlists = existing.playlists,
                playlistSubscriptions = existing.playlistSubscriptions,
                playlistCopy = existing.playlistCopy,
                instanceId = existing.instanceId,
            )
        }
        return loginAndSaveServer(
            server = detected,
            cleartextConfirmedOrigin = existing.cleartextConfirmedOrigin,
            username = username,
            password = password,
            deviceName = deviceName,
        )
    }

    /**
     * 改址核验：
     * - 仅允许同实例更新地址，并清除旧凭据；若原状态已锁定（SIGNED_OUT/LOCKED）则保持锁定态防无密码绕过，
     *   否则置 REAUTH_REQUIRED，引导用户在新地址重登原账号恢复本机数据；
     * - 若新地址为明文 HTTP 且源变化，必须先重新确认明文风险；
     * - 不同实例严格拒绝覆盖，保留原后台与全部本机数据。
     */
    fun updateServerAddress(
        instanceId: String,
        detected: DetectedServer,
        cleartextConfirmedOrigin: String?,
    ): UpdateAddressOutcome {
        val detectedId = detected.instanceId?.trim().orEmpty()
        if (detectedId.isEmpty()) {
            logger.warn(event = "server.address_update_no_instance_id")
            return UpdateAddressOutcome.Rejected("新地址未返回实例标识（instanceId），无法核验实例归属")
        }

        var stoppedKey: PartitionKey? = null
        val outcome: UpdateAddressOutcome = synchronized(stateLock) {
            val existing = profiles[instanceId]
                ?: return@synchronized UpdateAddressOutcome.Rejected("目标后台不存在")
            if (detectedId != existing.instanceId) {
                logger.warn(
                    event = "server.address_update_different_instance",
                    partitionTag = existing.partitionKey.shortTag,
                )
                return@synchronized UpdateAddressOutcome.DifferentInstance(
                    detected = detected,
                    expectedInstanceId = existing.instanceId,
                )
            }
            if (detected.address.isCleartext) {
                val hostKind = CleartextPolicy.classifyHost(detected.address.host)
                if (cleartextEvaluator(hostKind) == CleartextHostPolicy.FORBIDDEN) {
                    logger.warn(
                        event = "server.address_update_cleartext_forbidden",
                        partitionTag = existing.partitionKey.shortTag,
                        errorCode = CleartextPolicy.CODE_PUBLIC_BLOCKED,
                    )
                    return@synchronized UpdateAddressOutcome.Rejected(CleartextPolicy.forbiddenMessage(hostKind))
                }
                if (cleartextConfirmedOrigin != detected.address.cleartextOriginKey) {
                    logger.warn(
                        event = "server.address_update_cleartext_unconfirmed",
                        partitionTag = existing.partitionKey.shortTag,
                        errorCode = CleartextPolicy.CODE_UNCONFIRMED,
                    )
                    return@synchronized UpdateAddressOutcome.CleartextConfirmationRequired(detected.address)
                }
            }

            // 同实例改址：绝不把旧令牌直接发往新地址；若原先已锁定则严禁降级解锁为 REAUTH_REQUIRED。
            val removed = credentialStore.clear(existing.partitionKey)
            val nextHealth = if (!removed) SessionHealth.LOCKED else if (existing.health.isLocalDataLocked) existing.health else SessionHealth.REAUTH_REQUIRED
            val updated = existing.copy(
                address = detected.address,
                cleartextConfirmedOrigin = if (detected.address.isCleartext) cleartextConfirmedOrigin else null,
                serverVersion = detected.serverVersion,
                audio = detected.audio,
                transcode = detected.transcode,
                relay = detected.relay,
                favorites = detected.favorites,
                playlists = detected.playlists,
                playlistSubscriptions = detected.playlistSubscriptions,
                playlistCopy = detected.playlistCopy,
                health = nextHealth,
                currentSessionId = null,
                credentialCleanupFailed = !removed,
            )
            profiles[instanceId] = updated
            if (activeInstanceId == instanceId) {
                epochCounter.incrementAndGet()
                stoppedKey = existing.partitionKey
            }
            saveProfilesLocked()
            logger.info(event = "server.address_updated", partitionTag = existing.partitionKey.shortTag)
            UpdateAddressOutcome.UpdatedReauthRequired(buildSnapshotLocked())
        }
        val keyToStop = stoppedKey
        if (keyToStop != null) {
            notifySessionStopped(keyToStop, SessionStopReason.ADDRESS_CHANGED)
        }
        return outcome
    }

    /**
     * 退出指定后台：优先原子完成本地清凭据、置 SIGNED_OUT 锁定数据、递增 epoch 与触发停止回调（防止挂起或强杀残留本地凭据），
     * 随后使用已捕获令牌尽最大努力吊销服务端会话（绝不将任何刷新后的新凭据写回磁盘）。
     */
    fun logoutServer(instanceId: String): LogoutOutcome {
        var localCleared = false
        val captured: Pair<SavedServerProfile, StoredCredentials?> = synchronized(stateLock) {
            val current = profiles[instanceId] ?: return LogoutOutcome(false, buildSnapshotLocked())
            val creds = credentialStore.load(current.partitionKey)
            profiles[instanceId] = current.copy(
                health = SessionHealth.SIGNED_OUT,
                currentSessionId = null,
                credentialCleanupFailed = true,
            )
            if (activeInstanceId == instanceId) {
                epochCounter.incrementAndGet()
            }
            saveProfilesLocked()
            localCleared = credentialStore.clear(current.partitionKey)
            profiles[instanceId] = checkNotNull(profiles[instanceId]).copy(credentialCleanupFailed = !localCleared)
            saveProfilesLocked()
            logger.info(event = "session.logged_out", partitionTag = current.partitionKey.shortTag)
            current to creds
        }
        val (profile, creds) = captured
        notifySessionStopped(profile.partitionKey, SessionStopReason.LOGOUT)

        var remoteRevoked = false
        var note: String? = null
        val generation = currentNetworkGeneration()
        if (creds != null && profile.health == SessionHealth.ACTIVE && verifyBackend(profile, generation)) {
            when (val res = apiClient.logout(profile.address, profile.cleartextConfirmedOrigin, creds.accessToken)) {
                is ApiCallResult.Success -> remoteRevoked = true
                is ApiCallResult.Failure -> {
                    val err = res.error
                    if (err is ApiError.Unauthorized && !isTerminalRevocation(err.code) && verifyBackend(profile, generation)) {
                        // 仅用已捕获 refreshToken 在内存中单次换票以完成远端吊销，绝不落盘。
                        when (val ref = apiClient.refresh(profile.address, profile.cleartextConfirmedOrigin, creds.refreshToken)) {
                            is ApiCallResult.Success -> {
                                val nextAccess = ref.value.accessToken
                                if (!nextAccess.isNullOrBlank() && ref.value.user.id == profile.account.userId &&
                                    ref.value.session.id == creds.sessionId && ref.value.session.transport == "bearer" && verifyBackend(profile, generation) &&
                                    apiClient.logout(profile.address, profile.cleartextConfirmedOrigin, nextAccess) is ApiCallResult.Success
                                ) {
                                    remoteRevoked = true
                                } else {
                                    note = "本地已安全退出并锁定数据，远端会话撤销未确认"
                                }
                            }
                            is ApiCallResult.Failure -> {
                                note = "本地已安全退出并锁定数据，远端会话已失效或暂不可达"
                            }
                        }
                    } else {
                        note = "本地已安全退出并锁定数据，远端不可达时将在下次登录时失效"
                    }
                }
            }
        }
        return LogoutOutcome(
            remoteRevoked = remoteRevoked,
            snapshot = currentSnapshot(),
            note = if (!localCleared) "本机数据已锁定，但凭据文件清除失败，请重试退出登录。" else note,
        )
    }

    /**
     * 切换当前活跃后台：立即递增 epoch 以隔离旧后台迟到响应，通知外部停止旧播放/通知/下载，并加载目标分区的独立本地快照。
     */
    fun switchServer(instanceId: String): ActiveSessionSnapshot {
        val previousPartition = synchronized(stateLock) {
            if (!profiles.containsKey(instanceId) || activeInstanceId == instanceId) {
                return buildSnapshotLocked()
            }
            val prev = activeInstanceId?.let { profiles[it]?.partitionKey }
            activeInstanceId = instanceId
            epochCounter.incrementAndGet()
            saveProfilesLocked()
            val next = profiles[instanceId]
            logger.info(event = "session.switched", partitionTag = next?.partitionKey?.shortTag)
            prev
        }
        if (previousPartition != null) {
            onBeforeSwitch?.invoke(previousPartition)
            notifySessionStopped(previousPartition, SessionStopReason.SWITCH)
        }
        return synchronized(stateLock) { buildSnapshotLocked() }
    }

    /**
     * 返回指定后台当前设备的非敏感会话标识（兼容 P2-03 升级档案回退读取加密凭据元数据）。
     */
    fun currentSessionIdFor(profile: SavedServerProfile): String? {
        val fromProfile = synchronized(stateLock) { profiles[profile.instanceId]?.currentSessionId }
        return fromProfile ?: credentialStore.load(profile.partitionKey)?.sessionId
    }

    /**
     * 在当前 epoch 与分区下执行受保护的 GET /v1/auth/me（含并发 401 自动续期与迟到响应丢弃）。
     */
    fun verifyCurrentSession(epoch: Long, profile: SavedServerProfile): ScopedCallResult<CurrentAuthResponse> =
        executeProtected(epoch, profile) { token ->
            apiClient.me(profile.address, profile.cleartextConfirmedOrigin, token)
        }

    /**
     * 分页读取本人已登录设备会话列表（仅调用成员本人 /v1/auth/sessions）。
     */
    fun listActiveSessions(
        epoch: Long,
        profile: SavedServerProfile,
        limit: Int = 20,
        cursor: String? = null,
    ): ScopedCallResult<SessionPage> = executeProtected(epoch, profile) { token ->
        apiClient.listSessions(profile.address, profile.cleartextConfirmedOrigin, token, limit, cursor)
    }

    /**
     * 撤销本人指定设备会话：
     * - 撤销其他设备后，当前设备保持 ACTIVE；
     * - 撤销当前设备后，立即清除本地凭据、递增 epoch、触发停止回调并锁定本机数据。
     */
    fun revokeSession(
        epoch: Long,
        profile: SavedServerProfile,
        sessionId: String,
    ): ScopedCallResult<RevokeSessionOutcome> {
        val partition = profile.partitionKey
        val knownCurrentSessionId = synchronized(stateLock) {
            profiles[profile.instanceId]?.currentSessionId
        } ?: credentialStore.load(partition)?.sessionId
        val isCurrentDevice = knownCurrentSessionId != null && knownCurrentSessionId == sessionId

        val callResult = executeProtected(epoch, profile) { token ->
            apiClient.revokeSession(profile.address, profile.cleartextConfirmedOrigin, token, sessionId)
        }
        return when (callResult) {
            is ScopedCallResult.StaleDiscarded -> ScopedCallResult.StaleDiscarded
            is ScopedCallResult.Failure -> callResult
            is ScopedCallResult.Success -> {
                if (!isCurrent(epoch, partition)) {
                    return ScopedCallResult.StaleDiscarded
                }
                if (isCurrentDevice) {
                    val locked = synchronized(stateLock) {
                        val current = profiles[profile.instanceId]
                        if (current != null && current.account.userId == partition.userId) {
                            profiles[profile.instanceId] = current.copy(
                                health = SessionHealth.LOCKED,
                                currentSessionId = null,
                                credentialCleanupFailed = true,
                            )
                            epochCounter.incrementAndGet()
                            saveProfilesLocked()
                            val cleared = credentialStore.clear(partition)
                            profiles[profile.instanceId] = checkNotNull(profiles[profile.instanceId]).copy(credentialCleanupFailed = !cleared)
                            saveProfilesLocked()
                            logger.info(event = "session.current_revoked", partitionTag = partition.shortTag)
                            true
                        } else {
                            false
                        }
                    }
                    if (locked) {
                        notifySessionStopped(partition, SessionStopReason.REVOKED)
                    }
                    ScopedCallResult.Success(
                        RevokeSessionOutcome(
                            revokedCurrentSession = true,
                            snapshot = currentSnapshot(),
                        )
                    )
                } else {
                    logger.info(event = "session.other_revoked", partitionTag = partition.shortTag)
                    ScopedCallResult.Success(
                        RevokeSessionOutcome(
                            revokedCurrentSession = false,
                            snapshot = currentSnapshot(),
                        )
                    )
                }
            }
        }
    }

    /**
     * 修改本人密码（POST /v1/auth/password）：
     * - 服务端校验当前密码并轮换当前设备凭据、撤销其他设备；
     * - 当前密码错误（401 invalid_credentials）仅提示错误，不清除或锁定当前会话；
     * - 成功后原子保存轮换后的新凭据，当前设备继续保持 ACTIVE。
     */
    fun changeOwnPassword(
        epoch: Long,
        profile: SavedServerProfile,
        currentPassword: String,
        newPassword: String,
    ): ScopedCallResult<ActiveSessionSnapshot> {
        if (currentPassword.isEmpty() || newPassword.codePointCount(0, newPassword.length) < MIN_PASSWORD_CODE_POINTS) {
            return ScopedCallResult.Failure(
                ApiError.HttpFailure(
                    status = 400,
                    code = "validation_error",
                    detail = "请输入当前密码，且新密码长度不少于 $MIN_PASSWORD_CODE_POINTS 位",
                )
            )
        }
        val partition = profile.partitionKey
        val callResult = executeProtected(epoch, profile) { token ->
            apiClient.changePassword(
                address = profile.address,
                cleartextConfirmedOrigin = profile.cleartextConfirmedOrigin,
                accessToken = token,
                currentPassword = currentPassword,
                newPassword = newPassword,
            )
        }
        return when (callResult) {
            is ScopedCallResult.StaleDiscarded -> ScopedCallResult.StaleDiscarded
            is ScopedCallResult.Failure -> callResult
            is ScopedCallResult.Success -> {
                val payload = callResult.value
                val nextAccess = payload.accessToken
                val nextRefresh = payload.refreshToken
                if (nextAccess.isNullOrBlank() || nextRefresh.isNullOrBlank() ||
                    payload.user.id != partition.userId || payload.user.status != "active" || payload.session.transport != "bearer") {
                    return ScopedCallResult.Failure(
                        ApiError.HttpFailure(
                            status = 500,
                            code = "invalid_response_schema",
                            detail = "修改密码后后台未返回新的会话令牌",
                        )
                    )
                }
                val savedSnapshot = synchronized(stateLock) {
                    if (!isCurrentLocked(epoch, partition)) {
                        null
                    } else {
                        val current = profiles[profile.instanceId]
                        if (current != null && current.account.userId == partition.userId) {
                            credentialStore.save(
                                partition = partition,
                                credentials = payload.toStoredCredentials(nextAccess, nextRefresh),
                            )
                            profiles[profile.instanceId] = current.copy(
                                health = SessionHealth.ACTIVE,
                                currentSessionId = payload.session.id,
                            )
                            saveProfilesLocked()
                            logger.info(event = "session.password_changed", partitionTag = partition.shortTag)
                            buildSnapshotLocked()
                        } else {
                            null
                        }
                    }
                }
                if (savedSnapshot == null) {
                    ScopedCallResult.StaleDiscarded
                } else {
                    ScopedCallResult.Success(savedSnapshot)
                }
            }
        }
    }

    /**
     * 汇总单个账号分区的本地下载、缓存与待办事件占用（用于二次确认前展示）。
     */
    fun inspectAccountStorage(instanceId: String, userId: String): PartitionUsageSummary =
        partitionStorage.summarizePartition(PartitionKey(instanceId = instanceId, userId = userId))

    /**
     * 汇总单个服务器实例下所有历史账号分区的本地下载、缓存与待办事件占用（用于删除后台前展示）。
     */
    fun inspectServerStorage(instanceId: String): ServerStorageSummary =
        partitionStorage.summarizeServer(instanceId)

    /**
     * 仅清除指定账号的本机凭据与分区数据（需用户二次确认后调用）。
     * 绝不触碰同后台其他账号、其他后台或服务端资产。
     */
    fun removeAccountData(instanceId: String, userId: String): RemoveAccountDataOutcome {
        val partition = PartitionKey(instanceId = instanceId, userId = userId)
        val wasActive: Boolean
        val removed: Boolean
        var capturedForLogout: Pair<SavedServerProfile, StoredCredentials>? = null
        synchronized(stateLock) {
            val current = profiles[instanceId]
            val matchesCurrentAccount = current != null && current.account.userId == userId
            wasActive = activeInstanceId == instanceId && matchesCurrentAccount
            if (current != null && current.account.userId == userId && current.health == SessionHealth.ACTIVE) {
                credentialStore.load(partition)?.let { capturedForLogout = current to it }
            }
            if (wasActive) {
                epochCounter.incrementAndGet()
            }
            val credentialsRemoved = credentialStore.clear(partition)
            removed = partitionStorage.deletePartition(partition) && credentialsRemoved
            if (current != null && current.account.userId == userId) {
                profiles[instanceId] = current.copy(
                    health = SessionHealth.SIGNED_OUT,
                    currentSessionId = null,
                    credentialCleanupFailed = !credentialsRemoved,
                )
                saveProfilesLocked()
            }
            logger.info(event = "partition.account_data_removed", partitionTag = partition.shortTag)
        }
        if (wasActive) {
            notifySessionStopped(partition, SessionStopReason.ACCOUNT_REMOVED)
        }
        capturedForLogout?.let { (prof, creds) ->
            try {
                if (verifyBackend(prof, currentNetworkGeneration())) apiClient.logout(prof.address, prof.cleartextConfirmedOrigin, creds.accessToken)
            } catch (_: Exception) {
                // 远端吊销失败不阻塞本地数据清理
            }
        }
        return RemoveAccountDataOutcome(removed = removed, snapshot = currentSnapshot())
    }

    /**
     * 删除指定后台及其下所有账号的本机数据（需用户二次确认后调用）。
     * - 仅清除该实例本地凭据、分区数据与档案；
     * - 尽最大努力吊销当前在线会话，不阻塞本地清理；
     * - 绝不影响其他后台，服务端资产保持原状。
     */
    fun deleteServer(instanceId: String): DeleteServerOutcome {
        val captured: Pair<SavedServerProfile, StoredCredentials?>?
        val deleted: Boolean
        synchronized(stateLock) {
            val existing = profiles[instanceId]
            if (existing == null) {
                return DeleteServerOutcome(
                    deleted = false,
                    remoteLogoutAttempted = false,
                    snapshot = buildSnapshotLocked(),
                )
            }
            val creds = credentialStore.load(existing.partitionKey)
            captured = existing to creds
            if (activeInstanceId == instanceId) {
                epochCounter.incrementAndGet()
            }
            profiles[instanceId] = existing.copy(health = SessionHealth.LOCKED, currentSessionId = null, credentialCleanupFailed = true)
            saveProfilesLocked()
            val credentialsRemoved = credentialStore.clearServer(instanceId)
            deleted = credentialsRemoved && partitionStorage.deleteServerPartitions(instanceId)
            if (credentialsRemoved) {
                profiles.remove(instanceId)
                if (activeInstanceId == instanceId) activeInstanceId = profiles.keys.firstOrNull()
            }
            saveProfilesLocked()
            if (credentialsRemoved) logger.info(event = "server.deleted", partitionTag = existing.partitionKey.shortTag)
        }

        val (removedProfile, removedCreds) = captured ?: return DeleteServerOutcome(
            deleted = false,
            remoteLogoutAttempted = false,
            snapshot = currentSnapshot(),
        )
        notifySessionStopped(removedProfile.partitionKey, SessionStopReason.SERVER_DELETED)

        var remoteLogoutAttempted = false
        if (removedCreds != null && removedProfile.health == SessionHealth.ACTIVE && verifyBackend(removedProfile, currentNetworkGeneration())) {
            remoteLogoutAttempted = true
            try {
                apiClient.logout(
                    removedProfile.address,
                    removedProfile.cleartextConfirmedOrigin,
                    removedCreds.accessToken,
                )
            } catch (_: Exception) {
                // 远端吊销失败不阻塞本地后台删除
            }
        }
        return DeleteServerOutcome(
            deleted = deleted,
            remoteLogoutAttempted = remoteLogoutAttempted,
            snapshot = currentSnapshot(),
        )
    }

    /**
     * 读取当前活跃分区的已下载离线内容：
     * - ACTIVE / REAUTH_REQUIRED 允许离线读取；
     * - SIGNED_OUT / LOCKED 严格锁定，返回 null。
     */
    fun readActiveDownloadPayload(trackId: String): ByteArray? {
        val active = synchronized(stateLock) { activeInstanceId?.let { profiles[it] } } ?: return null
        if (!active.health.allowsOfflineDataAccess) return null
        return partitionStorage.readDownloadPayload(active.partitionKey, trackId)
    }

    /** 本机分区操作与会话选择串行，禁止旧账号的迟到结果发布。 */
    internal fun <T> withActivePartitionAccess(
        epoch: Long,
        profile: SavedServerProfile,
        requireOnline: Boolean = false,
        action: () -> T,
    ): T? = synchronized(stateLock) {
        if (!isCurrentLocked(epoch, profile.partitionKey)) return null
        val active = profiles[profile.instanceId] ?: return null
        if (active.address != profile.address || active.cleartextConfirmedOrigin != profile.cleartextConfirmedOrigin) return null
        if (!active.health.allowsOfflineDataAccess || requireOnline && !active.health.allowsProtectedNetwork) return null
        action()
    }

    internal fun <T> withActiveDownloadAccess(
        epoch: Long,
        profile: SavedServerProfile,
        requireOnline: Boolean = false,
        action: () -> T,
    ): T? = withActivePartitionAccess(epoch, profile, requireOnline, action)

    /** 只刷新匿名能力，同一地址与实例的既有凭据保持原样。 */
    fun refreshAssetCapabilities(epoch: Long, profile: SavedServerProfile, detected: DetectedServer): Boolean =
        synchronized(stateLock) {
            if (!isCurrentLocked(epoch, profile.partitionKey)) return@synchronized false
            val active = profiles[profile.instanceId] ?: return@synchronized false
            if (detected.instanceId != active.instanceId || detected.address != active.address) return@synchronized false
            val next = active.copy(
                favorites = detected.favorites,
                playlists = detected.playlists,
                playlistSubscriptions = detected.playlistSubscriptions,
                playlistCopy = detected.playlistCopy,
            )
            if (next == active) return@synchronized false
            profiles[active.instanceId] = next
            saveProfilesLocked()
            true
        }

    /**
     * 读取当前活跃分区的本地播放缓存：SIGNED_OUT / LOCKED 严格锁定返回 null。
     */
    fun readActiveCachePayload(trackId: String): ByteArray? {
        val active = synchronized(stateLock) { activeInstanceId?.let { profiles[it] } } ?: return null
        if (!active.health.allowsOfflineDataAccess) return null
        return partitionStorage.readCachePayload(active.partitionKey, trackId)
    }

    /**
     * 在指定 epoch 与分区下拉取曲目列表（含并发 401 自动续期与迟到响应丢弃）。
     */
    fun loadTracks(epoch: Long, profile: SavedServerProfile, limit: Int = 20): ScopedCallResult<MemberTrackPage> =
        executeProtected(epoch, profile) { token ->
            apiClient.listTracks(profile.address, profile.cleartextConfirmedOrigin, token, limit)
        }

    /**
     * 在指定 epoch 与分区下搜索曲目；仅在响应到达时仍处于同一 epoch 且同分区，才记录本机搜索历史。
     */
    fun searchTracks(
        epoch: Long,
        profile: SavedServerProfile,
        query: String,
        limit: Int = 20,
    ): ScopedCallResult<MemberSearchPage> {
        val result = executeProtected(epoch, profile) { token ->
            apiClient.searchTracks(profile.address, profile.cleartextConfirmedOrigin, token, query, limit)
        }
        if (result is ScopedCallResult.Success) {
            if (!isCurrent(epoch, profile.partitionKey)) {
                logger.info(event = "session.stale_search_discarded", partitionTag = profile.partitionKey.shortTag)
                return ScopedCallResult.StaleDiscarded
            }
            if (query.isNotBlank()) {
                partitionStorage.appendSearchHistory(profile.partitionKey, query)
            }
        }
        return result
    }

    /**
     * 仅在 epoch 与活跃分区均未变化时，将检索词原子写入当前账号的本机搜索历史。
     */
    fun recordActiveSearchHistory(
        epoch: Long,
        profile: SavedServerProfile,
        query: String,
    ): ActiveSessionSnapshot? = synchronized(stateLock) {
        if (!isCurrentLocked(epoch, profile.partitionKey)) {
            return null
        }
        val active = activeInstanceId?.let { profiles[it] } ?: return null
        if (!active.health.allowsOfflineDataAccess) {
            return null
        }
        if (query.isNotBlank()) {
            partitionStorage.appendSearchHistory(profile.partitionKey, query)
        }
        buildSnapshotLocked()
    }

    fun clearActiveSearchHistory(): ActiveSessionSnapshot = synchronized(stateLock) {
        val active = activeInstanceId?.let { profiles[it] }
        if (active != null && active.health.allowsOfflineDataAccess) {
            partitionStorage.clearSearchHistory(active.partitionKey)
        }
        buildSnapshotLocked()
    }

    fun saveActiveQueue(snapshot: QueueSnapshot): ActiveSessionSnapshot = synchronized(stateLock) {
        val active = activeInstanceId?.let { profiles[it] }
        if (active != null && active.health.allowsOfflineDataAccess) {
            partitionStorage.writeQueue(active.partitionKey, snapshot)
        }
        buildSnapshotLocked()
    }

    /** 仅向发起播放时的活跃分区保存队列。 */
    fun saveActiveQueue(
        epoch: Long,
        profile: SavedServerProfile,
        snapshot: QueueSnapshot,
    ): ActiveSessionSnapshot? = synchronized(stateLock) {
        if (persistActiveQueue(epoch, profile, snapshot)) buildSnapshotLocked() else null
    }

    /** 只写队列快照，避免位置检查点反复读取无关的搜索历史和待报事件。 */
    internal fun persistActiveQueue(
        epoch: Long,
        profile: SavedServerProfile,
        snapshot: QueueSnapshot,
    ): Boolean = synchronized(stateLock) {
        if (!isCurrentLocked(epoch, profile.partitionKey)) return false
        val active = activeInstanceId?.let { profiles[it] } ?: return false
        if (!active.health.allowsOfflineDataAccess) return false
        partitionStorage.writeQueue(active.partitionKey, snapshot)
        true
    }

    fun <T> executeProtected(
        epoch: Long,
        profile: SavedServerProfile,
        call: (accessToken: String) -> ApiCallResult<T>,
    ): ScopedCallResult<T> {
        val partition = profile.partitionKey
        if (!isCurrent(epoch, partition)) {
            logger.info(event = "session.stale_before_call", partitionTag = partition.shortTag)
            return ScopedCallResult.StaleDiscarded
        }

        val generation = currentNetworkGeneration()
        if (!verifyBackend(profile, generation)) return ScopedCallResult.Failure(backendUnavailable())
        val (currentProfile, creds) = synchronized(stateLock) {
            if (!isCurrentLocked(epoch, partition)) {
                return ScopedCallResult.StaleDiscarded
            }
            val prof = profiles[profile.instanceId] ?: return ScopedCallResult.StaleDiscarded
            if (prof.address != profile.address || prof.cleartextConfirmedOrigin != profile.cleartextConfirmedOrigin ||
                generation != networkGeneration.get()) return ScopedCallResult.StaleDiscarded
            if (!prof.health.allowsProtectedNetwork) {
                return ScopedCallResult.Failure(
                    error = ApiError.Unauthorized("reauth_required", "会话已失效或已退出，请重新登录当前后台"),
                    reauthRequired = true,
                )
            }
            val loadedCreds = credentialStore.load(partition)
            if (loadedCreds == null) {
                markHealthForPartitionLocked(partition, SessionHealth.REAUTH_REQUIRED, prof.currentSessionId)
                return ScopedCallResult.Failure(
                    error = ApiError.Unauthorized("credentials_missing", "本地凭据已失效或不可用，请重新登录"),
                    reauthRequired = true,
                )
            }
            prof to loadedCreds
        }
        val expectedSessionId = creds.sessionId

        if (!isCurrent(epoch, partition) || generation != networkGeneration.get()) return ScopedCallResult.StaleDiscarded
        val firstAttempt = call(creds.accessToken)
        if (!isCurrent(epoch, partition) || generation != networkGeneration.get()) {
            logger.info(event = "session.stale_response_discarded", partitionTag = partition.shortTag)
            return ScopedCallResult.StaleDiscarded
        }

        when (firstAttempt) {
            is ApiCallResult.Success -> return ScopedCallResult.Success(firstAttempt.value)
            is ApiCallResult.Failure -> {
                val err = firstAttempt.error
                if (err !is ApiError.Unauthorized) {
                    return ScopedCallResult.Failure(err)
                }
                // 修改密码时提交错误当前密码返回 401 invalid_credentials，绝不应误判为当前会话失效。
                if (err.code == CODE_INVALID_CREDENTIALS) {
                    return ScopedCallResult.Failure(err, reauthRequired = false)
                }
                if (isTerminalRevocation(err.code)) {
                    invalidatePartitionCredentials(partition, err.code, expectedSessionId)
                    return ScopedCallResult.Failure(err, reauthRequired = true)
                }

                // 同会话并发续期合并（single-flight）
                val refreshed = refreshSingleFlight(currentProfile, creds.accessToken, expectedSessionId, generation)
                return when (refreshed) {
                    is RefreshOutcome.Rotated -> {
                        if (!isCurrent(epoch, partition)) {
                            logger.info(event = "session.stale_after_refresh_discarded", partitionTag = partition.shortTag)
                            return ScopedCallResult.StaleDiscarded
                        }
                        if (!verifyBackend(profile, generation) || !isCurrent(epoch, partition)) return ScopedCallResult.StaleDiscarded
                        val retry = call(refreshed.accessToken)
                        if (!isCurrent(epoch, partition) || generation != networkGeneration.get()) {
                            logger.info(event = "session.stale_retry_discarded", partitionTag = partition.shortTag)
                            return ScopedCallResult.StaleDiscarded
                        }
                        when (retry) {
                            is ApiCallResult.Success -> ScopedCallResult.Success(retry.value)
                            is ApiCallResult.Failure -> {
                                val retryErr = retry.error
                                if (retryErr is ApiError.Unauthorized) {
                                    if (retryErr.code == CODE_INVALID_CREDENTIALS) {
                                        ScopedCallResult.Failure(retryErr, reauthRequired = false)
                                    } else {
                                        invalidatePartitionCredentials(partition, retryErr.code, refreshed.sessionId)
                                        ScopedCallResult.Failure(retryErr, reauthRequired = true)
                                    }
                                } else {
                                    ScopedCallResult.Failure(retryErr)
                                }
                            }
                        }
                    }
                    is RefreshOutcome.ReauthRequired -> {
                        if (!isActivePartition(partition)) {
                            logger.info(event = "session.stale_after_refresh_discarded", partitionTag = partition.shortTag)
                            ScopedCallResult.StaleDiscarded
                        } else {
                            ScopedCallResult.Failure(refreshed.error, reauthRequired = true)
                        }
                    }
                    is RefreshOutcome.TransientFailure -> {
                        if (!isCurrent(epoch, partition)) {
                            logger.info(event = "session.stale_after_refresh_discarded", partitionTag = partition.shortTag)
                            ScopedCallResult.StaleDiscarded
                        } else {
                            ScopedCallResult.Failure(refreshed.error, reauthRequired = false)
                        }
                    }
                }
            }
        }
    }

    private sealed interface RefreshOutcome {
        data class Rotated(val accessToken: String, val sessionId: String) : RefreshOutcome
        data class ReauthRequired(val error: ApiError) : RefreshOutcome
        data class TransientFailure(val error: ApiError) : RefreshOutcome
    }

    private fun refreshSingleFlight(
        profile: SavedServerProfile,
        failedAccessToken: String,
        expectedSessionId: String,
        generation: Long,
    ): RefreshOutcome {
        val partition = profile.partitionKey
        var owner = false
        val future: CompletableFuture<RefreshOutcome>

        synchronized(refreshLock) {
            val latest = credentialStore.load(partition)
            if (latest != null && latest.accessToken != failedAccessToken && latest.sessionId == expectedSessionId) {
                return RefreshOutcome.Rotated(latest.accessToken, latest.sessionId)
            }
            val existing = inFlightRefreshes[partition]
            if (existing != null) {
                future = existing
            } else {
                val created = CompletableFuture<RefreshOutcome>()
                inFlightRefreshes[partition] = created
                future = created
                owner = true
            }
        }

        if (!owner) {
            return try {
                future.get(15, TimeUnit.SECONDS)
            } catch (_: Exception) {
                RefreshOutcome.TransientFailure(ApiError.Unreachable("等待会话续期超时，请重试"))
            }
        }

        var outcome: RefreshOutcome = RefreshOutcome.TransientFailure(ApiError.Unreachable("续期未完成，请重试"))
        try {
            val latest = synchronized(stateLock) {
                val cur = profiles[partition.instanceId]
                if (cur == null ||
                    cur.account.userId != partition.userId ||
                    cur.health != SessionHealth.ACTIVE ||
                    cur.address != profile.address ||
                    (cur.currentSessionId != null && cur.currentSessionId != expectedSessionId)
                ) {
                    return@synchronized null
                }
                credentialStore.load(partition)
            }
            outcome = if (latest == null) {
                markHealthForPartition(partition, SessionHealth.REAUTH_REQUIRED, expectedSessionId)
                RefreshOutcome.ReauthRequired(
                    ApiError.Unauthorized("credentials_missing", "续期凭据不存在或会话已变更，请重新登录")
                )
            } else if (latest.accessToken != failedAccessToken && latest.sessionId == expectedSessionId) {
                RefreshOutcome.Rotated(latest.accessToken, latest.sessionId)
            } else {
                if (!verifyBackend(profile, generation)) RefreshOutcome.TransientFailure(backendUnavailable())
                else when (val res = apiClient.refresh(profile.address, profile.cleartextConfirmedOrigin, latest.refreshToken)) {
                    is ApiCallResult.Success -> {
                        val nextAccess = res.value.accessToken
                        val nextRefresh = res.value.refreshToken
                        if (generation != networkGeneration.get()) {
                            RefreshOutcome.TransientFailure(backendUnavailable())
                        } else if (nextAccess.isNullOrBlank() || nextRefresh.isNullOrBlank() ||
                            res.value.user.id != partition.userId || res.value.user.status != "active" ||
                            res.value.session.id != expectedSessionId || res.value.session.transport != "bearer") {
                            invalidatePartitionCredentials(partition, "refresh_invalid_payload", expectedSessionId)
                            RefreshOutcome.ReauthRequired(
                                ApiError.Unauthorized("refresh_invalid_payload", "后台续期未返回有效令牌，请重新登录", res.requestId)
                            )
                        } else {
                            // 仅在原账号、同地址、同会话且仍为 ACTIVE 时原子落盘轮换凭据，严禁覆盖并发退出/锁定/改址/换号！
                            val stillSameSession = synchronized(stateLock) {
                                val current = profiles[partition.instanceId]
                                if (generation == networkGeneration.get() && current != null &&
                                    current.account.userId == partition.userId &&
                                    current.health == SessionHealth.ACTIVE &&
                                    current.address == profile.address &&
                                    (current.currentSessionId == null || current.currentSessionId == expectedSessionId)
                                ) {
                                    credentialStore.save(
                                        partition = partition,
                                        credentials = res.value.toStoredCredentials(nextAccess, nextRefresh),
                                    )
                                    if (current.currentSessionId != res.value.session.id) {
                                        profiles[partition.instanceId] = current.copy(
                                            currentSessionId = res.value.session.id,
                                        )
                                        saveProfilesLocked()
                                    }
                                    true
                                } else {
                                    false
                                }
                            }
                            if (stillSameSession) {
                                logger.info(event = "session.refresh_rotated", partitionTag = partition.shortTag)
                                RefreshOutcome.Rotated(nextAccess, res.value.session.id)
                            } else {
                                logger.info(event = "session.refresh_discarded_state_changed", partitionTag = partition.shortTag)
                                RefreshOutcome.ReauthRequired(
                                    ApiError.Unauthorized("session_state_changed", "当前会话状态已变更，迟到续期已丢弃")
                                )
                            }
                        }
                    }
                    is ApiCallResult.Failure -> {
                        val err = res.error
                        if (generation != networkGeneration.get()) {
                            RefreshOutcome.TransientFailure(backendUnavailable())
                        } else if (err is ApiError.Unauthorized) {
                            invalidatePartitionCredentials(partition, err.code, expectedSessionId)
                            logger.warn(
                                event = "session.refresh_unauthorized",
                                partitionTag = partition.shortTag,
                                errorCode = err.code,
                                requestId = err.requestId,
                            )
                            RefreshOutcome.ReauthRequired(err)
                        } else {
                            logger.warn(
                                event = "session.refresh_transient_error",
                                partitionTag = partition.shortTag,
                                errorCode = err.code,
                                requestId = err.requestId,
                            )
                            RefreshOutcome.TransientFailure(err)
                        }
                    }
                }
            }
        } catch (_: Throwable) {
            outcome = RefreshOutcome.TransientFailure(ApiError.Unreachable("续期过程出现异常，请稍后重试"))
        } finally {
            synchronized(refreshLock) {
                inFlightRefreshes.remove(partition, future)
            }
            future.complete(outcome)
        }
        return outcome
    }

    private fun invalidatePartitionCredentials(
        partition: PartitionKey,
        errorCode: String?,
        expectedSessionId: String? = null,
    ) {
        val terminal = isTerminalRevocation(errorCode)
        val nextHealth = if (terminal) SessionHealth.LOCKED else SessionHealth.REAUTH_REQUIRED
        val shouldNotifyStopped = synchronized(stateLock) {
            val current = profiles[partition.instanceId] ?: return@synchronized false
            if (current.account.userId != partition.userId) return@synchronized false
            // 若用户已重登出新会话 S2，迟到的旧会话 S1 失效通知严禁清除或锁定 S2。
            if (expectedSessionId != null && current.currentSessionId != null && current.currentSessionId != expectedSessionId) {
                return@synchronized false
            }
            // 严禁把已锁定的 SIGNED_OUT/LOCKED 降级回离线可读的 REAUTH_REQUIRED。
            if (!terminal && current.health.isLocalDataLocked) {
                return@synchronized false
            }
            val cleared = credentialStore.clear(partition)
            val resultingHealth = if (cleared) nextHealth else SessionHealth.LOCKED
            val changed = current.health != resultingHealth || current.currentSessionId != null || current.credentialCleanupFailed != !cleared
            if (changed) {
                profiles[partition.instanceId] = current.copy(
                    health = resultingHealth,
                    currentSessionId = null,
                    credentialCleanupFailed = !cleared,
                )
                if (resultingHealth.isLocalDataLocked && activeInstanceId == partition.instanceId) {
                    epochCounter.incrementAndGet()
                }
                saveProfilesLocked()
            }
            resultingHealth.isLocalDataLocked
        }
        if (shouldNotifyStopped) {
            notifySessionStopped(partition, SessionStopReason.REVOKED)
        }
    }

    private fun isTerminalRevocation(code: String?): Boolean =
        code == CODE_ACCOUNT_DISABLED || code == CODE_SESSION_REVOKED || code == CODE_MEMBER_DISABLED

    private fun markHealthForPartition(
        partition: PartitionKey,
        health: SessionHealth,
        expectedSessionId: String? = null,
    ) {
        synchronized(stateLock) {
            markHealthForPartitionLocked(partition, health, expectedSessionId)
        }
    }

    private fun markHealthForPartitionLocked(
        partition: PartitionKey,
        health: SessionHealth,
        expectedSessionId: String? = null,
    ) {
        val current = profiles[partition.instanceId] ?: return
        if (current.account.userId != partition.userId) return
        if (expectedSessionId != null && current.currentSessionId != null && current.currentSessionId != expectedSessionId) {
            return
        }
        // 严禁从已锁定态降级为离线可读的 REAUTH_REQUIRED。
        if (health == SessionHealth.REAUTH_REQUIRED && current.health.isLocalDataLocked) {
            return
        }
        if (current.health != health || (health != SessionHealth.ACTIVE && current.currentSessionId != null)) {
            profiles[partition.instanceId] = current.copy(
                health = health,
                currentSessionId = if (health == SessionHealth.ACTIVE) current.currentSessionId else null,
            )
            saveProfilesLocked()
        }
    }

    private fun isCurrentLocked(epoch: Long, partition: PartitionKey): Boolean {
        if (epochCounter.get() != epoch) return false
        val active = activeInstanceId?.let { profiles[it] } ?: return false
        return active.partitionKey == partition
    }

    private fun isActivePartition(partition: PartitionKey): Boolean = synchronized(stateLock) {
        val active = activeInstanceId?.let { profiles[it] } ?: return false
        active.partitionKey == partition
    }

    private fun buildSnapshotLocked(): ActiveSessionSnapshot {
        val active = activeInstanceId?.let { profiles[it] }
        val serverList = profiles.values.toList()
        if (active == null || active.health.isLocalDataLocked) {
            return ActiveSessionSnapshot(
                epoch = epochCounter.get(),
                activeServer = active,
                servers = serverList,
            )
        }
        val partition = active.partitionKey
        return ActiveSessionSnapshot(
            epoch = epochCounter.get(),
            activeServer = active,
            servers = serverList,
            queue = partitionStorage.readQueue(partition),
            searchHistory = partitionStorage.readSearchHistory(partition),
            pendingEvents = partitionStorage.readPendingEvents(partition),
        )
    }

    private fun profilesFile(): File = File(rootDir, "profiles.json")

    private fun saveProfilesLocked() {
        val arr = profiles.values.map { p ->
            linkedMapOf<String, Any?>(
                "instanceId" to p.instanceId,
                "displayUrl" to p.address.displayUrl,
                "cleartextConfirmedOrigin" to p.cleartextConfirmedOrigin,
                "serverVersion" to p.serverVersion,
                "audio" to p.audio,
                "transcode" to p.transcode,
                "relay" to p.relay,
                "favorites" to p.favorites,
                "playlists" to p.playlists,
                "playlistSubscriptions" to p.playlistSubscriptions,
                "playlistCopy" to p.playlistCopy,
                "userId" to p.account.userId,
                "username" to p.account.username,
                "displayName" to p.account.displayName,
                "role" to p.account.role,
                "health" to p.health.name,
                "currentSessionId" to p.currentSessionId,
                "credentialCleanupFailed" to p.credentialCleanupFailed,
            )
        }
        val root = linkedMapOf<String, Any?>(
            "activeInstanceId" to activeInstanceId,
            "servers" to arr,
        )
        writeAtomicBytes(profilesFile(), SimpleJson.encode(root).toByteArray(Charsets.UTF_8))
    }

    private fun loadProfilesFromDisk() {
        val file = profilesFile()
        if (!file.isFile) return
        try {
            val root = SimpleJson.parseObject(file.readText(Charsets.UTF_8))
            val arr = root["servers"] as? List<*> ?: return
            for (entry in arr) {
                val obj = entry as? Map<*, *> ?: continue
                val instanceId = (obj["instanceId"] as? String).orEmpty()
                val displayUrl = (obj["displayUrl"] as? String).orEmpty()
                val parsedAddr = ServerAddress.parse(displayUrl) as? ServerAddressResult.Valid ?: continue
                val userId = (obj["userId"] as? String).orEmpty()
                val username = (obj["username"] as? String).orEmpty()
                val displayName = (obj["displayName"] as? String).orEmpty()
                val role = (obj["role"] as? String).orEmpty()
                if (instanceId.isBlank() || userId.isBlank() || username.isBlank()) continue
                val health = try {
                    SessionHealth.valueOf((obj["health"] as? String) ?: SessionHealth.ACTIVE.name)
                } catch (_: Exception) {
                    SessionHealth.ACTIVE
                }
                val rawConfirmedOrigin = (obj["cleartextConfirmedOrigin"] as? String)?.takeIf { it.isNotBlank() }
                // 历史持久化若含当前变体已禁止的明文地址，保留本机离线数据不删除，但撤销确认状态以阻断联网发包。
                val confirmedOrigin = if (
                    parsedAddr.address.isCleartext &&
                    cleartextEvaluator(CleartextPolicy.classifyHost(parsedAddr.address.host)) == CleartextHostPolicy.FORBIDDEN
                ) {
                    null
                } else {
                    rawConfirmedOrigin
                }
                val savedSessionId = (obj["currentSessionId"] as? String)?.takeIf { it.isNotBlank() }
                profiles[instanceId] = SavedServerProfile(
                    instanceId = instanceId,
                    address = parsedAddr.address,
                    cleartextConfirmedOrigin = confirmedOrigin,
                    serverVersion = (obj["serverVersion"] as? String).orEmpty(),
                    audio = (obj["audio"] as? Boolean) ?: true,
                    transcode = (obj["transcode"] as? Boolean) ?: false,
                    relay = (obj["relay"] as? Boolean) ?: false,
                    favorites = (obj["favorites"] as? Boolean) ?: false,
                    playlists = (obj["playlists"] as? Boolean) ?: false,
                    playlistSubscriptions = (obj["playlistSubscriptions"] as? Boolean) ?: false,
                    playlistCopy = (obj["playlistCopy"] as? Boolean) ?: false,
                    account = SavedAccountSummary(
                        userId = userId,
                        username = username,
                        displayName = displayName.ifBlank { username },
                        role = role.ifBlank { "member" },
                    ),
                    health = if ((obj["credentialCleanupFailed"] as? Boolean) == true) SessionHealth.LOCKED else health,
                    currentSessionId = savedSessionId,
                    credentialCleanupFailed = (obj["credentialCleanupFailed"] as? Boolean) == true,
                )
            }
            val savedActive = (root["activeInstanceId"] as? String)?.takeIf { it.isNotBlank() }
            activeInstanceId = savedActive?.takeIf { profiles.containsKey(it) } ?: profiles.keys.firstOrNull()
        } catch (_: Exception) {
            logger.warn(event = "session.profiles_load_failed")
        }
    }

    private fun AuthSessionResponse.toStoredCredentials(
        accessToken: String,
        refreshToken: String,
    ): StoredCredentials = StoredCredentials(
        accessToken = accessToken,
        refreshToken = refreshToken,
        sessionId = session.id,
        accessExpiresAt = session.accessExpiresAt,
        refreshExpiresAt = session.refreshExpiresAt,
        absoluteExpiresAt = session.absoluteExpiresAt,
    )

    companion object {
        const val MIN_PASSWORD_CODE_POINTS = 10
        private const val CODE_INVALID_CREDENTIALS = "invalid_credentials"
        private const val CODE_ACCOUNT_DISABLED = "account_disabled"
        private const val CODE_SESSION_REVOKED = "session_revoked"
        private const val CODE_MEMBER_DISABLED = "member_disabled"
    }
}
