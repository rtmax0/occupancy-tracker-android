package cn.vvip.occupancytracker.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

@Dao
abstract class MinuteRecordDao {

    @Query(
        "SELECT * FROM minute_records WHERE server_url = :serverUrl AND connection_id = :connectionId " +
            "AND camera_id = :cameraId AND minute_start_epoch_s = :minuteStart LIMIT 1",
    )
    abstract suspend fun find(serverUrl: String, connectionId: String, cameraId: String, minuteStart: Long): MinuteRecordEntity?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    abstract suspend fun insert(entity: MinuteRecordEntity)

    @Query(
        "UPDATE minute_records SET seconds_json = :secondsJson, synthetic = :synthetic, " +
            "detector_backend = :backend, updated_at_ms = :nowMs WHERE record_id = :recordId AND state = 'OPEN'",
    )
    abstract suspend fun updateOpen(recordId: String, secondsJson: String, synthetic: Boolean, backend: String, nowMs: Long): Int

    /**
     * 写入当前分钟的最新快照。记录不存在则创建；已存在且仍为 OPEN 则更新；
     * 已结束的记录（时间回拨等情况）保持不变。返回是否写入。
     */
    @Transaction
    open suspend fun upsertOpen(candidate: MinuteRecordEntity): Boolean {
        val existing = find(candidate.serverUrl, candidate.connectionId, candidate.cameraId, candidate.minuteStartEpochSecond)
        if (existing == null) {
            insert(candidate)
            return true
        }
        if (existing.state != UploadState.OPEN) return false
        return updateOpen(
            recordId = existing.recordId,
            secondsJson = candidate.secondsJson,
            synthetic = existing.synthetic || candidate.synthetic,
            backend = candidate.detectorBackend,
            nowMs = candidate.updatedAtMs,
        ) > 0
    }

    /** 结束早于 [minuteStart] 的全部 OPEN 记录：真实数据转为待上报，模拟数据转为排除。 */
    @Transaction
    open suspend fun finalizeBefore(minuteStart: Long, nowMs: Long) {
        finalizeSyntheticBefore(minuteStart, nowMs)
        finalizeRealBefore(minuteStart, nowMs)
    }

    @Query(
        "UPDATE minute_records SET state = 'EXCLUDED', updated_at_ms = :nowMs, last_error = '模拟检测数据，不上报' " +
            "WHERE state = 'OPEN' AND synthetic = 1 AND minute_start_epoch_s < :minuteStart",
    )
    protected abstract suspend fun finalizeSyntheticBefore(minuteStart: Long, nowMs: Long)

    @Query(
        "UPDATE minute_records SET state = 'PENDING', updated_at_ms = :nowMs " +
            "WHERE state = 'OPEN' AND synthetic = 0 AND minute_start_epoch_s < :minuteStart",
    )
    protected abstract suspend fun finalizeRealBefore(minuteStart: Long, nowMs: Long)

    @Query(
        "SELECT * FROM minute_records WHERE state = 'PENDING' AND synthetic = 0 " +
            "AND server_url = :serverUrl AND connection_id = :connectionId " +
            "ORDER BY minute_start_epoch_s ASC LIMIT :limit",
    )
    abstract suspend fun pending(serverUrl: String, connectionId: String, limit: Int): List<MinuteRecordEntity>

    @Query(
        "SELECT COUNT(*) FROM minute_records WHERE state = 'PENDING' AND synthetic = 0 " +
            "AND server_url = :serverUrl AND connection_id = :connectionId",
    )
    abstract fun observePendingCount(serverUrl: String, connectionId: String): Flow<Int>

    @Query(
        "UPDATE minute_records SET state = 'UPLOADED', last_attempt_at_ms = :nowMs, last_success_at_ms = :nowMs, " +
            "last_error = NULL, updated_at_ms = :nowMs WHERE record_id IN (:recordIds) AND state = 'PENDING'",
    )
    abstract suspend fun markUploaded(recordIds: List<String>, nowMs: Long)

    @Query(
        "UPDATE minute_records SET retry_count = retry_count + 1, last_attempt_at_ms = :nowMs, " +
            "last_error = :error, updated_at_ms = :nowMs WHERE record_id IN (:recordIds) AND state = 'PENDING'",
    )
    abstract suspend fun markAttemptFailed(recordIds: List<String>, error: String, nowMs: Long)

    @Query(
        "UPDATE minute_records SET state = 'REJECTED', retry_count = retry_count + 1, last_attempt_at_ms = :nowMs, " +
            "last_error = :reason, updated_at_ms = :nowMs WHERE record_id = :recordId AND state = 'PENDING'",
    )
    abstract suspend fun markRejected(recordId: String, reason: String, nowMs: Long)

    @Query(
        "SELECT MAX(last_success_at_ms) FROM minute_records WHERE server_url = :serverUrl AND connection_id = :connectionId",
    )
    abstract suspend fun lastSuccessAt(serverUrl: String, connectionId: String): Long?

    /** 清理已有最终状态且超过保留期的记录，以及超过最长保留期仍未上报的记录。 */
    @Query(
        "DELETE FROM minute_records WHERE " +
            "(state IN ('UPLOADED', 'REJECTED', 'EXCLUDED') AND minute_start_epoch_s < :finishedBefore) " +
            "OR (state = 'PENDING' AND minute_start_epoch_s < :pendingBefore)",
    )
    abstract suspend fun purge(finishedBefore: Long, pendingBefore: Long): Int

    @Query("SELECT * FROM minute_records ORDER BY minute_start_epoch_s ASC")
    abstract suspend fun all(): List<MinuteRecordEntity>
}
