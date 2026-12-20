package cn.vvip.occupancytracker.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamLagTrackerTest {
    /** 以 [fps] 的码流、每帧实际间隔 [arrivalIntervalMs] 毫秒到达，连续 [frames] 帧后的落后时长。 */
    private fun lagAfter(frames: Int, fps: Int, arrivalIntervalMs: Long, startTimestamp: Long = 0): Long {
        val tracker = StreamLagTracker()
        var lag = 0L
        for (i in 0 until frames) {
            lag = tracker.onFrame((startTimestamp + i * 90_000L / fps) and 0xFFFFFFFFL, 1_000 + i * arrivalIntervalMs)
        }
        return lag
    }

    @Test
    fun `按码流节奏到达时不算落后`() {
        assertEquals(0, lagAfter(frames = 200, fps = 8, arrivalIntervalMs = 125))
    }

    @Test
    fun `处理比码流慢时落后时长持续增长`() {
        // 8 fps 的码流每帧花 139 毫秒处理：每帧多落后约 14 毫秒
        val lag = lagAfter(frames = 100, fps = 8, arrivalIntervalMs = 139)
        assertTrue("落后约 1.3 秒，实际 $lag", lag in 1_200..1_400)
    }

    @Test
    fun `摄像头与本机的时钟偏差不会被当成落后`() {
        // 每帧多 0.1 毫秒，相当于 800 ppm 的时钟偏差，持续 10 分钟
        val tracker = StreamLagTracker()
        var worst = 0L
        for (i in 0 until 4_800) {
            worst = maxOf(worst, tracker.onFrame(i * 11_250L, 1_000 + i * 125L + i / 10))
        }
        assertTrue("时钟偏差应被基线吸收，实际最大 $worst", worst < 50)
    }

    @Test
    fun `RTP时间戳回绕不影响估算`() {
        assertEquals(0, lagAfter(frames = 50, fps = 8, arrivalIntervalMs = 125, startTimestamp = 0xFFFFFFFFL - 100_000))
    }

    @Test
    fun `追上码流后落后时长回到零附近`() {
        val tracker = StreamLagTracker()
        var arrival = 1_000L
        var lag = 0L
        for (i in 0 until 60) {
            // 前 30 帧每帧 200 毫秒，之后以 20 毫秒一帧的速度追赶，追上后恢复正常节奏
            arrival += if (i < 30) 200 else maxOf(20, (1_000 + i * 125L) - arrival)
            lag = tracker.onFrame(i * 11_250L, arrival)
        }
        assertTrue("追上后应不再落后，实际 $lag", lag < 100)
    }
}
