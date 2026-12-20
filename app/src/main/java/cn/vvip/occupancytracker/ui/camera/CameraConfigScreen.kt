package cn.vvip.occupancytracker.ui.camera

import cn.vvip.occupancytracker.diagnostics.quietly
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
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
import cn.vvip.occupancytracker.camera.sadp.SadpCamera
import cn.vvip.occupancytracker.data.settings.ConfigValidator
import cn.vvip.occupancytracker.domain.StreamType
import cn.vvip.occupancytracker.ui.components.ButtonKind
import cn.vvip.occupancytracker.ui.components.ResultBanner
import cn.vvip.occupancytracker.ui.components.SegmentedSelector
import cn.vvip.occupancytracker.ui.components.TvButton
import cn.vvip.occupancytracker.ui.components.TvTextField
import cn.vvip.occupancytracker.ui.dashboard.DashboardUiState
import cn.vvip.occupancytracker.ui.dashboard.PreviewFrames
import cn.vvip.occupancytracker.ui.dashboard.VideoPanel
import cn.vvip.occupancytracker.ui.theme.AppColors

class CameraConfigActions(
    val onEdit: ((CameraFormState) -> CameraFormState) -> Unit = {},
    val onTest: () -> Unit = {},
    val onPreview: () -> Unit = {},
    val onSave: () -> Unit = {},
    val onCancel: () -> Unit = {},
    val onUnbind: () -> Unit = {},
    val onDiscover: (() -> Unit)? = null,
    val onBindDiscovered: (SadpCamera) -> Unit = {},
)

/** 摄像头配置页：左侧表单，右侧实时预览与操作。全部控件可用方向键与确认键操作。 */
@Composable
fun CameraConfigScreen(
    form: CameraFormState,
    ui: DashboardUiState,
    frames: PreviewFrames,
    actions: CameraConfigActions,
) {
    val firstField = remember { FocusRequester() }
    val firstCandidate = remember { FocusRequester() }
    val cameraPassword = remember { FocusRequester() }
    LaunchedEffect(Unit) { quietly { firstField.requestFocus() } }
    LaunchedEffect(form.discoveredCameras, form.activeCameraToBind, form.autoConfiguring) {
        if (!form.autoConfiguring) {
            if (form.activeCameraToBind != null) quietly { cameraPassword.requestFocus() }
            else if (form.discoveredCameras.isNotEmpty()) quietly { firstCandidate.requestFocus() }
        }
    }
    val streaming = ui.tracker.running && ui.tracker.camera.isStreaming

    // imePadding：软键盘弹出时为表单让出空间，保证正在输入的字段可见。
    Column(Modifier.fillMaxSize().imePadding().padding(horizontal = 48.dp, vertical = 28.dp)) {
        Text("配置摄像头", color = AppColors.TextPrimary, fontSize = 40.sp, fontWeight = FontWeight.Bold)
        Text(
            "第一版仅支持绑定一台局域网摄像头，优先使用子码流进行识别。", color = AppColors.TextSecondary, fontSize = 24.sp,
        )
        Spacer(Modifier.height(16.dp))
        Row(Modifier.weight(1f).fillMaxWidth()) {
            Column(
                Modifier.weight(0.5f).fillMaxHeight().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                actions.onDiscover?.let { discover ->
                    TvButton(
                        "搜索海康摄像头", discover,
                        modifier = Modifier.fillMaxWidth().testTag("btn-camera-discover"),
                        enabled = !form.autoConfiguring && !form.testing && !form.saving,
                    )
                }
                form.discoveredCameras.forEachIndexed { index, camera ->
                    val buttonModifier = if (index == 0) Modifier.focusRequester(firstCandidate) else Modifier
                    val label = if (camera.activated) "已激活" else "激活并绑定"
                    TvButton(
                        "$label  ${camera.model}  ${camera.host}  (${camera.serial.takeLast(6)})",
                        { actions.onBindDiscovered(camera) },
                        modifier = buttonModifier.fillMaxWidth().testTag("btn-camera-discovered-$index"),
                        enabled = !form.autoConfiguring && !form.testing && !form.saving,
                    )
                }
                if (form.activeCameraToBind == null) {
                    TvTextField(
                        "摄像头名称", form.name, { v -> actions.onEdit { it.copy(name = v) } },
                        modifier = Modifier.focusRequester(firstField), placeholder = "例如：门口",
                        error = form.errors[ConfigValidator.FIELD_CAMERA_NAME], tag = "field-camera-name",
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        TvTextField(
                            "IP 地址或主机名", form.host, { v -> actions.onEdit { it.copy(host = v) } },
                            modifier = Modifier.weight(0.7f), placeholder = "192.168.1.64",
                            error = form.errors[ConfigValidator.FIELD_CAMERA_ADDRESS], keyboardType = KeyboardType.Uri,
                            tag = "field-camera-host",
                        )
                        TvTextField(
                            "RTSP 端口", form.port, { v -> actions.onEdit { it.copy(port = v.filter(Char::isDigit).take(5)) } },
                            modifier = Modifier.weight(0.3f), keyboardType = KeyboardType.Number, tag = "field-camera-port",
                        )
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    TvTextField(
                        "用户名", form.username, { v -> actions.onEdit { it.copy(username = v) } },
                        modifier = Modifier.weight(0.5f), tag = "field-camera-username",
                    )
                    TvTextField(
                        "密码", form.password, { v -> actions.onEdit { it.copy(password = v) } },
                        modifier = Modifier.weight(0.5f).focusRequester(cameraPassword),
                        password = true,
                        revealPassword = form.activeCameraToBind == null && !form.passwordIsStored && form.revealPassword,
                        tag = "field-camera-password",
                    )
                }
                if (form.activeCameraToBind == null) {
                    Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        SegmentedSelector(
                            options = listOf(
                                StreamType.HIKVISION_SUB to "海康子码流",
                                StreamType.HIKVISION_MAIN to "海康主码流",
                                StreamType.CUSTOM to "自定义",
                            ),
                            selected = form.streamType,
                            onSelect = { v -> actions.onEdit { it.copy(streamType = v) } },
                        )
                        TvButton(
                            if (form.revealPassword) "隐藏密码" else "显示密码",
                            { actions.onEdit { it.copy(revealPassword = !it.revealPassword) } }, height = 54.dp,
                            enabled = !form.passwordIsStored,
                        )
                    }
                    if (form.streamType == StreamType.CUSTOM) {
                        TvTextField(
                            "自定义 RTSP 路径", form.customPath, { v -> actions.onEdit { it.copy(customPath = v) } },
                            placeholder = "/Streaming/Channels/102", keyboardType = KeyboardType.Uri, tag = "field-camera-path",
                        )
                    } else {
                        Text(
                            "RTSP 路径：${form.streamType.defaultPath}", color = AppColors.TextSecondary, fontSize = 22.sp,
                            modifier = Modifier.padding(start = 8.dp),
                        )
                    }
                    TvTextField(
                        "完整 RTSP 地址（高级，可选；填写后忽略以上地址与路径）", form.fullUrl,
                        { v -> actions.onEdit { it.copy(fullUrl = v) } },
                        placeholder = "rtsp://192.168.1.64:554/Streaming/Channels/102", keyboardType = KeyboardType.Uri,
                        password = form.fullUrl.contains('@'), revealPassword = form.revealPassword, tag = "field-camera-url",
                    )
                }
            }
            Spacer(Modifier.width(32.dp))
            Column(Modifier.weight(0.5f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                // 预览区占用剩余高度并可缩小：软键盘弹出时下方按钮仍在可视区内，遥控器焦点可达。
                Column(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    VideoPanel(
                        ui = ui, frames = frames,
                        modifier = Modifier.weight(1f, fill = false).aspectRatio(16f / 9f),
                    )
                    form.message?.let { ResultBanner(it.first, it.second, Modifier.testTag("camera-message")) }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    TvButton(
                        when {
                            form.testing -> "测试中…"
                            form.activeCameraToBind != null -> "验证并绑定"
                            else -> "测试连接"
                        },
                        {
                            val selected = form.activeCameraToBind
                            if (selected == null) actions.onTest() else actions.onBindDiscovered(selected)
                        },
                        modifier = Modifier.weight(1f).testTag("btn-camera-test"),
                        kind = if (form.canSave) ButtonKind.SECONDARY else ButtonKind.PRIMARY,
                        enabled = !form.autoConfiguring,
                    )
                    TvButton(
                        "实时预览", actions.onPreview, modifier = Modifier.weight(1f).testTag("btn-camera-preview"),
                        enabled = streaming && !form.autoConfiguring,
                    )
                    TvButton(
                        if (form.saving) "保存中…" else "保存并应用", actions.onSave,
                        modifier = Modifier.weight(1f).testTag("btn-camera-save"),
                        kind = if (form.canSave) ButtonKind.PRIMARY else ButtonKind.SECONDARY, enabled = form.canSave,
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    TvButton("取消", actions.onCancel, modifier = Modifier.weight(1f).testTag("btn-camera-cancel"), enabled = !form.autoConfiguring)
                    TvButton(
                        if (form.confirmUnbind) "确认解除绑定" else "解除绑定", actions.onUnbind,
                        modifier = Modifier.weight(1f).testTag("btn-camera-unbind"),
                        kind = ButtonKind.DANGER, enabled = form.hasSavedCamera && !form.autoConfiguring,
                    )
                }
            }
        }
    }
}
