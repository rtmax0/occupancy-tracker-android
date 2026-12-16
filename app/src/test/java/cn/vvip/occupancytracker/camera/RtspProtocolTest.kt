package cn.vvip.occupancytracker.camera

import cn.vvip.occupancytracker.camera.rtsp.AuthChallenge
import cn.vvip.occupancytracker.camera.rtsp.RtspAuthenticator
import cn.vvip.occupancytracker.camera.rtsp.RtspTarget
import cn.vvip.occupancytracker.camera.rtsp.SdpParser
import cn.vvip.occupancytracker.camera.rtsp.VideoCodec
import cn.vvip.occupancytracker.camera.rtsp.redactCredentials
import cn.vvip.occupancytracker.domain.CameraConfig
import cn.vvip.occupancytracker.domain.StreamType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class RtspProtocolTest {
    private fun config(
        host: String = "192.168.1.64",
        port: Int = 554,
        streamType: StreamType = StreamType.HIKVISION_SUB,
        customPath: String = "",
        fullUrl: String = "",
    ) = CameraConfig("cam", "门口", host, port, "admin", "s3cret!", streamType, customPath, fullUrl)

    @Test
    fun `海康子码流与主码流使用默认路径`() {
        assertEquals("rtsp://192.168.1.64:554/Streaming/Channels/102", RtspTarget.from(config()).requestUrl)
        assertEquals(
            "rtsp://192.168.1.64:554/Streaming/Channels/101",
            RtspTarget.from(config(streamType = StreamType.HIKVISION_MAIN)).requestUrl,
        )
    }

    @Test
    fun `自定义路径自动补全前导斜杠`() {
        val target = RtspTarget.from(config(streamType = StreamType.CUSTOM, customPath = "live/ch1", port = 8554))
        assertEquals("rtsp://192.168.1.64:8554/live/ch1", target.requestUrl)
    }

    @Test
    fun `请求地址中不包含用户名和密码`() {
        val target = RtspTarget.from(config(fullUrl = "rtsp://user:p%40ss@10.0.0.8/h264/ch1/sub/av_stream?x=1"))
        assertEquals("rtsp://10.0.0.8:554/h264/ch1/sub/av_stream?x=1", target.requestUrl)
        assertEquals("user", target.username)
        assertEquals("p@ss", target.password)
        assertFalse(target.requestUrl.contains("user"))
    }

    @Test
    fun `无效地址被识别为地址无效`() {
        val invalid = listOf(
            config(host = ""),
            config(host = "192.168.1"),
            config(host = "300.1.1.1"),
            config(host = "bad host"),
            config(port = 70000),
            config(streamType = StreamType.CUSTOM, customPath = ""),
            config(fullUrl = "http://10.0.0.8/stream"),
            config(fullUrl = "rtsp://"),
        )
        for (c in invalid) {
            val e = assertThrows(CameraException::class.java) { RtspTarget.from(c) }
            assertEquals(CameraError.INVALID_ADDRESS, e.error)
        }
        assertTrue(RtspTarget.isValidHost("camera-01.lan"))
    }

    @Test
    fun `日志脱敏会去除URL中的凭据`() {
        assertEquals(
            "连接 rtsp://***@192.168.1.64:554/Streaming/Channels/102 失败",
            redactCredentials("连接 rtsp://admin:s3cret!@192.168.1.64:554/Streaming/Channels/102 失败"),
        )
    }

    @Test
    fun `Digest认证响应符合RFC2617示例`() {
        val challenge = AuthChallenge.parse(
            "Digest realm=\"testrealm@host.com\", qop=\"auth,auth-int\", " +
                "nonce=\"dcd98b7102dd2f0e8b11d0f600bfb0c093\", opaque=\"5ccc069c403ebaf9f0171e9517f40e41\"",
        )!!
        val header = RtspAuthenticator("Mufasa", "Circle Of Life", challenge, cnonce = "0a4f113b")
            .authorization("GET", "/dir/index.html")
        assertTrue(header.contains("response=\"6629fae49393a05397450978507c4ef1\""))
        assertTrue(header.contains("nc=00000001"))
        assertTrue(header.contains("opaque=\"5ccc069c403ebaf9f0171e9517f40e41\""))
    }

    @Test
    fun `无qop的Digest与Basic认证`() {
        val digest = AuthChallenge.parse("Digest realm=\"IP Camera(G1234)\", nonce=\"abc123\", stale=\"FALSE\"")!!
        val header = RtspAuthenticator("admin", "12345", digest).authorization("DESCRIBE", "rtsp://192.168.1.64:554/Streaming/Channels/102")
        // md5(md5("admin:IP Camera(G1234):12345"):abc123:md5("DESCRIBE:rtsp://..."))
        assertTrue(header.startsWith("Digest username=\"admin\", realm=\"IP Camera(G1234)\", nonce=\"abc123\""))
        assertFalse(header.contains("qop="))
        assertTrue(Regex("response=\"[0-9a-f]{32}\"").containsMatchIn(header))

        val basic = AuthChallenge.parse("Basic realm=\"cam\"")!!
        assertEquals("Basic YWRtaW46MTIzNDU=", RtspAuthenticator("admin", "12345", basic).authorization("DESCRIBE", "x"))
        assertTrue(AuthChallenge.choose(listOf("Basic realm=\"cam\"", "Digest realm=\"cam\", nonce=\"n\""))!!.isDigest)
    }

    @Test
    fun `解析海康风格的H265 SDP`() {
        val sdp = """
            v=0
            o=- 1700000000000000 1700000000000000 IN IP4 192.168.1.64
            s=Media Presentation
            a=control:rtsp://192.168.1.64:554/Streaming/Channels/102/
            m=video 0 RTP/AVP 96
            a=recvonly
            a=control:rtsp://192.168.1.64:554/Streaming/Channels/102/trackID=1
            a=rtpmap:96 H265/90000
            a=fmtp:96 sprop-vps=QAEMAf//AWAAAAMAsAAAAwAAAwBarAk=; sprop-sps=QgEBAWAAAAMAsAAAAwAAAwBaoAWCAeFja5JFL83BQYFBAAADAAEAAAMADKE=; sprop-pps=RAHA8vA8kAA=
            m=audio 0 RTP/AVP 8
            a=control:rtsp://192.168.1.64:554/Streaming/Channels/102/trackID=2
            a=rtpmap:8 PCMA/8000
        """.trimIndent()
        val info = SdpParser.parse(sdp)
        val track = info.videoTrack
        assertNotNull(track)
        assertEquals(VideoCodec.H265, track!!.codec)
        assertEquals(96, track.payloadType)
        assertEquals("rtsp://192.168.1.64:554/Streaming/Channels/102/trackID=1", track.control)
        assertEquals(3, track.parameterSets.size)
        assertEquals(0x40, track.parameterSets[0][0].toInt())
    }

    @Test
    fun `解析H264 SDP与相对control地址`() {
        val sdp = "v=0\r\nm=video 0 RTP/AVP 96\r\na=rtpmap:96 H264/90000\r\n" +
            "a=fmtp:96 packetization-mode=1;profile-level-id=420029;sprop-parameter-sets=Z0IAKeKQFAe2AtwEBAaQeJEV,aM48gA==\r\n" +
            "a=control:trackID=1\r\n"
        val track = SdpParser.parse(sdp).videoTrack!!
        assertEquals(VideoCodec.H264, track.codec)
        assertEquals(2, track.parameterSets.size)
        assertEquals(7, track.parameterSets[0][0].toInt() and 0x1F)
        assertEquals("rtsp://h/a/trackID=1", SdpParser.resolveControl("rtsp://h/a/", track.control))
        assertEquals("rtsp://h/a/trackID=1", SdpParser.resolveControl("rtsp://h/a", track.control))
    }

    @Test
    fun `不支持的视频编码会被单独标记`() {
        val info = SdpParser.parse("v=0\nm=video 0 RTP/AVP 26\na=rtpmap:26 JPEG/90000\na=control:track1\n")
        assertNull(info.videoTrack)
        assertEquals("JPEG", info.unsupportedVideoCodec)
    }

    @Test
    fun `退避间隔指数增长并有上限`() {
        val backoff = Backoff(initialMs = 1_000, maxMs = 30_000)
        assertEquals(listOf(1_000L, 2_000L, 4_000L, 8_000L, 16_000L, 30_000L, 30_000L), List(7) { backoff.nextDelayMs() })
        backoff.reset()
        assertEquals(1_000L, backoff.nextDelayMs())
    }
}
