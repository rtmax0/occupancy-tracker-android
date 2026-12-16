package cn.vvip.occupancytracker.occupancy

import cn.vvip.occupancytracker.data.local.MinuteRecordDao
import cn.vvip.occupancytracker.data.local.MinuteRecordEntity
import cn.vvip.occupancytracker.data.local.UploadState
import cn.vvip.occupancytracker.domain.DetectorBackend
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.nullable
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.util.UUID

/** 统计数据归属：采集时生效的服务器、连接 ID 与摄像头。 */
data class RecordBinding(
    val serverUrl: String,
    val connectionId: String,
    val cameraId: String,
)

/** 待上报的分钟记录。 */
data class MinuteRecord(
    val recordId: String,
    val binding: RecordBinding,
    val snapshot: MinuteSnapshot,
    val synthetic: Boolean,
    val detectorBackend: String,
    val createdAtMs: Long,
    val retryCount: Int,
)

/** 本地统计数据持久化与待上报数据查询。 */
interface OccupancyRepository {
    /** 读取仍处于采集中的指定分钟（进程重启后在同一分钟内恢复已采集的秒）。 */
    suspend fun loadOpenMinute(binding: RecordBinding, minuteStartEpochSecond: Long): MinuteSnapshot?

    /** 落盘当前分钟的最新快照。 */
    suspend fun saveOpenMinute(binding: RecordBinding, snapshot: MinuteSnapshot, backend: DetectorBackend, nowMs: Long)

    /** 结束早于指定分钟的全部采集中记录，使其进入待上报（或排除）状态。 */
    suspend fun finalizeMinutesBefore(minuteStartEpochSecond: Long, nowMs: Long)

    /** 属于指定服务器与连接 ID 的待上报记录，按时间从早到晚。 */
    suspend fun pending(serverUrl: String, connectionId: String, limit: Int): List<MinuteRecord>

    fun observePendingCount(serverUrl: String, connectionId: String): Flow<Int>

    suspend fun markUploaded(recordIds: List<String>, nowMs: Long)

    suspend fun markAttemptFailed(recordIds: List<String>, error: String, nowMs: Long)

    suspend fun markRejected(recordId: String, reason: String, nowMs: Long)

    suspend fun lastSuccessAt(serverUrl: String, connectionId: String): Long?

    /** 按保留策略清理，返回删除条数。 */
    suspend fun purge(nowMs: Long): Int
}

class RoomOccupancyRepository(
    private val dao: MinuteRecordDao,
    /** 已有最终状态的记录保留天数。 */
    private val retentionDays: Int = 30,
    /** 始终无法上报的记录最长保留天数，防止存储无限增长。 */
    private val pendingRetentionDays: Int = 60,
    private val newRecordId: () -> String = { UUID.randomUUID().toString() },
) : OccupancyRepository {

    override suspend fun loadOpenMinute(binding: RecordBinding, minuteStartEpochSecond: Long): MinuteSnapshot? {
        val entity = dao.find(binding.serverUrl, binding.connectionId, binding.cameraId, minuteStartEpochSecond)
        if (entity == null || entity.state != UploadState.OPEN) return null
        return MinuteSnapshot(entity.minuteStartEpochSecond, decodeSeconds(entity.secondsJson))
    }

    override suspend fun saveOpenMinute(binding: RecordBinding, snapshot: MinuteSnapshot, backend: DetectorBackend, nowMs: Long) {
        dao.upsertOpen(
            MinuteRecordEntity(
                recordId = newRecordId(),
                serverUrl = binding.serverUrl,
                connectionId = binding.connectionId,
                cameraId = binding.cameraId,
                minuteStartEpochSecond = snapshot.minuteStartEpochSecond,
                secondsJson = encodeSeconds(snapshot.seconds),
                synthetic = backend.synthetic,
                detectorBackend = backend.name,
                createdAtMs = nowMs,
                updatedAtMs = nowMs,
                state = UploadState.OPEN,
            ),
        )
    }

    override suspend fun finalizeMinutesBefore(minuteStartEpochSecond: Long, nowMs: Long) =
        dao.finalizeBefore(minuteStartEpochSecond, nowMs)

    override suspend fun pending(serverUrl: String, connectionId: String, limit: Int): List<MinuteRecord> =
        dao.pending(serverUrl, connectionId, limit).map { e ->
            MinuteRecord(
                recordId = e.recordId,
                binding = RecordBinding(e.serverUrl, e.connectionId, e.cameraId),
                snapshot = MinuteSnapshot(e.minuteStartEpochSecond, decodeSeconds(e.secondsJson)),
                synthetic = e.synthetic,
                detectorBackend = e.detectorBackend,
                createdAtMs = e.createdAtMs,
                retryCount = e.retryCount,
            )
        }

    override fun observePendingCount(serverUrl: String, connectionId: String): Flow<Int> =
        dao.observePendingCount(serverUrl, connectionId)

    override suspend fun markUploaded(recordIds: List<String>, nowMs: Long) = dao.markUploaded(recordIds, nowMs)

    override suspend fun markAttemptFailed(recordIds: List<String>, error: String, nowMs: Long) =
        dao.markAttemptFailed(recordIds, error.take(MAX_ERROR_LENGTH), nowMs)

    override suspend fun markRejected(recordId: String, reason: String, nowMs: Long) =
        dao.markRejected(recordId, reason.take(MAX_ERROR_LENGTH), nowMs)

    override suspend fun lastSuccessAt(serverUrl: String, connectionId: String): Long? =
        dao.lastSuccessAt(serverUrl, connectionId)

    override suspend fun purge(nowMs: Long): Int {
        val nowSecond = nowMs / 1000
        return dao.purge(
            finishedBefore = nowSecond - retentionDays * SECONDS_PER_DAY,
            pendingBefore = nowSecond - pendingRetentionDays * SECONDS_PER_DAY,
        )
    }

    companion object {
        private const val SECONDS_PER_DAY = 86_400L
        private const val MAX_ERROR_LENGTH = 300
        private val secondsSerializer = ListSerializer(Int.serializer().nullable)

        fun encodeSeconds(seconds: List<Int?>): String = Json.encodeToString(secondsSerializer, seconds)
        fun decodeSeconds(json: String): List<Int?> = Json.decodeFromString(secondsSerializer, json)
    }
}
