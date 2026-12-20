package cn.vvip.occupancytracker.inference

import cn.vvip.occupancytracker.diagnostics.quietly
import android.content.Context
import android.os.Build
import cn.vvip.occupancytracker.BuildConfig
import cn.vvip.occupancytracker.diagnostics.AppLog
import cn.vvip.occupancytracker.domain.TrackingTuning
import java.io.File
import java.io.IOException

/** 检测器加载结果。 */
class DetectorLoadResult(
    /** 可用的检测器；全部后端都不可用时为 null。 */
    val detector: PersonDetector?,
    /** 没有任何可用后端时的原因说明。 */
    val failureMessage: String?,
    /** NPU 未启用的原因（当前使用 NPU 时为 null），用于诊断页面如实展示。 */
    val npuNote: String?,
)

/**
 * 按优先级选择推理后端：RKNN NPU → ONNX Runtime CPU。
 * 模拟检测器只在构建参数显式开启时使用，且绝不作为真实后端失败后的静默回退。
 */
object DetectorFactory {

    fun create(context: Context, tuning: TrackingTuning): DetectorLoadResult {
        if (BuildConfig.ALLOW_FAKE_DETECTOR) {
            AppLog.i("当前构建显式启用了模拟检测器，统计数据不会上报")
            return DetectorLoadResult(FakePersonDetector(), null, "当前为模拟检测构建")
        }

        val npuNote = when (val rknn = tryRknn(context, tuning)) {
            is Attempt.Ready -> return DetectorLoadResult(rknn.detector, null, null)
            is Attempt.Failed -> rknn.reason
        }
        return when (val cpu = tryCpu(context, tuning)) {
            is Attempt.Ready -> DetectorLoadResult(cpu.detector, null, npuNote)
            is Attempt.Failed -> DetectorLoadResult(null, "NPU：$npuNote；CPU：${cpu.reason}", npuNote)
        }
    }

    private sealed interface Attempt {
        class Ready(val detector: PersonDetector) : Attempt
        class Failed(val reason: String) : Attempt
    }

    private fun tryRknn(context: Context, tuning: TrackingTuning): Attempt {
        if (!RknnNative.supported) return Attempt.Failed(RknnNative.loadError ?: "当前构建或 CPU 架构未集成 RKNN runtime")
        val model = readModel(context, RknnPersonDetector.MODEL_FILE, RknnPersonDetector.MODEL_ASSET)
            ?: return Attempt.Failed("缺少模型文件 ${RknnPersonDetector.MODEL_FILE}")
        return try {
            Attempt.Ready(RknnPersonDetector(model, tuning))
        } catch (e: Exception) {
            AppLog.w("RKNN 检测器不可用", e)
            Attempt.Failed(e.message ?: "RKNN 初始化失败")
        }
    }

    private fun tryCpu(context: Context, tuning: TrackingTuning): Attempt {
        val model = readModel(context, "yolov8n.onnx", CpuPersonDetector.MODEL_ASSET)
            ?: return Attempt.Failed("缺少模型文件 yolov8n.onnx（请运行 scripts/fetch-models.sh 后重新构建）")
        return try {
            // 现场 rk3568_r 盒子使用多线程 CPU 推理时出现过整机重启，单线程降低回退路径的负载。
            val detector = if (Build.DEVICE == "rk3568_r") {
                CpuPersonDetector(model, tuning, threads = 1)
            } else {
                CpuPersonDetector(model, tuning)
            }
            Attempt.Ready(detector)
        } catch (e: Throwable) {
            AppLog.w("CPU 检测器不可用", e)
            Attempt.Failed("ONNX Runtime 初始化失败")
        }
    }

    /** 优先读取应用外部文件目录 models/ 下的模型（便于实机替换模型而不必重新打包），其次读取 assets。 */
    private fun readModel(context: Context, fileName: String, assetPath: String): ByteArray? {
        val external = context.getExternalFilesDir(null)?.let { File(File(it, "models"), fileName) }
        if (external != null && external.isFile && external.length() > 0) {
            quietly { return external.readBytes() }
        }
        return try {
            context.assets.open(assetPath).use { it.readBytes() }
        } catch (e: IOException) {
            null
        }
    }
}
