package cn.vvip.occupancytracker.app

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.viewmodel.compose.viewModel
import cn.vvip.occupancytracker.BuildConfig
import cn.vvip.occupancytracker.service.TrackingService
import cn.vvip.occupancytracker.ui.camera.CameraConfigActions
import cn.vvip.occupancytracker.ui.camera.CameraConfigScreen
import cn.vvip.occupancytracker.ui.camera.CameraConfigViewModel
import cn.vvip.occupancytracker.ui.dashboard.DashboardActions
import cn.vvip.occupancytracker.ui.dashboard.DashboardScreen
import cn.vvip.occupancytracker.ui.dashboard.DiagnosticsScreen
import cn.vvip.occupancytracker.ui.dashboard.PreviewFrames
import cn.vvip.occupancytracker.ui.dashboard.VideoPanel
import cn.vvip.occupancytracker.ui.server.ServerConfigActions
import cn.vvip.occupancytracker.ui.server.ServerConfigScreen
import cn.vvip.occupancytracker.ui.server.ServerConfigViewModel
import cn.vvip.occupancytracker.ui.theme.TvCanvas
import kotlinx.coroutines.launch

/**
 * 唯一的 Activity：只负责配置、预览与状态展示。
 * 采集由 [TrackingService] 承载，Activity 销毁不影响采集。
 */
class MainActivity : ComponentActivity() {
    private val notificationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
        val container = (application as OccupancyApp).container

        // 按持久化的运行意愿恢复采集；服务已在运行时重复启动没有副作用。
        lifecycleScope.launch {
            if (container.settings.current().runIntent) TrackingService.start(this@MainActivity)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }

        setContent {
            TvCanvas { AppRoot(container) }
        }
    }
}

@Composable
private fun AppRoot(container: AppContainer) {
    val vm: MainViewModel = viewModel { MainViewModel(container) }
    val ui by vm.ui.collectAsStateWithLifecycle()
    val screen by vm.screen.collectAsStateWithLifecycle()
    val serverTestMessage by vm.serverTestMessage.collectAsStateWithLifecycle()
    val context = androidx.compose.ui.platform.LocalContext.current

    // 仅在界面可见时请求预览帧；界面不可见时采集与识别照常进行。
    val hub = container.engine.previewHub
    LifecycleStartEffect(hub) {
        hub.addViewer()
        onStopOrDispose { hub.removeViewer() }
    }
    val frameSeq by hub.frameSeq.collectAsStateWithLifecycle()
    val frames = PreviewFrames(frameSeq) { hub.currentFrame() }

    when (screen) {
        Screen.DASHBOARD -> DashboardScreen(
            ui = ui,
            frames = frames,
            actions = DashboardActions(
                onConfigureCamera = { vm.navigate(Screen.CAMERA_CONFIG) },
                onReconnectCamera = vm::reconnectCamera,
                onConfigureServer = { vm.navigate(Screen.SERVER_CONFIG) },
                onTestServer = vm::testSavedServer,
                onFullscreen = { vm.navigate(Screen.FULLSCREEN) },
                onDiagnostics = { vm.navigate(Screen.DIAGNOSTICS) },
            ),
            serverTestMessage = serverTestMessage,
        )

        Screen.FULLSCREEN -> {
            BackHandler { vm.navigate(Screen.DASHBOARD) }
            VideoPanel(ui, frames, Modifier.fillMaxSize(), onClick = { vm.navigate(Screen.DASHBOARD) }, showBorder = false)
        }

        Screen.DIAGNOSTICS -> {
            BackHandler { vm.navigate(Screen.DASHBOARD) }
            DiagnosticsScreen(ui, onToggleRunning = { vm.toggleRunning(context) }, onBack = { vm.navigate(Screen.DASHBOARD) })
        }

        Screen.CAMERA_CONFIG, Screen.CAMERA_PREVIEW -> {
            val cameraVm: CameraConfigViewModel = viewModel(key = "camera-${vm.configSession}") {
                CameraConfigViewModel(container.settings, container.engine, container.sadpClient)
            }
            LaunchedEffect(cameraVm) { cameraVm.load() }
            val form by cameraVm.form.collectAsStateWithLifecycle()
            val leave = {
                if (!cameraVm.form.value.autoConfiguring) {
                    cameraVm.cancel()
                    vm.navigate(Screen.DASHBOARD)
                }
            }
            if (screen == Screen.CAMERA_PREVIEW) {
                BackHandler { vm.navigate(Screen.CAMERA_CONFIG) }
                VideoPanel(ui, frames, Modifier.fillMaxSize(), onClick = { vm.navigate(Screen.CAMERA_CONFIG) }, showBorder = false)
            } else {
                BackHandler(onBack = leave)
                CameraConfigScreen(
                    form = form,
                    ui = ui,
                    frames = frames,
                    actions = CameraConfigActions(
                        onEdit = cameraVm::edit,
                        onTest = cameraVm::test,
                        onPreview = { vm.navigate(Screen.CAMERA_PREVIEW) },
                        onSave = { cameraVm.save { vm.navigate(Screen.DASHBOARD) } },
                        onCancel = leave,
                        onUnbind = { cameraVm.unbind { vm.navigate(Screen.DASHBOARD) } },
                        onDiscover = cameraVm::discoverCameras.takeIf { cameraVm.canDiscoverCameras },
                        onBindDiscovered = { camera ->
                            cameraVm.bindDiscoveredCamera(camera) { vm.navigate(Screen.DASHBOARD) }
                        },
                    ),
                )
            }
        }

        Screen.SERVER_CONFIG -> {
            val serverVm: ServerConfigViewModel = viewModel(key = "server-${vm.configSession}") {
                ServerConfigViewModel(
                    settings = container.settings,
                    allowCleartext = BuildConfig.ALLOW_CLEARTEXT_UPSTREAM,
                    testConnection = container.engine::testServer,
                    onSaved = container.engine::notifyServerChanged,
                )
            }
            LaunchedEffect(serverVm) { serverVm.load() }
            val form by serverVm.form.collectAsStateWithLifecycle()
            BackHandler { vm.navigate(Screen.DASHBOARD) }
            ServerConfigScreen(
                form = form,
                allowCleartext = BuildConfig.ALLOW_CLEARTEXT_UPSTREAM,
                actions = ServerConfigActions(
                    onEdit = serverVm::edit,
                    onTest = serverVm::test,
                    onSave = { serverVm.save { vm.navigate(Screen.DASHBOARD) } },
                    onRestoreFactory = serverVm::restoreFactoryUrl,
                    onCancel = { vm.navigate(Screen.DASHBOARD) },
                ),
            )
        }
    }
}
