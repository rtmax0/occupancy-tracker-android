package cn.vvip.occupancytracker.inference

import cn.vvip.occupancytracker.domain.Detection
import cn.vvip.occupancytracker.domain.DetectorBackend
import java.nio.ByteBuffer

/**
 * 模拟检测器：仅用于自动化测试与显式开启的开发构建（-Poccupancy.allowFakeDetector=true）。
 * 其后端被标记为 synthetic，产生的统计数据会被标记并永不上报，界面也会明确显示为“模拟检测”。
 */
class FakePersonDetector(
    inputSize: Int = 640,
    private val counts: () -> Int = defaultPattern(),
) : PersonDetector {
    override val backend = DetectorBackend.FAKE
    override val inputWidth = inputSize
    override val inputHeight = inputSize

    override fun detect(rgb: ByteBuffer, letterbox: Letterbox): List<Detection> {
        val count = counts().coerceIn(0, 8)
        return List(count) { i ->
            val left = 0.05f + i * 0.11f
            Detection(left, 0.3f, left + 0.09f, 0.85f, 0.99f)
        }
    }

    override fun close() = Unit

    companion object {
        /** 固定的周期性人数序列（非随机），每 20 次调用变化一次。 */
        fun defaultPattern(): () -> Int {
            val sequence = intArrayOf(2, 3, 3, 1, 0, 4)
            var calls = 0
            return { sequence[(calls++ / 20) % sequence.size] }
        }
    }
}
