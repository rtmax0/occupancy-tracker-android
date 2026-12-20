package cn.vvip.occupancytracker.inference

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import cn.vvip.occupancytracker.domain.TrackingTuning
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.FloatBuffer
import javax.imageio.ImageIO

/**
 * 用真实的 YOLOv8n ONNX 模型与示例图片验证后处理（非模拟数据）。
 * 模型与图片由 scripts/fetch-models.sh 下载；缺失时跳过。
 */
class OnnxModelSampleTest {
    private val model = File("src/main/assets/models/yolov8n.onnx")
    private val sample = File("src/test/resources/samples/bus.jpg")

    @Test
    fun `真实模型在示例图片上的检测人数与官方参考结果一致`() {
        assumeTrue("缺少模型或示例图片，请先运行 scripts/fetch-models.sh", model.exists() && sample.exists())
        val image = ImageIO.read(sample)
        val size = 640
        val letterbox = Letterbox(image.width, image.height, size)
        val input = FloatArray(3 * size * size) { 114f / 255f }
        for (y in 0 until letterbox.scaledHeight) {
            val sy = (y / letterbox.scale).toInt().coerceAtMost(image.height - 1)
            for (x in 0 until letterbox.scaledWidth) {
                val sx = (x / letterbox.scale).toInt().coerceAtMost(image.width - 1)
                val rgb = image.getRGB(sx, sy)
                val index = (y + letterbox.padY) * size + (x + letterbox.padX)
                input[index] = ((rgb shr 16) and 0xFF) / 255f
                input[size * size + index] = ((rgb shr 8) and 0xFF) / 255f
                input[2 * size * size + index] = (rgb and 0xFF) / 255f
            }
        }

        val env = OrtEnvironment.getEnvironment()
        val detections = env.createSession(model.absolutePath).use { session ->
            OnnxTensor.createTensor(env, FloatBuffer.wrap(input), longArrayOf(1, 3, size.toLong(), size.toLong())).use { tensor ->
                session.run(mapOf(session.inputNames.first() to tensor)).use { result ->
                    val outputs = (0 until result.size()).map { i -> OnnxOutputs.toTensor(result.get(i) as OnnxTensor) }
                    val tuning = TrackingTuning.DEFAULT
                    // 0.25 为 rknn_model_zoo 参考结果使用的阈值：4 人（含画面左缘得分约 0.31 的半身）。
                    val reference = YoloPostProcessor(size, size, 0.25f, tuning.nmsThreshold).process(outputs, letterbox)
                    assertEquals("阈值 0.25 时应与官方参考结果一致（4 人）：$reference", 4, reference.size)
                    YoloPostProcessor(size, size, tuning.confidenceThreshold, tuning.nmsThreshold).process(outputs, letterbox)
                }
            }
        }

        assertEquals("默认阈值下应检测到 3 个清晰可见的人：$detections", 3, detections.size)
        detections.forEach {
            assertTrue(it.left in 0f..1f && it.right in 0f..1f && it.top in 0f..1f && it.bottom in 0f..1f)
            assertTrue("人体框应为竖长形状", (it.bottom - it.top) * image.height > (it.right - it.left) * image.width)
        }
    }
}
