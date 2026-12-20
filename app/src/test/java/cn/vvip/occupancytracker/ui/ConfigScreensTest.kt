package cn.vvip.occupancytracker.ui

import android.os.Looper
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.pressKey
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import cn.vvip.occupancytracker.camera.sadp.SadpCamera
import cn.vvip.occupancytracker.data.settings.ConfigValidator
import cn.vvip.occupancytracker.data.settings.SettingsRepository
import cn.vvip.occupancytracker.domain.ServerConfig
import cn.vvip.occupancytracker.domain.StreamType
import cn.vvip.occupancytracker.reporting.UpstreamResult
import cn.vvip.occupancytracker.testutil.ReversingCipher
import cn.vvip.occupancytracker.ui.camera.CameraConfigActions
import cn.vvip.occupancytracker.ui.camera.CameraConfigScreen
import cn.vvip.occupancytracker.ui.camera.CameraFormState
import cn.vvip.occupancytracker.ui.dashboard.DashboardUiState
import cn.vvip.occupancytracker.ui.dashboard.PreviewFrames
import cn.vvip.occupancytracker.ui.server.ServerConfigActions
import cn.vvip.occupancytracker.ui.server.ServerConfigScreen
import cn.vvip.occupancytracker.ui.server.ServerConfigViewModel
import cn.vvip.occupancytracker.ui.theme.Level
import cn.vvip.occupancytracker.ui.theme.TvCanvas
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w960dp-h540dp-land-xhdpi")
@OptIn(ExperimentalTestApi::class, ExperimentalComposeUiApi::class)
class ConfigScreensTest {
    @get:Rule
    val compose = createComposeRule()

    @get:Rule
    val tmp = TemporaryFolder()

    /** 输入框实际显示在屏幕上的文字（密码框为掩码）。 */
    private fun displayedText(tag: String): String =
        compose.onNodeWithTag(tag).fetchSemanticsNode().config[SemanticsProperties.EditableText].text

    /** 等待条件成立；每轮先排空主线程消息队列，让从 IO 线程切回主线程的协程得以继续。 */
    private fun awaitCondition(condition: () -> Boolean) {
        compose.waitUntil(5_000) {
            shadowOf(Looper.getMainLooper()).idle()
            condition()
        }
    }

    private fun settingsRepository(allowCleartext: Boolean = false, factoryUrl: String = "https://factory.invalid") =
        SettingsRepository(
            PreferenceDataStoreFactory.create { File(tmp.root, "settings-${System.nanoTime()}.preferences_pb") },
            ReversingCipher(), factoryUrl, allowCleartext,
        )

    private fun showServer(
        repository: SettingsRepository,
        testResult: UpstreamResult<Unit> = UpstreamResult.Success(Unit),
        onDone: () -> Unit = {},
    ): ServerConfigViewModel {
        val vm = ServerConfigViewModel(repository, allowCleartext = false, testConnection = { testResult }, onSaved = {})
        vm.load()
        compose.setContent {
            val form by vm.form.collectAsState()
            TvCanvas {
                ServerConfigScreen(
                    form, allowCleartext = false,
                    actions = ServerConfigActions(
                        onEdit = vm::edit, onTest = vm::test, onSave = { vm.save(onDone) },
                        onRestoreFactory = vm::restoreFactoryUrl,
                    ),
                )
            }
        }
        awaitCondition { vm.form.value.factoryUrl.isNotEmpty() || vm.form.value.serverUrl.isNotEmpty() }
        return vm
    }

    @Test
    fun `服务器配置页预填出厂地址并在缺少字段时逐项报错且不保存`() {
        val repository = settingsRepository()
        showServer(repository)
        compose.onNodeWithTag("field-server-url").assertTextContains("https://factory.invalid", substring = true)
        compose.onNodeWithTag("btn-server-save").performClick()
        compose.onAllNodesWithText("请填写连接 ID")[0].assertExists()
        compose.onAllNodesWithText("请填写连接 Secret")[0].assertExists()
        assertNull(runBlocking { repository.current().server })
    }

    @Test
    fun `生产构建填写http地址时提示必须使用https`() {
        val repository = settingsRepository(factoryUrl = "")
        val vm = ServerConfigViewModel(repository, allowCleartext = false, testConnection = { UpstreamResult.Success(Unit) }, onSaved = {})
        compose.setContent {
            val form by vm.form.collectAsState()
            TvCanvas { ServerConfigScreen(form, false, ServerConfigActions(onEdit = vm::edit, onTest = vm::test, onSave = { vm.save {} })) }
        }
        compose.onNodeWithTag("field-server-url").performTextInput("http://insecure.invalid")
        compose.onNodeWithTag("field-server-id").performTextInput("conn-1")
        compose.onNodeWithTag("field-server-secret").performTextInput("s3cret")
        compose.onNodeWithTag("btn-server-test").performClick()
        compose.onAllNodesWithText("生产环境必须使用 https:// 地址")[0].assertExists()
        assertNull(runBlocking { repository.current().server })
    }

    @Test
    fun `服务器配置填写完整后可以测试并保存且Secret默认隐藏`() {
        val repository = settingsRepository()
        var done = false
        showServer(repository, onDone = { done = true })
        compose.onNodeWithTag("field-server-id").performTextInput("conn-1")
        compose.onNodeWithTag("field-server-secret").performTextInput("s3cret-value")
        assertEquals("•".repeat(12), displayedText("field-server-secret"))
        compose.onNodeWithTag("btn-server-reveal").performClick()
        assertEquals("s3cret-value", displayedText("field-server-secret"))

        compose.onNodeWithTag("btn-server-test").performClick()
        awaitCondition { compose.onAllNodesWithText("连接成功，认证通过").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("btn-server-save").performClick()
        awaitCondition { done }
        assertEquals(ServerConfig("https://factory.invalid", "conn-1", "s3cret-value"), runBlocking { repository.current().server })
    }

    @Test
    fun `服务器连接测试失败时显示原因且保留原配置`() {
        val repository = settingsRepository()
        runBlocking { repository.saveServer(ServerConfig("https://old.invalid", "old-conn", "old-secret")) }
        showServer(repository, testResult = UpstreamResult.AuthFailed("连接 ID 或 Secret 被服务器拒绝（HTTP 401）"))
        compose.onNodeWithTag("field-server-id").performTextInput("-changed")
        compose.onNodeWithTag("btn-server-test").performClick()
        awaitCondition { compose.onAllNodesWithText("连接 ID 或 Secret 被服务器拒绝（HTTP 401）").fetchSemanticsNodes().isNotEmpty() }
        assertEquals("old-conn", runBlocking { repository.current().server!!.connectionId })
    }

    @Test
    fun `恢复出厂默认服务器地址`() {
        val repository = settingsRepository()
        runBlocking { repository.saveServer(ServerConfig("https://user.invalid", "c", "s")) }
        val vm = showServer(repository)
        compose.onNodeWithTag("field-server-url").assertTextContains("https://user.invalid", substring = true)
        compose.onNodeWithTag("btn-server-factory").performClick()
        compose.onNodeWithTag("field-server-url").assertTextContains("https://factory.invalid", substring = true)
        assertEquals("https://factory.invalid", vm.form.value.serverUrl)
    }

    @Test
    fun `服务器配置页输入框可用方向键离开`() {
        showServer(settingsRepository())
        compose.waitForIdle()
        compose.onNodeWithTag("field-server-url").assertIsFocused()
        compose.onNodeWithTag("field-server-url").performKeyInput { pressKey(Key.DirectionDown) }
        compose.onNodeWithTag("field-server-id").assertIsFocused()
        compose.onNodeWithTag("field-server-id").performKeyInput { pressKey(Key.DirectionDown) }
        compose.onNodeWithTag("field-server-secret").assertIsFocused()
        compose.onNodeWithTag("field-server-secret").performKeyInput { pressKey(Key.DirectionDown) }
        compose.onNodeWithTag("btn-server-test").assertIsFocused()
        compose.onNodeWithTag("btn-server-test").performKeyInput { pressKey(Key.DirectionRight) }
        compose.onNodeWithTag("btn-server-save").assertIsFocused()
        compose.onNodeWithTag("btn-server-save").performKeyInput { pressKey(Key.DirectionUp) }
        compose.onNodeWithTag("btn-server-reveal").assertExists()
    }

    private fun showCamera(form: CameraFormState, actions: CameraConfigActions = CameraConfigActions()) {
        compose.setContent {
            TvCanvas { CameraConfigScreen(form, DashboardUiState(), PreviewFrames(), actions) }
        }
    }

    @Test
    fun `摄像头配置页未通过测试时不能保存并显示校验错误`() {
        showCamera(
            CameraFormState(
                host = "999.1.1.1",
                errors = mapOf(ConfigValidator.FIELD_CAMERA_ADDRESS to "IP 地址或主机名格式不正确"),
                message = "IP 地址或主机名格式不正确" to Level.ERROR,
            ),
        )
        compose.onAllNodesWithText("IP 地址或主机名格式不正确")[0].assertExists()
        compose.onNodeWithTag("btn-camera-save").assertIsNotEnabled()
        compose.onNodeWithTag("btn-camera-unbind").assertIsNotEnabled()
        compose.onNodeWithTag("btn-camera-preview").assertIsNotEnabled()
        compose.onNodeWithTag("btn-camera-test").assertIsEnabled()
        compose.onNodeWithText("RTSP 路径：/Streaming/Channels/102").assertExists()
    }

    @Test
    fun `摄像头密码默认隐藏且自定义码流显示路径输入框`() {
        showCamera(CameraFormState(host = "192.168.1.64", password = "Pa55word!", streamType = StreamType.CUSTOM))
        assertEquals("•".repeat(9), displayedText("field-camera-password"))
        compose.onNodeWithTag("field-camera-path").assertExists()
    }

    @Test
    fun `已激活海康摄像头使用现有账号验证并绑定`() {
        val camera = SadpCamera("test-camera", "DS-2DE", "192.0.2.10", activated = true)
        var selected: SadpCamera? = null
        showCamera(
            CameraFormState(discoveredCameras = listOf(camera), activeCameraToBind = camera),
            CameraConfigActions(onBindDiscovered = { selected = it }),
        )
        compose.onNodeWithTag("field-camera-password").assertExists()
        compose.onNodeWithText("验证并绑定").performClick()
        assertEquals(camera, selected)
    }

    @Test
    fun `摄像头表单只有连接参数通过测试后才允许保存`() {
        val form = CameraFormState(name = "门口", host = "192.168.1.64", password = "pw")
        assertFalse(form.canSave)
        val passed = form.copy(passedKey = form.connectionKey)
        assertTrue(passed.canSave)
        // 测试通过后只改名称仍可保存；改了地址或密码必须重新测试
        assertTrue(passed.copy(name = "收银台").canSave)
        assertFalse(passed.copy(host = "192.168.1.65").canSave)
        assertFalse(passed.copy(password = "other").canSave)
        assertFalse(passed.copy(streamType = StreamType.HIKVISION_MAIN).canSave)
        // 已保存且未改动连接参数的配置可以直接保存（例如只改名称）
        val saved = form.copy(savedKey = form.connectionKey, hasSavedCamera = true)
        assertTrue(saved.copy(name = "新名称").canSave)
        assertFalse(saved.copy(testing = true).canSave)
        assertEquals(554, form.toConfig().port)
        assertEquals(-1, form.copy(port = "abc").toConfig().port)
    }
}
