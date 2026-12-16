package cn.vvip.occupancytracker.inference

import ai.onnxruntime.OnnxTensor

/** ONNX Runtime 输出张量（[1,C,H,W] float）→ [OutputTensor]。 */
object OnnxOutputs {
    fun toTensor(tensor: OnnxTensor): OutputTensor {
        val shape = tensor.info.shape
        require(shape.size == 4) { "模型输出维度应为 4，实际为 ${shape.size}" }
        val buffer = tensor.floatBuffer
        val data = FloatArray(buffer.remaining())
        buffer.get(data)
        return OutputTensor(shape[1].toInt(), shape[2].toInt(), shape[3].toInt(), data)
    }
}
