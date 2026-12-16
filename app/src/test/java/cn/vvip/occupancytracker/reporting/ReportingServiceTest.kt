package cn.vvip.occupancytracker.reporting

import cn.vvip.occupancytracker.data.local.AppDatabase
import cn.vvip.occupancytracker.data.local.UploadState
import cn.vvip.occupancytracker.domain.DetectorBackend
import cn.vvip.occupancytracker.domain.ServerConfig
import cn.vvip.occupancytracker.occupancy.MinuteSnapshot
import cn.vvip.occupancytracker.occupancy.RecordBinding
import cn.vvip.occupancytracker.occupancy.RoomOccupancyRepository
import cn.vvip.occupancytracker.reporting.ReportingService.CycleResult
import cn.vvip.occupancytracker.testutil.ScriptedUpstreamClient
import cn.vvip.occupancytracker.testutil.inMemoryDatabase
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ReportingServiceTest {
    private lateinit var db: AppDatabase
    private lateinit var repository: RoomOccupancyRepository
    private val client = ScriptedUpstreamClient()
    private var server: ServerConfig? = ServerConfig("https://a.invalid", "conn-a", "secret-a")
    private var now = 1_800_000_000_000L
    private lateinit var service: ReportingService

    private val bindingA = RecordBinding("https://a.invalid", "conn-a", "cam-1")

    @Before
    fun setUp() {
        db = inMemoryDatabase()
        repository = RoomOccupancyRepository(db.minuteRecordDao())
        service = ReportingService(repository, client, { server }, { now }, batchSize = 3)
    }

    @After
    fun tearDown() = db.close()

    /** 写入 [count] 个已结束的分钟记录。 */
    private suspend fun seed(count: Int, binding: RecordBinding = bindingA, firstMinute: Long = 60_000L, backend: DetectorBackend = DetectorBackend.ONNX_CPU) {
        for (i in 0 until count) {
            val start = firstMinute + i * 60
            repository.saveOpenMinute(binding, MinuteSnapshot(start, List(60) { 2 }), backend, now)
        }
        repository.finalizeMinutesBefore(firstMinute + count * 60L, now)
    }

    private suspend fun states() = db.minuteRecordDao().all().map { it.state }

    @Test
    fun `服务端确认后才标记为已上报`() = runTest {
        seed(2)
        assertEquals(CycleResult.PROGRESS, service.runOnce())
        assertEquals(listOf(UploadState.UPLOADED, UploadState.UPLOADED), states())
        assertEquals(2, client.stored.size)
        assertEquals(UpstreamLink.ONLINE, service.state.value.link)
        assertEquals(UpstreamAuth.OK, service.state.value.auth)
        assertEquals(now, service.state.value.lastSuccessAtMs)
        assertEquals(CycleResult.IDLE, service.runOnce())
    }

    @Test
    fun `上报失败时记录保留在本地并累计重试信息`() = runTest {
        seed(2)
        client.failure = UpstreamResult.Unreachable("无法连接服务器")
        assertEquals(CycleResult.FAILED, service.runOnce())
        assertEquals(CycleResult.FAILED, service.runOnce())
        val all = db.minuteRecordDao().all()
        assertTrue(all.all { it.state == UploadState.PENDING && it.retryCount == 2 })
        assertTrue(all.all { it.lastError == "无法连接服务器" && it.lastAttemptAtMs == now })
        assertEquals(UpstreamLink.OFFLINE, service.state.value.link)
        assertEquals(2, repository.observePendingCount("https://a.invalid", "conn-a").first())
    }

    @Test
    fun `网络恢复后按时间顺序分批补报全部历史记录`() = runTest {
        seed(7)
        client.failure = UpstreamResult.Unreachable("离线")
        service.runOnce()
        client.failure = null
        var cycles = 0
        while (service.runOnce() == CycleResult.PROGRESS) cycles++
        assertEquals(3, cycles) // 7 条记录，每批 3 条
        assertTrue(states().all { it == UploadState.UPLOADED })
        val minutes = client.stored.values.map { it.snapshot.minuteStartEpochSecond }
        assertEquals(minutes.sorted(), minutes)
        assertNull(service.state.value.lastError)
    }

    @Test
    fun `重试使用相同的记录标识和内容且服务端不会重复入库`() = runTest {
        seed(2)
        client.dropResponseOnce = true // 服务端已收到，但响应丢失
        assertEquals(CycleResult.FAILED, service.runOnce())
        assertEquals(CycleResult.PROGRESS, service.runOnce())
        assertEquals(2, client.calls.size)
        val first = client.calls[0].second
        val second = client.calls[1].second
        assertEquals(first.map { it.recordId }, second.map { it.recordId })
        assertEquals(first.map { it.snapshot }, second.map { it.snapshot })
        assertEquals(2, client.stored.size)
        assertTrue(states().all { it == UploadState.UPLOADED })
    }

    @Test
    fun `应用重启后恢复未上报记录`() = runTest {
        seed(3)
        client.failure = UpstreamResult.ServerError(503, "服务器内部错误")
        service.runOnce()
        // 模拟重启：全新的 Repository 与 ReportingService 实例，数据库不变
        client.failure = null
        val restarted = ReportingService(RoomOccupancyRepository(db.minuteRecordDao()), client, { server }, { now }, batchSize = 10)
        assertEquals(CycleResult.PROGRESS, restarted.runOnce())
        assertEquals(3, client.stored.size)
    }

    @Test
    fun `认证失败时保留数据并单独标记认证状态`() = runTest {
        seed(1)
        client.failure = UpstreamResult.AuthFailed("连接 ID 或 Secret 被服务器拒绝")
        assertEquals(CycleResult.FAILED, service.runOnce())
        assertEquals(UpstreamAuth.FAILED, service.state.value.auth)
        assertEquals(UpstreamLink.ONLINE, service.state.value.link)
        assertEquals(listOf(UploadState.PENDING), states())
        // 认证失败不影响本地继续写入新的统计记录
        seed(1, firstMinute = 120_000L)
        assertEquals(2, repository.pending("https://a.invalid", "conn-a", 10).size)
    }

    @Test
    fun `更换服务器或连接ID后旧记录不会发往新服务器`() = runTest {
        seed(2)
        server = ServerConfig("https://b.invalid", "conn-b", "secret-b")
        assertEquals(CycleResult.IDLE, service.runOnce())
        assertTrue(client.calls.isEmpty())
        seed(1, binding = RecordBinding("https://b.invalid", "conn-b", "cam-1"), firstMinute = 600_000L)
        assertEquals(CycleResult.PROGRESS, service.runOnce())
        val (config, sent) = client.calls.single()
        assertEquals("conn-b", config.connectionId)
        assertEquals(listOf(600_000L), sent.map { it.snapshot.minuteStartEpochSecond })
        assertTrue(sent.all { it.binding.connectionId == "conn-b" })

        // 同一服务器只换连接 ID 也不串数据
        server = ServerConfig("https://a.invalid", "conn-other", "x")
        assertEquals(CycleResult.IDLE, service.runOnce())
        // 切回原配置后旧记录仍可补报
        server = ServerConfig("https://a.invalid", "conn-a", "secret-a")
        assertEquals(CycleResult.PROGRESS, service.runOnce())
        assertEquals(3, client.stored.size)
    }

    @Test
    fun `切换服务器后不沿用旧服务器的认证状态`() = runTest {
        seed(1)
        service.runOnce()
        assertEquals(UpstreamAuth.OK, service.state.value.auth)
        server = ServerConfig("https://b.invalid", "conn-b", "secret-b")
        service.runOnce()
        assertEquals(UpstreamAuth.UNKNOWN, service.state.value.auth)
        assertNull(service.state.value.lastSuccessAtMs)
    }

    @Test
    fun `模拟检测数据不会进入上报`() = runTest {
        seed(2, backend = DetectorBackend.FAKE)
        seed(1, firstMinute = 600_000L)
        while (service.runOnce() == CycleResult.PROGRESS) { /* 持续上报直到没有进展 */ }
        assertEquals(1, client.stored.size)
        assertTrue(client.calls.flatMap { it.second }.none { it.synthetic })
        assertEquals(2, states().count { it == UploadState.EXCLUDED })
    }

    @Test
    fun `服务器未配置时不上报且状态为未配置`() = runTest {
        seed(1)
        server = null
        assertEquals(CycleResult.NOT_CONFIGURED, service.runOnce())
        assertEquals(UpstreamLink.NOT_CONFIGURED, service.state.value.link)
        server = ServerConfig("https://a.invalid", "conn-a", "")
        assertEquals(CycleResult.NOT_CONFIGURED, service.runOnce())
        assertTrue(client.calls.isEmpty())
    }

    @Test
    fun `被服务端逐条拒绝的记录不会阻塞后续记录`() = runTest {
        seed(3)
        val ids = db.minuteRecordDao().all().map { it.recordId }
        client.rejectIds.add(ids[0])
        assertEquals(CycleResult.PROGRESS, service.runOnce())
        assertEquals(listOf(UploadState.REJECTED, UploadState.UPLOADED, UploadState.UPLOADED), states())
        assertNotNull(db.minuteRecordDao().all()[0].lastError)
    }

    @Test
    fun `整批被拒绝时降为逐条提交以隔离问题记录`() = runTest {
        seed(2)
        client.failure = UpstreamResult.Rejected(422, "服务器拒绝了请求")
        assertEquals(CycleResult.FAILED, service.runOnce())
        assertEquals(2, client.calls.last().second.size)
        assertEquals(CycleResult.PROGRESS, service.runOnce())
        assertEquals(1, client.calls.last().second.size)
        assertEquals(listOf(UploadState.REJECTED, UploadState.PENDING), states())
        client.failure = null
        assertEquals(CycleResult.PROGRESS, service.runOnce())
        assertEquals(listOf(UploadState.REJECTED, UploadState.UPLOADED), states())
    }

    @Test
    fun `重试间隔指数退避并有上限`() {
        assertEquals(5_000L, ReportingService.retryDelayMs(1))
        assertEquals(10_000L, ReportingService.retryDelayMs(2))
        assertEquals(300_000L, ReportingService.retryDelayMs(30))
    }

    @Test
    fun `保留策略清理过期的已上报记录并保留待上报记录`() = runTest {
        val day = 86_400L
        val nowSecond = now / 1000
        seed(1, firstMinute = (nowSecond - 31 * day) / 60 * 60)
        service.runOnce() // 31 天前的记录已上报
        seed(1, firstMinute = (nowSecond - 40 * day) / 60 * 60, binding = bindingA.copy(cameraId = "cam-2"))
        client.failure = UpstreamResult.Unreachable("离线")
        seed(1, firstMinute = (nowSecond - 1 * day) / 60 * 60)
        assertEquals(1, repository.purge(now))
        val left = db.minuteRecordDao().all()
        assertEquals(2, left.size)
        assertTrue(left.all { it.state == UploadState.PENDING })
    }
}
