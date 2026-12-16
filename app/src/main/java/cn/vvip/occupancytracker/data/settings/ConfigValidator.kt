package cn.vvip.occupancytracker.data.settings

import cn.vvip.occupancytracker.camera.CameraException
import cn.vvip.occupancytracker.camera.rtsp.RtspTarget
import cn.vvip.occupancytracker.domain.CameraConfig
import cn.vvip.occupancytracker.domain.ServerConfig
import java.net.URI
import java.util.UUID

/** 配置校验结果：[errors] 为空表示通过。键为字段名，值为中文错误提示。 */
data class ValidationResult(val errors: Map<String, String>) {
    val isValid: Boolean get() = errors.isEmpty()
}

object ConfigValidator {
    const val FIELD_SERVER_URL = "serverUrl"
    const val FIELD_CONNECTION_ID = "connectionId"
    const val FIELD_CONNECTION_SECRET = "connectionSecret"
    const val FIELD_CAMERA_NAME = "name"
    const val FIELD_CAMERA_ADDRESS = "address"

    /** [allowCleartext] 仅在开发构建为 true；生产构建强制 HTTPS。 */
    fun validateServer(config: ServerConfig, allowCleartext: Boolean): ValidationResult {
        val errors = LinkedHashMap<String, String>()
        val url = config.serverUrl.trim()
        if (url.isEmpty()) {
            errors[FIELD_SERVER_URL] = "请填写服务器地址"
        } else {
            val uri = try { URI(url) } catch (e: Exception) { null }
            val scheme = uri?.scheme?.lowercase()
            when {
                uri == null || uri.host.isNullOrBlank() -> errors[FIELD_SERVER_URL] = "服务器地址格式不正确"
                scheme == "https" -> Unit
                scheme == "http" && allowCleartext -> Unit
                scheme == "http" -> errors[FIELD_SERVER_URL] = "生产环境必须使用 https:// 地址"
                else -> errors[FIELD_SERVER_URL] = "服务器地址必须以 https:// 开头"
            }
            if (uri?.userInfo != null) errors[FIELD_SERVER_URL] = "服务器地址中不能包含用户名或密码"
        }
        if (config.connectionId.isBlank()) errors[FIELD_CONNECTION_ID] = "请填写连接 ID"
        if (config.connectionSecret.isBlank()) errors[FIELD_CONNECTION_SECRET] = "请填写连接 Secret"
        return ValidationResult(errors)
    }

    fun validateCamera(config: CameraConfig): ValidationResult {
        val errors = LinkedHashMap<String, String>()
        if (config.name.isBlank()) errors[FIELD_CAMERA_NAME] = "请填写摄像头名称"
        try {
            RtspTarget.from(config)
        } catch (e: CameraException) {
            errors[FIELD_CAMERA_ADDRESS] = e.detail ?: e.error.message
        }
        return ValidationResult(errors)
    }

    /** 去掉首尾空白与末尾斜杠，保证同一服务器地址的归属键稳定。 */
    fun normalizeServerUrl(url: String): String = url.trim().trimEnd('/')

    /**
     * 决定新配置的 cameraId：取流目标（主机、端口、路径）与旧配置一致时沿用，否则生成新的，
     * 避免更换摄像头后历史统计归属到新摄像头。
     */
    fun resolveCameraId(previous: CameraConfig?, next: CameraConfig, newId: () -> String = { UUID.randomUUID().toString() }): String {
        if (previous == null) return newId()
        val same = try {
            RtspTarget.from(previous).requestUrl == RtspTarget.from(next).requestUrl
        } catch (e: CameraException) {
            false
        }
        return if (same) previous.cameraId else newId()
    }
}
