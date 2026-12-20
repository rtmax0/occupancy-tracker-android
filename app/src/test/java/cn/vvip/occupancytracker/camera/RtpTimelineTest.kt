package cn.vvip.occupancytracker.camera

import cn.vvip.occupancytracker.camera.rtsp.RtpTimeline
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RtpTimelineTest {
    @Test
    fun `从零开始按帧间隔递增`() {
        val timeline = RtpTimeline()
        assertEquals(0, timeline.presentationTimeUs(123_456))
        assertEquals(100_000, timeline.presentationTimeUs(123_456 + 9_000))
        assertEquals(200_000, timeline.presentationTimeUs(123_456 + 18_000))
    }

    @Test
    fun `时间戳回绕时显示时间继续递增`() {
        val timeline = RtpTimeline()
        var last = timeline.presentationTimeUs(0xFFFFFFFFL - 20_000)
        for (i in 1..10) {
            val wrapped = (0xFFFFFFFFL - 20_000 + i * 9_000L) and 0xFFFFFFFFL
            val now = timeline.presentationTimeUs(wrapped)
            assertTrue("第 $i 帧不应倒退：$last -> $now", now > last)
            assertEquals(i * 100_000L, now)
            last = now
        }
    }
}
