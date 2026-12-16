package cn.vvip.occupancytracker.camera

import android.media.Image
import cn.vvip.occupancytracker.domain.CameraConfig
import kotlinx.coroutines.flow.StateFlow

enum class CameraStatus {
    /** 未启动（尚未绑定摄像头或采集已停止）。 */
    IDLE,
    /** 正在进行首次连接。 */
    CONNECTING,
    /** 已连接并持续解码出画面。 */
    STREAMING,
    /** 连接失败或中断，等待自动重连。 */
    RECONNECTING,
}

/** 摄像头与解码的运行状态。 */
data class CameraState(
    val status: CameraStatus = CameraStatus.IDLE,
    /** 最近一次失败的原因；恢复出画面后清空。 */
    val error: CameraError? = null,
    val errorDetail: String? = null,
    /** 连续失败次数。 */
    val failedAttempts: Int = 0,
    val codec: String? = null,
    val decoderName: String? = null,
    val width: Int = 0,
    val height: Int = 0,
    /** 实际解码输出帧率。 */
    val fps: Float = 0f,
) {
    val isStreaming: Boolean get() = status == CameraStatus.STREAMING

    /** 当前故障是否出在解码环节（而不是网络或认证）。 */
    val isDecodeFailure: Boolean
        get() = error == CameraError.DECODE_FAILED || error == CameraError.UNSUPPORTED_CODEC

    /** 面向界面的故障说明，不含任何凭据。 */
    val errorText: String? get() = error?.let { errorDetail ?: it.message }
}

/** 解码后的一帧画面，仅在回调期间有效，不得跨线程持有。 */
class VideoFrame(
    /** YUV_420_888 图像。 */
    val image: Image,
    val width: Int,
    val height: Int,
    /** 解码输出时的墙上时间。 */
    val epochMs: Long,
    val elapsedRealtimeMs: Long,
)

/** 视频帧的唯一消费入口，在采集线程上同步调用，实现必须快速返回。 */
fun interface FrameSink {
    fun onFrame(frame: VideoFrame)
}

/** 负责摄像头连接、视频取流、断流检测和自动重连。同一时刻只维持一路连接。 */
interface CameraSource {
    val state: StateFlow<CameraState>

    /** 开始持续取流；重复调用会先停止之前的连接。 */
    fun start(config: CameraConfig, sink: FrameSink)

    /** 停止取流并释放连接与解码器。 */
    fun stop()

    /** 跳过退避等待，立即重新连接。 */
    fun reconnectNow()
}
