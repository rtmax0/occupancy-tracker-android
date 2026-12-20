package cn.vvip.occupancytracker.inference

/**
 * 等比缩放 + 居中填充（letterbox）的几何参数。
 * 原生帧转换与检测框坐标还原必须使用同一组参数。
 */
data class Letterbox(
    val srcWidth: Int,
    val srcHeight: Int,
    val dstWidth: Int,
    val dstHeight: Int,
) {
    /** 正方形模型输入。 */
    constructor(srcWidth: Int, srcHeight: Int, dstSize: Int) : this(srcWidth, srcHeight, dstSize, dstSize)

    val scale: Float = minOf(dstWidth.toFloat() / srcWidth, dstHeight.toFloat() / srcHeight)
    val scaledWidth: Int = (srcWidth * scale).toInt().coerceIn(1, dstWidth)
    val scaledHeight: Int = (srcHeight * scale).toInt().coerceIn(1, dstHeight)
    val padX: Int = (dstWidth - scaledWidth) / 2
    val padY: Int = (dstHeight - scaledHeight) / 2

    /** 模型输入坐标 → 原始画面归一化坐标（0..1）。 */
    fun toSourceNormalizedX(x: Float): Float = ((x - padX) / scaledWidth).coerceIn(0f, 1f)
    fun toSourceNormalizedY(y: Float): Float = ((y - padY) / scaledHeight).coerceIn(0f, 1f)
}

/** 视频在显示区域内保持宽高比居中显示（黑边）时的目标矩形。 */
data class FitRect(val left: Float, val top: Float, val width: Float, val height: Float) {
    companion object {
        fun fit(srcWidth: Int, srcHeight: Int, containerWidth: Float, containerHeight: Float): FitRect {
            if (srcWidth <= 0 || srcHeight <= 0 || containerWidth <= 0f || containerHeight <= 0f) {
                return FitRect(0f, 0f, 0f, 0f)
            }
            val scale = minOf(containerWidth / srcWidth, containerHeight / srcHeight)
            val w = srcWidth * scale
            val h = srcHeight * scale
            return FitRect((containerWidth - w) / 2f, (containerHeight - h) / 2f, w, h)
        }
    }
}
