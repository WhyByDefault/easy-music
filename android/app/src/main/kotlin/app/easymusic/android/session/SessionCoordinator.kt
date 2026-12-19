package app.easymusic.android.session

import AuthSessionResponse
import CurrentAuthResponse
import MemberSearchPage
import MemberTrackPage
import app.easymusic.android.partition.PartitionKey
import app.easymusic.android.partition.PartitionStorage
import app.easymusic.android.partition.PendingPlayEvent
import app.easymusic.android.partition.QueueSnapshot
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
    ACTIVE,
    REAUTH_REQUIRED,
    LOCKED,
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

/**
 * 多后台会话、并发续期（single-flight）与迟到响应隔离协调器：
 * - 每个后台以服务端 instanceId 为主键保存一个个人账号；
 * - 切换后台时递增单调 epoch，所有迟到响应在写入状态或本地存储前核验 epoch 与分区键，不匹配即丢弃；
 * - 同会话并发 401 续期合并为一次 refresh，原子落盘轮换凭据，续期失败按规则停止受保护请求。
 */
class SessionCoordinator(
    private val rootDir: File,
    private val apiClient: SessionApiClient,
    private val credentialStore: CredentialStore,
    val partitionStorage: PartitionStorage,
    private val logger: SanitizedLogger = SanitizedLogger(),
    private val onBeforeSwitch: ((PartitionKey) -> Unit)? = null,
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
                }
                val snapshot = synchronized(stateLock) { buildSnapshotLocked() }
                LoginOutcome.Success(snapshot)
            }
        }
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
        if (active != null) {
            partitionStorage.clearSearchHistory(active.partitionKey)
        }
        buildSnapshotLocked()
    }

    fun saveActiveQueue(snapshot: QueueSnapshot): ActiveSessionSnapshot = synchronized(stateLock) {
        val active = activeInstanceId?.let { profiles[it] }
        if (active != null) {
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
        if (currentProfile.health != SessionHealth.ACTIVE) {
            return ScopedCallResult.Failure(
                error = ApiError.Unauthorized("reauth_required", "会话已失效，请重新登录当前后台"),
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
                if (isTerminalRevocation(err.code)) {
                    invalidatePartitionCredentials(partition, err.code)
                    return ScopedCallResult.Failure(err, reauthRequired = true)
                }

                // 同会话并发续期合并（single-flight）
                val refreshed = refreshSingleFlight(currentProfile, creds.accessToken)
                if (!isCurrent(epoch, partition)) {
                    logger.info(event = "session.stale_after_refresh_discarded", partitionTag = partition.shortTag)
                    return ScopedCallResult.StaleDiscarded
                }

                return when (refreshed) {
                    is RefreshOutcome.Rotated -> {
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
                                    invalidatePartitionCredentials(partition, retryErr.code)
                                    ScopedCallResult.Failure(retryErr, reauthRequired = true)
                                } else {
                                    ScopedCallResult.Failure(retryErr)
                                }
                            }
                        }
                    }
                    is RefreshOutcome.ReauthRequired -> {
                        ScopedCallResult.Failure(refreshed.error, reauthRequired = true)
                    }
                    is RefreshOutcome.TransientFailure -> {
                        ScopedCallResult.Failure(refreshed.error, reauthRequired = false)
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
                                    if (current.health != SessionHealth.ACTIVE) {
                                        profiles[partition.instanceId] = current.copy(health = SessionHealth.ACTIVE)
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
        val nextHealth = if (isTerminalRevocation(errorCode)) SessionHealth.LOCKED else SessionHealth.REAUTH_REQUIRED
        synchronized(stateLock) {
            credentialStore.clear(partition)
            val current = profiles[partition.instanceId]
            if (current != null && current.account.userId == partition.userId && current.health != nextHealth) {
                profiles[partition.instanceId] = current.copy(health = nextHealth)
                saveProfilesLocked()
            }
        }
    }

    private fun isTerminalRevocation(code: String?): Boolean =
        code == "account_disabled" || code == "session_revoked" || code == "member_disabled"

    private fun markHealthForPartition(partition: PartitionKey, health: SessionHealth) {
        synchronized(stateLock) {
            val current = profiles[partition.instanceId] ?: return
            if (current.account.userId == partition.userId && current.health != health) {
                profiles[partition.instanceId] = current.copy(health = health)
                saveProfilesLocked()
            }
        }
    }

    private fun buildSnapshotLocked(): ActiveSessionSnapshot {
        val active = activeInstanceId?.let { profiles[it] }
        val serverList = profiles.values.toList()
        if (active == null) {
            return ActiveSessionSnapshot(
                epoch = epochCounter.get(),
                activeServer = null,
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
