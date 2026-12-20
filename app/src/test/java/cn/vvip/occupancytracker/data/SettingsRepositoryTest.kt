package cn.vvip.occupancytracker.data

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.stringPreferencesKey
import cn.vvip.occupancytracker.data.settings.InvalidConfigException
import cn.vvip.occupancytracker.data.settings.SettingsRepository
import cn.vvip.occupancytracker.domain.CameraConfig
import cn.vvip.occupancytracker.domain.ServerConfig
import cn.vvip.occupancytracker.domain.StreamType
import cn.vvip.occupancytracker.testutil.ReversingCipher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class SettingsRepositoryTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val scope = TestScope(UnconfinedTestDispatcher())
    private val file: File by lazy { File(tmp.root, "settings.preferences_pb") }
    private val dataStore by lazy {
        PreferenceDataStoreFactory.create(scope = CoroutineScope(scope.coroutineContext)) { file }
    }

    private fun repository(factoryUrl: String = "", allowCleartext: Boolean = false) =
        SettingsRepository(dataStore, ReversingCipher(), factoryUrl, allowCleartext)

    private val camera = CameraConfig("", "门口", "192.168.1.64", 554, "admin", "Passw0rd!", StreamType.HIKVISION_SUB)
    private val server = ServerConfig("https://example.invalid/", "conn-1", "top-secret")

    @Test
    fun `首次启动没有任何配置并默认保持运行意愿`() = scope.runTest {
        val settings = repository().current()
        assertNull(settings.camera)
        assertNull(settings.server)
        assertTrue(settings.runIntent)
        assertEquals(4, settings.missingItems().size)
    }

    @Test
    fun `出厂预置地址在用户未配置时生效`() = scope.runTest {
        val repo = repository(factoryUrl = "https://factory.invalid/")
        assertEquals("https://factory.invalid", repo.current().effectiveServerUrl)
        repo.saveServer(server)
        assertEquals("https://example.invalid", repo.current().effectiveServerUrl)
    }

    @Test
    fun `保存后可以完整读回配置`() = scope.runTest {
        val repo = repository()
        val savedCamera = repo.saveCamera(camera)
        repo.saveServer(server)
        repo.setRunIntent(false)
        val settings = repo.current()
        assertTrue(savedCamera.cameraId.isNotBlank())
        assertEquals(savedCamera, settings.camera)
        assertEquals(ServerConfig("https://example.invalid", "conn-1", "top-secret"), settings.server)
        assertFalse(settings.runIntent)
        assertTrue(settings.missingItems().isEmpty())
    }

    @Test
    fun `密码与Secret不以明文落盘`() = scope.runTest {
        val repo = repository()
        repo.saveCamera(camera.copy(fullUrlOverride = "rtsp://admin:UrlPass99@192.168.1.64/Streaming/Channels/102"))
        repo.saveServer(server)
        val raw = String(file.readBytes(), Charsets.ISO_8859_1)
        assertFalse(raw.contains("Passw0rd!"))
        assertFalse(raw.contains("UrlPass99"))
        assertFalse(raw.contains("top-secret"))
        assertTrue(raw.contains("conn-1"))
    }

    @Test
    fun `自动激活密码可加密续用并在绑定成功后移除待绑定记录`() = scope.runTest {
        val serial = "test-camera"
        val password = camera.password
        val repo = repository()
        assertEquals(password, repo.prepareCameraPassword(serial) { password })
        assertFalse(String(file.readBytes(), Charsets.ISO_8859_1).contains(password))
        assertNull(repo.current().camera)
        assertEquals(password, repository().prepareCameraPassword(serial) { error("应复用待绑定密码") })

        val saved = repo.saveCamera(camera, sadpSerial = serial)
        assertNull(repo.pendingCameraPassword(serial))
        assertEquals(saved, repo.current().camera)
        assertEquals(saved, repo.savedCameraForSadp(serial))
        val replacement = repo.saveCamera(camera, sadpSerial = "replacement-camera")
        assertNotEquals(saved.cameraId, replacement.cameraId)
        assertNull(repo.savedCameraForSadp(serial))
    }

    @Test
    fun `保存无效配置失败时保留之前的有效配置`() = scope.runTest {
        val repo = repository()
        val savedCamera = repo.saveCamera(camera)
        repo.saveServer(server)

        try {
            repo.saveCamera(camera.copy(host = "999.999.1.1"))
            fail("应当抛出 InvalidConfigException")
        } catch (e: InvalidConfigException) {
            assertTrue(e.result.errors.isNotEmpty())
        }
        try {
            repo.saveServer(ServerConfig("http://insecure.invalid", "conn-2", "s2"))
            fail("生产构建应拒绝 http 地址")
        } catch (e: InvalidConfigException) {
            assertTrue(e.result.errors.isNotEmpty())
        }
        try {
            repo.saveServer(ServerConfig("https://example.invalid", "", ""))
            fail("应当拒绝空的连接 ID")
        } catch (e: InvalidConfigException) {
            assertEquals(2, e.result.errors.size)
        }

        val settings = repo.current()
        assertEquals(savedCamera, settings.camera)
        assertEquals("conn-1", settings.server!!.connectionId)
        assertEquals("top-secret", settings.server.connectionSecret)
    }

    @Test
    fun `更换摄像头地址后cameraId变化而改名不变`() = scope.runTest {
        val repo = repository()
        val first = repo.saveCamera(camera)
        val renamed = repo.saveCamera(camera.copy(name = "收银台", password = "other"))
        assertEquals(first.cameraId, renamed.cameraId)
        val moved = repo.saveCamera(camera.copy(host = "192.168.1.70"))
        assertNotEquals(first.cameraId, moved.cameraId)
    }

    @Test
    fun `解除绑定只清除摄像头配置`() = scope.runTest {
        val repo = repository()
        repo.saveCamera(camera)
        repo.saveServer(server)
        repo.clearCamera()
        val settings = repo.current()
        assertNull(settings.camera)
        assertEquals("conn-1", settings.server!!.connectionId)
        assertEquals(listOf("摄像头"), settings.missingItems())
    }

    @Test
    fun `密钥丢失导致无法解密时按缺少配置处理`() = scope.runTest {
        val repo = repository()
        repo.saveServer(server)
        dataStore.updateData { prefs ->
            prefs.toMutablePreferences().apply { set(stringPreferencesKey("server_secret_enc"), "corrupted") }
        }
        val settings = repo.current()
        assertEquals("", settings.server!!.connectionSecret)
        assertFalse(settings.serverReady)
        assertTrue(settings.missingItems().contains("连接 Secret"))
    }
}
