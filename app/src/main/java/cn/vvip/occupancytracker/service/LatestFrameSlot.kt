package cn.vvip.occupancytracker.service

import cn.vvip.occupancytracker.camera.VideoFrame
import cn.vvip.occupancytracker.inference.FrameConverter
import cn.vvip.occupancytracker.inference.Letterbox
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** 已转换为模型输入的一帧。 */
class InferenceFrame(width: Int, height: Int) {
    val rgb: ByteBuffer = ByteBuffer.allocateDirect(width * height * 3).order(ByteOrder.nativeOrder())
    var letterbox: Letterbox = Letterbox(width, height, width, height)
    var frameEpochMs: Long = 0
    var frameElapsedMs: Long = 0
}

/**
 * 容量为 1 的“最新帧”队列：推理跟不上采样速度时，新帧直接覆盖尚未处理的旧帧，
 * 不会积压。全程只使用两块预分配的缓冲（一块推理中、一块待处理）。
 */
class LatestFrameSlot(private val inputWidth: Int, private val inputHeight: Int) {
    @Suppress("PLATFORM_CLASS_MAPPED_TO_KOTLIN")
    private val lock = Object()
    private val buffers = arrayOf(InferenceFrame(inputWidth, inputHeight), InferenceFrame(inputWidth, inputHeight))
    private var pending: InferenceFrame? = null
    private var inUse: InferenceFrame? = null

    /** 采集线程调用：转换并放入最新帧（覆盖未处理的旧帧）。 */
    fun offer(frame: VideoFrame): Boolean = synchronized(lock) {
        val target = pending ?: buffers.first { it !== inUse }
        val letterbox = Letterbox(frame.width, frame.height, inputWidth, inputHeight)
        if (!FrameConverter.toRgbLetterbox(frame, letterbox, target.rgb)) return false
        target.letterbox = letterbox
        target.frameEpochMs = frame.epochMs
        target.frameElapsedMs = frame.elapsedRealtimeMs
        pending = target
        lock.notifyAll()
        true
    }

    /** 推理线程调用：取出最新帧，最多等待 [timeoutMs]；取出的缓冲在下次调用前有效。 */
    fun take(timeoutMs: Long): InferenceFrame? = synchronized(lock) {
        if (pending == null) lock.wait(timeoutMs)
        val frame = pending ?: return null
        pending = null
        inUse = frame
        frame
    }

    /** 丢弃尚未处理的帧（断流、切换摄像头时调用）。 */
    fun clear() = synchronized(lock) {
        pending = null
    }
}
