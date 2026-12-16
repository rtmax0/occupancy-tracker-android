package cn.vvip.occupancytracker.camera

import cn.vvip.occupancytracker.camera.rtsp.RtpDepacketizer
import cn.vvip.occupancytracker.camera.rtsp.VideoCodec
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RtpDepacketizerTest {
    private val sc = byteArrayOf(0, 0, 0, 1)

    private fun rtp(timestamp: Int, marker: Boolean, payload: ByteArray, seq: Int = 0): ByteArray {
        val header = byteArrayOf(
            0x80.toByte(), ((if (marker) 0x80 else 0) or 96).toByte(),
            (seq shr 8).toByte(), seq.toByte(),
            (timestamp shr 24).toByte(), (timestamp shr 16).toByte(), (timestamp shr 8).toByte(), timestamp.toByte(),
            0, 0, 0, 1,
        )
        return header + payload
    }

    private fun bytes(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }

    @Test
    fun `H264单NAL包在marker处输出一帧`() {
        val d = RtpDepacketizer(VideoCodec.H264)
        val unit = d.onPacket(rtp(1000, true, bytes(0x41, 1, 2, 3)))
        assertNotNull(unit)
        assertArrayEquals(sc + bytes(0x41, 1, 2, 3), unit!!.data)
        assertFalse(unit.isKeyFrame)
        assertEquals(1000L, unit.rtpTimestamp)
    }

    @Test
    fun `H264的STAP-A与FU-A重组为带起始码的关键帧`() {
        val d = RtpDepacketizer(VideoCodec.H264)
        // STAP-A：SPS(0x67 0xAA) + PPS(0x68 0xBB)
        assertNull(d.onPacket(rtp(2000, false, bytes(24, 0, 2, 0x67, 0xAA, 0, 2, 0x68, 0xBB))))
        // FU-A：IDR（类型 5，NRI=3）分三片
        assertNull(d.onPacket(rtp(2000, false, bytes(0x7C, 0x85, 1, 2))))
        assertNull(d.onPacket(rtp(2000, false, bytes(0x7C, 0x05, 3, 4))))
        val unit = d.onPacket(rtp(2000, true, bytes(0x7C, 0x45, 5, 6)))
        assertNotNull(unit)
        assertTrue(unit!!.isKeyFrame)
        assertArrayEquals(
            sc + bytes(0x67, 0xAA) + sc + bytes(0x68, 0xBB) + sc + bytes(0x65, 1, 2, 3, 4, 5, 6),
            unit.data,
        )
    }

    @Test
    fun `H265的FU分片重组并识别关键帧`() {
        val d = RtpDepacketizer(VideoCodec.H265)
        // FU：PayloadHdr 类型 49 (0x62 0x01)，FU header S=1 类型 19 (IDR_W_RADL)
        assertNull(d.onPacket(rtp(3000, false, bytes(0x62, 0x01, 0x80 or 19, 9, 8))))
        val unit = d.onPacket(rtp(3000, true, bytes(0x62, 0x01, 0x40 or 19, 7)))
        assertNotNull(unit)
        assertTrue(unit!!.isKeyFrame)
        // 还原的 NAL 头：类型 19 → (19 shl 1)=0x26，第二字节 0x01
        assertArrayEquals(sc + bytes(0x26, 0x01, 9, 8, 7), unit.data)
    }

    @Test
    fun `H265聚合包拆分为多个NAL`() {
        val d = RtpDepacketizer(VideoCodec.H265)
        // AP：类型 48 (0x60 0x01)，含 VPS(0x40 0x01 0xAA) 与 SPS(0x42 0x01 0xBB)
        val unit = d.onPacket(rtp(4000, true, bytes(0x60, 0x01, 0, 3, 0x40, 0x01, 0xAA, 0, 3, 0x42, 0x01, 0xBB)))
        assertArrayEquals(sc + bytes(0x40, 0x01, 0xAA) + sc + bytes(0x42, 0x01, 0xBB), unit!!.data)
        assertFalse(unit.isKeyFrame)
    }

    @Test
    fun `没有marker时以时间戳变化作为帧边界`() {
        val d = RtpDepacketizer(VideoCodec.H264)
        assertNull(d.onPacket(rtp(5000, false, bytes(0x41, 1))))
        val unit = d.onPacket(rtp(8000, false, bytes(0x41, 2)))
        assertArrayEquals(sc + bytes(0x41, 1), unit!!.data)
        assertEquals(5000L, unit.rtpTimestamp)
    }

    @Test
    fun `畸形或过短的包被忽略而不抛异常`() {
        val d = RtpDepacketizer(VideoCodec.H265)
        assertNull(d.onPacket(ByteArray(5)))
        assertNull(d.onPacket(rtp(1, true, ByteArray(0))))
        assertNull(d.onPacket(rtp(1, false, bytes(0x62))))
        assertNull(RtpDepacketizer(VideoCodec.H264).onPacket(rtp(1, false, bytes(24, 0, 9, 1))))
    }
}
