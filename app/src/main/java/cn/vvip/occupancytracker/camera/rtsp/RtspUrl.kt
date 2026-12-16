package cn.vvip.occupancytracker.camera.rtsp

import cn.vvip.occupancytracker.camera.CameraError
import cn.vvip.occupancytracker.camera.CameraException
import cn.vvip.occupancytracker.domain.CameraConfig
import cn.vvip.occupancytracker.domain.StreamType
import java.net.URI

/**
 * 解析后的 RTSP 取流目标。[requestUrl] 不含任何凭据，可安全用于日志和界面；
 * 凭据只通过 Authorization 头发送。
 */
data class RtspTarget(
    val host: String,
    val port: Int,
    val requestUrl: String,
    val username: String,
    val password: String,
) {
    companion object {
        private const val DEFAULT_PORT = 554
        private val HOST_REGEX = Regex("^[A-Za-z0-9]([A-Za-z0-9.-]*[A-Za-z0-9])?$")

        /** 由摄像头配置得到取流目标；地址非法时抛出 INVALID_ADDRESS。 */
        fun from(config: CameraConfig): RtspTarget {
            if (config.fullUrlOverride.isNotBlank()) {
                return parseFullUrl(config.fullUrlOverride.trim(), config.username, config.password)
            }
            val host = config.host.trim()
            if (!isValidHost(host)) throw CameraException(CameraError.INVALID_ADDRESS, "IP 地址或主机名格式不正确")
            if (config.port !in 1..65535) throw CameraException(CameraError.INVALID_ADDRESS, "RTSP 端口必须在 1-65535 之间")
            val rawPath = when (config.streamType) {
                StreamType.CUSTOM -> config.customPath.trim()
                else -> config.streamType.defaultPath.orEmpty()
            }
            if (rawPath.isBlank()) throw CameraException(CameraError.INVALID_ADDRESS, "自定义码流需要填写 RTSP 路径")
            val path = if (rawPath.startsWith("/")) rawPath else "/$rawPath"
            if (path.any { it.isWhitespace() }) throw CameraException(CameraError.INVALID_ADDRESS, "RTSP 路径不能包含空白字符")
            return RtspTarget(host, config.port, "rtsp://$host:${config.port}$path", config.username, config.password)
        }

        fun isValidHost(host: String): Boolean {
            if (host.isEmpty() || host.length > 253 || !HOST_REGEX.matches(host)) return false
            val parts = host.split('.')
            // 纯数字点分形式按 IPv4 校验
            if (parts.all { p -> p.isNotEmpty() && p.all(Char::isDigit) }) {
                return parts.size == 4 && parts.all { it.length <= 3 && it.toInt() in 0..255 }
            }
            return parts.all { it.isNotEmpty() }
        }

        private fun parseFullUrl(url: String, fallbackUser: String, fallbackPassword: String): RtspTarget {
            val uri = try {
                URI(url)
            } catch (e: Exception) {
                throw CameraException(CameraError.INVALID_ADDRESS, "完整 RTSP 地址格式不正确")
            }
            if (!uri.scheme.equals("rtsp", ignoreCase = true)) {
                throw CameraException(CameraError.INVALID_ADDRESS, "完整地址必须以 rtsp:// 开头")
            }
            val host = uri.host
            if (host.isNullOrBlank() || !isValidHost(host)) {
                throw CameraException(CameraError.INVALID_ADDRESS, "完整 RTSP 地址缺少有效主机")
            }
            val port = if (uri.port == -1) DEFAULT_PORT else uri.port
            var user = fallbackUser
            var password = fallbackPassword
            uri.userInfo?.let { info ->
                user = info.substringBefore(':')
                password = info.substringAfter(':', "")
            }
            val path = uri.rawPath.orEmpty().ifEmpty { "/" }
            val query = uri.rawQuery?.let { "?$it" }.orEmpty()
            return RtspTarget(host, port, "rtsp://$host:$port$path$query", user, password)
        }
    }
}

// 去除文本中 URL 的凭据部分（“协议://用户:密码@主机”中的“用户:密码”替换为星号），用于日志与界面。
fun redactCredentials(text: String): String =
    text.replace(Regex("(?i)(rtsp|http|https)://[^/@\\s]+@"), "$1://***@")
