package cn.vvip.occupancytracker.camera

/** 指数退避：1s、2s、4s … 上限 [maxMs]。成功后调用 [reset]。 */
class Backoff(
    private val initialMs: Long = 1_000,
    private val maxMs: Long = 30_000,
) {
    var attempt: Int = 0
        private set

    fun nextDelayMs(): Long {
        val shift = attempt.coerceAtMost(20)
        attempt++
        return (initialMs shl shift).coerceIn(initialMs, maxMs)
    }

    fun reset() {
        attempt = 0
    }
}
