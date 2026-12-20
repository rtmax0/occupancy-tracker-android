package cn.vvip.occupancytracker.inference

import cn.vvip.occupancytracker.domain.Detection
import cn.vvip.occupancytracker.domain.DetectorBackend
import java.io.Closeable
import java.nio.ByteBuffer

/**
 * 人体检测统一接口。实现不要求线程安全，由单一推理线程独占调用。
 */
interface PersonDetector : Closeable {
    val backend: DetectorBackend

    /** 模型输入宽高（像素）。 */
    val inputWidth: Int
    val inputHeight: Int

    /**
     * @param rgb 直接缓冲，inputWidth×inputHeight×3，RGB888，已按 [letterbox] 缩放填充。
     * @return 画面中的人体框，坐标为相对原始画面的归一化值。
     */
    fun detect(rgb: ByteBuffer, letterbox: Letterbox): List<Detection>
}

/** 推理失败（模型运行出错）。 */
class DetectorException(message: String, cause: Throwable? = null) : Exception(message, cause)
