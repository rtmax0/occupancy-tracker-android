package cn.vvip.occupancytracker.ui.camera

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import cn.vvip.occupancytracker.camera.sadp.SadpCamera
import cn.vvip.occupancytracker.camera.sadp.SadpClient
import cn.vvip.occupancytracker.camera.sadp.SadpException
import cn.vvip.occupancytracker.data.settings.ConfigValidator
import cn.vvip.occupancytracker.data.settings.InvalidConfigException
import cn.vvip.occupancytracker.data.settings.SettingsRepository
import cn.vvip.occupancytracker.domain.CameraConfig
import cn.vvip.occupancytracker.domain.StreamType
import cn.vvip.occupancytracker.service.TrackingEngine
import cn.vvip.occupancytracker.ui.theme.Level
import java.security.SecureRandom
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** 摄像头配置表单。 */
data class CameraFormState(
    val name: String = "",
    val host: String = "",
    val port: String = "554",
    val username: String = "admin",
    val password: String = "",
    val streamType: StreamType = StreamType.HIKVISION_SUB,
    val customPath: String = "",
    val fullUrl: String = "",
    val revealPassword: Boolean = false,
    val passwordIsStored: Boolean = false,
    val errors: Map<String, String> = emptyMap(),
    val testing: Boolean = false,
    val saving: Boolean = false,
    /** 最近一次操作结果。 */
    val message: Pair<String, Level>? = null,
    /** 最近一次测试通过时的连接参数；与当前表单一致时才允许保存。 */
    val passedKey: List<Any?>? = null,
    /** 表单打开时已保存配置的连接参数（它此前已验证过）。 */
    val savedKey: List<Any?>? = null,
    val hasSavedCamera: Boolean = false,
    val confirmUnbind: Boolean = false,
    val autoConfiguring: Boolean = false,
    val discoveredCameras: List<SadpCamera> = emptyList(),
    val activeCameraToBind: SadpCamera? = null,
) {
    fun toConfig(cameraId: String = ""): CameraConfig = CameraConfig(
        cameraId = cameraId,
        name = name.trim(),
        host = host.trim(),
        port = port.trim().toIntOrNull() ?: -1,
        username = username.trim(),
        password = password,
        streamType = streamType,
        customPath = customPath.trim(),
        fullUrlOverride = fullUrl.trim(),
    )

    /** 决定连接的字段（不含名称）。 */
    val connectionKey: List<Any?>
        get() = listOf(host.trim(), port.trim(), username.trim(), password, streamType, customPath.trim(), fullUrl.trim())

    /** 只有当前连接参数已通过真实测试（或与已保存且未改动的配置一致）才允许保存。 */
    val canSave: Boolean
        get() = !testing && !saving && !autoConfiguring && activeCameraToBind == null &&
            (connectionKey == passedKey || connectionKey == savedKey)
}

class CameraConfigViewModel(
    private val settings: SettingsRepository,
    private val engine: TrackingEngine,
    private val sadp: SadpClient? = null,
) : ViewModel() {
    val canDiscoverCameras: Boolean get() = sadp != null
    private val _form = MutableStateFlow(CameraFormState())
    val form: StateFlow<CameraFormState> = _form.asStateFlow()
    private var loaded = false

    /** 进入页面时加载已保存的配置。 */
    fun load() {
        if (loaded) return
        loaded = true
        viewModelScope.launch {
            val saved = settings.current().camera ?: return@launch
            val state = CameraFormState(
                name = saved.name, host = saved.host, port = saved.port.toString(), username = saved.username,
                password = saved.password, streamType = saved.streamType, customPath = saved.customPath,
                fullUrl = saved.fullUrlOverride, hasSavedCamera = true, passwordIsStored = saved.password.isNotEmpty(),
            )
            _form.update { if (it.autoConfiguring) it else state.copy(savedKey = state.connectionKey) }
        }
    }

    fun edit(transform: (CameraFormState) -> CameraFormState) {
        _form.update {
            if (it.autoConfiguring) return@update it
            val edited = transform(it)
            edited.copy(
                errors = emptyMap(), confirmUnbind = false,
                passwordIsStored = it.passwordIsStored && edited.password == it.password,
            )
        }
    }

    fun discoverCameras() {
        val client = sadp ?: return
        if (_form.value.let { it.testing || it.saving || it.autoConfiguring }) return
        _form.update { it.copy(discoveredCameras = emptyList(), activeCameraToBind = null) }
        runAutoConfiguration("正在搜索局域网内的海康摄像头…") {
            val cameras = client.discover()
            _form.update {
                it.copy(
                    discoveredCameras = cameras,
                    message = if (cameras.isEmpty()) {
                        "未找到海康摄像头，请检查有线网络" to Level.WARN
                    } else {
                        "请选择要自动绑定的摄像头" to Level.OK
                    },
                )
            }
        }
    }

    fun bindDiscoveredCamera(camera: SadpCamera, onDone: () -> Unit) {
        val client = sadp ?: return
        val current = _form.value
        if (current.testing || current.saving || current.autoConfiguring || camera !in current.discoveredCameras) return
        val message = if (camera.activated) "正在准备绑定已激活的摄像头…" else "正在准备摄像头激活…"
        runAutoConfiguration(message) {
            val pending = settings.pendingCameraPassword(camera.serial)
            if (!camera.activated || pending != null) {
                val password = pending ?: settings.prepareCameraPassword(camera.serial, ::generatePassword)
                val activated = client.activate(camera, password)
                finishBinding(activated, "admin", password, onDone)
            } else if (current.activeCameraToBind != camera) {
                val known = settings.savedCameraForSadp(camera.serial)
                _form.update {
                    it.copy(
                        activeCameraToBind = camera, name = camera.model, host = camera.host, port = "554",
                        username = known?.username ?: "admin", password = known?.password.orEmpty(),
                        fullUrl = "", customPath = "",
                        streamType = StreamType.HIKVISION_SUB, revealPassword = false, passwordIsStored = known != null,
                        message = if (known == null) {
                            "请输入这台摄像头的账号和密码，再按“验证并绑定”" to Level.WARN
                        } else {
                            "已载入这台摄像头的账号和密码，请按“验证并绑定”" to Level.OK
                        },
                    )
                }
            } else {
                val username = current.username.trim()
                if (username.isEmpty() || current.password.isEmpty()) {
                    throw SadpException("请输入已激活摄像头的账号和密码")
                }
                val online = client.discover().firstOrNull { it.serial == camera.serial && it.activated }
                    ?: throw SadpException("找不到所选的已激活摄像头，请重新搜索")
                finishBinding(online, username, current.password, onDone)
            }
        }
    }

    private suspend fun finishBinding(
        camera: SadpCamera,
        username: String,
        password: String,
        onDone: () -> Unit,
    ) {
        val candidate = CameraConfig(
            cameraId = "", name = camera.model, host = camera.host,
            username = username, password = password, streamType = StreamType.HIKVISION_SUB,
        )
        _form.update { it.copy(message = "正在验证连接并等待视频画面…" to Level.WARN) }
        try {
            val result = engine.testCamera(candidate)
            if (!result.success) throw SadpException("试播失败：${result.message}")
            val saved = settings.saveCamera(candidate, sadpSerial = camera.serial)
            engine.endTrialAfterSave(saved)
        } finally {
            engine.endTrial()
        }
        onDone()
    }

    private fun runAutoConfiguration(message: String, action: suspend () -> Unit) {
        _form.update {
            it.copy(autoConfiguring = true, passedKey = null, confirmUnbind = false, message = message to Level.WARN)
        }
        viewModelScope.launch {
            try {
                action()
            } catch (e: CancellationException) {
                throw e
            } catch (e: SadpException) {
                _form.update { it.copy(message = e.userMessage to Level.ERROR) }
            } catch (_: Exception) {
                _form.update { it.copy(message = "自动配置失败，请重新搜索后重试" to Level.ERROR) }
            } finally {
                _form.update { it.copy(autoConfiguring = false) }
            }
        }
    }

    private fun generatePassword(): String {
        val random = SecureRandom()
        val groups = listOf("ABCDEFGHJKLMNPQRSTUVWXYZ", "abcdefghijkmnopqrstuvwxyz", "23456789")
        val alphabet = groups.joinToString("")
        val chars = groups.map { it[random.nextInt(it.length)] }.toMutableList()
        repeat(13) { chars += alphabet[random.nextInt(alphabet.length)] }
        java.util.Collections.shuffle(chars, random)
        return chars.joinToString("")
    }

    /** 真实连接测试：RTSP 认证、取流并解码出至少一帧。失败时恢复原有采集。 */
    fun test() {
        val current = _form.value
        if (current.testing || current.saving || current.autoConfiguring) return
        val candidate = current.toConfig()
        val validation = ConfigValidator.validateCamera(candidate.copy(name = candidate.name.ifBlank { "待测试" }))
        if (!validation.isValid) {
            _form.update { it.copy(errors = validation.errors, message = validation.errors.values.first() to Level.ERROR) }
            return
        }
        val key = current.connectionKey
        _form.update { it.copy(testing = true, message = "正在连接摄像头并等待画面…" to Level.WARN) }
        viewModelScope.launch {
            val result = engine.testCamera(candidate)
            if (!result.success) engine.endTrial() // 测试失败：立即恢复之前的采集任务
            _form.update {
                it.copy(
                    testing = false,
                    passedKey = if (result.success) key else null,
                    message = result.message to if (result.success) Level.OK else Level.ERROR,
                )
            }
        }
    }

    /** 保存并应用。成功后回调 [onDone]；失败时保留之前的有效配置。 */
    fun save(onDone: () -> Unit) {
        val current = _form.value
        if (current.saving || current.testing || current.autoConfiguring) return
        if (!current.canSave) {
            _form.update { it.copy(message = "请先通过“测试连接”再保存" to Level.WARN) }
            return
        }
        _form.update { it.copy(saving = true) }
        viewModelScope.launch {
            try {
                val saved = settings.saveCamera(current.toConfig())
                engine.endTrialAfterSave(saved)
                onDone()
            } catch (e: InvalidConfigException) {
                _form.update { it.copy(saving = false, errors = e.result.errors, message = "保存失败，原配置保持不变" to Level.ERROR) }
            }
        }
    }

    /** 解除绑定需要连续确认两次，避免遥控器误触。 */
    fun unbind(onDone: () -> Unit) {
        if (_form.value.autoConfiguring) return
        if (!_form.value.confirmUnbind) {
            _form.update { it.copy(confirmUnbind = true, message = "再按一次“确认解除绑定”将停止该摄像头的采集" to Level.WARN) }
            return
        }
        viewModelScope.launch {
            engine.endTrial()
            settings.clearCamera()
            onDone()
        }
    }

    /** 取消或离开页面：结束试连，恢复原有采集任务。 */
    fun cancel() {
        engine.endTrial()
    }
}
