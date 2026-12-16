package cn.vvip.occupancytracker.app

import android.content.Context
import android.os.SystemClock
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import cn.vvip.occupancytracker.BuildConfig
import cn.vvip.occupancytracker.diagnostics.DeviceInfo
import cn.vvip.occupancytracker.domain.ServerConfig
import cn.vvip.occupancytracker.service.TrackingService
import cn.vvip.occupancytracker.ui.dashboard.DashboardUiState
import cn.vvip.occupancytracker.ui.server.describeUpstreamResult
import cn.vvip.occupancytracker.ui.theme.Level
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

enum class Screen { DASHBOARD, FULLSCREEN, CAMERA_CONFIG, CAMERA_PREVIEW, SERVER_CONFIG, DIAGNOSTICS }

/** 界面层的状态汇聚与导航。运行状态全部来自采集引擎的唯一 StateFlow。 */
class MainViewModel(private val container: AppContainer) : ViewModel() {
    private val _screen = MutableStateFlow(Screen.DASHBOARD)
    val screen: StateFlow<Screen> = _screen.asStateFlow()

    /** 每次进入配置页面自增，用于创建全新的表单状态。 */
    var configSession: Int = 0
        private set

    private val _serverTestMessage = MutableStateFlow<Pair<String, Level>?>(null)
    val serverTestMessage: StateFlow<Pair<String, Level>?> = _serverTestMessage.asStateFlow()

    private data class Tick(val epochMs: Long, val elapsedMs: Long, val lanIp: String?)

    private val ticker = flow {
        var lanIp: String? = null
        var count = 0
        while (true) {
            if (count++ % 5 == 0) lanIp = DeviceInfo.lanIp()
            val now = System.currentTimeMillis()
            emit(Tick(now, SystemClock.elapsedRealtime(), lanIp))
            delay(1000 - now % 1000)
        }
    }.flowOn(Dispatchers.IO)

    val ui: StateFlow<DashboardUiState> =
        combine(container.settings.settings, container.engine.state, ticker) { settings, tracker, tick ->
            DashboardUiState(settings, tracker, tick.epochMs, tick.elapsedMs, tick.lanIp, BuildConfig.VERSION_NAME)
        }.stateIn(
            viewModelScope, SharingStarted.WhileSubscribed(5_000),
            DashboardUiState(nowEpochMs = System.currentTimeMillis(), versionName = BuildConfig.VERSION_NAME),
        )

    fun navigate(target: Screen) {
        if (target == Screen.CAMERA_CONFIG && _screen.value != Screen.CAMERA_PREVIEW) configSession++
        if (target == Screen.SERVER_CONFIG) configSession++
        _screen.value = target
    }

    fun reconnectCamera() = container.engine.reconnectCamera()

    /** Dashboard 上的“测试连接”：用已保存的配置做一次真实连接测试。 */
    fun testSavedServer() {
        val settings = ui.value.settings
        val server = settings.server ?: return
        val config = ServerConfig(settings.effectiveServerUrl, server.connectionId, server.connectionSecret)
        _serverTestMessage.value = "正在测试连接…" to Level.WARN
        viewModelScope.launch {
            _serverTestMessage.value = describeUpstreamResult(container.engine.testServer(config))
            delay(8_000)
            _serverTestMessage.value = null
        }
    }

    /** 启动或停止采集，并持久化运行意愿（决定开机后是否自动恢复）。 */
    fun toggleRunning(context: Context) {
        val running = container.engine.state.value.running
        viewModelScope.launch {
            container.settings.setRunIntent(!running)
            if (running) TrackingService.stop(context) else TrackingService.start(context)
        }
    }
}
