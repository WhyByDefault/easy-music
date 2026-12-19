package app.easymusic.android.ui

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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.easymusic.android.server.DetectedServer
import app.easymusic.android.server.ServerAddress
import app.easymusic.android.server.ServerAddressResult
import app.easymusic.android.server.ServerOnboardingState
import app.easymusic.android.server.ServerProbeError
import app.easymusic.android.server.ServerProber
import app.easymusic.android.session.ActiveSessionSnapshot
import app.easymusic.android.session.LoginOutcome
import app.easymusic.android.session.SessionCoordinator
import app.easymusic.android.ui.components.EasyMusicPrimaryButton
import app.easymusic.android.ui.components.EasyMusicTextField
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val ServerOnboardingStateSaver: Saver<ServerOnboardingState, List<Any?>> = Saver(
    save = { s ->
        val err = s.error
        val errKind = when (err) {
            is ServerProbeError.InvalidAddress -> "invalid"
            is ServerProbeError.CertificateError -> "cert"
            is ServerProbeError.Unreachable -> "unreachable"
            is ServerProbeError.Incompatible -> "incompatible"
            null -> null
        }
        val detected = s.detectedServer
        listOf(
            s.input,
            s.confirmedCleartextOrigin,
            errKind,
            err?.detail,
            err?.requestId,
            detected?.address?.displayUrl,
            detected?.apiVersion,
            detected?.serverVersion,
            detected?.audio,
            detected?.transcode,
            detected?.relay,
            detected?.instanceId,
        )
    },
    restore = { saved ->
        val input = saved[0] as String
        val confirmedOrigin = saved[1] as String?
        val errKind = saved[2] as String?
        val errDetail = saved[3] as String?
        val errReqId = saved[4] as String?
        val error = if (errKind != null && errDetail != null) {
            when (errKind) {
                "invalid" -> ServerProbeError.InvalidAddress(errDetail)
                "cert" -> ServerProbeError.CertificateError(errDetail)
                "unreachable" -> ServerProbeError.Unreachable(errDetail, errReqId)
                "incompatible" -> ServerProbeError.Incompatible(errDetail, errReqId)
                else -> null
            }
        } else {
            null
        }
        val detectedUrl = saved[5] as String?
        val detected = if (detectedUrl != null) {
            val parsed = ServerAddress.parse(detectedUrl)
            if (parsed is ServerAddressResult.Valid) {
                DetectedServer(
                    address = parsed.address,
                    apiVersion = saved[6] as String,
                    serverVersion = saved[7] as String,
                    audio = saved[8] as Boolean,
                    transcode = saved[9] as Boolean,
                    relay = saved[10] as Boolean,
                    instanceId = saved.getOrNull(11) as String?,
                )
            } else {
                null
            }
        } else {
            null
        }
        ServerOnboardingState(
            input = input,
            confirmedCleartextOrigin = confirmedOrigin,
            error = error,
            detectedServer = detected,
        )
    },
)

@Composable
fun ServerOnboardingScreen(
    prober: ServerProber,
    coordinator: SessionCoordinator,
    onLoginSuccess: (ActiveSessionSnapshot) -> Unit,
    initialAddress: String = "",
    onCancel: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    var state by rememberSaveable(initialAddress, stateSaver = ServerOnboardingStateSaver) {
        mutableStateOf(ServerOnboardingState(input = initialAddress))
    }
    var probeGeneration by remember { mutableLongStateOf(0L) }
    val scope = rememberCoroutineScope()

    fun launchProbe(address: ServerAddress) {
        val generation = probeGeneration + 1L
        probeGeneration = generation
        scope.launch {
            val result = withContext(Dispatchers.IO) { prober.probe(address) }
            if (probeGeneration == generation) {
                state = state.onProbeResult(result)
            }
        }
    }

    fun submitAddress() {
        val decision = state.submit()
        state = decision.state
        decision.addressToProbe?.let(::launchProbe)
    }

    Surface(
        modifier = modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background,
    ) {
        val detected = state.detectedServer
        if (detected == null) {
            AddServerStep(
                state = state,
                onInputChange = { next ->
                    probeGeneration += 1L
                    state = state.onInputChange(next)
                },
                onSubmit = ::submitAddress,
                onCancel = onCancel,
            )
        } else {
            PersonalLoginStep(
                server = detected,
                cleartextConfirmedOrigin = state.confirmedCleartextOrigin,
                coordinator = coordinator,
                onEditServer = {
                    probeGeneration += 1L
                    state = state.editServer()
                },
                onLoginSuccess = onLoginSuccess,
            )
        }
    }

    val pendingCleartext = state.pendingCleartextConfirmation
    if (pendingCleartext != null) {
        AlertDialog(
            onDismissRequest = { state = state.dismissCleartextConfirmation() },
            title = { Text("确认明文 HTTP 连接") },
            text = {
                Text(
                    text = "当前地址使用未加密的 HTTP（${pendingCleartext.cleartextOriginKey}），" +
                        "网络传输内容可能被监听。推荐改用 HTTPS；若确认仅在受信任网络使用，可继续检测。" +
                        "修改协议、主机或端口后将重新确认。",
                    fontSize = 13.sp,
                )
            },
            dismissButton = {
                TextButton(
                    onClick = { state = state.dismissCleartextConfirmation() },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text("取消")
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val decision = state.confirmCleartextAndSubmit()
                        state = decision.state
                        decision.addressToProbe?.let(::launchProbe)
                    },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text("了解风险，继续检测")
                }
            },
        )
    }
}

@Composable
private fun AddServerStep(
    state: ServerOnboardingState,
    onInputChange: (String) -> Unit,
    onSubmit: () -> Unit,
    onCancel: (() -> Unit)?,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .safeDrawingPadding()
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 20.dp),
    ) {
        if (onCancel != null) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.Start,
            ) {
                TextButton(
                    onClick = onCancel,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text("返回当前后台")
                }
            }
            Spacer(Modifier.height(8.dp))
        } else {
            Spacer(Modifier.height(28.dp))
        }
        Text(
            text = "添加音乐服务器",
            fontSize = 22.sp,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onBackground,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = "输入自建或获准使用的兼容后台地址，支持端口与反向代理路径。推荐使用 HTTPS。",
            fontSize = 13.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(24.dp))

        EasyMusicTextField(
            value = state.input,
            onValueChange = onInputChange,
            label = "后台地址",
            placeholder = "https://music.example:8443/easymusic",
            enabled = !state.isProbing,
            isError = state.error != null,
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Uri,
                imeAction = ImeAction.Done,
            ),
            keyboardActions = KeyboardActions(onDone = { onSubmit() }),
        )

        Spacer(Modifier.height(12.dp))
        val err = state.error
        if (err != null) {
            ProbeErrorCard(error = err)
            Spacer(Modifier.height(16.dp))
        } else {
            Spacer(Modifier.height(8.dp))
        }

        EasyMusicPrimaryButton(
            text = if (state.error != null) "重试检测" else "检测并继续",
            onClick = onSubmit,
            loading = state.isProbing,
            loadingText = "正在检测后台…",
        )
    }
}

@Composable
private fun ProbeErrorCard(error: ServerProbeError) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.errorContainer,
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Text(
                text = error.title,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onErrorContainer,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = error.detail,
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onErrorContainer,
            )
            val reqId = error.requestId
            if (!reqId.isNullOrBlank()) {
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "追踪号：$reqId",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onErrorContainer.copy(alpha = 0.85f),
                )
            }
        }
    }
}

@Composable
private fun PersonalLoginStep(
    server: DetectedServer,
    cleartextConfirmedOrigin: String?,
    coordinator: SessionCoordinator,
    onEditServer: () -> Unit,
    onLoginSuccess: (ActiveSessionSnapshot) -> Unit,
) {
    var username by rememberSaveable { mutableStateOf("") }
    // 密码仅存于内存态，严禁使用 rememberSaveable 持久化到 Bundle。
    var password by remember { mutableStateOf("") }
    var isLoggingIn by remember { mutableStateOf(false) }
    var errorDetail by remember { mutableStateOf<String?>(null) }
    var errorRequestId by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    fun submitLogin() {
        if (isLoggingIn) return
        if (username.isBlank() || password.isBlank()) {
            errorDetail = "请填写账号和密码"
            errorRequestId = null
            return
        }
        val pwdSnapshot = password
        isLoggingIn = true
        errorDetail = null
        errorRequestId = null
        scope.launch {
            val outcome = withContext(Dispatchers.IO) {
                coordinator.loginAndSaveServer(
                    server = server,
                    cleartextConfirmedOrigin = cleartextConfirmedOrigin,
                    username = username,
                    password = pwdSnapshot,
                )
            }
            isLoggingIn = false
            when (outcome) {
                is LoginOutcome.Success -> {
                    password = ""
                    onLoginSuccess(outcome.snapshot)
                }
                is LoginOutcome.Failure -> {
                    password = ""
                    errorDetail = outcome.detail
                    errorRequestId = outcome.requestId
                }
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .safeDrawingPadding()
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 20.dp),
    ) {
        Spacer(Modifier.height(16.dp))
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(14.dp),
            color = MaterialTheme.colorScheme.surface,
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "已检测到兼容后台",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = server.address.displayUrl,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    OutlinedButton(
                        onClick = onEditServer,
                        enabled = !isLoggingIn,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text("更换后台")
                    }
                }
                Spacer(Modifier.height(8.dp))
                val capabilities = buildList {
                    add("API ${server.apiVersion}")
                    add("版本 ${server.serverVersion}")
                    add("基础播放")
                    if (server.transcode) add("转码")
                    if (server.relay) add("外部导入")
                    if (!server.instanceId.isNullOrBlank()) {
                        add("实例 ${server.instanceId.take(10)}")
                    }
                }.joinToString(" · ")
                Text(
                    text = capabilities,
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        Spacer(Modifier.height(24.dp))
        Text(
            text = "登录个人账号",
            fontSize = 22.sp,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onBackground,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = "账号由服务器管理员创建，请使用已有个人账号登录。每个后台独立保存个人账号与本地数据。",
            fontSize = 13.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(16.dp))

        EasyMusicTextField(
            value = username,
            onValueChange = {
                username = it
                errorDetail = null
                errorRequestId = null
            },
            label = "账号",
            enabled = !isLoggingIn,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
        )
        Spacer(Modifier.height(12.dp))
        EasyMusicTextField(
            value = password,
            onValueChange = {
                password = it
                errorDetail = null
                errorRequestId = null
            },
            label = "密码",
            enabled = !isLoggingIn,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Password,
                imeAction = ImeAction.Done,
            ),
            keyboardActions = KeyboardActions(onDone = { submitLogin() }),
        )

        Spacer(Modifier.height(12.dp))
        val err = errorDetail
        if (!err.isNullOrBlank()) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.errorContainer,
            ) {
                Column(modifier = Modifier.padding(14.dp)) {
                    Text(
                        text = err,
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                    )
                    val reqId = errorRequestId
                    if (!reqId.isNullOrBlank()) {
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = "追踪号：$reqId",
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onErrorContainer.copy(alpha = 0.85f),
                        )
                    }
                }
            }
            Spacer(Modifier.height(14.dp))
        } else {
            Spacer(Modifier.height(8.dp))
        }

        EasyMusicPrimaryButton(
            text = "登录",
            onClick = ::submitLogin,
            loading = isLoggingIn,
            loadingText = "正在登录…",
        )
    }
}
