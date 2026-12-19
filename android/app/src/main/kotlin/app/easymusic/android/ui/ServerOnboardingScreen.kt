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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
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
import app.easymusic.android.server.ServerOnboardingState
import app.easymusic.android.server.ServerProbeError
import app.easymusic.android.server.ServerProber
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun ServerOnboardingScreen(
    prober: ServerProber,
    modifier: Modifier = Modifier,
) {
    var state by remember { mutableStateOf(ServerOnboardingState()) }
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
            )
        } else {
            PersonalLoginStep(
                server = detected,
                onEditServer = {
                    probeGeneration += 1L
                    state = state.editServer()
                },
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
) {
    val fieldShape = RoundedCornerShape(14.dp)
    val outlineColor = MaterialTheme.colorScheme.outline.copy(alpha = 0.42f)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .safeDrawingPadding()
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp, vertical = 20.dp),
    ) {
        Spacer(Modifier.height(28.dp))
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

        OutlinedTextField(
            value = state.input,
            onValueChange = onInputChange,
            modifier = Modifier.fillMaxWidth(),
            enabled = !state.isProbing,
            singleLine = true,
            isError = state.error != null,
            label = { Text("后台地址") },
            placeholder = { Text("https://music.example:8443/easymusic") },
            shape = fieldShape,
            colors = OutlinedTextFieldDefaults.colors(unfocusedBorderColor = outlineColor),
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

        Button(
            onClick = onSubmit,
            enabled = !state.isProbing,
            modifier = Modifier
                .fillMaxWidth()
                .height(54.dp),
            shape = RoundedCornerShape(27.dp),
        ) {
            if (state.isProbing) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.onPrimary,
                )
                Spacer(Modifier.width(10.dp))
                Text("正在检测后台…")
            } else {
                Text(if (state.error != null) "重试检测" else "检测并继续")
            }
        }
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
    onEditServer: () -> Unit,
) {
    var username by rememberSaveable { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var notice by remember { mutableStateOf("") }
    val fieldShape = RoundedCornerShape(14.dp)
    val outlineColor = MaterialTheme.colorScheme.outline.copy(alpha = 0.42f)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .safeDrawingPadding()
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp, vertical = 20.dp),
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
            text = "账号由服务器管理员创建，请使用已有个人账号登录。",
            fontSize = 13.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(16.dp))

        OutlinedTextField(
            value = username,
            onValueChange = {
                username = it
                notice = ""
            },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            label = { Text("账号") },
            shape = fieldShape,
            colors = OutlinedTextFieldDefaults.colors(unfocusedBorderColor = outlineColor),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
        )
        Spacer(Modifier.height(12.dp))
        OutlinedTextField(
            value = password,
            onValueChange = {
                password = it
                notice = ""
            },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            label = { Text("密码") },
            shape = fieldShape,
            colors = OutlinedTextFieldDefaults.colors(unfocusedBorderColor = outlineColor),
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Password,
                imeAction = ImeAction.Done,
            ),
        )

        Spacer(Modifier.height(10.dp))
        Text(
            text = notice,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 22.dp),
            fontSize = 13.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(8.dp))

        Button(
            onClick = {
                notice = if (username.isBlank() || password.isBlank()) {
                    "请填写账号和密码"
                } else {
                    password = ""
                    "后台已通过兼容检测，个人账号登录与会话管理将在下一阶段接入。"
                }
            },
            modifier = Modifier
                .fillMaxWidth()
                .height(54.dp),
            shape = RoundedCornerShape(27.dp),
        ) {
            Text("登录")
        }
    }
}
