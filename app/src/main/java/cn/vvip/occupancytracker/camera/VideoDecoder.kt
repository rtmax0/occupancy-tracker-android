package cn.vvip.occupancytracker.camera

import cn.vvip.occupancytracker.diagnostics.quietly
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.os.Build
import android.os.SystemClock
import cn.vvip.occupancytracker.camera.rtsp.AccessUnit
import cn.vvip.occupancytracker.camera.rtsp.RtpDepacketizer
import cn.vvip.occupancytracker.camera.rtsp.RtpTimeline
import cn.vvip.occupancytracker.camera.rtsp.VideoCodec
import java.io.Closeable
import java.nio.ByteBuffer

/** 负责视频解码并输出可供推理与预览使用的视频帧。 */
interface VideoDecoder : Closeable {
    /** 实际使用的解码器名称（用于诊断，判断是否为硬件解码）。 */
    val name: String

    /** 送入一个访问单元，并把已解码完成的帧同步交给 [onFrame]。解码器故障时抛出 DECODE_FAILED。 */
    fun decode(unit: AccessUnit, onFrame: (VideoFrame) -> Unit)
}

/**
 * 基于 MediaCodec 的解码器（优先使用系统硬件解码器），以 ByteBuffer 模式输出 YUV_420_888，
 * 使预览与推理共享同一份解码结果，且不依赖任何 Surface 或 Activity。
 */
class MediaCodecVideoDecoder(codec: VideoCodec, parameterSets: List<ByteArray>) : VideoDecoder {
    private val mediaCodec: MediaCodec
    private val bufferInfo = MediaCodec.BufferInfo()
    private val timeline = RtpTimeline()
    private var released = false

    override val name: String

    init {
        var decoder = try {
            MediaCodec.createDecoderByType(codec.mimeType)
        } catch (e: Exception) {
            throw CameraException(CameraError.UNSUPPORTED_CODEC, "本设备没有 ${codec.label} 解码器", e)
        }
        try {
            // 宽高仅为初始提示，实际尺寸以码流中的参数集为准。
            val format = MediaFormat.createVideoFormat(codec.mimeType, 1920, 1080)
            format.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
            format.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, MAX_INPUT_BYTES)
            if (parameterSets.isNotEmpty()) {
                when (codec) {
                    VideoCodec.H264 -> parameterSets.take(2).forEachIndexed { i, nal -> format.setByteBuffer("csd-$i", annexB(listOf(nal))) }
                    VideoCodec.H265 -> format.setByteBuffer("csd-0", annexB(parameterSets))
                }
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                decoder.codecInfo.getCapabilitiesForType(codec.mimeType)
                    .isFeatureSupported(MediaCodecInfo.CodecCapabilities.FEATURE_LowLatency)
            ) {
                format.setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
                try {
                    decoder.configure(format, null, null, 0)
                } catch (_: Exception) {
                    // 部分厂商解码器声明支持低延迟，但在配置时仍会拒绝该选项。
                    quietly { decoder.release() }
                    format.removeKey(MediaFormat.KEY_LOW_LATENCY)
                    decoder = MediaCodec.createDecoderByType(codec.mimeType)
                    decoder.configure(format, null, null, 0)
                }
            } else {
                decoder.configure(format, null, null, 0)
            }
            decoder.start()
            mediaCodec = decoder
            name = mediaCodec.name
        } catch (e: Exception) {
            quietly { decoder.release() }
            throw CameraException(CameraError.DECODE_FAILED, "视频解码器初始化失败", e)
        }
    }

    override fun decode(unit: AccessUnit, onFrame: (VideoFrame) -> Unit) {
        try {
            val presentationTimeUs = timeline.presentationTimeUs(unit.rtpTimestamp)
            val deadline = SystemClock.elapsedRealtime() + INPUT_WAIT_MS
            var queued = false
            while (!queued) {
                val index = mediaCodec.dequeueInputBuffer(10_000)
                if (index >= 0) {
                    val buffer = mediaCodec.getInputBuffer(index)
                        ?: throw CameraException(CameraError.DECODE_FAILED, "解码器输入缓冲不可用")
                    if (unit.data.size > buffer.capacity()) {
                        // 异常过大的帧：归还缓冲并丢弃该帧，等待下一个关键帧恢复。
                        mediaCodec.queueInputBuffer(index, 0, 0, 0, 0)
                        return
                    }
                    buffer.clear()
                    buffer.put(unit.data)
                    mediaCodec.queueInputBuffer(index, 0, unit.data.size, presentationTimeUs, 0)
                    queued = true
                }
                drain(onFrame)
                // 解码器长时间不接收输入：丢弃该帧而不是无限等待，避免画面延迟累积。
                if (!queued && SystemClock.elapsedRealtime() > deadline) return
            }
        } catch (e: CameraException) {
            throw e
        } catch (e: Exception) {
            throw CameraException(CameraError.DECODE_FAILED, null, e)
        }
    }

    private fun drain(onFrame: (VideoFrame) -> Unit) {
        while (true) {
            val index = mediaCodec.dequeueOutputBuffer(bufferInfo, 0)
            if (index < 0) {
                if (index == MediaCodec.INFO_TRY_AGAIN_LATER) return
                continue
            }
            try {
                if (bufferInfo.size > 0) {
                    mediaCodec.getOutputImage(index)?.let { image ->
                        val crop = image.cropRect
                        onFrame(VideoFrame(image, crop.width(), crop.height(), System.currentTimeMillis(), SystemClock.elapsedRealtime()))
                    }
                }
            } finally {
                mediaCodec.releaseOutputBuffer(index, false)
            }
        }
    }

    @Synchronized
    override fun close() {
        if (released) return
        released = true
        quietly { mediaCodec.stop() }
        quietly { mediaCodec.release() }
    }

    private fun annexB(nals: List<ByteArray>): ByteBuffer {
        val buffer = ByteBuffer.allocate(nals.sumOf { it.size + RtpDepacketizer.START_CODE.size })
        nals.forEach { buffer.put(RtpDepacketizer.START_CODE).put(it) }
        buffer.flip()
        return buffer
    }

    private companion object {
        const val MAX_INPUT_BYTES = 2 * 1024 * 1024
        const val INPUT_WAIT_MS = 500L
    }
}
