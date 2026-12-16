package cn.vvip.occupancytracker.ui.server

import cn.vvip.occupancytracker.diagnostics.quietly
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cn.vvip.occupancytracker.data.settings.ConfigValidator
import cn.vvip.occupancytracker.ui.components.ButtonKind
import cn.vvip.occupancytracker.ui.components.Panel
import cn.vvip.occupancytracker.ui.components.ResultBanner
import cn.vvip.occupancytracker.ui.components.TvButton
import cn.vvip.occupancytracker.ui.components.TvTextField
import cn.vvip.occupancytracker.ui.theme.AppColors

class ServerConfigActions(
    val onEdit: ((ServerFormState) -> ServerFormState) -> Unit = {},
    val onTest: () -> Unit = {},
    val onSave: () -> Unit = {},
    val onRestoreFactory: () -> Unit = {},
    val onCancel: () -> Unit = {},
)

/** 上游服务器配置页。 */
@Composable
fun ServerConfigScreen(form: ServerFormState, allowCleartext: Boolean, actions: ServerConfigActions) {
    val firstField = remember { FocusRequester() }
    LaunchedEffect(Unit) { quietly { firstField.requestFocus() } }

    // imePadding：软键盘弹出时为表单让出空间，保证正在输入的字段可见。
    Column(Modifier.fillMaxSize().imePadding().padding(horizontal = 48.dp, vertical = 28.dp)) {
        Text("配置上游服务器", color = AppColors.TextPrimary, fontSize = 40.sp, fontWeight = FontWeight.Bold)
        Text("统计数据每分钟批量上报到该服务器；视频与图片不会离开本设备。", color = AppColors.TextSecondary, fontSize = 24.sp)
        Spacer(Modifier.height(20.dp))
        Row(Modifier.weight(1f).fillMaxWidth()) {
            Column(
                Modifier.weight(0.55f).fillMaxHeight().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                TvTextField(
                    "服务器地址 Server URL", form.serverUrl, { v -> actions.onEdit { it.copy(serverUrl = v) } },
                    modifier = Modifier.focusRequester(firstField),
                    placeholder = if (allowCleartext) "https://…（开发构建允许 http://）" else "https://…",
                    error = form.errors[ConfigValidator.FIELD_SERVER_URL], keyboardType = KeyboardType.Uri, tag = "field-server-url",
                )
                TvTextField(
                    "连接 ID Connection ID", form.connectionId, { v -> actions.onEdit { it.copy(connectionId = v) } },
                    error = form.errors[ConfigValidator.FIELD_CONNECTION_ID], tag = "field-server-id",
                )
                Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    TvTextField(
                        "连接密钥 Connection Secret", form.connectionSecret,
                        { v -> actions.onEdit { it.copy(connectionSecret = v) } },
                        modifier = Modifier.weight(1f), password = true, revealPassword = form.revealSecret,
                        error = form.errors[ConfigValidator.FIELD_CONNECTION_SECRET], tag = "field-server-secret",
                    )
                    TvButton(
                        if (form.revealSecret) "隐藏" else "显示",
                        { actions.onEdit { it.copy(revealSecret = !it.revealSecret) } },
                        modifier = Modifier.padding(top = 8.dp).testTag("btn-server-reveal"),
                    )
                }
                form.message?.let { ResultBanner(it.first, it.second, Modifier.testTag("server-message")) }
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    TvButton(
                        if (form.testing) "测试中…" else "测试连接", actions.onTest,
                        modifier = Modifier.weight(1f).testTag("btn-server-test"),
                    )
                    TvButton(
                        if (form.saving) "保存中…" else "保存并应用", actions.onSave,
                        modifier = Modifier.weight(1f).testTag("btn-server-save"), kind = ButtonKind.PRIMARY,
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    TvButton("恢复出厂默认服务器地址", actions.onRestoreFactory, modifier = Modifier.weight(1f).testTag("btn-server-factory"))
                    TvButton("取消", actions.onCancel, modifier = Modifier.weight(1f).testTag("btn-server-cancel"))
                }
            }
            Spacer(Modifier.width(32.dp))
            Panel(Modifier.weight(0.45f), title = "说明") {
                val notes = listOf(
                    "配置优先级：已保存的配置 > 出厂预置地址 > 等待配置。",
                    "出厂预置地址：" + form.factoryUrl.ifBlank { "未预置" },
                    "连接 Secret 使用 Android Keystore 加密保存，默认隐藏。",
                    "更换服务器地址或连接 ID 后，此前尚未上报的记录不会发送到新的服务器。",
                    "服务器暂时不可用时，统计数据缓存在本地，恢复后自动补报。",
                    "当前上报接口为开发阶段的 provisional 协议，正式契约确定后会替换。",
                )
                notes.forEach {
                    Text("· $it", color = AppColors.TextSecondary, fontSize = 23.sp, modifier = Modifier.padding(vertical = 6.dp))
                }
            }
        }
    }
}
