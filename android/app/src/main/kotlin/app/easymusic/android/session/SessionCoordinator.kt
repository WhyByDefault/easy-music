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
import app.easymusic.android.security.CredentialStore
import app.easymusic.android.security.SanitizedLogger
import app.easymusic.android.security.SimpleJson
import app.easymusic.android.security.StoredCredentials
import app.easymusic.android.security.writeAtomicBytes
import app.easymusic.android.server.DetectedServer
import app.easymusic.android.server.ServerAddress
import app.easymusic.android.server.ServerAddressResult
import java.io.File
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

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
    private val onSessionStopped: ((PartitionKey, String) -> Unit)? = null,
) {
    private val stateLock = Any()
    private val epochCounter = AtomicLong(1L)
    private val profiles = LinkedHashMap<String, SavedServerProfile>()
    private var activeInstanceId: String? = null

    private val refreshLock = Any()
    private val inFlightRefreshes = ConcurrentHashMap<PartitionKey, CompletableFuture<RefreshOutcome>>()

    init {
        loadProfilesFromDisk()
    }

    fun currentEpoch(): Long = epochCounter.get()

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
        val instanceId = server.instanceId?.trim().orEmpty()
        if (instanceId.isEmpty()) {
            logger.warn(event = "session.login_rejected_no_instance_id")
            return LoginOutcome.Failure("该后台未返回实例标识（instanceId），无法安全隔离多后台数据，请升级后台后重试")
        }

        val trimmedUser = username.trim()
        if (trimmedUser.isEmpty() || password.isEmpty()) {
            return LoginOutcome.Failure("请填写账号和密码")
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
                val payload = result.value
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
                val previousActive = synchronized(stateLock) {
                    val prev = activeInstanceId?.let { profiles[it] }
                    // 若同一后台之前登录了其他账号，清除旧账号凭据（保留其隔离数据待原账号重登恢复）
                    val existing = profiles[instanceId]
                    if (existing != null && existing.account.userId != newProfile.account.userId) {
                        credentialStore.clear(existing.partitionKey)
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
                    onSessionStopped?.invoke(previousActive, "switch")
                }
                val snapshot = synchronized(stateLock) { buildSnapshotLocked() }
                LoginOutcome.Success(snapshot)
            }
        }
    }

    /**
     * 使用已有后台的地址与已确认明文源重新登录原账号或换号登录。
     */
    fun reloginServer(
        instanceId: String,
        username: String,
        password: String,
        deviceName: String = "EasyMusic Android",
    ): LoginOutcome {
        val existing = synchronized(stateLock) { profiles[instanceId] }
            ?: return LoginOutcome.Failure("目标后台不存在")
        val detected = DetectedServer(
            address = existing.address,
            apiVersion = "v1",
            serverVersion = existing.serverVersion,
            audio = existing.audio,
            transcode = existing.transcode,
            relay = existing.relay,
            instanceId = existing.instanceId,
        )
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
     * - 仅允许同实例更新地址，并清除旧凭据置 REAUTH_REQUIRED，引导用户在新地址重登原账号恢复本机数据；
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

        val stoppedKey: PartitionKey?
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
            if (detected.address.isCleartext && cleartextConfirmedOrigin != detected.address.cleartextOriginKey) {
                logger.warn(
                    event = "server.address_update_cleartext_unconfirmed",
                    partitionTag = existing.partitionKey.shortTag,
                )
                return@synchronized UpdateAddressOutcome.CleartextConfirmationRequired(detected.address)
            }

            // 同实例改址：绝不把旧令牌直接发往新地址；清除旧凭据、要求重登原账号恢复本机数据。
            credentialStore.clear(existing.partitionKey)
            val updated = existing.copy(
                address = detected.address,
                cleartextConfirmedOrigin = if (detected.address.isCleartext) cleartextConfirmedOrigin else null,
                serverVersion = detected.serverVersion,
                audio = detected.audio,
                transcode = detected.transcode,
                relay = detected.relay,
                health = SessionHealth.REAUTH_REQUIRED,
                currentSessionId = null,
            )
            profiles[instanceId] = updated
            val wasActive = activeInstanceId == instanceId
            if (wasActive) {
                epochCounter.incrementAndGet()
            }
            saveProfilesLocked()
            logger.info(event = "server.address_updated", partitionTag = existing.partitionKey.shortTag)
            return@synchronized UpdateAddressOutcome.UpdatedReauthRequired(buildSnapshotLocked())
        }
        if (outcome is UpdateAddressOutcome.UpdatedReauthRequired) {
            stoppedKey = synchronized(stateLock) {
                profiles[instanceId]?.takeIf { activeInstanceId == instanceId }?.partitionKey
            }
            if (stoppedKey != null) {
                onSessionStopped?.invoke(stoppedKey, "address_changed")
            }
        }
        return outcome
    }

    /**
     * 退出指定后台：尽最大努力吊销服务端当前会话，随后清除本地加密凭据、锁定本机数据（不删文件），
     * 仅在重新登录同一账号后恢复。
     */
    fun logoutServer(instanceId: String): LogoutOutcome {
        val captured = synchronized(stateLock) {
            val p = profiles[instanceId] ?: return LogoutOutcome(false, buildSnapshotLocked())
            p to credentialStore.load(p.partitionKey)
        }
        val profile = captured.first
        val creds = captured.second
        var remoteRevoked = false
        var note: String? = null

        if (creds != null && profile.health == SessionHealth.ACTIVE) {
            when (val res = apiClient.logout(profile.address, profile.cleartextConfirmedOrigin, creds.accessToken)) {
                is ApiCallResult.Success -> remoteRevoked = true
                is ApiCallResult.Failure -> {
                    val err = res.error
                    if (err is ApiError.Unauthorized && !isTerminalRevocation(err.code)) {
                        when (val refreshed = refreshSingleFlight(profile, creds.accessToken)) {
                            is RefreshOutcome.Rotated -> {
                                val retry = apiClient.logout(
                                    profile.address,
                                    profile.cleartextConfirmedOrigin,
                                    refreshed.accessToken,
                                )
                                if (retry is ApiCallResult.Success) {
                                    remoteRevoked = true
                                } else {
                                    note = "本地已安全退出并锁定数据，远端会话撤销未确认"
                                }
                            }
                            else -> note = "本地已安全退出并锁定数据，远端会话已失效或暂不可达"
                        }
                    } else {
                        note = "本地已安全退出并锁定数据，远端不可达时将在下次登录时失效"
                    }
                }
            }
        }

        val stoppedPartition = synchronized(stateLock) {
            val current = profiles[instanceId]
            if (current != null && current.account.userId == profile.account.userId) {
                credentialStore.clear(current.partitionKey)
                profiles[instanceId] = current.copy(
                    health = SessionHealth.SIGNED_OUT,
                    currentSessionId = null,
                )
                if (activeInstanceId == instanceId) {
                    epochCounter.incrementAndGet()
                }
                saveProfilesLocked()
                logger.info(event = "session.logged_out", partitionTag = current.partitionKey.shortTag)
                current.partitionKey
            } else {
                null
            }
        }
        if (stoppedPartition != null) {
            onSessionStopped?.invoke(stoppedPartition, "logout")
        }
        return LogoutOutcome(
            remoteRevoked = remoteRevoked,
            snapshot = currentSnapshot(),
            note = note,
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
            onSessionStopped?.invoke(previousPartition, "switch")
        }
        return synchronized(stateLock) { buildSnapshotLocked() }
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
                            credentialStore.clear(partition)
                            profiles[profile.instanceId] = current.copy(
                                health = SessionHealth.LOCKED,
                                currentSessionId = null,
                            )
                            epochCounter.incrementAndGet()
                            saveProfilesLocked()
                            logger.info(event = "session.current_revoked", partitionTag = partition.shortTag)
                            true
                        } else {
                            false
                        }
                    }
                    if (locked) {
                        onSessionStopped?.invoke(partition, "revoked")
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
        if (currentPassword.isEmpty() || newPassword.length < 10) {
            return ScopedCallResult.Failure(
                ApiError.HttpFailure(
                    status = 400,
                    code = "validation_error",
                    detail = "请输入当前密码，且新密码长度不少于 10 位",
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
                if (nextAccess.isNullOrBlank() || nextRefresh.isNullOrBlank()) {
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
        synchronized(stateLock) {
            val current = profiles[instanceId]
            val matchesCurrentAccount = current != null && current.account.userId == userId
            wasActive = activeInstanceId == instanceId && matchesCurrentAccount
            if (wasActive) {
                epochCounter.incrementAndGet()
            }
            credentialStore.clear(partition)
            removed = partitionStorage.deletePartition(partition)
            if (current != null && current.account.userId == userId) {
                profiles[instanceId] = current.copy(
                    health = SessionHealth.SIGNED_OUT,
                    currentSessionId = null,
                )
                saveProfilesLocked()
            }
            logger.info(event = "partition.account_data_removed", partitionTag = partition.shortTag)
        }
        if (wasActive) {
            onSessionStopped?.invoke(partition, "account_removed")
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
            credentialStore.clearServer(instanceId)
            deleted = partitionStorage.deleteServerPartitions(instanceId)
            profiles.remove(instanceId)
            if (activeInstanceId == instanceId) {
                activeInstanceId = profiles.keys.firstOrNull()
            }
            saveProfilesLocked()
            logger.info(event = "server.deleted", partitionTag = existing.partitionKey.shortTag)
        }

        val (removedProfile, removedCreds) = captured ?: return DeleteServerOutcome(
            deleted = false,
            remoteLogoutAttempted = false,
            snapshot = currentSnapshot(),
        )
        onSessionStopped?.invoke(removedProfile.partitionKey, "server_deleted")

        var remoteLogoutAttempted = false
        if (removedCreds != null && removedProfile.health == SessionHealth.ACTIVE) {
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

        val currentProfile = synchronized(stateLock) { profiles[profile.instanceId] } ?: return ScopedCallResult.StaleDiscarded
        if (!currentProfile.health.allowsProtectedNetwork) {
            return ScopedCallResult.Failure(
                error = ApiError.Unauthorized("reauth_required", "会话已失效或已退出，请重新登录当前后台"),
                reauthRequired = true,
            )
        }

        val creds = credentialStore.load(partition)
        if (creds == null) {
            markHealthForPartition(partition, SessionHealth.REAUTH_REQUIRED)
            return ScopedCallResult.Failure(
                error = ApiError.Unauthorized("credentials_missing", "本地凭据已失效或不可用，请重新登录"),
                reauthRequired = true,
            )
        }

        val firstAttempt = call(creds.accessToken)
        if (!isCurrent(epoch, partition)) {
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
                if (err.code == "invalid_credentials") {
                    return ScopedCallResult.Failure(err, reauthRequired = false)
                }
                if (isTerminalRevocation(err.code)) {
                    invalidatePartitionCredentials(partition, err.code)
                    return ScopedCallResult.Failure(err, reauthRequired = true)
                }

                // 同会话并发续期合并（single-flight）
                val refreshed = refreshSingleFlight(currentProfile, creds.accessToken)
                return when (refreshed) {
                    is RefreshOutcome.Rotated -> {
                        if (!isCurrent(epoch, partition)) {
                            logger.info(event = "session.stale_after_refresh_discarded", partitionTag = partition.shortTag)
                            return ScopedCallResult.StaleDiscarded
                        }
                        val retry = call(refreshed.accessToken)
                        if (!isCurrent(epoch, partition)) {
                            logger.info(event = "session.stale_retry_discarded", partitionTag = partition.shortTag)
                            return ScopedCallResult.StaleDiscarded
                        }
                        when (retry) {
                            is ApiCallResult.Success -> ScopedCallResult.Success(retry.value)
                            is ApiCallResult.Failure -> {
                                val retryErr = retry.error
                                if (retryErr is ApiError.Unauthorized) {
                                    if (retryErr.code == "invalid_credentials") {
                                        ScopedCallResult.Failure(retryErr, reauthRequired = false)
                                    } else {
                                        invalidatePartitionCredentials(partition, retryErr.code)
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
        data class Rotated(val accessToken: String) : RefreshOutcome
        data class ReauthRequired(val error: ApiError) : RefreshOutcome
        data class TransientFailure(val error: ApiError) : RefreshOutcome
    }

    private fun refreshSingleFlight(
        profile: SavedServerProfile,
        failedAccessToken: String,
    ): RefreshOutcome {
        val partition = profile.partitionKey
        var owner = false
        val future: CompletableFuture<RefreshOutcome>

        synchronized(refreshLock) {
            val latest = credentialStore.load(partition)
            if (latest != null && latest.accessToken != failedAccessToken) {
                return RefreshOutcome.Rotated(latest.accessToken)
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
            val latest = credentialStore.load(partition)
            outcome = if (latest == null) {
                markHealthForPartition(partition, SessionHealth.REAUTH_REQUIRED)
                RefreshOutcome.ReauthRequired(
                    ApiError.Unauthorized("credentials_missing", "续期凭据不存在，请重新登录")
                )
            } else if (latest.accessToken != failedAccessToken) {
                RefreshOutcome.Rotated(latest.accessToken)
            } else {
                when (val res = apiClient.refresh(profile.address, profile.cleartextConfirmedOrigin, latest.refreshToken)) {
                    is ApiCallResult.Success -> {
                        val nextAccess = res.value.accessToken
                        val nextRefresh = res.value.refreshToken
                        if (nextAccess.isNullOrBlank() || nextRefresh.isNullOrBlank()) {
                            invalidatePartitionCredentials(partition, "refresh_invalid_payload")
                            RefreshOutcome.ReauthRequired(
                                ApiError.Unauthorized("refresh_invalid_payload", "后台续期未返回有效令牌，请重新登录", res.requestId)
                            )
                        } else {
                            // 仅在原账号仍为该后台当前账号时原子落盘轮换凭据，防止同后台换号后旧凭据写回磁盘
                            val stillSameAccount = synchronized(stateLock) {
                                val current = profiles[partition.instanceId]
                                if (current != null && current.account.userId == partition.userId) {
                                    credentialStore.save(
                                        partition = partition,
                                        credentials = res.value.toStoredCredentials(nextAccess, nextRefresh),
                                    )
                                    if (current.health != SessionHealth.ACTIVE || current.currentSessionId != res.value.session.id) {
                                        profiles[partition.instanceId] = current.copy(
                                            health = SessionHealth.ACTIVE,
                                            currentSessionId = res.value.session.id,
                                        )
                                        saveProfilesLocked()
                                    }
                                    true
                                } else {
                                    false
                                }
                            }
                            if (stillSameAccount) {
                                logger.info(event = "session.refresh_rotated", partitionTag = partition.shortTag)
                                RefreshOutcome.Rotated(nextAccess)
                            } else {
                                logger.info(event = "session.refresh_discarded_account_changed", partitionTag = partition.shortTag)
                                RefreshOutcome.ReauthRequired(
                                    ApiError.Unauthorized("account_changed", "当前后台已切换账号，旧续期已丢弃")
                                )
                            }
                        }
                    }
                    is ApiCallResult.Failure -> {
                        val err = res.error
                        if (err is ApiError.Unauthorized) {
                            invalidatePartitionCredentials(partition, err.code)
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

    private fun invalidatePartitionCredentials(partition: PartitionKey, errorCode: String?) {
        val terminal = isTerminalRevocation(errorCode)
        val nextHealth = if (terminal) SessionHealth.LOCKED else SessionHealth.REAUTH_REQUIRED
        val shouldNotifyStopped = synchronized(stateLock) {
            credentialStore.clear(partition)
            val current = profiles[partition.instanceId]
            if (current != null && current.account.userId == partition.userId) {
                val changed = current.health != nextHealth || current.currentSessionId != null
                if (changed) {
                    profiles[partition.instanceId] = current.copy(
                        health = nextHealth,
                        currentSessionId = null,
                    )
                    if (terminal && activeInstanceId == partition.instanceId) {
                        epochCounter.incrementAndGet()
                    }
                    saveProfilesLocked()
                }
                terminal
            } else {
                false
            }
        }
        if (shouldNotifyStopped) {
            onSessionStopped?.invoke(partition, "revoked")
        }
    }

    private fun isTerminalRevocation(code: String?): Boolean =
        code == "account_disabled" || code == "session_revoked" || code == "member_disabled"

    private fun markHealthForPartition(partition: PartitionKey, health: SessionHealth) {
        synchronized(stateLock) {
            val current = profiles[partition.instanceId] ?: return
            if (current.account.userId == partition.userId && (current.health != health || current.currentSessionId != null)) {
                profiles[partition.instanceId] = current.copy(
                    health = health,
                    currentSessionId = if (health == SessionHealth.ACTIVE) current.currentSessionId else null,
                )
                saveProfilesLocked()
            }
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
                "userId" to p.account.userId,
                "username" to p.account.username,
                "displayName" to p.account.displayName,
                "role" to p.account.role,
                "health" to p.health.name,
                "currentSessionId" to p.currentSessionId,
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
                val confirmedOrigin = (obj["cleartextConfirmedOrigin"] as? String)?.takeIf { it.isNotBlank() }
                val savedSessionId = (obj["currentSessionId"] as? String)?.takeIf { it.isNotBlank() }
                profiles[instanceId] = SavedServerProfile(
                    instanceId = instanceId,
                    address = parsedAddr.address,
                    cleartextConfirmedOrigin = confirmedOrigin,
                    serverVersion = (obj["serverVersion"] as? String).orEmpty(),
                    audio = (obj["audio"] as? Boolean) ?: true,
                    transcode = (obj["transcode"] as? Boolean) ?: false,
                    relay = (obj["relay"] as? Boolean) ?: false,
                    account = SavedAccountSummary(
                        userId = userId,
                        username = username,
                        displayName = displayName.ifBlank { username },
                        role = role.ifBlank { "member" },
                    ),
                    health = health,
                    currentSessionId = savedSessionId,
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
}
