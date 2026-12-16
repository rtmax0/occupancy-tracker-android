package cn.vvip.occupancytracker.ui.camera

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import cn.vvip.occupancytracker.data.settings.ConfigValidator
import cn.vvip.occupancytracker.data.settings.InvalidConfigException
import cn.vvip.occupancytracker.data.settings.SettingsRepository
import cn.vvip.occupancytracker.domain.CameraConfig
import cn.vvip.occupancytracker.domain.StreamType
import cn.vvip.occupancytracker.service.TrackingEngine
import cn.vvip.occupancytracker.ui.theme.Level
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
        get() = !testing && !saving && (connectionKey == passedKey || connectionKey == savedKey)
}

class CameraConfigViewModel(
    private val settings: SettingsRepository,
    private val engine: TrackingEngine,
) : ViewModel() {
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
                fullUrl = saved.fullUrlOverride, hasSavedCamera = true,
            )
            _form.value = state.copy(savedKey = state.connectionKey)
        }
    }

    fun edit(transform: (CameraFormState) -> CameraFormState) {
        _form.update { transform(it).copy(errors = emptyMap(), confirmUnbind = false) }
    }

    /** 真实连接测试：RTSP 认证、取流并解码出至少一帧。失败时恢复原有采集。 */
    fun test() {
        val current = _form.value
        if (current.testing) return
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
        if (current.saving || current.testing) return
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
