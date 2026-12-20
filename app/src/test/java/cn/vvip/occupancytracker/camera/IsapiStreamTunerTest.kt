package cn.vvip.occupancytracker.camera

import cn.vvip.occupancytracker.camera.isapi.IsapiException
import cn.vvip.occupancytracker.camera.isapi.IsapiStreamTuner
import cn.vvip.occupancytracker.camera.isapi.IsapiStreamXml
import cn.vvip.occupancytracker.camera.isapi.StreamCapabilities
import cn.vvip.occupancytracker.camera.isapi.StreamProfile
import cn.vvip.occupancytracker.domain.CameraConfig
import cn.vvip.occupancytracker.domain.StreamType
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class IsapiStreamTunerTest {
    private val server = MockWebServer()
    private val camera = CameraConfig(
        cameraId = "cam", name = "测试", host = "192.0.2.10", username = "admin", password = "example-password",
        streamType = StreamType.HIKVISION_MAIN,
    )
    private lateinit var tuner: IsapiStreamTuner

    private val capabilities = """
        <StreamingChannel version="2.0" xmlns="http://www.hikvision.com/ver20/XMLSchema">
        <Video>
        <videoResolutionWidth opt="1920,1280,960">1920</videoResolutionWidth>
        <videoResolutionHeight opt="1080,720,540">1080</videoResolutionHeight>
        <maxFrameRate opt="2500,1500,1000,800,400,200">400</maxFrameRate>
        </Video>
        </StreamingChannel>
    """.trimIndent()

    private val channel = """
        <StreamingChannel version="2.0" xmlns="http://www.hikvision.com/ver20/XMLSchema">
        <id>101</id>
        <Video>
        <videoCodecType>H.265</videoCodecType>
        <videoResolutionWidth>1920</videoResolutionWidth>
        <videoResolutionHeight>1080</videoResolutionHeight>
        <maxFrameRate>400</maxFrameRate>
        <GovLength>8</GovLength>
        </Video>
        </StreamingChannel>
    """.trimIndent()

    @Before
    fun setUp() {
        server.start()
        tuner = IsapiStreamTuner(baseUrl = { server.url("/").toString().trimEnd('/') })
    }

    @After
    fun tearDown() {
        server.close()
    }

    private fun ok(body: String) = MockResponse.Builder().code(200).body(body).build()

    @Test
    fun `能力表中宽高按下标配对并解析帧率`() {
        val caps = IsapiStreamXml.parseCapabilities(capabilities)
        assertEquals(listOf(1920 to 1080, 1280 to 720, 960 to 540), caps.resolutions)
        assertEquals(listOf(2500, 1500, 1000, 800, 400, 200), caps.frameRates)
    }

    @Test
    fun `宽高可选值数量不一致时不猜测分辨率`() {
        val broken = capabilities.replace("opt=\"1080,720,540\"", "opt=\"1080,720\"")
        assertTrue(IsapiStreamXml.parseCapabilities(broken).resolutions.isEmpty())
    }

    @Test
    fun `优先选择与模型输入一致的分辨率和刚好满足需求的帧率`() {
        val caps = IsapiStreamXml.parseCapabilities(capabilities)
        val chosen = IsapiStreamXml.choose(caps, StreamProfile(1920, 1080, 400), 960, 544, 800)
        assertEquals(StreamProfile(960, 540, 800), chosen)
    }

    @Test
    fun `没有一致的分辨率时选能覆盖模型输入的最小分辨率`() {
        val caps = StreamCapabilities(listOf(1920 to 1080, 1280 to 720, 704 to 576), listOf(2500))
        assertEquals(1280 to 720, IsapiStreamXml.choose(caps, StreamProfile(1920, 1080, 2500), 960, 544, 800).let { it.width to it.height })
    }

    @Test
    fun `都无法覆盖时选有效像素最多的分辨率而不是面积最大的`() {
        val caps = StreamCapabilities(listOf(704 to 576, 768 to 432, 640 to 360), listOf(1500))
        assertEquals(768 to 432, IsapiStreamXml.choose(caps, StreamProfile(640, 360, 1500), 960, 544, 800).let { it.width to it.height })
    }

    @Test
    fun `帧率取不低于需求的最小值且达不到需求时取最大值`() {
        val caps = StreamCapabilities(listOf(960 to 540), listOf(1500, 800, 600, 400, 200))
        assertEquals(600, IsapiStreamXml.choose(caps, StreamProfile(960, 540, 1500), 960, 544, 500).frameRate)
        val slow = StreamCapabilities(listOf(960 to 540), listOf(400, 200))
        assertEquals(400, IsapiStreamXml.choose(slow, StreamProfile(960, 540, 200), 960, 544, 800).frameRate)
    }

    @Test
    fun `改写配置时只替换分辨率和帧率`() {
        val updated = IsapiStreamXml.withProfile(channel, StreamProfile(960, 540, 800))
        assertEquals(StreamProfile(960, 540, 800), IsapiStreamXml.parseProfile(updated))
        assertEquals(
            channel.replace(">1920<", ">960<").replace(">1080<", ">540<").replace(">400<", ">800<"),
            updated,
        )
    }

    @Test
    fun `经过Digest认证后读取能力并写回调整后的配置`() {
        server.enqueue(
            MockResponse.Builder().code(401)
                .addHeader("WWW-Authenticate", "Digest qop=\"auth\", realm=\"IP Camera\", nonce=\"abc123\"").build(),
        )
        server.enqueue(ok(capabilities))
        server.enqueue(ok(channel))
        server.enqueue(ok("<ResponseStatus><statusCode>1</statusCode></ResponseStatus>"))

        val outcome = tuner.tune(camera, 960, 544, 8)

        assertTrue(outcome.changed)
        assertFalse("日志摘要不得包含密码", outcome.summary.contains("example-password"))
        assertNull(server.takeRequest().headers["Authorization"])
        val capsRequest = server.takeRequest()
        assertEquals("/ISAPI/Streaming/channels/101/capabilities", capsRequest.url.encodedPath)
        assertTrue(capsRequest.headers["Authorization"]!!.startsWith("Digest username=\"admin\""))
        assertEquals("/ISAPI/Streaming/channels/101", server.takeRequest().url.encodedPath)
        val put = server.takeRequest()
        assertEquals("PUT", put.method)
        assertEquals(StreamProfile(960, 540, 800), IsapiStreamXml.parseProfile(put.body!!.utf8()))
        assertFalse(put.body!!.utf8().contains("example-password"))
    }

    @Test
    fun `码流已符合需求时不写摄像头配置`() {
        server.enqueue(ok(capabilities))
        server.enqueue(ok(channel.replace(">1920<", ">960<").replace(">1080<", ">540<").replace(">400<", ">800<")))

        assertFalse(tuner.tune(camera, 960, 544, 8).changed)
        assertEquals(2, server.requestCount)
    }

    @Test
    fun `密码错误时报告失败且不写配置`() {
        repeat(2) {
            server.enqueue(
                MockResponse.Builder().code(401)
                    .addHeader("WWW-Authenticate", "Digest realm=\"IP Camera\", nonce=\"abc123\"").build(),
            )
        }
        assertThrows(IsapiException::class.java) { tuner.tune(camera, 960, 544, 8) }
        assertEquals(2, server.requestCount)
    }

    @Test
    fun `自定义完整地址或非海康路径不做适配`() {
        assertFalse(tuner.tune(camera.copy(fullUrlOverride = "rtsp://192.0.2.10/live"), 960, 544, 8).changed)
        assertFalse(tuner.tune(camera.copy(streamType = StreamType.CUSTOM, customPath = "/live/main"), 960, 544, 8).changed)
        assertEquals(0, server.requestCount)
    }
}
