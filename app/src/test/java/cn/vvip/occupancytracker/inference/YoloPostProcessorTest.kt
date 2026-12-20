package cn.vvip.occupancytracker.inference

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class YoloPostProcessorTest {
    private val processor = YoloPostProcessor(inputWidth = 640, inputHeight = 640, confidenceThreshold = 0.35f, nmsThreshold = 0.45f)

    /** 构造一个 20×20 分支（步长 32）：在指定网格放置一个各边距离为 [dist] 个步长的目标。 */
    private fun branch(cells: List<Triple<Int, Int, Float>>, dist: Int = 2, classIndex: Int = 0): List<OutputTensor> {
        val h = 20
        val w = 20
        val area = h * w
        val box = FloatArray(64 * area)
        val cls = FloatArray(80 * area)
        for ((gx, gy, score) in cells) {
            val i = gy * w + gx
            for (side in 0 until 4) box[(side * 16 + dist) * area + i] = 20f // softmax 后期望值≈dist
            cls[classIndex * area + i] = score
        }
        return listOf(OutputTensor(64, h, w, box), OutputTensor(80, h, w, cls), OutputTensor(1, h, w, FloatArray(area)))
    }

    @Test
    fun `没有超过阈值的目标时返回空列表`() {
        val result = processor.process(branch(listOf(Triple(5, 5, 0.2f))), Letterbox(640, 640, 640))
        assertTrue(result.isEmpty())
    }

    @Test
    fun `解码单个人体框并还原为归一化坐标`() {
        val result = processor.process(branch(listOf(Triple(10, 10, 0.9f))), Letterbox(640, 640, 640))
        assertEquals(1, result.size)
        val d = result[0]
        // 中心 (10.5, 10.5)×32=336，各边距离 2×32=64 → [272, 400] / 640
        assertEquals(272f / 640, d.left, 0.01f)
        assertEquals(400f / 640, d.right, 0.01f)
        assertEquals(272f / 640, d.top, 0.01f)
        assertEquals(400f / 640, d.bottom, 0.01f)
        assertEquals(0.9f, d.score, 1e-6f)
    }

    @Test
    fun `只统计person类别`() {
        val result = processor.process(branch(listOf(Triple(10, 10, 0.9f)), classIndex = 2), Letterbox(640, 640, 640))
        assertTrue(result.isEmpty())
    }

    @Test
    fun `NMS合并高度重叠的框并保留相互分离的目标`() {
        val result = processor.process(
            branch(listOf(Triple(5, 5, 0.9f), Triple(5, 6, 0.8f), Triple(15, 15, 0.7f)), dist = 3),
            Letterbox(640, 640, 640),
        )
        assertEquals(2, result.size)
        assertEquals(0.9f, result[0].score, 1e-6f)
        assertEquals(0.7f, result[1].score, 1e-6f)
    }

    @Test
    fun `宽屏画面的检测框扣除上下黑边后再归一化`() {
        // 1280×720 → 640×360，上下各填充 140 像素
        val letterbox = Letterbox(1280, 720, 640)
        assertEquals(140, letterbox.padY)
        assertEquals(0, letterbox.padX)
        val result = processor.process(branch(listOf(Triple(10, 10, 0.9f))), letterbox)
        val d = result.single()
        assertEquals(272f / 640, d.left, 0.01f)
        assertEquals((272f - 140) / 360, d.top, 0.01f)
        assertEquals((400f - 140) / 360, d.bottom, 0.01f)
    }

    @Test
    fun `显示区域内按原始宽高比居中并留黑边`() {
        val wide = FitRect.fit(640, 360, 1000f, 1000f)
        assertEquals(0f, wide.left, 0.01f)
        assertEquals(1000f, wide.width, 0.01f)
        assertEquals(562.5f, wide.height, 0.01f)
        assertEquals(218.75f, wide.top, 0.01f)

        val tall = FitRect.fit(360, 640, 1000f, 500f)
        assertEquals(500f, tall.height, 0.01f)
        assertEquals(281.25f, tall.width, 0.01f)
        assertEquals(359.375f, tall.left, 0.01f)
    }
}
