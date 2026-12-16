package cn.vvip.occupancytracker.ui.dashboard

import cn.vvip.occupancytracker.diagnostics.quietly
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cn.vvip.occupancytracker.diagnostics.DeviceInfo
import cn.vvip.occupancytracker.domain.DetectorBackend
import cn.vvip.occupancytracker.ui.components.ButtonKind
import cn.vvip.occupancytracker.ui.components.Format
import cn.vvip.occupancytracker.ui.components.InfoRow
import cn.vvip.occupancytracker.ui.components.Panel
import cn.vvip.occupancytracker.ui.components.TvButton
import cn.vvip.occupancytracker.ui.theme.AppColors

/** 诊断信息页：设备、推理、上报的基础诊断数据，以及采集服务的启停。不显示任何凭据。 */
@Composable
fun DiagnosticsScreen(
    ui: DashboardUiState,
    onToggleRunning: () -> Unit,
    onBack: () -> Unit,
) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { quietly { focus.requestFocus() } }
    val t = ui.tracker
    Column(Modifier.fillMaxSize().padding(horizontal = 60.dp, vertical = 36.dp)) {
        Text("诊断信息", color = AppColors.TextPrimary, fontSize = 40.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(20.dp))
        Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(24.dp)) {
            Panel(Modifier.weight(1f), title = "设备") {
                InfoRow("App 版本", ui.versionName)
                InfoRow("Android", DeviceInfo.androidVersion)
                InfoRow("设备型号", DeviceInfo.model)
                InfoRow("CPU ABI", DeviceInfo.abis)
                InfoRow("局域网 IP", ui.lanIp ?: "无网络")
                InfoRow("可用存储", Format.bytes(t.storage.freeBytes), valueColor = if (t.storage.low) AppColors.Error else AppColors.TextPrimary)
                InfoRow("服务运行", if (t.running) Format.duration(ui.uptimeMs) else "已停止")
                InfoRow("整体状态", ui.overall.label, valueColor = ui.overallLevel.color)
            }
            Panel(Modifier.weight(1f), title = "视频与 AI") {
                InfoRow("摄像头", ui.cameraStatus.first, valueColor = ui.cameraStatus.second.color)
                InfoRow("解码器", t.camera.decoderName ?: "--")
                InfoRow("视频帧率", "${Format.fps(t.camera.fps)} fps")
                InfoRow("推理后端", t.detector.backend.label, valueColor = ui.detectorStatus.second.color)
                InfoRow("推理帧率", "${Format.fps(t.detector.inferenceFps)} fps")
                InfoRow("识别耗时", t.detector.lastInferenceMs?.let { "$it ms" } ?: "--")
                InfoRow("NPU 状态", t.detector.npuNote ?: if (t.detector.backend == DetectorBackend.RKNN_NPU) "已启用" else "--")
                InfoRow("AI 故障", t.detector.message ?: "无")
            }
            Panel(Modifier.weight(1f), title = "数据上报") {
                InfoRow("上游状态", ui.authStatus.first, valueColor = ui.authStatus.second.color)
                InfoRow("最近成功", Format.shortDateTime(t.reporting.lastSuccessAtMs))
                InfoRow("最近尝试", Format.shortDateTime(t.reporting.lastAttemptAtMs).replace("尚未成功", "--"))
                InfoRow("待上报", "${t.pendingMinutes} 分钟")
                InfoRow("最近错误", t.reporting.lastError ?: "无")
                InfoRow("本地缓存", t.storage.writeError?.let { "写入失败：$it" } ?: "正常")
                InfoRow("设备网络", if (t.networkAvailable) "可用" else "无网络")
            }
        }
        if (ui.problems.isNotEmpty()) {
            Spacer(Modifier.height(16.dp))
            Panel(Modifier.fillMaxWidth(), title = "当前异常") {
                ui.problems.take(4).forEach { Text("· $it", color = AppColors.Warn, fontSize = 24.sp, maxLines = 1) }
            }
        }
        Spacer(Modifier.height(20.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            TvButton("返回", onBack, modifier = Modifier.focusRequester(focus).testTag("btn-diagnostics-back"), kind = ButtonKind.PRIMARY)
            TvButton(
                if (t.running) "停止采集" else "启动采集", onToggleRunning,
                modifier = Modifier.testTag("btn-toggle-running"),
                kind = if (t.running) ButtonKind.DANGER else ButtonKind.SECONDARY,
            )
        }
    }
}
