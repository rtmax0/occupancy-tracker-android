package cn.vvip.occupancytracker.inference

import cn.vvip.occupancytracker.domain.Detection
import cn.vvip.occupancytracker.domain.DetectorBackend
import cn.vvip.occupancytracker.domain.TrackingTuning
import java.nio.ByteBuffer

/** RKNN Runtime 的 JNI 入口（liboccupancy_rknn.so，依赖厂商库 librknnrt.so）。 */
object RknnNative {
    /** 原生库加载结果；为 null 表示加载成功，否则为失败原因。 */
    val loadError: String? = try {
        System.loadLibrary("occupancy_rknn")
        null
    } catch (e: UnsatisfiedLinkError) {
        "RKNN 原生库加载失败"
    }

    /** 当前构建是否包含真实的 RKNN 支持（否则为桩实现）。 */
    val supported: Boolean get() = loadError == null && nativeIsSupported()

    external fun nativeIsSupported(): Boolean
    external fun nativeInit(model: ByteArray): Long
    external fun nativeDescribe(handle: Long): IntArray?
    external fun nativeRun(handle: Long, rgb: ByteBuffer, rgbBytes: Int, outputs: Array<FloatArray>): Int
    external fun nativeRelease(handle: Long)
}

/**
 * RK3568 NPU 推理：通过 RKNN Runtime 运行 INT8 量化的 YOLOv8n，输出以 float 取回后
 * 与 CPU 路径共用同一套后处理。需在 RK3568 实机验证，见 docs/rknn-integration.md。
 */
class RknnPersonDetector(modelBytes: ByteArray, tuning: TrackingTuning) : PersonDetector {
    override val backend = DetectorBackend.RKNN_NPU
    override val inputWidth: Int
    override val inputHeight: Int

    private var handle: Long
    private val outputMeta: List<OutputMeta>
    private val outputArrays: Array<FloatArray>
    private val postProcessor: YoloPostProcessor

    private class OutputMeta(val nhwc: Boolean, val dims: IntArray)

    init {
        if (!RknnNative.supported) throw DetectorException(RknnNative.loadError ?: "当前构建未集成 RKNN runtime")
        // 句柄是原生指针：arm64 上堆指针带标记位，转成 Long 可能为负数，失败只能按错误码区间判断。
        val initResult = RknnNative.nativeInit(modelBytes)
        if (initResult in INIT_ERROR_CODES) {
            handle = 0
            throw DetectorException("RKNN 模型初始化失败（错误码 $initResult），请确认设备 NPU 驱动与模型的目标平台")
        }
        handle = initResult
        try {
            val info = RknnNative.nativeDescribe(handle) ?: throw DetectorException("无法查询 RKNN 模型输入输出")
            val inputNhwc = info[0] == FMT_NHWC
            // 输入维度：NHWC 为 [1,H,W,C]，NCHW 为 [1,C,H,W]
            inputHeight = if (inputNhwc) info[2] else info[3]
            inputWidth = if (inputNhwc) info[3] else info[4]
            val count = info[5]
            val metas = ArrayList<OutputMeta>(count)
            val arrays = ArrayList<FloatArray>(count)
            var offset = 6
            repeat(count) {
                metas.add(OutputMeta(info[offset] == FMT_NHWC, info.copyOfRange(offset + 2, offset + 6)))
                arrays.add(FloatArray(info[offset + 1]))
                offset += 6
            }
            outputMeta = metas
            outputArrays = arrays.toTypedArray()
            postProcessor = YoloPostProcessor(inputWidth, inputHeight, tuning.confidenceThreshold, tuning.nmsThreshold)
        } catch (e: Exception) {
            close()
            throw if (e is DetectorException) e else DetectorException("RKNN 模型输入输出不符合预期", e)
        }
    }

    override fun detect(rgb: ByteBuffer, letterbox: Letterbox): List<Detection> {
        val code = RknnNative.nativeRun(handle, rgb, inputWidth * inputHeight * 3, outputArrays)
        if (code != 0) throw DetectorException("RKNN 推理失败（错误码 $code）")
        val tensors = outputMeta.mapIndexed { i, meta ->
            val d = meta.dims
            if (meta.nhwc) {
                OutputTensor(d[3], d[1], d[2], nhwcToNchw(outputArrays[i], d[1], d[2], d[3]))
            } else {
                OutputTensor(d[1], d[2], d[3], outputArrays[i])
            }
        }
        return postProcessor.process(tensors, letterbox)
    }

    override fun close() {
        if (handle != 0L) {
            RknnNative.nativeRelease(handle)
            handle = 0
        }
    }

    companion object {
        /** 模型文件名：可放在 APK assets/models/ 下，或推送到应用外部文件目录的 models/ 下。 */
        const val MODEL_FILE = "yolov8n_rk3568.rknn"
        const val MODEL_ASSET = "models/$MODEL_FILE"
        private const val FMT_NHWC = 1
        /** nativeInit 的失败返回值：RKNN 错误码（小的负数）、-1000（未集成）或 0。 */
        private val INIT_ERROR_CODES = -1000L..0L

        fun nhwcToNchw(src: FloatArray, h: Int, w: Int, c: Int): FloatArray {
            val out = FloatArray(h * w * c)
            val area = h * w
            for (i in 0 until area) {
                for (ch in 0 until c) out[ch * area + i] = src[i * c + ch]
            }
            return out
        }
    }
}
