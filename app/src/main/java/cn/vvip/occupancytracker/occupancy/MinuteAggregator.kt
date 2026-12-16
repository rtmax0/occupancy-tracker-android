package cn.vvip.occupancytracker.occupancy

/** 一个自然分钟的 60 个秒级人数快照。[minuteStartEpochSecond] 为 UTC 纪元秒，必为 60 的整数倍。 */
data class MinuteSnapshot(
    val minuteStartEpochSecond: Long,
    val seconds: List<Int?>,
) {
    init {
        require(seconds.size == SECONDS_PER_MINUTE) { "分钟快照必须恰好包含 60 个元素" }
        require(Math.floorMod(minuteStartEpochSecond, 60L) == 0L) { "分钟起点必须对齐自然分钟" }
    }

    companion object {
        const val SECONDS_PER_MINUTE = 60
        fun empty(minuteStart: Long) = MinuteSnapshot(minuteStart, List<Int?>(SECONDS_PER_MINUTE) { null })
    }
}

/**
 * 把逐秒人数写入所属自然分钟的槽位。
 *
 * - 未写入的槽位保持 null（分钟中途启动、断流、时间向前跳变均如此）。
 * - 进入新的分钟时返回上一分钟的最终快照，由调用方持久化并标记为待上报。
 * - 系统时间回拨到已结束的分钟时不改写历史，只从当前分钟继续。
 */
class MinuteAggregator(initial: MinuteSnapshot? = null) {
    private var minuteStart: Long? = initial?.minuteStartEpochSecond
    private val slots: Array<Int?> = arrayOfNulls<Int?>(MinuteSnapshot.SECONDS_PER_MINUTE).also { arr ->
        initial?.seconds?.forEachIndexed { i, v -> arr[i] = v }
    }

    data class Update(
        /** 当前分钟的最新快照（需要落盘）。 */
        val current: MinuteSnapshot,
        /** 若本次写入跨入了新的分钟，则为刚结束的那一分钟的最终快照。 */
        val finished: MinuteSnapshot?,
    )

    fun record(epochSecond: Long, occupancy: Int?): Update {
        val targetMinute = Math.floorDiv(epochSecond, 60L) * 60L
        var finished: MinuteSnapshot? = null
        val currentMinute = minuteStart
        if (currentMinute != targetMinute) {
            if (currentMinute != null) finished = snapshot(currentMinute)
            slots.fill(null)
            minuteStart = targetMinute
        }
        slots[(epochSecond - targetMinute).toInt()] = occupancy
        return Update(snapshot(targetMinute), finished)
    }

    /** 当前未结束分钟的快照；尚无数据时为 null。 */
    fun current(): MinuteSnapshot? = minuteStart?.let(::snapshot)

    private fun snapshot(start: Long) = MinuteSnapshot(start, slots.toList())
}
