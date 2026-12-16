package cn.vvip.occupancytracker.ui

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import cn.vvip.occupancytracker.camera.CameraError
import cn.vvip.occupancytracker.camera.CameraState
import cn.vvip.occupancytracker.camera.CameraStatus
import cn.vvip.occupancytracker.domain.AppSettings
import cn.vvip.occupancytracker.domain.CameraConfig
import cn.vvip.occupancytracker.domain.DetectorBackend
import cn.vvip.occupancytracker.domain.DetectorState
import cn.vvip.occupancytracker.domain.DetectorStatus
import cn.vvip.occupancytracker.domain.OccupancyState
import cn.vvip.occupancytracker.domain.ServerConfig
import cn.vvip.occupancytracker.domain.TrackerState
import cn.vvip.occupancytracker.reporting.ReportingState
import cn.vvip.occupancytracker.reporting.UpstreamAuth
import cn.vvip.occupancytracker.reporting.UpstreamLink
import cn.vvip.occupancytracker.ui.dashboard.DashboardActions
import cn.vvip.occupancytracker.ui.dashboard.DashboardScreen
import cn.vvip.occupancytracker.ui.dashboard.DashboardUiState
import cn.vvip.occupancytracker.ui.dashboard.PreviewFrames
import cn.vvip.occupancytracker.ui.theme.TvCanvas
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w960dp-h540dp-land-xhdpi")
@OptIn(ExperimentalTestApi::class, ExperimentalComposeUiApi::class)
class DashboardScreenTest {
    @get:Rule
    val compose = createComposeRule()

    private val secret = "super-secret-value-123"
    private val configured = AppSettings(
        camera = CameraConfig("cam-1", "门口", "192.168.1.64", 554, "admin", "camera-password-xyz"),
        server = ServerConfig("https://example.invalid", "conn-1", secret),
    )
    private val streaming = CameraState(CameraStatus.STREAMING, codec = "H.265", width = 640, height = 360, fps = 25f)
    private val detectorReady = DetectorState(DetectorStatus.READY, DetectorBackend.ONNX_CPU, inferenceFps = 5f)
    private val healthy = TrackerState(
        running = true, startedAtElapsedMs = 0, camera = streaming, detector = detectorReady,
        occupancy = OccupancyState(current = 8, lastValidAtMs = 1_800_000_000_000),
        reporting = ReportingState(UpstreamLink.ONLINE, UpstreamAuth.OK, lastSuccessAtMs = 1_800_000_000_000),
    )

    private fun show(settings: AppSettings, tracker: TrackerState, actions: DashboardActions = DashboardActions()) {
        compose.setContent {
            TvCanvas {
                DashboardScreen(
                    ui = DashboardUiState(settings, tracker, nowEpochMs = 1_800_000_000_000, nowElapsedMs = 3_725_000, lanIp = "192.168.1.20", versionName = "0.1.0"),
                    frames = PreviewFrames(),
                    actions = actions,
                )
            }
        }
    }

    @Test
    fun `首次启动未配置时提示缺少的配置项且人数不显示为0`() {
        show(AppSettings(), TrackerState(running = true, detector = detectorReady))
        compose.onNodeWithTag("overall-status", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("等待配置").assertExists()
        compose.onNodeWithTag("occupancy-value").assertTextEquals("--")
        compose.onNodeWithTag("video-configure-camera").assertExists()
        compose.onNodeWithTag("problem-text").assertTextContains("缺少配置", substring = true)
        compose.onNodeWithTag("problem-text").assertTextContains("摄像头", substring = true)
        compose.onNodeWithTag("btn-reconnect-camera").assertIsNotEnabled()
        compose.onNodeWithTag("btn-test-server").assertIsNotEnabled()
    }

    @Test
    fun `正常运行时显示人数与各项状态`() {
        show(configured, healthy)
        compose.onNodeWithText("正常运行").assertExists()
        compose.onNodeWithTag("occupancy-value").assertTextEquals("08")
        compose.onAllNodesWithText("摄像头已连接")[0].assertExists()
        compose.onNodeWithText("认证正常").assertExists()
        compose.onNodeWithText("H.265 · 640×360 · 25.0 fps").assertExists()
        compose.onNodeWithTag("problem-text").assertTextEquals("各项功能运行正常")
        compose.onNodeWithText("01:02:05").assertExists() // 运行时长
    }

    @Test
    fun `正常识别到无人时显示00`() {
        show(configured, healthy.copy(occupancy = OccupancyState(current = 0, lastValidAtMs = 1_800_000_000_000)))
        compose.onNodeWithTag("occupancy-value").assertTextEquals("00")
    }

    @Test
    fun `摄像头离线时人数显示为横线并提示正在重连`() {
        val offline = healthy.copy(
            camera = CameraState(CameraStatus.RECONNECTING, CameraError.TIMEOUT, failedAttempts = 3),
            occupancy = OccupancyState(current = null, lastValidAtMs = 1_800_000_000_000),
        )
        show(configured, offline)
        compose.onNodeWithText("部分异常").assertExists()
        compose.onNodeWithTag("occupancy-value").assertTextEquals("--")
        compose.onAllNodesWithText("正在自动重连")[0].assertExists()
        compose.onNodeWithTag("problem-text").assertTextContains("摄像头响应超时", substring = true)
        // 服务器状态不受摄像头故障影响
        compose.onNodeWithText("认证正常").assertExists()
    }

    @Test
    fun `摄像头首次连接失败与解码异常分别提示`() {
        show(configured, healthy.copy(camera = CameraState(CameraStatus.RECONNECTING, CameraError.AUTH_FAILED, failedAttempts = 1), occupancy = OccupancyState()))
        compose.onAllNodesWithText("摄像头连接失败")[0].assertExists()
        compose.onNodeWithTag("problem-text").assertTextContains("用户名或密码错误", substring = true)
    }

    @Test
    fun `上游服务器离线时本地识别照常显示`() {
        val upstreamDown = healthy.copy(
            reporting = ReportingState(UpstreamLink.OFFLINE, UpstreamAuth.OK, lastError = "无法连接服务器"),
            pendingMinutes = 12,
        )
        show(configured, upstreamDown)
        compose.onNodeWithText("部分异常").assertExists()
        compose.onNodeWithText("服务器不可达").assertExists()
        compose.onNodeWithText("12 分钟").assertExists()
        compose.onNodeWithTag("occupancy-value").assertTextEquals("08")
        compose.onAllNodesWithText("摄像头已连接")[0].assertExists()
        compose.onNodeWithTag("problem-text").assertTextContains("恢复后自动补报", substring = true)
    }

    @Test
    fun `上游认证失败单独提示`() {
        show(configured, healthy.copy(reporting = ReportingState(UpstreamLink.ONLINE, UpstreamAuth.FAILED, lastError = "被拒绝")))
        compose.onNodeWithText("认证失败").assertExists()
        compose.onNodeWithTag("problem-text").assertTextContains("上游认证失败", substring = true)
    }

    @Test
    fun `AI不可用时如实显示且人数为横线`() {
        val noAi = healthy.copy(
            detector = DetectorState(DetectorStatus.LOAD_FAILED, DetectorBackend.NONE, message = "缺少模型文件"),
            occupancy = OccupancyState(),
        )
        show(configured, noAi)
        compose.onNodeWithText("部分异常").assertExists()
        compose.onAllNodesWithText("AI 模型加载失败")[0].assertExists()
        compose.onNodeWithTag("occupancy-value").assertTextEquals("--")
        compose.onNodeWithTag("problem-text").assertTextContains("缺少模型文件", substring = true)
    }

    @Test
    fun `模拟检测后端被明确标记且不算正常运行`() {
        show(configured, healthy.copy(detector = DetectorState(DetectorStatus.READY, DetectorBackend.FAKE)))
        compose.onNodeWithText("部分异常").assertExists()
        compose.onNodeWithTag("problem-text").assertTextContains("模拟检测", substring = true)
    }

    @Test
    fun `采集停止时显示已停止`() {
        show(configured, TrackerState(running = false))
        compose.onNodeWithText("已停止").assertExists()
        compose.onNodeWithTag("occupancy-value").assertTextEquals("--")
    }

    @Test
    fun `界面不显示Secret与摄像头密码`() {
        show(configured, healthy)
        compose.onAllNodesWithText(secret, substring = true).assertCountEquals(0)
        compose.onAllNodesWithText("camera-password-xyz", substring = true).assertCountEquals(0)
        compose.onNodeWithText("••••••••").assertExists()
    }

    @Test
    fun `方向键可以在按钮间移动焦点并用确认键触发`() {
        val clicks = ArrayList<String>()
        show(
            configured, healthy,
            DashboardActions(
                onConfigureCamera = { clicks.add("camera") },
                onReconnectCamera = { clicks.add("reconnect") },
                onConfigureServer = { clicks.add("server") },
                onTestServer = { clicks.add("test") },
                onDiagnostics = { clicks.add("diagnostics") },
            ),
        )
        compose.waitForIdle()
        // 初始焦点在“配置摄像头”
        compose.onNodeWithTag("btn-configure-camera").assertIsFocused()
        compose.onNodeWithTag("btn-configure-camera").performKeyInput { pressKey(Key.DirectionRight) }
        compose.onNodeWithTag("btn-reconnect-camera").assertIsFocused().assertIsEnabled()
        compose.onNodeWithTag("btn-reconnect-camera").performKeyInput { pressKey(Key.DirectionCenter) }
        compose.onNodeWithTag("btn-reconnect-camera").performKeyInput { pressKey(Key.DirectionDown) }
        compose.onNodeWithTag("btn-test-server").assertIsFocused()
        compose.onNodeWithTag("btn-test-server").performKeyInput { pressKey(Key.DirectionLeft) }
        compose.onNodeWithTag("btn-configure-server").assertIsFocused()
        compose.onNodeWithTag("btn-configure-server").performKeyInput { pressKey(Key.Enter) }
        compose.onNodeWithTag("btn-configure-server").performKeyInput { pressKey(Key.DirectionDown) }
        compose.onNodeWithTag("btn-diagnostics").assertIsFocused()
        compose.onNodeWithTag("btn-diagnostics").performKeyInput { pressKey(Key.DirectionCenter) }
        assertEquals(listOf("reconnect", "server", "diagnostics"), clicks)
    }
}
