package cn.vvip.occupancytracker.camera

/**
 * 估算采集线程落后于实时的程度：比较相邻帧的 RTP 时间戳间隔与到达时间间隔，
 * 处理速度跟不上码流时，帧会在摄像头和网络缓冲里排队，到达时间相对媒体时间不断推迟。
 *
 * 基线取历史最小偏移，并允许以 [driftMsPerSecond] 的速度缓慢上移，用来吸收摄像头与本机的时钟偏差；
 * 真实的积压增长远快于这个速度，不会被吸收掉。
 */
class StreamLagTracker(private val driftMsPerSecond: Double = 2.0) {
    private var lastTimestamp = 0L
    private var lastArrivalMs = 0L
    private var mediaMs = 0.0
    private var baselineMs = 0.0
    private var started = false

    /** 记录一帧的 RTP 时间戳（90 kHz）与到达时刻，返回当前落后的毫秒数（不小于 0）。 */
    fun onFrame(rtpTimestamp: Long, arrivalMs: Long): Long {
        if (!started) {
            started = true
            lastTimestamp = rtpTimestamp
            lastArrivalMs = arrivalMs
            baselineMs = arrivalMs.toDouble()
            return 0
        }
        // RTP 时间戳为 32 位，按有符号差值处理回绕。
        mediaMs += (rtpTimestamp - lastTimestamp).toInt() / 90.0
        lastTimestamp = rtpTimestamp
        val offset = arrivalMs - mediaMs
        baselineMs = minOf(offset, baselineMs + driftMsPerSecond * (arrivalMs - lastArrivalMs) / 1000.0)
        lastArrivalMs = arrivalMs
        return (offset - baselineMs).toLong()
    }
}
