package cn.vvip.occupancytracker.ui.dashboard

import cn.vvip.occupancytracker.camera.CameraStatus
import cn.vvip.occupancytracker.camera.rtsp.RtspTarget
import cn.vvip.occupancytracker.domain.AppSettings
import cn.vvip.occupancytracker.domain.DetectorStatus
import cn.vvip.occupancytracker.domain.OverallStatus
import cn.vvip.occupancytracker.domain.TrackerState
import cn.vvip.occupancytracker.domain.activeProblems
import cn.vvip.occupancytracker.domain.overallStatus
import cn.vvip.occupancytracker.reporting.UpstreamAuth
import cn.vvip.occupancytracker.reporting.UpstreamLink
import cn.vvip.occupancytracker.ui.theme.Level

/** Dashboard 的完整输入：配置 + 唯一运行状态 + 时钟。界面不持有其他状态来源。 */
data class DashboardUiState(
    val settings: AppSettings = AppSettings(),
    val tracker: TrackerState = TrackerState(),
    val nowEpochMs: Long = 0,
    val nowElapsedMs: Long = 0,
    val lanIp: String? = null,
    val versionName: String = "",
) {
    val overall: OverallStatus get() = overallStatus(settings, tracker)
    val problems: List<String> get() = activeProblems(settings, tracker)

    val overallLevel: Level
        get() = when (overall) {
            OverallStatus.RUNNING -> Level.OK
            OverallStatus.WAITING_CONFIG, OverallStatus.STARTING, OverallStatus.DEGRADED -> Level.WARN
            OverallStatus.STOPPED -> Level.NEUTRAL
        }

    val uptimeMs: Long? get() = tracker.startedAtElapsedMs?.let { nowElapsedMs - it }

    /** 摄像头地址（仅主机，不含凭据与路径）。 */
    val cameraHost: String
        get() = settings.camera?.let { c -> runCatching { RtspTarget.from(c).host }.getOrDefault(c.host) } ?: "--"

    /** 视频区域 / 摄像头卡片的状态文字与等级。 */
    val cameraStatus: Pair<String, Level>
        get() {
            val camera = tracker.camera
            return when {
                settings.camera == null && !tracker.trialActive -> "尚未绑定摄像头" to Level.NEUTRAL
                !tracker.running -> "采集已停止" to Level.NEUTRAL
                camera.status == CameraStatus.STREAMING -> "摄像头已连接" to Level.OK
                camera.status == CameraStatus.RECONNECTING && camera.isDecodeFailure -> "视频解码异常" to Level.ERROR
                camera.status == CameraStatus.RECONNECTING && camera.failedAttempts <= 1 -> "摄像头连接失败" to Level.ERROR
                camera.status == CameraStatus.RECONNECTING -> "正在自动重连" to Level.WARN
                else -> "正在连接摄像头" to Level.WARN
            }
        }

    /** AI 推理状态文字与等级。 */
    val detectorStatus: Pair<String, Level>
        get() {
            val d = tracker.detector
            return when (d.status) {
                DetectorStatus.IDLE -> "未运行" to Level.NEUTRAL
                DetectorStatus.LOADING -> "正在加载模型" to Level.WARN
                DetectorStatus.LOAD_FAILED -> "AI 模型加载失败" to Level.ERROR
                DetectorStatus.INFERENCE_FAILED -> "AI 推理暂不可用" to Level.ERROR
                DetectorStatus.READY -> when {
                    d.backend.synthetic -> d.backend.label to Level.WARN
                    !tracker.camera.isStreaming -> "${d.backend.label} · 等待画面" to Level.NEUTRAL
                    else -> "${d.backend.label} · 运行中" to Level.OK
                }
            }
        }

    /** 上游认证状态文字与等级。 */
    val authStatus: Pair<String, Level>
        get() = when {
            !settings.serverReady -> "未配置" to Level.NEUTRAL
            !tracker.running -> "采集已停止" to Level.NEUTRAL
            tracker.reporting.auth == UpstreamAuth.FAILED -> "认证失败" to Level.ERROR
            tracker.reporting.link == UpstreamLink.OFFLINE -> "服务器不可达" to Level.ERROR
            tracker.reporting.auth == UpstreamAuth.OK && tracker.reporting.lastError != null -> "上报异常" to Level.WARN
            tracker.reporting.auth == UpstreamAuth.OK -> "认证正常" to Level.OK
            tracker.reporting.lastError != null -> "上报异常" to Level.WARN
            else -> "等待首次上报" to Level.NEUTRAL
        }
}
