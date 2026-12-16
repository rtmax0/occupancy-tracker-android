package cn.vvip.occupancytracker.occupancy

/**
 * 将多帧识别结果转换为每秒人数。
 *
 * 每个采样按其视频帧的墙上时间归入对应的自然秒；收口某一秒时取该秒全部有效采样的中位数。
 * 该秒没有任何有效采样时返回 null（表示缺失），绝不返回 0，也不沿用上一秒的值。
 * 采样数为偶数时取较小的中位数，保证结果为整数且不高估人数。
 */
class OccupancySampler {
    private val samples = HashMap<Long, MutableList<Int>>()

    /** 记录一次有效识别结果。 */
    @Synchronized
    fun add(frameEpochMs: Long, count: Int) {
        require(count >= 0) { "人数不能为负" }
        samples.getOrPut(Math.floorDiv(frameEpochMs, 1000L)) { ArrayList(8) }.add(count)
    }

    /** 收口指定自然秒并返回人数；同时丢弃更早的残留采样。 */
    @Synchronized
    fun closeSecond(epochSecond: Long): Int? {
        val values = samples.remove(epochSecond)
        samples.keys.removeAll { it < epochSecond }
        if (values.isNullOrEmpty()) return null
        values.sort()
        return values[(values.size - 1) / 2]
    }

    /** 清空全部采样（断流、切换摄像头、系统时间跳变时调用）。 */
    @Synchronized
    fun reset() = samples.clear()
}
