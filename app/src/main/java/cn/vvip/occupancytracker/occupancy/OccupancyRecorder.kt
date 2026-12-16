package cn.vvip.occupancytracker.occupancy

import cn.vvip.occupancytracker.domain.DetectorBackend

/**
 * 每秒人数统计的收口与落盘。由采集服务每秒调用一次 [tick]。
 *
 * - 每个自然秒在结束并经过宽限时间后收口，取该秒有效识别结果的中位数；没有有效结果记为 null。
 * - 每秒把当前分钟的快照写入数据库，进程异常退出最多丢失尚未收口的 1～2 秒。
 * - 进入新分钟时结束上一分钟的记录并通知上报。
 * - 系统时间跳变：向前跳过的秒保持 null；向后回拨不改写已结束的分钟。
 */
class OccupancyRecorder(
    private val sampler: OccupancySampler,
    private val repository: OccupancyRepository,
    private val graceMs: Long,
    private val onMinuteFinished: () -> Unit = {},
) {
    private var binding: RecordBinding? = null
    private var aggregator: MinuteAggregator? = null
    private var lastClosedSecond: Long? = null

    /** 启动时调用：把上次运行遗留的未结束分钟转为待上报，保证重启后能够补报。 */
    suspend fun recoverOnStart(nowMs: Long) {
        repository.finalizeMinutesBefore(minuteOf(Math.floorDiv(nowMs, 1000L)), nowMs)
        onMinuteFinished()
    }

    /**
     * @param activeBinding 当前数据归属；为 null（未绑定摄像头或正在试连新配置）时不记录。
     * @return 本次收口的最后一秒的人数；没有收口任何一秒时返回 null。
     */
    suspend fun tick(nowMs: Long, activeBinding: RecordBinding?, backend: DetectorBackend): Int? {
        val target = Math.floorDiv(nowMs - graceMs, 1000L) - 1
        if (activeBinding == null) {
            sampler.reset()
            binding = null
            aggregator = null
            lastClosedSecond = target
            finalizeIfMinuteChanged(target, nowMs)
            return null
        }

        val last = lastClosedSecond
        val bindingChanged = activeBinding != binding
        val from: Long
        when {
            bindingChanged || last == null || aggregator == null -> {
                // 仅在归属发生切换时清空采样；首次绑定时保留已有的有效识别结果。
                if (bindingChanged && binding != null) sampler.reset()
                from = target
                reload(activeBinding, target, nowMs)
            }
            target <= last -> {
                if (last - target < BACKWARD_TOLERANCE_SECONDS) return null
                // 系统时间被回拨：丢弃旧采样，从当前分钟重新开始。
                sampler.reset()
                from = target
                reload(activeBinding, target, nowMs)
            }
            target - last > MAX_CATCH_UP_SECONDS -> from = target // 时间向前跳变，中间的秒保持缺失
            else -> from = last + 1
        }

        val agg = aggregator ?: return null
        var lastValue: Int? = null
        var minuteFinished = false
        for (second in from..target) {
            lastValue = sampler.closeSecond(second)
            val update = agg.record(second, lastValue)
            if (update.finished != null) minuteFinished = true
            repository.saveOpenMinute(activeBinding, update.current, backend, nowMs)
        }
        lastClosedSecond = target
        if (minuteFinished) {
            repository.finalizeMinutesBefore(minuteOf(target), nowMs)
            onMinuteFinished()
        }
        return lastValue
    }

    private suspend fun reload(activeBinding: RecordBinding, second: Long, nowMs: Long) {
        binding = activeBinding
        repository.finalizeMinutesBefore(minuteOf(second), nowMs)
        aggregator = MinuteAggregator(repository.loadOpenMinute(activeBinding, minuteOf(second)))
        onMinuteFinished()
    }

    private suspend fun finalizeIfMinuteChanged(second: Long, nowMs: Long) {
        if (Math.floorMod(second, 60L) == 0L) {
            repository.finalizeMinutesBefore(minuteOf(second), nowMs)
            onMinuteFinished()
        }
    }

    private fun minuteOf(epochSecond: Long) = Math.floorDiv(epochSecond, 60L) * 60L

    private companion object {
        const val MAX_CATCH_UP_SECONDS = 120L
        const val BACKWARD_TOLERANCE_SECONDS = 5L
    }
}
