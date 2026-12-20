package cn.vvip.occupancytracker.data.settings

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import cn.vvip.occupancytracker.domain.AppSettings
import cn.vvip.occupancytracker.domain.CameraConfig
import cn.vvip.occupancytracker.domain.ServerConfig
import cn.vvip.occupancytracker.domain.StreamType
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

/** 保存配置失败（校验未通过）时抛出；此时已持久化的配置保持不变。 */
class InvalidConfigException(val result: ValidationResult) :
    Exception(result.errors.values.joinToString("；"))

/**
 * 全部配置的唯一持久化入口（DataStore）。
 * 摄像头密码、完整 RTSP URL（可能含凭据）与连接 Secret 经 [SecretCipher] 加密后保存。
 */
class SettingsRepository(
    private val dataStore: DataStore<Preferences>,
    private val cipher: SecretCipher,
    private val factoryServerUrl: String,
    private val allowCleartextUpstream: Boolean,
) {
    val settings: Flow<AppSettings> = dataStore.data.map(::toSettings).distinctUntilChanged()

    suspend fun current(): AppSettings = settings.first()

    /**
     * 校验并保存摄像头配置，返回实际保存的配置（含确定后的 cameraId）。
     * 校验失败抛出 [InvalidConfigException]，原配置不受影响。
     */
    suspend fun saveCamera(candidate: CameraConfig, sadpSerial: String? = null): CameraConfig {
        val trimmed = candidate.copy(
            name = candidate.name.trim(),
            host = candidate.host.trim(),
            username = candidate.username.trim(),
            customPath = candidate.customPath.trim(),
            fullUrlOverride = candidate.fullUrlOverride.trim(),
        )
        val validation = ConfigValidator.validateCamera(trimmed)
        if (!validation.isValid) throw InvalidConfigException(validation)
        val updated = dataStore.edit { p ->
            val previous = toSettings(p).camera
            val previousSerial = p[CAM_SADP_SERIAL]
            val replaced = previousSerial != null && sadpSerial != null && previousSerial != sadpSerial
            val saved = trimmed.copy(cameraId = ConfigValidator.resolveCameraId(previous.takeUnless { replaced }, trimmed))
            p[CAM_ID] = saved.cameraId
            p[CAM_NAME] = saved.name
            p[CAM_HOST] = saved.host
            p[CAM_PORT] = saved.port
            p[CAM_USER] = saved.username
            p[CAM_PASSWORD_ENC] = cipher.encrypt(saved.password)
            p[CAM_STREAM] = saved.streamType.name
            p[CAM_PATH] = saved.customPath
            p[CAM_FULL_URL_ENC] = cipher.encrypt(saved.fullUrlOverride)
            if (sadpSerial != null) {
                p[CAM_SADP_SERIAL] = sadpSerial
                p.remove(pendingCameraPasswordKey(sadpSerial))
            } else if (previous?.cameraId != saved.cameraId) {
                p.remove(CAM_SADP_SERIAL)
            }
        }
        return trimmed.copy(cameraId = checkNotNull(updated[CAM_ID]))
    }

    suspend fun pendingCameraPassword(serial: String): String? =
        dataStore.data.first()[pendingCameraPasswordKey(serial)]?.let(cipher::decrypt)

    suspend fun savedCameraForSadp(serial: String): CameraConfig? {
        val stored = dataStore.data.first()
        return if (stored[CAM_SADP_SERIAL] == serial) toSettings(stored).camera else null
    }

    /** 先持久化再激活；中途断电或试播失败后，仍可用同一个密码继续绑定。 */
    suspend fun prepareCameraPassword(serial: String, generate: () -> String): String {
        val key = pendingCameraPasswordKey(serial)
        val updated = dataStore.edit { p ->
            if (p[key] == null) p[key] = cipher.encrypt(generate())
        }
        return checkNotNull(updated[key]?.let(cipher::decrypt)) { "无法读取待绑定摄像头密码" }
    }

    private fun pendingCameraPasswordKey(serial: String) = stringPreferencesKey("pending_camera_password_$serial")

    /** 解除摄像头绑定。 */
    suspend fun clearCamera() {
        dataStore.edit { p ->
            listOf(CAM_ID, CAM_NAME, CAM_HOST, CAM_USER, CAM_PASSWORD_ENC, CAM_STREAM, CAM_PATH, CAM_FULL_URL_ENC, CAM_SADP_SERIAL)
                .forEach { p.remove(it) }
            p.remove(CAM_PORT)
        }
    }

    /** 校验并保存服务器配置；校验失败抛出 [InvalidConfigException]，原配置不受影响。 */
    suspend fun saveServer(candidate: ServerConfig): ServerConfig {
        val normalized = candidate.copy(
            serverUrl = ConfigValidator.normalizeServerUrl(candidate.serverUrl),
            connectionId = candidate.connectionId.trim(),
            connectionSecret = candidate.connectionSecret.trim(),
        )
        val validation = ConfigValidator.validateServer(normalized, allowCleartextUpstream)
        if (!validation.isValid) throw InvalidConfigException(validation)
        dataStore.edit { p ->
            p[SRV_URL] = normalized.serverUrl
            p[SRV_CONNECTION_ID] = normalized.connectionId
            p[SRV_SECRET_ENC] = cipher.encrypt(normalized.connectionSecret)
        }
        return normalized
    }

    suspend fun setRunIntent(run: Boolean) {
        dataStore.edit { it[RUN_INTENT] = run }
    }

    private fun toSettings(p: Preferences): AppSettings {
        val camera = p[CAM_ID]?.let { id ->
            CameraConfig(
                cameraId = id,
                name = p[CAM_NAME].orEmpty(),
                host = p[CAM_HOST].orEmpty(),
                port = p[CAM_PORT] ?: 554,
                username = p[CAM_USER].orEmpty(),
                password = cipher.decrypt(p[CAM_PASSWORD_ENC].orEmpty()).orEmpty(),
                streamType = runCatching { StreamType.valueOf(p[CAM_STREAM].orEmpty()) }
                    .getOrDefault(StreamType.HIKVISION_SUB),
                customPath = p[CAM_PATH].orEmpty(),
                fullUrlOverride = cipher.decrypt(p[CAM_FULL_URL_ENC].orEmpty()).orEmpty(),
            )
        }
        val savedUrl = p[SRV_URL].orEmpty()
        val server = if (savedUrl.isNotEmpty() || p[SRV_CONNECTION_ID] != null) {
            ServerConfig(
                serverUrl = savedUrl,
                connectionId = p[SRV_CONNECTION_ID].orEmpty(),
                connectionSecret = cipher.decrypt(p[SRV_SECRET_ENC].orEmpty()).orEmpty(),
            )
        } else {
            null
        }
        return AppSettings(
            camera = camera,
            server = server,
            factoryServerUrl = ConfigValidator.normalizeServerUrl(factoryServerUrl),
            runIntent = p[RUN_INTENT] ?: true,
        )
    }

    private companion object {
        val CAM_ID = stringPreferencesKey("camera_id")
        val CAM_NAME = stringPreferencesKey("camera_name")
        val CAM_HOST = stringPreferencesKey("camera_host")
        val CAM_PORT = intPreferencesKey("camera_port")
        val CAM_USER = stringPreferencesKey("camera_username")
        val CAM_PASSWORD_ENC = stringPreferencesKey("camera_password_enc")
        val CAM_STREAM = stringPreferencesKey("camera_stream_type")
        val CAM_PATH = stringPreferencesKey("camera_custom_path")
        val CAM_FULL_URL_ENC = stringPreferencesKey("camera_full_url_enc")
        val CAM_SADP_SERIAL = stringPreferencesKey("camera_sadp_serial")
        val SRV_URL = stringPreferencesKey("server_url")
        val SRV_CONNECTION_ID = stringPreferencesKey("server_connection_id")
        val SRV_SECRET_ENC = stringPreferencesKey("server_secret_enc")
        val RUN_INTENT = booleanPreferencesKey("run_intent")
    }
}
