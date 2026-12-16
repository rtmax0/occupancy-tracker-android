package cn.vvip.occupancytracker.occupancy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneOffset

class MinuteAggregatorTest {
    private fun epoch(text: String) = LocalDateTime.parse(text).toEpochSecond(ZoneOffset.UTC)

    @Test
    fun `一分钟恰好包含60个快照且下标对应秒数`() {
        val agg = MinuteAggregator()
        val start = epoch("2026-12-16T09:30:00")
        var last: MinuteAggregator.Update? = null
        for (s in 0 until 60) last = agg.record(start + s, s % 5)
        val current = last!!.current
        assertEquals(60, current.seconds.size)
        assertEquals(start, current.minuteStartEpochSecond)
        assertEquals(0, current.seconds[0])
        assertEquals(4, current.seconds[59])
        assertNull(last.finished)
    }

    @Test
    fun `分钟中途启动时之前的秒为null`() {
        val agg = MinuteAggregator()
        val start = epoch("2026-12-16T09:30:00")
        val update = agg.record(start + 42, 3)
        assertEquals(List<Int?>(42) { null }, update.current.seconds.take(42))
        assertEquals(3, update.current.seconds[42])
        assertEquals(List<Int?>(17) { null }, update.current.seconds.drop(43))
    }

    @Test
    fun `跨分钟时返回上一分钟的最终快照`() {
        val agg = MinuteAggregator()
        val start = epoch("2026-12-16T09:30:00")
        agg.record(start + 58, 2)
        agg.record(start + 59, 3)
        val update = agg.record(start + 60, 4)
        val finished = update.finished
        assertNotNull(finished)
        assertEquals(start, finished!!.minuteStartEpochSecond)
        assertEquals(2, finished.seconds[58])
        assertEquals(3, finished.seconds[59])
        assertEquals(start + 60, update.current.minuteStartEpochSecond)
        assertEquals(4, update.current.seconds[0])
        assertNull(update.current.seconds[1])
    }

    @Test
    fun `跨小时与跨日的分钟起点正确`() {
        val agg = MinuteAggregator()
        agg.record(epoch("2026-12-16T23:59:59"), 1)
        val update = agg.record(epoch("2026-12-17T00:00:00"), 2)
        assertEquals(epoch("2026-12-16T23:59:00"), update.finished!!.minuteStartEpochSecond)
        assertEquals(epoch("2026-12-17T00:00:00"), update.current.minuteStartEpochSecond)
        assertEquals(2, update.current.seconds[0])

        val hour = MinuteAggregator()
        hour.record(epoch("2026-12-16T09:59:30"), 5)
        val next = hour.record(epoch("2026-12-16T10:00:10"), 6)
        assertEquals(epoch("2026-12-16T09:59:00"), next.finished!!.minuteStartEpochSecond)
        assertEquals(6, next.current.seconds[10])
    }

    @Test
    fun `断流的秒记录为null并与0区分`() {
        val agg = MinuteAggregator()
        val start = epoch("2026-12-16T09:30:00")
        agg.record(start, 0)
        val update = agg.record(start + 1, null)
        assertEquals(0, update.current.seconds[0])
        assertNull(update.current.seconds[1])
    }

    @Test
    fun `可以从已落盘的快照恢复并继续写入`() {
        val start = epoch("2026-12-16T09:30:00")
        val saved = MinuteSnapshot(start, List(60) { if (it < 10) 2 else null })
        val agg = MinuteAggregator(saved)
        val update = agg.record(start + 20, 5)
        assertEquals(2, update.current.seconds[9])
        assertNull(update.current.seconds[15])
        assertEquals(5, update.current.seconds[20])
        assertNull(update.finished)
    }

    @Test
    fun `快照元素数量不是60时拒绝构造`() {
        assertThrows(IllegalArgumentException::class.java) { MinuteSnapshot(0, List(59) { 0 }) }
        assertThrows(IllegalArgumentException::class.java) { MinuteSnapshot(30, List(60) { 0 }) }
    }
}
