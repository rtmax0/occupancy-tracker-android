package cn.vvip.occupancytracker.camera

/** 摄像头连接/取流/解码错误分类，[message] 为面向安装人员的中文说明。 */
enum class CameraError(val message: String) {
    INVALID_ADDRESS("摄像头地址无效"),
    UNREACHABLE("摄像头不可访问，请检查网络与 IP 地址"),
    AUTH_FAILED("用户名或密码错误"),
    STREAM_NOT_FOUND("视频流地址错误"),
    TIMEOUT("摄像头响应超时"),
    UNSUPPORTED_CODEC("视频编码不支持（仅支持 H.264 / H.265）"),
    DECODE_FAILED("视频解码失败"),
    STREAM_LOST("视频流中断"),
    PROTOCOL("摄像头返回了无法识别的响应"),
}

/** 携带错误分类的异常；[detail] 不得包含密码或带凭据的 URL。 */
class CameraException(val error: CameraError, val detail: String? = null, cause: Throwable? = null) :
    Exception(detail ?: error.message, cause)
