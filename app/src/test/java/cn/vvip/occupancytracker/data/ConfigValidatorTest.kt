package cn.vvip.occupancytracker.data

import cn.vvip.occupancytracker.data.settings.ConfigValidator
import cn.vvip.occupancytracker.domain.AppSettings
import cn.vvip.occupancytracker.domain.CameraConfig
import cn.vvip.occupancytracker.domain.ServerConfig
import cn.vvip.occupancytracker.domain.StreamType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ConfigValidatorTest {
    private val camera = CameraConfig("id-1", "门口", "192.168.1.64", 554, "admin", "pw", StreamType.HIKVISION_SUB)

    @Test
    fun `生产构建拒绝http地址而开发构建允许`() {
        val config = ServerConfig("http://10.0.2.2:8787", "dev-conn", "dev-secret")
        assertFalse(ConfigValidator.validateServer(config, allowCleartext = false).isValid)
        assertTrue(ConfigValidator.validateServer(config, allowCleartext = true).isValid)
        assertTrue(ConfigValidator.validateServer(config.copy(serverUrl = "https://example.invalid"), false).isValid)
    }

    @Test
    fun `服务器配置缺少字段时逐项报错`() {
        val result = ConfigValidator.validateServer(ServerConfig("", " ", ""), allowCleartext = false)
        assertEquals(
            setOf(ConfigValidator.FIELD_SERVER_URL, ConfigValidator.FIELD_CONNECTION_ID, ConfigValidator.FIELD_CONNECTION_SECRET),
            result.errors.keys,
        )
        assertFalse(ConfigValidator.validateServer(ServerConfig("ftp://x", "a", "b"), true).isValid)
        assertFalse(ConfigValidator.validateServer(ServerConfig("https://u:p@host", "a", "b"), true).isValid)
        assertFalse(ConfigValidator.validateServer(ServerConfig("not a url", "a", "b"), true).isValid)
    }

    @Test
    fun `摄像头配置校验名称与地址`() {
        assertTrue(ConfigValidator.validateCamera(camera).isValid)
        val result = ConfigValidator.validateCamera(camera.copy(name = "", host = "999.1.1.1"))
        assertEquals(setOf(ConfigValidator.FIELD_CAMERA_NAME, ConfigValidator.FIELD_CAMERA_ADDRESS), result.errors.keys)
    }

    @Test
    fun `取流地址不变时沿用cameraId而更换地址后生成新的`() {
        val renamed = camera.copy(cameraId = "", name = "收银台", password = "new")
        assertEquals("id-1", ConfigValidator.resolveCameraId(camera, renamed) { "id-2" })
        assertEquals("id-2", ConfigValidator.resolveCameraId(camera, camera.copy(host = "192.168.1.65")) { "id-2" })
        assertEquals("id-2", ConfigValidator.resolveCameraId(camera, camera.copy(streamType = StreamType.HIKVISION_MAIN)) { "id-2" })
        assertEquals("id-2", ConfigValidator.resolveCameraId(null, camera) { "id-2" })
        assertNotEquals(ConfigValidator.resolveCameraId(null, camera), ConfigValidator.resolveCameraId(null, camera))
    }

    @Test
    fun `未完成配置时列出缺少的配置项`() {
        assertEquals(listOf("上游服务器地址", "连接 ID", "连接 Secret", "摄像头"), AppSettings().missingItems())
        assertEquals(listOf("连接 ID", "连接 Secret", "摄像头"), AppSettings(factoryServerUrl = "https://example.invalid").missingItems())
        val complete = AppSettings(camera = camera, server = ServerConfig("https://example.invalid", "c", "s"))
        assertTrue(complete.missingItems().isEmpty())
        assertTrue(complete.serverReady)
    }

    @Test
    fun `用户保存的服务器地址优先于出厂预置地址`() {
        val factoryOnly = AppSettings(factoryServerUrl = "https://factory.invalid")
        assertEquals("https://factory.invalid", factoryOnly.effectiveServerUrl)
        val user = factoryOnly.copy(server = ServerConfig("https://user.invalid", "c", "s"))
        assertEquals("https://user.invalid", user.effectiveServerUrl)
    }
}
