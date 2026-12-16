package cn.vvip.occupancytracker.occupancy

import cn.vvip.occupancytracker.data.local.AppDatabase
import cn.vvip.occupancytracker.data.local.UploadState
import cn.vvip.occupancytracker.domain.DetectorBackend
import cn.vvip.occupancytracker.testutil.inMemoryDatabase
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.time.LocalDateTime
import java.time.ZoneOffset

@RunWith(RobolectricTestRunner::class)
class OccupancyRecorderTest {
    private lateinit var db: AppDatabase
    private lateinit var repository: RoomOccupancyRepository
    private lateinit var sampler: OccupancySampler
    private lateinit var recorder: OccupancyRecorder
    private var minutesFinished = 0

    private val binding = RecordBinding("https://example.invalid", "conn-a", "cam-a")
    private val t0 = LocalDateTime.parse("2026-12-16T09:30:00").toEpochSecond(ZoneOffset.UTC)

    @Before
    fun setUp() {
        db = inMemoryDatabase()
        repository = RoomOccupancyRepository(db.minuteRecordDao())
        newRecorder()
    }

    @After
    fun tearDown() = db.close()

    private fun newRecorder() {
        sampler = OccupancySampler()
        recorder = OccupancyRecorder(sampler, repository, graceMs = 0) { minutesFinished++ }
    }

    /** 模拟“第 [second] 秒结束”时的调度：此时该秒可以收口。 */
    private suspend fun tickAfter(second: Long, b: RecordBinding? = binding, backend: DetectorBackend = DetectorBackend.ONNX_CPU) =
        recorder.tick((second + 1) * 1000, b, backend)

    private suspend fun records() = db.minuteRecordDao().all()

    @Test
    fun `每秒落盘一次且人数为当秒中位数`() = runTest {
        for (s in 0 until 5) {
            listOf(3, 4, 3).forEachIndexed { i, c -> sampler.add((t0 + s) * 1000 + i * 300, c) }
            assertEquals(3, tickAfter(t0 + s))
        }
        val record = records().single()
        assertEquals(UploadState.OPEN, record.state)
        val seconds = RoomOccupancyRepository.decodeSeconds(record.secondsJson)
        assertEquals(60, seconds.size)
        assertEquals(listOf(3, 3, 3, 3, 3), seconds.take(5))
        assertTrue(seconds.drop(5).all { it == null })
    }

    @Test
    fun `摄像头断流期间记录null而不是0或上一秒的值`() = runTest {
        sampler.add(t0 * 1000 + 100, 5)
        assertEquals(5, tickAfter(t0))
        assertNull(tickAfter(t0 + 1))
        assertNull(tickAfter(t0 + 2))
        sampler.add((t0 + 3) * 1000 + 100, 0)
        assertEquals(0, tickAfter(t0 + 3))
        val seconds = RoomOccupancyRepository.decodeSeconds(records().single().secondsJson)
        assertEquals(listOf(5, null, null, 0), seconds.take(4))
    }

    @Test
    fun `分钟中途启动时之前的秒为null并在分钟结束后转为待上报`() = runTest {
        for (s in 45 until 62) {
            sampler.add((t0 + s) * 1000 + 100, 2)
            tickAfter(t0 + s)
        }
        val all = records()
        assertEquals(2, all.size)
        val first = all[0]
        assertEquals(UploadState.PENDING, first.state)
        val seconds = RoomOccupancyRepository.decodeSeconds(first.secondsJson)
        assertTrue(seconds.take(45).all { it == null })
        assertTrue(seconds.drop(45).all { it == 2 })
        assertEquals(UploadState.OPEN, all[1].state)
        assertEquals(t0 + 60, all[1].minuteStartEpochSecond)
        assertTrue(minutesFinished >= 1)
    }

    @Test
    fun `跨日时前一分钟归属前一天`() = runTest {
        val midnight = LocalDateTime.parse("2026-12-17T00:00:00").toEpochSecond(ZoneOffset.UTC)
        sampler.add((midnight - 1) * 1000, 1)
        tickAfter(midnight - 1)
        sampler.add(midnight * 1000, 2)
        tickAfter(midnight)
        val all = records()
        assertEquals(listOf(midnight - 60, midnight), all.map { it.minuteStartEpochSecond })
        assertEquals(1, RoomOccupancyRepository.decodeSeconds(all[0].secondsJson)[59])
        assertEquals(2, RoomOccupancyRepository.decodeSeconds(all[1].secondsJson)[0])
    }

    @Test
    fun `调度延迟时补齐错过的秒`() = runTest {
        sampler.add(t0 * 1000, 1)
        tickAfter(t0)
        sampler.add((t0 + 1) * 1000, 2)
        sampler.add((t0 + 2) * 1000, 3)
        sampler.add((t0 + 3) * 1000, 4)
        tickAfter(t0 + 3)
        val seconds = RoomOccupancyRepository.decodeSeconds(records().single().secondsJson)
        assertEquals(listOf(1, 2, 3, 4), seconds.take(4))
    }

    @Test
    fun `系统时间向前跳变时中间的秒保持缺失`() = runTest {
        sampler.add(t0 * 1000, 1)
        tickAfter(t0)
        val later = t0 + 3600 + 10
        sampler.add(later * 1000, 7)
        tickAfter(later)
        val all = records()
        assertEquals(2, all.size)
        assertEquals(UploadState.PENDING, all[0].state)
        val seconds = RoomOccupancyRepository.decodeSeconds(all[1].secondsJson)
        assertEquals(7, seconds[10])
        assertEquals(1, seconds.count { it != null })
    }

    @Test
    fun `系统时间回拨不改写已结束的分钟`() = runTest {
        sampler.add((t0 + 59) * 1000, 4)
        tickAfter(t0 + 59)
        sampler.add((t0 + 60) * 1000, 4)
        tickAfter(t0 + 60)
        // 时间回拨到上一分钟
        sampler.add((t0 + 30) * 1000, 9)
        tickAfter(t0 + 30)
        val first = records().first { it.minuteStartEpochSecond == t0 }
        assertEquals(UploadState.PENDING, first.state)
        val seconds = RoomOccupancyRepository.decodeSeconds(first.secondsJson)
        assertNull(seconds[30])
        assertEquals(4, seconds[59])
    }

    @Test
    fun `进程重启后在同一分钟内恢复已采集的秒`() = runTest {
        for (s in 0 until 10) {
            sampler.add((t0 + s) * 1000, 6)
            tickAfter(t0 + s)
        }
        newRecorder() // 模拟进程重启
        recorder.recoverOnStart((t0 + 20) * 1000)
        sampler.add((t0 + 20) * 1000, 8)
        tickAfter(t0 + 20)
        val record = records().single()
        val seconds = RoomOccupancyRepository.decodeSeconds(record.secondsJson)
        assertTrue(seconds.take(10).all { it == 6 })
        assertTrue(seconds.subList(10, 20).all { it == null })
        assertEquals(8, seconds[20])
    }

    @Test
    fun `重启跨过分钟后遗留记录转为待上报`() = runTest {
        sampler.add(t0 * 1000, 6)
        tickAfter(t0)
        newRecorder()
        recorder.recoverOnStart((t0 + 600) * 1000)
        assertEquals(UploadState.PENDING, records().single().state)
        assertEquals(1, repository.pending(binding.serverUrl, binding.connectionId, 10).size)
    }

    @Test
    fun `未绑定摄像头或试连期间不产生记录`() = runTest {
        sampler.add(t0 * 1000, 3)
        assertNull(tickAfter(t0, b = null))
        assertTrue(records().isEmpty())
    }

    @Test
    fun `切换摄像头后数据写入新的归属且不带入旧采样`() = runTest {
        sampler.add(t0 * 1000, 3)
        tickAfter(t0)
        val other = binding.copy(cameraId = "cam-b")
        sampler.add((t0 + 1) * 1000, 9) // 旧摄像头的残留结果
        assertNull(tickAfter(t0 + 1, b = other))
        sampler.add((t0 + 2) * 1000, 1)
        assertEquals(1, tickAfter(t0 + 2, b = other))
        val all = records()
        assertEquals(setOf("cam-a", "cam-b"), all.map { it.cameraId }.toSet())
        val b = all.first { it.cameraId == "cam-b" }
        val seconds = RoomOccupancyRepository.decodeSeconds(b.secondsJson)
        assertNull(seconds[0])
        assertNull(seconds[1])
        assertEquals(1, seconds[2])
        val a = RoomOccupancyRepository.decodeSeconds(all.first { it.cameraId == "cam-a" }.secondsJson)
        assertEquals(3, a[0])
        assertNull(a[1])
    }

    @Test
    fun `模拟检测产生的分钟被标记并在结束后排除上报`() = runTest {
        sampler.add((t0 + 59) * 1000, 12)
        tickAfter(t0 + 59, backend = DetectorBackend.FAKE)
        sampler.add((t0 + 60) * 1000, 12)
        tickAfter(t0 + 60, backend = DetectorBackend.FAKE)
        val first = records().first { it.minuteStartEpochSecond == t0 }
        assertTrue(first.synthetic)
        assertEquals(UploadState.EXCLUDED, first.state)
        assertTrue(repository.pending(binding.serverUrl, binding.connectionId, 10).isEmpty())
    }
}
