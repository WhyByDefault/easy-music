package app.easymusic.android.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.easymusic.android.R

/**
 * M0-H 基线顶部账号头像卡：
 * - 左侧 54 dp 圆形头像容器（使用 person_light 矢量占位，不混入合成样例头像）；
 * - 中间集中展示账号与后台地址，底部附会话状态行；
 * - 右侧同一位置：登录活跃态使用描边「退出登录」，退出/失效态使用主色「登录服务器」。
 */
@Composable
fun EasyMusicAccountCard(
    displayName: String,
    subtitle: String,
    statusText: String = "",
    isSignedIn: Boolean,
    onLogoutClick: () -> Unit,
    onSignInClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = colors.surface,
        border = BorderStroke(1.dp, colors.outlineVariant.copy(alpha = 0.7f)),
    ) {
        BoxWithConstraints(modifier = Modifier.padding(horizontal = 14.dp, vertical = 16.dp)) {
            val stackAction = maxWidth < 280.dp || LocalDensity.current.fontScale >= 1.4f
            val action: @Composable (Modifier) -> Unit = { actionModifier ->
                if (isSignedIn) {
                    OutlinedButton(
                        onClick = onLogoutClick,
                        modifier = actionModifier.heightIn(min = 48.dp),
                        shape = RoundedCornerShape(24.dp),
                        contentPadding = PaddingValues(horizontal = 14.dp),
                        border = BorderStroke(1.dp, colors.outline.copy(alpha = 0.42f)),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = colors.onSurface),
                    ) {
                        Text(stringResource(R.string.account_sign_out), fontSize = 13.sp)
                    }
                } else {
                    Button(
                        onClick = onSignInClick,
                        modifier = actionModifier.heightIn(min = 48.dp),
                        shape = RoundedCornerShape(24.dp),
                        contentPadding = PaddingValues(horizontal = 16.dp),
                    ) {
                        Text(stringResource(R.string.account_sign_in), fontSize = 13.sp)
                    }
                }
            }
            Column {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .size(54.dp)
                            .clip(CircleShape)
                            .background(
                                if (isSignedIn) {
                                    colors.primary.copy(alpha = 0.14f)
                                } else {
                                    colors.surfaceVariant
                                },
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.person_light),
                            contentDescription = null,
                            modifier = Modifier.size(28.dp),
                            tint = if (isSignedIn) colors.primary else colors.onSurfaceVariant,
                        )
                    }

                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = displayName,
                            fontSize = 20.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Spacer(Modifier.height(3.dp))
                        Text(
                            text = subtitle,
                            fontSize = 13.sp,
                            color = colors.onSurfaceVariant,
                            maxLines = if (stackAction) Int.MAX_VALUE else 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }

                    if (!stackAction) action(Modifier)
                }

                if (stackAction) {
                    Spacer(Modifier.height(8.dp))
                    action(Modifier.align(Alignment.End))
                }

                if (statusText.isNotBlank()) {
                    Spacer(Modifier.height(10.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (!stackAction) Spacer(Modifier.width(66.dp))
                        Text(
                            text = statusText,
                            fontSize = 12.sp,
                            color = if (isSignedIn) colors.primary else colors.error,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}
