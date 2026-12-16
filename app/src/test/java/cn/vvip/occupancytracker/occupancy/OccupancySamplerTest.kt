package cn.vvip.occupancytracker.occupancy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class OccupancySamplerTest {
    private val sampler = OccupancySampler()

    @Test
    fun `当秒多次识别结果取中位数`() {
        listOf(3, 3, 9, 3, 4).forEachIndexed { i, c -> sampler.add(10_000L + i * 200, c) }
        assertEquals(3, sampler.closeSecond(10))
    }

    @Test
    fun `偶数个采样取较小的中位数`() {
        listOf(2, 4, 3, 5).forEachIndexed { i, c -> sampler.add(10_000L + i * 200, c) }
        assertEquals(3, sampler.closeSecond(10))
    }

    @Test
    fun `正常识别到无人时结果为0`() {
        repeat(5) { sampler.add(20_000L + it * 200, 0) }
        assertEquals(0, sampler.closeSecond(20))
    }

    @Test
    fun `没有有效识别结果时为null而不是0`() {
        assertNull(sampler.closeSecond(30))
    }

    @Test
    fun `不会用上一秒的人数填充断流的秒`() {
        sampler.add(40_500, 6)
        assertEquals(6, sampler.closeSecond(40))
        assertNull(sampler.closeSecond(41))
        assertNull(sampler.closeSecond(42))
    }

    @Test
    fun `采样按帧时间归入各自的自然秒`() {
        sampler.add(50_999, 1)
        sampler.add(51_000, 7)
        assertEquals(1, sampler.closeSecond(50))
        assertEquals(7, sampler.closeSecond(51))
    }

    @Test
    fun `收口后迟到的旧采样被丢弃`() {
        sampler.add(60_100, 2)
        assertEquals(2, sampler.closeSecond(60))
        sampler.add(59_900, 9)
        assertNull(sampler.closeSecond(61))
        assertNull(sampler.closeSecond(59))
    }

    @Test
    fun `重置后不保留任何采样`() {
        sampler.add(70_100, 2)
        sampler.reset()
        assertNull(sampler.closeSecond(70))
    }
}
