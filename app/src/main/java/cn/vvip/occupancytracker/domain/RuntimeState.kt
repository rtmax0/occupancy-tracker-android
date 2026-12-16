package cn.vvip.occupancytracker.domain

import cn.vvip.occupancytracker.camera.CameraState
import cn.vvip.occupancytracker.camera.CameraStatus
import cn.vvip.occupancytracker.reporting.ReportingState
import cn.vvip.occupancytracker.reporting.UpstreamAuth
import cn.vvip.occupancytracker.reporting.UpstreamLink

enum class DetectorStatus {
    /** 尚未加载（采集服务未运行）。 */
    IDLE,
    /** 正在加载模型。 */
    LOADING,
    /** 模型已加载，可以推理。 */
    READY,
    /** 模型或运行库缺失、初始化失败。 */
    LOAD_FAILED,
    /** 模型已加载，但最近的推理连续失败。 */
    INFERENCE_FAILED,
}

/** AI 模型与推理状态。 */
data class DetectorState(
    val status: DetectorStatus = DetectorStatus.IDLE,
    val backend: DetectorBackend = DetectorBackend.NONE,
    /** 故障说明。 */
    val message: String? = null,
    /** NPU 未启用的原因；正在使用 NPU 时为 null。 */
    val npuNote: String? = null,
    /** 实际推理帧率。 */
    val inferenceFps: Float = 0f,
    /** 最近一次识别耗时（毫秒）。 */
    val lastInferenceMs: Long? = null,
) {
    val isReady: Boolean get() = status == DetectorStatus.READY
}

/** 人数采集状态。 */
data class OccupancyState(
    /** 当前人数；null 表示没有有效识别结果（界面显示 “--”，绝不显示为 0）。 */
    val current: Int? = null,
    /** 最近一次有效识别的墙上时间。 */
    val lastValidAtMs: Long? = null,
    /** 最近一次有效识别的人体框（相对原始画面归一化）。 */
    val detections: List<Detection> = emptyList(),
)

/** 本地缓存状态。 */
data class StorageState(
    val freeBytes: Long = -1,
    /** 可用空间低于阈值。 */
    val low: Boolean = false,
    /** 最近一次写库失败的说明。 */
    val writeError: String? = null,
)

/** 整体运行状态。 */
enum class OverallStatus(val label: String) {
    WAITING_CONFIG("等待配置"),
    STARTING("正在启动"),
    RUNNING("正常运行"),
    DEGRADED("部分异常"),
    STOPPED("已停止"),
}

/**
 * 应用唯一可信的运行状态。各子系统状态相互独立：
 * 服务器不可用不影响摄像头与 AI 的状态，反之亦然。
 */
data class TrackerState(
    /** 采集服务是否在运行。 */
    val running: Boolean = false,
    /** 服务启动时刻（elapsedRealtime）。 */
    val startedAtElapsedMs: Long? = null,
    val camera: CameraState = CameraState(),
    val detector: DetectorState = DetectorState(),
    val occupancy: OccupancyState = OccupancyState(),
    val reporting: ReportingState = ReportingState(),
    /** 归属当前服务器与连接 ID 的待上报分钟数。 */
    val pendingMinutes: Int = 0,
    val storage: StorageState = StorageState(),
    /** 正在用未保存的摄像头配置试连（此期间不记录统计）。 */
    val trialActive: Boolean = false,
    /** 设备当前是否有可用网络。 */
    val networkAvailable: Boolean = true,
)

/** 由配置与运行状态推导整体状态。 */
fun overallStatus(settings: AppSettings, state: TrackerState): OverallStatus {
    if (settings.missingItems().isNotEmpty()) return OverallStatus.WAITING_CONFIG
    if (!state.running) return OverallStatus.STOPPED
    val cameraStarting = state.camera.status == CameraStatus.CONNECTING || state.camera.status == CameraStatus.IDLE
    val detectorStarting = state.detector.status == DetectorStatus.LOADING || state.detector.status == DetectorStatus.IDLE
    if (cameraStarting || detectorStarting) return OverallStatus.STARTING
    val upstreamHealthy = state.reporting.auth != UpstreamAuth.FAILED &&
        state.reporting.link != UpstreamLink.OFFLINE && state.reporting.lastError == null
    val healthy = state.camera.isStreaming && state.detector.isReady && !state.detector.backend.synthetic &&
        upstreamHealthy && !state.storage.low && state.storage.writeError == null
    return if (healthy) OverallStatus.RUNNING else OverallStatus.DEGRADED
}

/** 当前需要提示的异常说明（按重要程度排序），不含任何凭据。 */
fun activeProblems(settings: AppSettings, state: TrackerState): List<String> = buildList {
    val missing = settings.missingItems()
    if (missing.isNotEmpty()) add("缺少配置：" + missing.joinToString("、"))
    if (!state.running) return@buildList
    if (settings.camera != null && state.camera.status == CameraStatus.RECONNECTING) {
        add("摄像头：" + (state.camera.errorText ?: "连接中断") + "，正在自动重连")
    }
    when (state.detector.status) {
        DetectorStatus.LOAD_FAILED -> add("AI 模型加载失败：" + (state.detector.message ?: "未知原因"))
        DetectorStatus.INFERENCE_FAILED -> add("AI 推理暂不可用：" + (state.detector.message ?: "未知原因"))
        else -> if (state.detector.backend.synthetic) add("当前为模拟检测，统计数据不会上报")
    }
    if (settings.serverReady) {
        when {
            state.reporting.auth == UpstreamAuth.FAILED -> add("上游认证失败：请检查连接 ID 与 Secret")
            state.reporting.link == UpstreamLink.OFFLINE -> add("上游服务器不可达，数据已缓存，恢复后自动补报")
            state.reporting.lastError != null -> add("上报异常：" + state.reporting.lastError)
        }
    }
    if (state.storage.writeError != null) add("本地缓存写入失败：" + state.storage.writeError)
    if (state.storage.low) add("存储空间不足，请清理设备存储")
}
