package cn.vvip.occupancytracker.inference

import cn.vvip.occupancytracker.domain.Detection
import kotlin.math.exp

/** 模型的一个输出张量（NCHW，batch=1）。 */
class OutputTensor(val channels: Int, val height: Int, val width: Int, val data: FloatArray) {
    init {
        require(data.size >= channels * height * width) { "张量数据长度不足" }
    }
}

/**
 * YOLOv8 后处理（rknn_model_zoo 导出格式），ONNX CPU 与 RKNN NPU 共用。
 *
 * 模型有 3 个检测分支（步长 8/16/32），每个分支输出：
 * - 边框分布 [64,H,W]（DFL，4 条边 × 16 个 bin）
 * - 类别得分 [80,H,W]（已过 sigmoid）
 * - 得分和 [1,H,W]（本实现不使用）
 * 只保留 person 类别（下标 0）。
 */
class YoloPostProcessor(
    private val inputWidth: Int,
    private val inputHeight: Int,
    private val confidenceThreshold: Float,
    private val nmsThreshold: Float,
    private val personClassIndex: Int = 0,
) {
    /** 模型输入坐标系下的候选框。 */
    data class Box(val x1: Float, val y1: Float, val x2: Float, val y2: Float, val score: Float)

    /** [outputs] 可以是任意顺序，按通道数与网格尺寸自动配对。 */
    fun process(outputs: List<OutputTensor>, letterbox: Letterbox): List<Detection> {
        val boxes = ArrayList<Box>()
        val boxTensors = outputs.filter { it.channels == 4 * DFL_BINS }
        for (boxTensor in boxTensors) {
            val cls = outputs.firstOrNull {
                it.channels > 1 && it.channels != 4 * DFL_BINS && it.height == boxTensor.height && it.width == boxTensor.width
            } ?: continue
            decodeBranch(boxTensor, cls, boxes)
        }
        return nms(boxes).map {
            Detection(
                left = letterbox.toSourceNormalizedX(it.x1),
                top = letterbox.toSourceNormalizedY(it.y1),
                right = letterbox.toSourceNormalizedX(it.x2),
                bottom = letterbox.toSourceNormalizedY(it.y2),
                score = it.score,
            )
        }.filter { it.right > it.left && it.bottom > it.top }
    }

    private fun decodeBranch(box: OutputTensor, cls: OutputTensor, out: MutableList<Box>) {
        val h = box.height
        val w = box.width
        val area = h * w
        val strideX = inputWidth.toFloat() / w
        val strideY = inputHeight.toFloat() / h
        val clsOffset = personClassIndex * area
        val dist = FloatArray(4)
        for (i in 0 until area) {
            val score = cls.data[clsOffset + i]
            if (score < confidenceThreshold) continue
            for (side in 0 until 4) {
                // 对 16 个 bin 做 softmax 后求期望
                var maxV = Float.NEGATIVE_INFINITY
                for (b in 0 until DFL_BINS) {
                    val v = box.data[(side * DFL_BINS + b) * area + i]
                    if (v > maxV) maxV = v
                }
                var sum = 0f
                var acc = 0f
                for (b in 0 until DFL_BINS) {
                    val e = exp(box.data[(side * DFL_BINS + b) * area + i] - maxV)
                    sum += e
                    acc += e * b
                }
                dist[side] = acc / sum
            }
            val cx = (i % w) + 0.5f
            val cy = (i / w) + 0.5f
            out.add(
                Box(
                    x1 = (cx - dist[0]) * strideX,
                    y1 = (cy - dist[1]) * strideY,
                    x2 = (cx + dist[2]) * strideX,
                    y2 = (cy + dist[3]) * strideY,
                    score = score,
                ),
            )
        }
    }

    internal fun nms(boxes: List<Box>): List<Box> {
        val sorted = boxes.sortedByDescending { it.score }
        val kept = ArrayList<Box>()
        for (candidate in sorted) {
            if (kept.none { iou(it, candidate) > nmsThreshold }) kept.add(candidate)
        }
        return kept
    }

    private fun iou(a: Box, b: Box): Float {
        val iw = (minOf(a.x2, b.x2) - maxOf(a.x1, b.x1)).coerceAtLeast(0f)
        val ih = (minOf(a.y2, b.y2) - maxOf(a.y1, b.y1)).coerceAtLeast(0f)
        val inter = iw * ih
        val union = (a.x2 - a.x1) * (a.y2 - a.y1) + (b.x2 - b.x1) * (b.y2 - b.y1) - inter
        return if (union <= 0f) 0f else inter / union
    }

    companion object {
        const val DFL_BINS = 16
    }
}
