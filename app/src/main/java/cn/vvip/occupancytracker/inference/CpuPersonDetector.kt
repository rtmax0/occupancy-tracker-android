package cn.vvip.occupancytracker.inference

import cn.vvip.occupancytracker.diagnostics.quietly
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import cn.vvip.occupancytracker.domain.Detection
import cn.vvip.occupancytracker.domain.DetectorBackend
import cn.vvip.occupancytracker.domain.TrackingTuning
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

/**
 * CPU 推理：ONNX Runtime 运行 YOLOv8n（FP32）。用于开发环境与没有可用 NPU 时的兼容性回退，
 * 在 RK3568 的 A55 上达不到 5 次/秒的目标，仅保证结果真实可用。
 */
class CpuPersonDetector(
    modelBytes: ByteArray,
    tuning: TrackingTuning,
    threads: Int = Runtime.getRuntime().availableProcessors().coerceIn(1, 3),
) : PersonDetector {
    override val backend = DetectorBackend.ONNX_CPU
    override val inputWidth = INPUT_SIZE
    override val inputHeight = INPUT_SIZE

    private val env = OrtEnvironment.getEnvironment()
    private val session: OrtSession
    private val inputName: String
    private val area = INPUT_SIZE * INPUT_SIZE
    private val rgbBytes = ByteArray(area * 3)
    private val chw = FloatArray(area * 3)
    private val inputBuffer: FloatBuffer =
        ByteBuffer.allocateDirect(area * 3 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
    private val shape = longArrayOf(1, 3, INPUT_SIZE.toLong(), INPUT_SIZE.toLong())
    private val postProcessor = YoloPostProcessor(INPUT_SIZE, INPUT_SIZE, tuning.confidenceThreshold, tuning.nmsThreshold)

    init {
        val options = OrtSession.SessionOptions()
        options.setIntraOpNumThreads(threads)
        options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
        session = env.createSession(modelBytes, options)
        inputName = session.inputNames.first()
    }

    override fun detect(rgb: ByteBuffer, letterbox: Letterbox): List<Detection> {
        rgb.position(0)
        rgb.get(rgbBytes)
        // RGB888 NHWC → float NCHW，归一化到 0..1
        var src = 0
        for (i in 0 until area) {
            chw[i] = (rgbBytes[src].toInt() and 0xFF) * SCALE
            chw[area + i] = (rgbBytes[src + 1].toInt() and 0xFF) * SCALE
            chw[2 * area + i] = (rgbBytes[src + 2].toInt() and 0xFF) * SCALE
            src += 3
        }
        inputBuffer.clear()
        inputBuffer.put(chw)
        inputBuffer.flip()
        try {
            OnnxTensor.createTensor(env, inputBuffer, shape).use { tensor ->
                session.run(mapOf(inputName to tensor)).use { result ->
                    val outputs = (0 until result.size()).map { OnnxOutputs.toTensor(result.get(it) as OnnxTensor) }
                    return postProcessor.process(outputs, letterbox)
                }
            }
        } catch (e: Exception) {
            throw DetectorException("ONNX Runtime 推理失败", e)
        }
    }

    override fun close() {
        quietly { session.close() }
    }

    companion object {
        const val INPUT_SIZE = 640
        const val MODEL_ASSET = "models/yolov8n.onnx"
        private const val SCALE = 1f / 255f
    }
}
