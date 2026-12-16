package cn.vvip.occupancytracker.reporting

import cn.vvip.occupancytracker.domain.ServerConfig
import cn.vvip.occupancytracker.occupancy.MinuteRecord
import cn.vvip.occupancytracker.occupancy.MinuteSnapshot
import cn.vvip.occupancytracker.occupancy.RecordBinding
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset

class ProvisionalHttpUpstreamClientTest {
    private val server = MockWebServer()
    private lateinit var config: ServerConfig
    private val client = ProvisionalHttpUpstreamClient(zone = { ZoneId.of("Asia/Shanghai") }, nowEpochSecond = { 1_800_000_000L })

    private val minuteStart = LocalDateTime.parse("2026-12-16T01:30:00").toEpochSecond(ZoneOffset.UTC)

    private fun record(id: String = "rec-1", synthetic: Boolean = false) = MinuteRecord(
        recordId = id,
        binding = RecordBinding(config.serverUrl, config.connectionId, "cam-1"),
        snapshot = MinuteSnapshot(minuteStart, List(60) { if (it < 2) null else 3 }),
        synthetic = synthetic,
        detectorBackend = "ONNX_CPU",
        createdAtMs = (minuteStart + 60) * 1000,
        retryCount = 0,
    )

    @Before
    fun setUp() {
        server.start()
        config = ServerConfig(server.url("/base").toString(), "conn-dev", "secret-dev")
    }

    @After
    fun tearDown() {
        server.close()
    }

    @Test
    fun `提交内容包含60个秒级快照与带时区的分钟时间`() = runTest {
        server.enqueue(MockResponse.Builder().code(200).body("""{"accepted":["rec-1"],"rejected":[]}""").build())
        val result = client.submit(config, listOf(record()))
        assertEquals(UpstreamResult.Success(SubmitOutcome(setOf("rec-1"), emptyMap())), result)

        val request = server.takeRequest()
        assertEquals("/base/provisional/v1/occupancy/minutes", request.url.encodedPath)
        val bodyText = request.body!!.utf8()
        val body = Json.parseToJsonElement(bodyText).jsonObject
        assertEquals("occupancy.provisional.v1", body["schema"]!!.jsonPrimitive.content)
        val item = body["records"]!!.jsonArray.single().jsonObject
        assertEquals("2026-12-16T09:30:00+08:00", item["minute"]!!.jsonPrimitive.content)
        val seconds = item["occupancy_seconds"]!!.jsonArray
        assertEquals(60, seconds.size)
        assertEquals(JsonNull, seconds[0])
        assertEquals(3, seconds[59].jsonPrimitive.content.toInt())
        assertFalse("不得出现 entries 字段", item.containsKey("entries"))
    }

    @Test
    fun `请求使用HMAC签名且不发送Secret明文`() = runTest {
        server.enqueue(MockResponse.Builder().code(200).body("{}").build())
        assertEquals(UpstreamResult.Success(Unit), client.testConnection(config))
        val request = server.takeRequest()
        val bodyBytes = request.body!!.toByteArray()
        assertEquals("conn-dev", request.headers["X-Occupancy-Connection-Id"])
        assertEquals("1800000000", request.headers["X-Occupancy-Timestamp"])
        assertEquals(
            RequestSigner.sign("secret-dev", "POST", "/provisional/v1/connection/verify", 1_800_000_000L, bodyBytes),
            request.headers["X-Occupancy-Signature"],
        )
        val raw = request.headers.toString() + String(bodyBytes)
        assertFalse(raw.contains("secret-dev"))
    }

    @Test
    fun `签名算法与已知向量一致`() {
        // echo -n "POST\n/p\n1\n$(echo -n '{}' | sha256sum)" | openssl dgst -sha256 -hmac k
        assertEquals("44136fa355b3678a1146ad16f7e8649e94fb4fc21fe77e8310c060f61caaff8a", RequestSigner.sha256Hex("{}".toByteArray()))
        val a = RequestSigner.sign("k", "post", "/p", 1, "{}".toByteArray())
        assertEquals(a, RequestSigner.sign("k", "POST", "/p", 1, "{}".toByteArray()))
        assertEquals(64, a.length)
        assertFalse(a == RequestSigner.sign("k2", "POST", "/p", 1, "{}".toByteArray()))
        assertFalse(a == RequestSigner.sign("k", "POST", "/p", 2, "{}".toByteArray()))
    }

    @Test
    fun `HTTP状态码映射为对应的结果类型`() = runTest {
        server.enqueue(MockResponse.Builder().code(401).build())
        assertTrue(client.testConnection(config) is UpstreamResult.AuthFailed)
        server.enqueue(MockResponse.Builder().code(403).build())
        assertTrue(client.submit(config, listOf(record())) is UpstreamResult.AuthFailed)
        server.enqueue(MockResponse.Builder().code(503).build())
        assertTrue(client.submit(config, listOf(record())) is UpstreamResult.ServerError)
        server.enqueue(MockResponse.Builder().code(429).build())
        assertTrue(client.submit(config, listOf(record())) is UpstreamResult.ServerError)
        server.enqueue(MockResponse.Builder().code(422).build())
        assertTrue(client.submit(config, listOf(record())) is UpstreamResult.Rejected)
        server.enqueue(MockResponse.Builder().code(200).body("not json").build())
        assertTrue(client.submit(config, listOf(record())) is UpstreamResult.Rejected)
    }

    @Test
    fun `服务器不可达时返回Unreachable且消息不含地址`() = runTest {
        val url = config.serverUrl
        server.close()
        val result = client.testConnection(config)
        assertTrue(result is UpstreamResult.Unreachable)
        assertFalse((result as UpstreamResult.Unreachable).message.contains(url))
    }

    @Test
    fun `模拟检测数据在适配层被拒绝提交`() = runTest {
        var thrown: Throwable? = null
        try {
            client.submit(config, listOf(record(synthetic = true)))
        } catch (e: IllegalArgumentException) {
            thrown = e
        }
        assertTrue(thrown is IllegalArgumentException)
        assertEquals(0, server.requestCount)
    }
}
