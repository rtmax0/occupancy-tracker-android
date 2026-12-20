package cn.vvip.occupancytracker.camera.rtsp

/**
 * 把 32 位 RTP 时间戳（90 kHz，约 13 小时回绕一次，起点随机）展开为从 0 开始、单调递增的微秒时间，
 * 用作解码器的显示时间戳。长期运行时直接使用原始时间戳会在回绕瞬间出现时间倒退。
 */
class RtpTimeline {
    private var lastTimestamp = -1L
    private var ticks = 0L

    fun presentationTimeUs(rtpTimestamp: Long): Long {
        // 按有符号 32 位差值累加，回绕时差值仍是正的一小步。
        if (lastTimestamp >= 0) ticks += (rtpTimestamp - lastTimestamp).toInt()
        lastTimestamp = rtpTimestamp
        return ticks * 1_000_000L / 90_000L
    }
}
