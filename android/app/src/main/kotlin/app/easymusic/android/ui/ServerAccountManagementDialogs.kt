package app.easymusic.android.ui

import SessionMeta
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.easymusic.android.partition.PartitionUsageSummary
import app.easymusic.android.partition.ServerStorageSummary
import app.easymusic.android.security.CleartextHostPolicy
import app.easymusic.android.security.CleartextPolicy
import app.easymusic.android.server.ServerAddress
import app.easymusic.android.server.ServerAddressResult
import app.easymusic.android.server.ServerOnboardingState
import app.easymusic.android.server.ServerProbeResult
import app.easymusic.android.server.ServerProber
import app.easymusic.android.session.ActiveSessionSnapshot
import app.easymusic.android.session.LoginOutcome
import app.easymusic.android.session.SavedServerProfile
import app.easymusic.android.session.ScopedCallResult
import app.easymusic.android.session.SessionCoordinator
import app.easymusic.android.session.UpdateAddressOutcome
import app.easymusic.android.ui.components.EasyMusicPrimaryButton
import app.easymusic.android.ui.components.EasyMusicTextField
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun LogoutConfirmDialog(
    profile: SavedServerProfile,
    isBusy: Boolean,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = { if (!isBusy) onDismiss() },
        title = { Text("确认退出登录") },
        text = {
            Text(
                text = "退出「${profile.account.displayName}」（@${profile.account.username}）将清除本机登录凭据，并锁定该账号的离线下载与本地数据；重新登录同一账号后自动恢复。",
                fontSize = 13.sp,
            )
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                enabled = !isBusy,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text("取消")
            }
        },
        confirmButton = {
            Button(
                onClick = onConfirm,
                enabled = !isBusy,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(if (isBusy) "正在退出…" else "确认退出")
            }
        },
    )
}

@Composable
fun ReloginOrSwitchAccountDialog(
    profile: SavedServerProfile,
    prober: ServerProber,
    coordinator: SessionCoordinator,
    prefillUsername: String,
    title: String,
    subtitle: String,
    onDismiss: () -> Unit,
    onSuccess: (ActiveSessionSnapshot, String) -> Unit,
    onSessionChanged: () -> Unit,
    isNetworkAvailable: Boolean = true,
) {
    val initialAddress = profile.address.displayUrl
    var onboardingState by remember(profile.instanceId) {
        mutableStateOf(
            ServerOnboardingState(
                input = initialAddress,
                confirmedCleartextOrigin = profile.cleartextConfirmedOrigin,
            ),
        )
    }
    var probeGeneration by remember(profile.instanceId) { mutableLongStateOf(0L) }
    var username by remember(profile.instanceId, prefillUsername) { mutableStateOf(prefillUsername) }
    // 密码仅存于内存态，严禁使用 rememberSaveable 持久化到 Bundle。
    var password by remember(profile.instanceId) { mutableStateOf("") }
    var isSubmitting by remember { mutableStateOf(false) }
    var errorTitle by remember { mutableStateOf<String?>(null) }
    var errorDetail by remember { mutableStateOf<String?>(null) }
    var errorRequestId by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    val isBusy = isSubmitting || onboardingState.isProbing

    BackHandler(enabled = !isBusy) {
        password = ""
        onDismiss()
    }

    fun clearErrors() {
        errorTitle = null
        errorDetail = null
        errorRequestId = null
    }

    fun handleOutcome(outcome: LoginOutcome, previousEpoch: Long, submittedUsername: String) {
        when (outcome) {
            is LoginOutcome.Success -> {
                password = ""
                val activeAcc = outcome.snapshot.activeServer?.account
                val notice = if (activeAcc != null && activeAcc.userId == profile.account.userId &&
                    outcome.snapshot.activeServer?.instanceId == profile.instanceId
                ) {
                    "已重新登录 @${activeAcc.username}，本机数据已恢复"
                } else {
                    "已切换至 @${activeAcc?.username ?: submittedUsername}，原账号数据已安全锁定隔离"
                }
                onSuccess(outcome.snapshot, notice)
            }
            is LoginOutcome.Failure -> {
                if (coordinator.currentEpoch() != previousEpoch) onSessionChanged()
                errorTitle = "登录验证失败"
                errorDetail = outcome.detail
                errorRequestId = outcome.requestId
            }
        }
    }

    fun launchProbeAndLogin(address: ServerAddress, confirmedCleartextOrigin: String?) {
        val generation = probeGeneration + 1L
        probeGeneration = generation
        val previousEpoch = coordinator.currentEpoch()
        val u = username.trim()
        val p = password
        scope.launch {
            val result = withContext(Dispatchers.IO) { prober.probe(address, confirmedCleartextOrigin) }
            if (probeGeneration == generation) {
                val nextState = onboardingState.onProbeResult(result)
                onboardingState = nextState
                val detected = nextState.detectedServer
                if (detected != null) {
                    isSubmitting = true
                    val outcome = withContext(Dispatchers.IO) {
                        coordinator.loginAndSaveServer(
                            server = detected,
                            cleartextConfirmedOrigin = nextState.confirmedCleartextOrigin ?: confirmedCleartextOrigin,
                            username = u,
                            password = p,
                        )
                    }
                    isSubmitting = false
                    handleOutcome(outcome, previousEpoch, u)
                }
            }
        }
    }

    fun submit() {
        if (isBusy) return
        clearErrors()
        if (!isNetworkAvailable) {
            errorTitle = "当前已离线"
            errorDetail = "当前设备处于离线状态，无法连接音乐服务器，请恢复网络后重试。"
            return
        }
        val trimmedAddress = onboardingState.input.trim()
        val u = username.trim()
        val p = password
        if (trimmedAddress.isEmpty() || u.isEmpty() || p.isEmpty()) {
            errorTitle = "请完善登录信息"
            errorDetail = "请填写后台地址、账号和密码"
            return
        }
        val sameAddress = trimmedAddress.trimEnd('/') == initialAddress.trimEnd('/')
        if (sameAddress) {
            isSubmitting = true
            val previousEpoch = coordinator.currentEpoch()
            scope.launch {
                val outcome = withContext(Dispatchers.IO) {
                    coordinator.reloginServer(
                        instanceId = profile.instanceId,
                        username = u,
                        password = p,
                        prober = prober,
                    )
                }
                isSubmitting = false
                handleOutcome(outcome, previousEpoch, u)
            }
        } else {
            val detected = onboardingState.detectedServer
            if (detected != null) {
                isSubmitting = true
                val previousEpoch = coordinator.currentEpoch()
                scope.launch {
                    val outcome = withContext(Dispatchers.IO) {
                        coordinator.loginAndSaveServer(
                            server = detected,
                            cleartextConfirmedOrigin = onboardingState.confirmedCleartextOrigin,
                            username = u,
                            password = p,
                        )
                    }
                    isSubmitting = false
                    handleOutcome(outcome, previousEpoch, u)
                }
            } else {
                val decision = onboardingState.submit()
                onboardingState = decision.state
                decision.addressToProbe?.let { address ->
                    launchProbeAndLogin(address, decision.state.confirmedCleartextOrigin)
                }
            }
        }
    }

    val probeErr = onboardingState.error
    val displayErrorTitle = probeErr?.title ?: errorTitle
    val displayErrorDetail = probeErr?.detail ?: errorDetail
    val displayRequestId = probeErr?.requestId ?: errorRequestId

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .safeDrawingPadding()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(24.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.Start,
            ) {
                TextButton(
                    onClick = {
                        password = ""
                        onDismiss()
                    },
                    enabled = !isBusy,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text("‹ 返回")
                }
            }
            Spacer(Modifier.height(12.dp))

            Text(
                text = title,
                fontSize = 25.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onBackground,
            )
            Text(
                text = subtitle,
                modifier = Modifier.padding(vertical = 12.dp),
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            if (!isNetworkAvailable) {
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 12.dp),
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant,
                ) {
                    Text(
                        text = "当前设备已离线，请先检查网络连接后再登录。",
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            EasyMusicTextField(
                value = onboardingState.input,
                onValueChange = { next ->
                    probeGeneration += 1L
                    clearErrors()
                    onboardingState = onboardingState.onInputChange(next)
                },
                label = "后台地址",
                placeholder = "https://music.example:8443/easymusic",
                enabled = !isBusy,
                isError = probeErr != null,
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Uri,
                    imeAction = ImeAction.Next,
                ),
            )
            Spacer(Modifier.height(10.dp))
            EasyMusicTextField(
                value = username,
                onValueChange = {
                    username = it
                    clearErrors()
                },
                label = "账号",
                enabled = !isBusy,
                isError = probeErr == null && errorDetail != null,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
            )
            Spacer(Modifier.height(10.dp))
            EasyMusicTextField(
                value = password,
                onValueChange = {
                    password = it
                    clearErrors()
                },
                label = "密码",
                enabled = !isBusy,
                isError = probeErr == null && errorDetail != null,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Password,
                    imeAction = ImeAction.Done,
                ),
                keyboardActions = KeyboardActions(onDone = { submit() }),
            )

            LoginErrorFeedback(
                title = displayErrorTitle,
                detail = displayErrorDetail,
                requestId = displayRequestId,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp)
                    .heightIn(min = 24.dp),
            )

            Spacer(Modifier.height(8.dp))
            EasyMusicPrimaryButton(
                text = "登录",
                onClick = ::submit,
                loading = isBusy,
                loadingText = if (onboardingState.isProbing) "正在检测后台…" else "正在登录…",
            )
        }
    }

    val pendingCleartext = onboardingState.pendingCleartextConfirmation
    if (pendingCleartext != null) {
        CleartextConfirmationDialog(
            originKey = pendingCleartext.cleartextOriginKey,
            policy = onboardingState.pendingCleartextPolicy ?: CleartextHostPolicy.REQUIRE_LOCAL_CONFIRMATION,
            onDismiss = { onboardingState = onboardingState.dismissCleartextConfirmation() },
            onConfirm = {
                val decision = onboardingState.confirmCleartextAndSubmit()
                onboardingState = decision.state
                decision.addressToProbe?.let { address ->
                    launchProbeAndLogin(address, decision.state.confirmedCleartextOrigin)
                }
            },
        )
    }
}

@Composable
fun UpdateServerAddressDialog(
    profile: SavedServerProfile,
    prober: ServerProber,
    coordinator: SessionCoordinator,
    onDismiss: () -> Unit,
    onUpdatedNeedRelogin: (ActiveSessionSnapshot) -> Unit,
    onAddDifferentServer: (String) -> Unit,
) {
    var inputUrl by remember(profile.instanceId) { mutableStateOf(profile.address.displayUrl) }
    var confirmedOrigin by remember(profile.instanceId) { mutableStateOf(profile.cleartextConfirmedOrigin) }
    var pendingCleartext by remember { mutableStateOf<ServerAddress?>(null) }
    var pendingCleartextPolicy by remember { mutableStateOf<CleartextHostPolicy?>(null) }
    var isProbing by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var differentInstanceUrl by remember { mutableStateOf<String?>(null) }
    var probeGen by remember { mutableLongStateOf(0L) }
    val scope = rememberCoroutineScope()

    fun runProbeAndVerify(address: ServerAddress, originConfirmation: String?) {
        val gen = probeGen + 1L
        probeGen = gen
        isProbing = true
        errorMessage = null
        differentInstanceUrl = null
        scope.launch {
            val probeResult = withContext(Dispatchers.IO) { prober.probe(address, originConfirmation) }
            if (probeGen != gen) return@launch
            when (probeResult) {
                is ServerProbeResult.Failure -> {
                    isProbing = false
                    errorMessage = "${probeResult.error.title}：${probeResult.error.detail}"
                }
                is ServerProbeResult.Compatible -> {
                    val outcome = withContext(Dispatchers.IO) {
                        coordinator.updateServerAddress(
                            instanceId = profile.instanceId,
                            detected = probeResult.server,
                            cleartextConfirmedOrigin = originConfirmation,
                        )
                    }
                    isProbing = false
                    when (outcome) {
                        is UpdateAddressOutcome.UpdatedReauthRequired -> {
                            onUpdatedNeedRelogin(outcome.snapshot)
                        }
                        is UpdateAddressOutcome.DifferentInstance -> {
                            val newId = outcome.detected.instanceId.orEmpty().take(12)
                            errorMessage = "该地址属于另一台独立服务器实例（$newId），已保留当前后台配置与本机数据。请使用「独立添加该后台」新增连接。"
                            differentInstanceUrl = outcome.detected.address.displayUrl
                        }
                        is UpdateAddressOutcome.CleartextConfirmationRequired -> {
                            pendingCleartext = outcome.address
                        }
                        is UpdateAddressOutcome.Rejected -> {
                            errorMessage = outcome.detail
                        }
                    }
                }
            }
        }
    }

    fun submitAddress() {
        if (isProbing) return
        differentInstanceUrl = null
        when (val parsed = ServerAddress.parse(inputUrl)) {
            is ServerAddressResult.Invalid -> {
                errorMessage = parsed.detail
            }
            is ServerAddressResult.Valid -> {
                val addr = parsed.address
                if (addr.isCleartext) {
                    val hostKind = CleartextPolicy.classifyHost(addr.host)
                    val policy = CleartextPolicy.evaluate(addr)
                    if (policy == CleartextHostPolicy.FORBIDDEN) {
                        errorMessage = CleartextPolicy.forbiddenMessage(hostKind)
                    } else if (confirmedOrigin != addr.cleartextOriginKey) {
                        pendingCleartext = addr
                        pendingCleartextPolicy = policy
                    } else {
                        runProbeAndVerify(addr, confirmedOrigin)
                    }
                } else {
                    runProbeAndVerify(addr, null)
                }
            }
        }
    }

    AlertDialog(
        onDismissRequest = { if (!isProbing) onDismiss() },
        title = { Text("修改后台地址") },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    text = "系统将匿名检测新地址并核验实例标识（${profile.instanceId.take(12)}）。仅同实例允许改址，改址后需重新登录原账号以恢复本机数据。",
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(12.dp))
                EasyMusicTextField(
                    value = inputUrl,
                    onValueChange = {
                        inputUrl = it
                        errorMessage = null
                        differentInstanceUrl = null
                    },
                    label = "新后台地址",
                    placeholder = "https://music.example:8443/easymusic",
                    enabled = !isProbing,
                    isError = errorMessage != null,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Uri,
                        imeAction = ImeAction.Done,
                    ),
                    keyboardActions = KeyboardActions(onDone = { submitAddress() }),
                )
                if (!errorMessage.isNullOrBlank()) {
                    Spacer(Modifier.height(10.dp))
                    Text(
                        text = errorMessage.orEmpty(),
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                val addNewUrl = differentInstanceUrl
                if (addNewUrl != null) {
                    Spacer(Modifier.height(10.dp))
                    OutlinedButton(
                        onClick = { onAddDifferentServer(addNewUrl) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp),
                    ) {
                        Text("独立添加该后台")
                    }
                }
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                enabled = !isProbing,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text("取消")
            }
        },
        confirmButton = {
            Button(
                onClick = ::submitAddress,
                enabled = !isProbing,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(if (isProbing) "正在核验…" else "核验并更新")
            }
        },
    )

    val cleartextAddr = pendingCleartext
    if (cleartextAddr != null) {
        val isPublicIpDebug = pendingCleartextPolicy == CleartextHostPolicy.REQUIRE_PUBLIC_IP_DEBUG_CONFIRMATION
        AlertDialog(
            onDismissRequest = {
                pendingCleartext = null
                pendingCleartextPolicy = null
            },
            title = { Text(if (isPublicIpDebug) "高风险：确认调试公网明文新地址" else "确认明文 HTTP 新地址") },
            text = {
                Text(
                    text = if (isPublicIpDebug) {
                        "【仅限调试过渡】新地址是公网 IP 明文 HTTP（${cleartextAddr.cleartextOriginKey}），密码与会话令牌将在公网明文传输，存在严重窃听与劫持风险。正式版已禁用此项，请尽快改用 HTTPS。"
                    } else {
                        "新地址使用未加密的 HTTP（${cleartextAddr.cleartextOriginKey}），协议、主机或端口已变更，网络内容可能被监听。仅在受信任局域网下继续。"
                    },
                    fontSize = 13.sp,
                )
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        pendingCleartext = null
                        pendingCleartextPolicy = null
                    },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text("取消")
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val origin = cleartextAddr.cleartextOriginKey
                        confirmedOrigin = origin
                        pendingCleartext = null
                        pendingCleartextPolicy = null
                        runProbeAndVerify(cleartextAddr, origin)
                    },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(if (isPublicIpDebug) "已知晓公网明文风险，继续调试" else "了解风险，继续核验")
                }
            },
        )
    }
}

@Composable
fun DeviceSessionsDialog(
    epoch: Long,
    profile: SavedServerProfile,
    coordinator: SessionCoordinator,
    onDismiss: () -> Unit,
    onSessionChanged: (ActiveSessionSnapshot, String) -> Unit,
) {
    var sessions by remember { mutableStateOf<List<SessionMeta>>(emptyList()) }
    var nextCursor by remember { mutableStateOf<String?>(null) }
    var currentDeviceSessionId by remember(profile.instanceId, profile.currentSessionId) {
        mutableStateOf(profile.currentSessionId)
    }
    var isLoading by remember { mutableStateOf(true) }
    var revokingId by remember { mutableStateOf<String?>(null) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var statusMessage by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    fun loadPage(cursor: String?) {
        isLoading = true
        errorMessage = null
        scope.launch {
            if (currentDeviceSessionId == null) {
                currentDeviceSessionId = withContext(Dispatchers.IO) {
                    coordinator.currentSessionIdFor(profile)
                }
            }
            val result = withContext(Dispatchers.IO) {
                coordinator.listActiveSessions(epoch, profile, limit = 20, cursor = cursor)
            }
            isLoading = false
            when (result) {
                is ScopedCallResult.Success -> {
                    sessions = if (cursor == null) {
                        result.value.items
                    } else {
                        (sessions + result.value.items).distinctBy { it.id }
                    }
                    nextCursor = result.value.nextCursor
                }
                is ScopedCallResult.Failure -> {
                    errorMessage = result.error.detail
                    if (result.reauthRequired) {
                        onSessionChanged(coordinator.currentSnapshot(), result.error.detail)
                        onDismiss()
                    }
                }
                is ScopedCallResult.StaleDiscarded -> onDismiss()
            }
        }
    }

    LaunchedEffect(epoch, profile.instanceId, profile.account.userId) {
        loadPage(null)
    }

    AlertDialog(
        onDismissRequest = { if (revokingId == null) onDismiss() },
        title = { Text("已登录设备会话") },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    text = "仅管理当前账号（@${profile.account.username}）的本人会话。撤销其他设备不影响本机使用；撤销本机将立即锁定本机数据。",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(10.dp))
                if (!statusMessage.isNullOrBlank()) {
                    Text(
                        text = statusMessage.orEmpty(),
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Spacer(Modifier.height(8.dp))
                }
                if (!errorMessage.isNullOrBlank()) {
                    Text(
                        text = errorMessage.orEmpty(),
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.error,
                    )
                    Spacer(Modifier.height(8.dp))
                }
                when {
                    isLoading && sessions.isEmpty() -> {
                        Text("正在加载设备会话…", fontSize = 13.sp)
                    }
                    errorMessage != null && sessions.isEmpty() -> {
                        OutlinedButton(
                            onClick = { loadPage(null) },
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text("重试加载")
                        }
                    }
                    sessions.isEmpty() -> {
                        Text("暂无活跃设备会话", fontSize = 13.sp)
                    }
                    else -> {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            for (sess in sessions) {
                                val isCurrent = sess.id == currentDeviceSessionId
                                Surface(
                                    modifier = Modifier.fillMaxWidth(),
                                    shape = RoundedCornerShape(10.dp),
                                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 12.dp, vertical = 10.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = buildString {
                                                    append(sess.deviceName?.ifBlank { "未命名设备" } ?: "未命名设备")
                                                    if (isCurrent) append("（当前设备）")
                                                },
                                                fontSize = 13.sp,
                                                fontWeight = FontWeight.Medium,
                                            )
                                            Text(
                                                text = "${sess.transport} · ${sess.id.take(10)}",
                                                fontSize = 11.sp,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                        Spacer(Modifier.width(8.dp))
                                        OutlinedButton(
                                            onClick = {
                                                if (revokingId != null) return@OutlinedButton
                                                revokingId = sess.id
                                                errorMessage = null
                                                statusMessage = null
                                                scope.launch {
                                                    val res = withContext(Dispatchers.IO) {
                                                        coordinator.revokeSession(epoch, profile, sess.id)
                                                    }
                                                    revokingId = null
                                                    when (res) {
                                                        is ScopedCallResult.Success -> {
                                                            if (res.value.revokedCurrentSession) {
                                                                onSessionChanged(
                                                                    res.value.snapshot,
                                                                    "当前设备会话已撤销，本机数据已锁定",
                                                                )
                                                                onDismiss()
                                                            } else {
                                                                sessions = sessions.filterNot { it.id == sess.id }
                                                                statusMessage = "已撤销设备会话（${sess.id.take(10)}），当前设备保持在线"
                                                            }
                                                        }
                                                        is ScopedCallResult.Failure -> {
                                                            errorMessage = res.error.detail
                                                            if (res.reauthRequired) {
                                                                onSessionChanged(coordinator.currentSnapshot(), res.error.detail)
                                                                onDismiss()
                                                            }
                                                        }
                                                        is ScopedCallResult.StaleDiscarded -> onDismiss()
                                                    }
                                                }
                                            },
                                            enabled = revokingId == null,
                                            modifier = Modifier.heightIn(min = 48.dp),
                                        ) {
                                            Text(if (revokingId == sess.id) "撤销中…" else "撤销")
                                        }
                                    }
                                }
                            }
                        }
                        val cursor = nextCursor
                        if (cursor != null) {
                            Spacer(Modifier.height(8.dp))
                            TextButton(
                                onClick = { loadPage(cursor) },
                                enabled = !isLoading,
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) {
                                Text(if (isLoading) "加载中…" else "加载更多")
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = onDismiss,
                enabled = revokingId == null,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text("关闭")
            }
        },
    )
}

@Composable
fun ChangePasswordDialog(
    epoch: Long,
    profile: SavedServerProfile,
    coordinator: SessionCoordinator,
    onDismiss: () -> Unit,
    onSessionUpdated: (ActiveSessionSnapshot, String) -> Unit,
) {
    // 密码严禁持久化，仅存于内存态。
    var currentPassword by remember { mutableStateOf("") }
    var newPassword by remember { mutableStateOf("") }
    var confirmPassword by remember { mutableStateOf("") }
    var isSubmitting by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    fun clearSecrets() {
        currentPassword = ""
        newPassword = ""
        confirmPassword = ""
    }

    fun submit() {
        if (isSubmitting) return
        if (currentPassword.isEmpty()) {
            errorMessage = "请输入当前密码"
            return
        }
        if (newPassword.codePointCount(0, newPassword.length) < SessionCoordinator.MIN_PASSWORD_CODE_POINTS) {
            errorMessage = "新密码长度至少为 ${SessionCoordinator.MIN_PASSWORD_CODE_POINTS} 位"
            return
        }
        if (newPassword != confirmPassword) {
            errorMessage = "两次输入的新密码不一致"
            return
        }
        val cur = currentPassword
        val next = newPassword
        isSubmitting = true
        errorMessage = null
        scope.launch {
            val res = withContext(Dispatchers.IO) {
                coordinator.changeOwnPassword(epoch, profile, cur, next)
            }
            isSubmitting = false
            clearSecrets()
            when (res) {
                is ScopedCallResult.Success -> {
                    onSessionUpdated(res.value, "密码已更新，当前设备凭据已轮换，其他设备会话已撤销")
                }
                is ScopedCallResult.Failure -> {
                    errorMessage = res.error.detail
                    if (res.reauthRequired) {
                        onSessionUpdated(coordinator.currentSnapshot(), res.error.detail)
                    }
                }
                is ScopedCallResult.StaleDiscarded -> onDismiss()
            }
        }
    }

    AlertDialog(
        onDismissRequest = {
            if (!isSubmitting) {
                clearSecrets()
                onDismiss()
            }
        },
        title = { Text("修改本人密码") },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    text = "修改成功后将自动轮换当前设备凭据，并撤销其他已登录设备。",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(10.dp))
                EasyMusicTextField(
                    value = currentPassword,
                    onValueChange = {
                        currentPassword = it
                        errorMessage = null
                    },
                    label = "当前密码",
                    enabled = !isSubmitting,
                    isError = errorMessage != null,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Password,
                        imeAction = ImeAction.Next,
                    ),
                )
                Spacer(Modifier.height(10.dp))
                EasyMusicTextField(
                    value = newPassword,
                    onValueChange = {
                        newPassword = it
                        errorMessage = null
                    },
                    label = "新密码（至少 ${SessionCoordinator.MIN_PASSWORD_CODE_POINTS} 位）",
                    enabled = !isSubmitting,
                    isError = errorMessage != null,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Password,
                        imeAction = ImeAction.Next,
                    ),
                )
                Spacer(Modifier.height(10.dp))
                EasyMusicTextField(
                    value = confirmPassword,
                    onValueChange = {
                        confirmPassword = it
                        errorMessage = null
                    },
                    label = "确认新密码",
                    enabled = !isSubmitting,
                    isError = errorMessage != null,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Password,
                        imeAction = ImeAction.Done,
                    ),
                    keyboardActions = KeyboardActions(onDone = { submit() }),
                )
                if (!errorMessage.isNullOrBlank()) {
                    Spacer(Modifier.height(10.dp))
                    Text(
                        text = errorMessage.orEmpty(),
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
        dismissButton = {
            TextButton(
                onClick = {
                    clearSecrets()
                    onDismiss()
                },
                enabled = !isSubmitting,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text("取消")
            }
        },
        confirmButton = {
            Button(
                onClick = ::submit,
                enabled = !isSubmitting,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(if (isSubmitting) "正在提交…" else "确认修改")
            }
        },
    )
}

@Composable
fun RemoveAccountDataDialog(
    profile: SavedServerProfile,
    summary: PartitionUsageSummary,
    isBusy: Boolean,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = { if (!isBusy) onDismiss() },
        title = { Text("确认移除账号本机数据") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "将清除当前账号 @${profile.account.username} 在本设备上的全部离线与缓存数据：",
                    fontSize = 13.sp,
                )
                StorageStatRow("离线下载", "${summary.downloadFileCount} 首（${formatStorageBytes(summary.downloadBytes)}）")
                StorageStatRow("播放缓存", formatStorageBytes(summary.cacheBytes))
                StorageStatRow("未同步播放事件（待办）", "${summary.pendingEventCount} 条")
                StorageStatRow("本地队列 / 搜索历史", "${summary.queueItemCount} 首 / ${summary.searchHistoryCount} 条")
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "此操作不可撤销：未同步的待报事件将丢失。仅影响所选账号，不影响同后台其他账号、其他后台及服务器上的任何资产。",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                enabled = !isBusy,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text("取消")
            }
        },
        confirmButton = {
            Button(
                onClick = onConfirm,
                enabled = !isBusy,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.error,
                    contentColor = MaterialTheme.colorScheme.onError,
                ),
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(if (isBusy) "正在移除…" else "确认移除账号数据")
            }
        },
    )
}

@Composable
fun DeleteServerDialog(
    profile: SavedServerProfile,
    summary: ServerStorageSummary,
    isBusy: Boolean,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = { if (!isBusy) onDismiss() },
        title = { Text("确认删除后台") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "将从本设备移除后台「${profile.address.displayUrl}」及其全部本机账号数据：",
                    fontSize = 13.sp,
                )
                StorageStatRow("本机账号分区", "${summary.accountPartitionCount} 个")
                StorageStatRow("合计离线下载", "${summary.downloadFileCount} 首（${formatStorageBytes(summary.downloadBytes)}）")
                StorageStatRow("合计播放缓存", formatStorageBytes(summary.cacheBytes))
                StorageStatRow("未同步播放事件（待办）", "${summary.pendingEventCount} 条")
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "此操作仅清除本机数据并移除该后台记录，不会删除服务器上的曲库、收藏、歌单或历史记录，也不影响其他已添加后台。",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                enabled = !isBusy,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text("取消")
            }
        },
        confirmButton = {
            Button(
                onClick = onConfirm,
                enabled = !isBusy,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.error,
                    contentColor = MaterialTheme.colorScheme.onError,
                ),
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(if (isBusy) "正在删除…" else "确认删除后台")
            }
        },
    )
}

@Composable
private fun StorageStatRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = label,
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = value,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}

private fun formatStorageBytes(bytes: Long): String {
    if (bytes <= 0L) return "0 B"
    if (bytes < 1024L) return "$bytes B"
    val kb = bytes / 1024.0
    if (kb < 1024.0) return String.format(java.util.Locale.US, "%.1f KB", kb)
    val mb = kb / 1024.0
    if (mb < 1024.0) return String.format(java.util.Locale.US, "%.1f MB", mb)
    val gb = mb / 1024.0
    return String.format(java.util.Locale.US, "%.2f GB", gb)
}
