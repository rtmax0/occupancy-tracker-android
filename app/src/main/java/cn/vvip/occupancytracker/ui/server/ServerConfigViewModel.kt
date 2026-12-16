package cn.vvip.occupancytracker.ui.server

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import cn.vvip.occupancytracker.data.settings.ConfigValidator
import cn.vvip.occupancytracker.data.settings.InvalidConfigException
import cn.vvip.occupancytracker.data.settings.SettingsRepository
import cn.vvip.occupancytracker.domain.ServerConfig
import cn.vvip.occupancytracker.reporting.UpstreamResult
import cn.vvip.occupancytracker.ui.theme.Level
import java.io.IOException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** 上游服务器配置表单。 */
data class ServerFormState(
    val serverUrl: String = "",
    val connectionId: String = "",
    val connectionSecret: String = "",
    val revealSecret: Boolean = false,
    val factoryUrl: String = "",
    val errors: Map<String, String> = emptyMap(),
    val testing: Boolean = false,
    val saving: Boolean = false,
    val message: Pair<String, Level>? = null,
) {
    fun toConfig() = ServerConfig(
        serverUrl = ConfigValidator.normalizeServerUrl(serverUrl),
        connectionId = connectionId.trim(),
        connectionSecret = connectionSecret.trim(),
    )
}

/** 把上游调用结果转成界面提示。 */
fun describeUpstreamResult(result: UpstreamResult<Unit>): Pair<String, Level> = when (result) {
    is UpstreamResult.Success -> "连接成功，认证通过" to Level.OK
    is UpstreamResult.AuthFailed -> result.message to Level.ERROR
    is UpstreamResult.Unreachable -> result.message to Level.ERROR
    is UpstreamResult.ServerError -> result.message to Level.ERROR
    is UpstreamResult.Rejected -> result.message to Level.ERROR
}

class ServerConfigViewModel(
    private val settings: SettingsRepository,
    private val allowCleartext: Boolean,
    private val testConnection: suspend (ServerConfig) -> UpstreamResult<Unit>,
    private val onSaved: () -> Unit,
) : ViewModel() {
    private val _form = MutableStateFlow(ServerFormState())
    val form: StateFlow<ServerFormState> = _form.asStateFlow()
    private var loaded = false

    /** 进入页面时加载：用户已保存的配置优先，其次出厂预置地址。 */
    fun load() {
        if (loaded) return
        loaded = true
        viewModelScope.launch {
            val current = settings.current()
            _form.value = ServerFormState(
                serverUrl = current.effectiveServerUrl,
                connectionId = current.server?.connectionId.orEmpty(),
                connectionSecret = current.server?.connectionSecret.orEmpty(),
                factoryUrl = current.factoryServerUrl,
            )
        }
    }

    fun edit(transform: (ServerFormState) -> ServerFormState) {
        _form.update { transform(it).copy(errors = emptyMap()) }
    }

    /** 恢复出厂默认服务器地址（只改表单，保存后才生效）。 */
    fun restoreFactoryUrl() {
        _form.update {
            if (it.factoryUrl.isBlank()) {
                it.copy(message = "本设备没有预置出厂服务器地址" to Level.WARN)
            } else {
                it.copy(serverUrl = it.factoryUrl, errors = emptyMap(), message = "已恢复出厂默认地址，保存后生效" to Level.WARN)
            }
        }
    }

    private fun validated(): ServerConfig? {
        val candidate = _form.value.toConfig()
        val validation = ConfigValidator.validateServer(candidate, allowCleartext)
        if (!validation.isValid) {
            _form.update { it.copy(errors = validation.errors, message = validation.errors.values.first() to Level.ERROR) }
            return null
        }
        return candidate
    }

    /** 用表单内容测试连接，不保存。 */
    fun test() {
        if (_form.value.testing) return
        val candidate = validated() ?: return
        _form.update { it.copy(testing = true, message = "正在连接服务器…" to Level.WARN) }
        viewModelScope.launch {
            val result = testConnection(candidate)
            _form.update { it.copy(testing = false, message = describeUpstreamResult(result)) }
        }
    }

    /** 保存并应用；校验失败时已保存的配置保持不变。 */
    fun save(onDone: () -> Unit) {
        if (_form.value.saving) return
        val candidate = validated() ?: return
        _form.update { it.copy(saving = true) }
        viewModelScope.launch {
            try {
                settings.saveServer(candidate)
                onSaved()
                onDone()
            } catch (e: InvalidConfigException) {
                _form.update { it.copy(saving = false, errors = e.result.errors, message = "保存失败，原配置保持不变" to Level.ERROR) }
            } catch (e: IOException) {
                _form.update { it.copy(saving = false, message = "保存失败（存储写入错误），原配置保持不变" to Level.ERROR) }
            }
        }
    }
}
