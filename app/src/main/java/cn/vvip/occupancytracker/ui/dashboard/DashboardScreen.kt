package cn.vvip.occupancytracker.ui.dashboard

import cn.vvip.occupancytracker.diagnostics.quietly
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cn.vvip.occupancytracker.ui.components.ButtonKind
import cn.vvip.occupancytracker.ui.components.Format
import cn.vvip.occupancytracker.ui.components.InfoRow
import cn.vvip.occupancytracker.ui.components.Panel
import cn.vvip.occupancytracker.ui.components.StatusChip
import cn.vvip.occupancytracker.ui.components.TvButton
import cn.vvip.occupancytracker.ui.theme.AppColors
import cn.vvip.occupancytracker.ui.theme.Level

/** Dashboard 上的全部操作。 */
class DashboardActions(
    val onConfigureCamera: () -> Unit = {},
    val onReconnectCamera: () -> Unit = {},
    val onConfigureServer: () -> Unit = {},
    val onTestServer: () -> Unit = {},
    val onFullscreen: () -> Unit = {},
    val onDiagnostics: () -> Unit = {},
)

/**
 * 主界面：一屏内展示视频、当前人数、摄像头与上游状态，无需滚动。
 * [serverTestMessage] 为 Dashboard 上“测试连接”的最近结果。
 */
@Composable
fun DashboardScreen(
    ui: DashboardUiState,
    frames: PreviewFrames,
    actions: DashboardActions,
    serverTestMessage: Pair<String, Level>? = null,
) {
    val initialFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) { quietly { initialFocus.requestFocus() } }

    Column(Modifier.fillMaxSize().padding(horizontal = 28.dp, vertical = 20.dp)) {
        TopBar(ui)
        Spacer(Modifier.height(16.dp))
        Row(Modifier.weight(1f).fillMaxWidth()) {
            VideoPanel(
                ui = ui,
                frames = frames,
                modifier = Modifier.weight(0.68f).fillMaxHeight(),
                onClick = actions.onFullscreen,
                onConfigureCamera = actions.onConfigureCamera,
            )
            Spacer(Modifier.width(20.dp))
            Column(Modifier.weight(0.32f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                OccupancyCard(ui, Modifier.weight(1f).fillMaxWidth())
                CameraCard(ui, actions, initialFocus)
                ServerCard(ui, actions, serverTestMessage)
            }
        }
        Spacer(Modifier.height(14.dp))
        BottomBar(ui, actions)
    }
}

@Composable
private fun TopBar(ui: DashboardUiState) {
    Row(Modifier.fillMaxWidth().height(60.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("Occupancy Tracker", color = AppColors.TextPrimary, fontSize = 36.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.width(20.dp))
        Text(
            ui.settings.camera?.name ?: "在场人数实时监测",
            color = AppColors.TextSecondary, fontSize = 26.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        StatusChip(ui.overall.label, ui.overallLevel, Modifier.testTag("overall-status"), fontSize = 28)
        Spacer(Modifier.width(28.dp))
        Text(
            Format.dateTime(ui.nowEpochMs), color = AppColors.TextPrimary, fontSize = 28.sp,
            fontFamily = FontFamily.Monospace, modifier = Modifier.testTag("clock"),
        )
        Spacer(Modifier.width(24.dp))
        Text("v${ui.versionName}", color = AppColors.TextSecondary, fontSize = 22.sp)
    }
}

@Composable
private fun OccupancyCard(ui: DashboardUiState, modifier: Modifier) {
    val occupancy = ui.tracker.occupancy
    val (detectorText, detectorLevel) = ui.detectorStatus
    Panel(modifier, title = "当前人数", trailing = { StatusChip(detectorText, detectorLevel, fontSize = 20) }) {
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            Row(verticalAlignment = Alignment.Bottom) {
                Text(
                    Format.occupancy(occupancy.current),
                    color = if (occupancy.current != null) AppColors.Ok else AppColors.Neutral,
                    fontSize = 170.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace,
                    modifier = Modifier.testTag("occupancy-value"),
                )
                Spacer(Modifier.width(14.dp))
                Text("人", color = AppColors.TextSecondary, fontSize = 48.sp, modifier = Modifier.padding(bottom = 34.dp))
            }
        }
        InfoRow("最近有效识别", Format.time(occupancy.lastValidAtMs))
    }
}

@Composable
private fun CameraCard(ui: DashboardUiState, actions: DashboardActions, initialFocus: FocusRequester) {
    val camera = ui.tracker.camera
    val (statusText, statusLevel) = ui.cameraStatus
    val configured = ui.settings.camera != null
    Panel(Modifier.fillMaxWidth(), title = "摄像头", trailing = { StatusChip(statusText, statusLevel, fontSize = 20) }) {
        InfoRow("名称 / 地址", if (configured) "${ui.settings.camera.name} · ${ui.cameraHost}" else "未绑定")
        InfoRow(
            "视频",
            if (camera.isStreaming) "${camera.codec} · ${camera.width}×${camera.height} · ${Format.fps(camera.fps)} fps" else "--",
        )
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            TvButton(
                "配置摄像头", actions.onConfigureCamera,
                modifier = Modifier.weight(1f).focusRequester(initialFocus).testTag("btn-configure-camera"),
                kind = if (configured) ButtonKind.SECONDARY else ButtonKind.PRIMARY,
            )
            TvButton(
                "重新连接", actions.onReconnectCamera,
                modifier = Modifier.weight(1f).testTag("btn-reconnect-camera"),
                enabled = configured && ui.tracker.running,
            )
        }
    }
}

@Composable
private fun ServerCard(ui: DashboardUiState, actions: DashboardActions, testMessage: Pair<String, Level>?) {
    val (authText, authLevel) = ui.authStatus
    val server = ui.settings.server
    Panel(Modifier.fillMaxWidth(), title = "上游服务器", trailing = { StatusChip(authText, authLevel, fontSize = 20) }) {
        InfoRow("服务器地址", ui.settings.effectiveServerUrl.ifBlank { "未配置" })
        InfoRow("连接 ID", server?.connectionId?.ifBlank { null } ?: "未配置")
        InfoRow("连接 Secret", Format.maskedSecret(server?.connectionSecret), Modifier.testTag("server-secret"))
        InfoRow("最近成功上报", Format.shortDateTime(ui.tracker.reporting.lastSuccessAtMs))
        InfoRow(
            "待上报",
            "${ui.tracker.pendingMinutes} 分钟",
            valueColor = if (ui.tracker.pendingMinutes > 5) AppColors.Warn else AppColors.TextPrimary,
        )
        if (testMessage != null) {
            Text(
                testMessage.first, color = testMessage.second.color, fontSize = 20.sp, maxLines = 1,
                overflow = TextOverflow.Ellipsis, modifier = Modifier.testTag("server-test-message"),
            )
        }
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            TvButton(
                "配置服务器", actions.onConfigureServer,
                modifier = Modifier.weight(1f).testTag("btn-configure-server"),
                kind = if (ui.settings.serverReady) ButtonKind.SECONDARY else ButtonKind.PRIMARY,
            )
            TvButton(
                "测试连接", actions.onTestServer,
                modifier = Modifier.weight(1f).testTag("btn-test-server"),
                enabled = ui.settings.serverReady,
            )
        }
    }
}

@Composable
private fun BottomBar(ui: DashboardUiState, actions: DashboardActions) {
    val problems = ui.problems
    Row(Modifier.fillMaxWidth().height(60.dp), verticalAlignment = Alignment.CenterVertically) {
        BottomItem("运行时长", Format.duration(ui.uptimeMs))
        BottomItem("AI 推理", "${Format.fps(ui.tracker.detector.inferenceFps)} fps")
        BottomItem("本机 IP", ui.lanIp ?: "无网络")
        Text(
            text = problems.firstOrNull()?.let { if (problems.size > 1) "$it（另有 ${problems.size - 1} 项）" else it } ?: "各项功能运行正常",
            color = if (problems.isEmpty()) AppColors.TextSecondary else AppColors.Warn,
            fontSize = 24.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).padding(horizontal = 12.dp).testTag("problem-text"),
        )
        TvButton("诊断信息", actions.onDiagnostics, modifier = Modifier.testTag("btn-diagnostics"), height = 54.dp)
    }
}

@Composable
private fun BottomItem(label: String, value: String) {
    Row(Modifier.padding(end = 34.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = AppColors.TextSecondary, fontSize = 22.sp)
        Spacer(Modifier.width(10.dp))
        Text(value, color = AppColors.TextPrimary, fontSize = 24.sp, fontWeight = FontWeight.Medium, fontFamily = FontFamily.Monospace)
    }
}
