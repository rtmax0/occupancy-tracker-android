package cn.vvip.occupancytracker.inference

import android.graphics.Bitmap
import cn.vvip.occupancytracker.camera.VideoFrame
import java.nio.ByteBuffer

/** 原生帧转换（libocupancy_frames.so）：YUV_420_888 → 模型输入 / 预览位图。 */
object FrameConverter {
    /** 原生库是否加载成功；失败时预览与推理都不可用，由状态模型如实反映。 */
    val available: Boolean = try {
        System.loadLibrary("occupancy_frames")
        true
    } catch (e: UnsatisfiedLinkError) {
        false
    }

    /** 把一帧按 [letterbox] 写入 [dst]（直接缓冲，dstWidth×dstHeight×3，RGB888）。 */
    fun toRgbLetterbox(frame: VideoFrame, letterbox: Letterbox, dst: ByteBuffer): Boolean {
        if (!available) return false
        val image = frame.image
        val planes = image.planes
        val crop = image.cropRect
        return nativeToRgbLetterbox(
            planes[0].buffer, planes[1].buffer, planes[2].buffer,
            planes[0].rowStride, planes[1].rowStride, planes[1].pixelStride,
            crop.left, crop.top, crop.width(), crop.height(),
            dst, letterbox.dstWidth, letterbox.dstHeight, letterbox.scaledWidth, letterbox.scaledHeight, letterbox.padX, letterbox.padY,
        )
    }

    /** 把一帧缩放写入 ARGB_8888 位图。 */
    fun toBitmap(frame: VideoFrame, bitmap: Bitmap): Boolean {
        if (!available) return false
        val image = frame.image
        val planes = image.planes
        val crop = image.cropRect
        return nativeToBitmap(
            planes[0].buffer, planes[1].buffer, planes[2].buffer,
            planes[0].rowStride, planes[1].rowStride, planes[1].pixelStride,
            crop.left, crop.top, crop.width(), crop.height(), bitmap,
        )
    }

    private external fun nativeToRgbLetterbox(
        y: ByteBuffer, u: ByteBuffer, v: ByteBuffer, yRowStride: Int, uvRowStride: Int, uvPixelStride: Int,
        cropLeft: Int, cropTop: Int, width: Int, height: Int,
        dst: ByteBuffer, dstWidth: Int, dstHeight: Int, scaledW: Int, scaledH: Int, padX: Int, padY: Int,
    ): Boolean

    private external fun nativeToBitmap(
        y: ByteBuffer, u: ByteBuffer, v: ByteBuffer, yRowStride: Int, uvRowStride: Int, uvPixelStride: Int,
        cropLeft: Int, cropTop: Int, width: Int, height: Int, bitmap: Bitmap,
    ): Boolean
}
