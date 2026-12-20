package cn.vvip.occupancytracker.domain

/** 码流类型。海康默认路径：主码流 101，子码流 102。 */
enum class StreamType(val defaultPath: String?) {
    HIKVISION_MAIN("/Streaming/Channels/101"),
    HIKVISION_SUB("/Streaming/Channels/102"),
    CUSTOM(null),
}

/**
 * 单摄像头配置。[fullUrlOverride] 非空时优先使用（高级用户直接填写完整 RTSP URL）。
 * [cameraId] 在取流地址（主机、端口、路径）变化时重新生成，用于统计数据归属。
 */
data class CameraConfig(
    val cameraId: String,
    val name: String,
    val host: String,
    val port: Int = 554,
    val username: String = "",
    val password: String = "",
    val streamType: StreamType = StreamType.HIKVISION_SUB,
    val customPath: String = "",
    val fullUrlOverride: String = "",
)

/** 上游服务器配置。 */
data class ServerConfig(
    val serverUrl: String,
    val connectionId: String,
    val connectionSecret: String,
) {
    val isComplete: Boolean
        get() = serverUrl.isNotBlank() && connectionId.isNotBlank() && connectionSecret.isNotBlank()
}

/** 已持久化的全部设置。 */
data class AppSettings(
    val camera: CameraConfig? = null,
    /** 用户保存的服务器配置；为空时回退到出厂预置地址。 */
    val server: ServerConfig? = null,
    val factoryServerUrl: String = "",
    /** 持久化的运行意愿：为 true 时开机/启动应用后自动恢复采集。 */
    val runIntent: Boolean = true,
) {
    /** 实际生效的服务器地址：用户配置优先，其次出厂预置。 */
    val effectiveServerUrl: String
        get() = server?.serverUrl?.takeIf { it.isNotBlank() } ?: factoryServerUrl

    val serverReady: Boolean get() = server?.isComplete == true

    /** 缺少的配置项（中文），用于“等待配置”提示。 */
    fun missingItems(): List<String> = buildList {
        if (effectiveServerUrl.isBlank()) add("上游服务器地址")
        if (server?.connectionId.isNullOrBlank()) add("连接 ID")
        if (server?.connectionSecret.isNullOrBlank()) add("连接 Secret")
        if (camera == null) add("摄像头")
    }
}

/** 推理后端。 */
enum class DetectorBackend(val label: String, val synthetic: Boolean) {
    RKNN_NPU("RKNN NPU", false),
    ONNX_CPU("ONNX Runtime CPU", false),
    FAKE("模拟检测（仅开发）", true),
    NONE("不可用", false),
}

/** 检测框，坐标为相对原始视频画面的归一化值（0..1）。 */
data class Detection(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
    val score: Float,
)

/** 一次推理结果。[frameEpochMs] 为该帧解码输出时的墙上时间。 */
data class DetectionResult(
    val frameEpochMs: Long,
    val detections: List<Detection>,
    val inferenceMs: Long,
    val backend: DetectorBackend,
) {
    val count: Int get() = detections.size
}

/** 集中管理的各类阈值与采样参数。 */
data class TrackingTuning(
    /** 检测置信度阈值。 */
    val confidenceThreshold: Float = 0.35f,
    /** NMS IoU 阈值。 */
    val nmsThreshold: Float = 0.45f,
    /**
     * 推理采样频率（次/秒）。每秒 3~5 次即可满足统计需要，不追求更高帧率，优先保证画面实时。
     */
    val inferenceSamplesPerSecond: Int = 4,
    /** 期望的码流分辨率，与 NPU 模型输入一致；摄像头支持时自动设置，画面无需缩放。 */
    val streamWidth: Int = 960,
    val streamHeight: Int = 544,
    /** 期望的码流帧率：只影响预览的流畅度，识别仍按 [inferenceSamplesPerSecond] 采样。摄像头会取不低于它的最小档。 */
    val streamFps: Int = 10,
    /** 有效帧过期时间：超过该时长没有新的有效识别结果时，当前人数显示为 “--”。 */
    val resultExpiryMs: Long = 3_000,
    /** 推理开始前帧已等待超过该时长则丢弃，避免处理过期画面。 */
    val staleFrameMs: Long = 1_500,
    /** 每秒统计收口的宽限时间，等待该秒内采样帧完成推理。 */
    val secondCloseGraceMs: Long = 1_200,
    /** 无数据超过该时长判定为断流。 */
    val streamStallTimeoutMs: Int = 10_000,
    /** 预览最高刷新率。 */
    val previewMaxFps: Int = 15,
    /** 预览位图最大宽度（像素）。 */
    val previewMaxWidth: Int = 1280,
) {
    companion object {
        val DEFAULT = TrackingTuning()
    }
}
