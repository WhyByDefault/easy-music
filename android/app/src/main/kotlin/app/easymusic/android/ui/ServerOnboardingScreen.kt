package app.easymusic.android.ui

import app.easymusic.android.R
import androidx.activity.compose.BackHandler
import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.easymusic.android.security.CleartextHostPolicy
import app.easymusic.android.server.DetectedServer
import app.easymusic.android.server.ServerAddress
import app.easymusic.android.server.ServerAddressResult
import app.easymusic.android.server.ServerOnboardingState
import app.easymusic.android.server.ServerProbeError
import app.easymusic.android.server.ServerProber
import app.easymusic.android.session.ActiveSessionSnapshot
import app.easymusic.android.session.LoginOutcome
import app.easymusic.android.session.SavedServerProfile
import app.easymusic.android.session.SessionCoordinator
import app.easymusic.android.ui.components.EasyMusicPrimaryButton
import app.easymusic.android.ui.components.EasyMusicTextField
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal val ServerOnboardingStateSaver: Saver<ServerOnboardingState, List<Any?>> = Saver(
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

/**
 * M0-H 基线首次连接与登录表单：
 * - 24 dp 页边距、25 sp 半粗标题、13 sp 简洁说明（账号由管理员创建，无演示按钮与合成封面）；
 * - 14 dp 圆角单行输入项（后台地址 / 账号 / 密码）与 54 dp 全宽胶囊主色按钮；
 * - 完整保留匿名探测、明文 HTTP 风险确认弹窗、已有后台快捷切换，并在失败时保留已输入内容。
 */
@Composable
fun ServerOnboardingScreen(
    prober: ServerProber,
    coordinator: SessionCoordinator,
    onLoginSuccess: (ActiveSessionSnapshot) -> Unit,
    initialAddress: String = "",
    savedServers: List<SavedServerProfile> = emptyList(),
    onSelectSavedServer: ((String) -> Unit)? = null,
    isNetworkAvailable: Boolean = true,
    onCancel: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    var state by rememberSaveable(initialAddress, stateSaver = ServerOnboardingStateSaver) {
        mutableStateOf(ServerOnboardingState(input = initialAddress))
    }
    var username by rememberSaveable(initialAddress) { mutableStateOf("") }
    // 密码仅存于内存态，严禁使用 rememberSaveable 持久化到 Bundle。
    var password by remember(initialAddress) { mutableStateOf("") }
    var probeGeneration by remember { mutableLongStateOf(0L) }
    var isLoggingIn by remember { mutableStateOf(false) }
    var loginErrorTitle by remember { mutableStateOf<String?>(null) }
    var loginErrorDetail by remember { mutableStateOf<String?>(null) }
    var loginErrorRequestId by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    val isBusy = state.isProbing || isLoggingIn

    if (onCancel != null) {
        BackHandler(enabled = !isBusy) {
            password = ""
            onCancel()
        }
    }

    fun clearLoginError() {
        loginErrorTitle = null
        loginErrorDetail = null
        loginErrorRequestId = null
    }

    fun runLogin(detected: DetectedServer, confirmedCleartextOrigin: String?) {
        if (isLoggingIn) return
        val u = username.trim()
        val p = password
        if (u.isEmpty() || p.isEmpty()) {
            loginErrorTitle = context.getString(R.string.fix_server_onboarding_screen_0)
            loginErrorDetail = context.getString(R.string.fix_server_onboarding_screen_1)
            loginErrorRequestId = null
            return
        }
        isLoggingIn = true
        clearLoginError()
        scope.launch {
            val outcome = withContext(Dispatchers.IO) {
                coordinator.loginAndSaveServer(
                    server = detected,
                    cleartextConfirmedOrigin = confirmedCleartextOrigin,
                    username = u,
                    password = p,
                )
            }
            isLoggingIn = false
            when (outcome) {
                is LoginOutcome.Success -> {
                    password = ""
                    onLoginSuccess(outcome.snapshot)
                }
                is LoginOutcome.Failure -> {
                    loginErrorTitle = context.getString(R.string.fix_server_onboarding_screen_2)
                    loginErrorDetail = outcome.detail
                    loginErrorRequestId = outcome.requestId
                }
            }
        }
    }

    fun launchProbeAndLogin(address: ServerAddress, confirmedCleartextOrigin: String?) {
        val generation = probeGeneration + 1L
        probeGeneration = generation
        scope.launch {
            val result = withContext(Dispatchers.IO) { prober.probe(address, confirmedCleartextOrigin) }
            if (probeGeneration == generation) {
                val nextState = state.onProbeResult(result)
                state = nextState
                val detected = nextState.detectedServer
                if (detected != null) {
                    runLogin(detected, nextState.confirmedCleartextOrigin ?: confirmedCleartextOrigin)
                }
            }
        }
    }

    fun submitForm() {
        if (isBusy) return
        clearLoginError()
        if (!isNetworkAvailable) {
            loginErrorTitle = context.getString(R.string.fix_server_onboarding_screen_3)
            loginErrorDetail = context.getString(R.string.fix_server_onboarding_screen_4)
            return
        }
        if (state.input.isBlank() || username.isBlank() || password.isBlank()) {
            loginErrorTitle = context.getString(R.string.fix_server_onboarding_screen_0)
            loginErrorDetail = context.getString(R.string.fix_server_onboarding_screen_5)
            return
        }
        val detected = state.detectedServer
        if (detected != null) {
            runLogin(detected, state.confirmedCleartextOrigin)
            return
        }
        val decision = state.submit()
        state = decision.state
        decision.addressToProbe?.let { address ->
            launchProbeAndLogin(address, decision.state.confirmedCleartextOrigin)
        }
    }

    val probeErr = state.error
    val displayErrorTitle = when {
        probeErr != null -> probeErr.title
        loginErrorTitle != null -> loginErrorTitle
        else -> null
    }
    val displayErrorDetail = when {
        probeErr != null -> probeErr.detail
        loginErrorDetail != null -> loginErrorDetail
        else -> null
    }
    val displayRequestId = probeErr?.requestId ?: loginErrorRequestId
    val hasAddressError = probeErr != null
    val hasCredentialError = probeErr == null && loginErrorDetail != null

    Surface(
        modifier = modifier.fillMaxSize(),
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
            if (onCancel != null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.Start,
                ) {
                    TextButton(
                        onClick = {
                            password = ""
                            onCancel()
                        },
                        enabled = !isBusy,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(context.getString(R.string.fix_server_onboarding_screen_6))
                    }
                }
                Spacer(Modifier.height(12.dp))
            } else {
                Spacer(Modifier.height(28.dp))
            }

            Text(
                text = context.getString(R.string.fix_server_onboarding_screen_7),
                fontSize = 25.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onBackground,
            )
            Text(
                text = context.getString(R.string.fix_server_onboarding_screen_8),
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
                        text = context.getString(R.string.fix_server_onboarding_screen_9),
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            EasyMusicTextField(
                value = state.input,
                onValueChange = { next ->
                    probeGeneration += 1L
                    clearLoginError()
                    state = state.onInputChange(next)
                },
                label = context.getString(R.string.fix_server_onboarding_screen_10),
                placeholder = "https://music.example:8443/easymusic",
                enabled = !isBusy,
                isError = hasAddressError,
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
                    clearLoginError()
                },
                label = context.getString(R.string.fix_server_onboarding_screen_11),
                enabled = !isBusy,
                isError = hasCredentialError,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
            )
            Spacer(Modifier.height(10.dp))
            EasyMusicTextField(
                value = password,
                onValueChange = {
                    password = it
                    clearLoginError()
                },
                label = context.getString(R.string.fix_server_onboarding_screen_12),
                enabled = !isBusy,
                isError = hasCredentialError,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Password,
                    imeAction = ImeAction.Done,
                ),
                keyboardActions = KeyboardActions(onDone = { submitForm() }),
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
                text = context.getString(R.string.fix_server_onboarding_screen_13),
                onClick = ::submitForm,
                loading = isBusy,
                loadingText = if (state.isProbing) context.getString(R.string.fix_server_onboarding_screen_14) else context.getString(R.string.fix_server_onboarding_screen_15),
            )

            if (savedServers.isNotEmpty() && onSelectSavedServer != null) {
                Spacer(Modifier.height(20.dp))
                Text(
                    text = context.getString(R.string.fix_server_onboarding_screen_16),
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(8.dp))
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (server in savedServers) {
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable(enabled = !isBusy) {
                                    password = ""
                                    onSelectSavedServer(server.instanceId)
                                },
                            shape = RoundedCornerShape(14.dp),
                            color = MaterialTheme.colorScheme.surface,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 52.dp)
                                    .padding(horizontal = 14.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "${server.account.displayName} (@${server.account.username})",
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = server.address.displayUrl,
                                        fontSize = 12.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                Text(
                                    text = context.getString(R.string.fix_server_onboarding_screen_17),
                                    fontSize = 13.sp,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    val pendingCleartext = state.pendingCleartextConfirmation
    if (pendingCleartext != null) {
        CleartextConfirmationDialog(
            originKey = pendingCleartext.cleartextOriginKey,
            policy = state.pendingCleartextPolicy ?: CleartextHostPolicy.REQUIRE_LOCAL_CONFIRMATION,
            onDismiss = { state = state.dismissCleartextConfirmation() },
            onConfirm = {
                val decision = state.confirmCleartextAndSubmit()
                state = decision.state
                decision.addressToProbe?.let { address ->
                    launchProbeAndLogin(address, decision.state.confirmedCleartextOrigin)
                }
            },
        )
    }
}

@Composable
internal fun CleartextConfirmationDialog(
    originKey: String?,
    policy: CleartextHostPolicy = CleartextHostPolicy.REQUIRE_LOCAL_CONFIRMATION,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    val context = LocalContext.current
    val isPublicIpDebug = policy == CleartextHostPolicy.REQUIRE_PUBLIC_IP_DEBUG_CONFIRMATION
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (isPublicIpDebug) context.getString(R.string.fix_server_onboarding_screen_18) else context.getString(R.string.fix_server_onboarding_screen_19)) },
        text = {
            Text(
                text = if (isPublicIpDebug) {
                    context.getString(R.string.fix_server_onboarding_screen_20, (originKey.orEmpty()).toString()) +
                        context.getString(R.string.fix_server_onboarding_screen_21) +
                        context.getString(R.string.fix_server_onboarding_screen_22)
                } else {
                    context.getString(R.string.fix_server_onboarding_screen_23, (originKey.orEmpty()).toString()) +
                        context.getString(R.string.fix_server_onboarding_screen_24) +
                        context.getString(R.string.fix_server_onboarding_screen_25)
                },
                fontSize = 13.sp,
            )
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(context.getString(R.string.fix_server_onboarding_screen_26))
            }
        },
        confirmButton = {
            Button(
                onClick = onConfirm,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(if (isPublicIpDebug) context.getString(R.string.fix_server_onboarding_screen_27) else context.getString(R.string.fix_server_onboarding_screen_28))
            }
        },
    )
}

@Composable
internal fun LoginErrorFeedback(
    title: String?,
    detail: String?,
    requestId: String?,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    if (detail.isNullOrBlank()) {
        Spacer(modifier)
        return
    }
    Column(modifier = modifier) {
        val message = buildString {
            if (!title.isNullOrBlank() && !detail.startsWith(title)) {
                append(title)
                append("：")
            }
            append(detail)
            if (!requestId.isNullOrBlank()) {
                append(context.getString(R.string.fix_server_onboarding_screen_29))
                append(requestId)
                append("）")
            }
        }
        Text(
            text = message,
            fontSize = 13.sp,
            color = MaterialTheme.colorScheme.error,
        )
    }
}
