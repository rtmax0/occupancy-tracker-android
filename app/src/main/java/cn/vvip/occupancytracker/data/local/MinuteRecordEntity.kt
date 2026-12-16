package cn.vvip.occupancytracker.data.local

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/** 上报状态。 */
object UploadState {
    /** 当前分钟仍在采集，尚未结束。 */
    const val OPEN = "OPEN"
    /** 分钟已结束，等待上报。 */
    const val PENDING = "PENDING"
    /** 服务端已确认。 */
    const val UPLOADED = "UPLOADED"
    /** 服务端明确拒绝（不可重试）。 */
    const val REJECTED = "REJECTED"
    /** 含模拟检测数据，永不上报。 */
    const val EXCLUDED = "EXCLUDED"
}

/**
 * 一个自然分钟的统计记录。server_url / connection_id / camera_id 在采集时写入并固定，
 * 之后更换服务器、连接 ID 或摄像头都不会改变历史记录的归属。
 */
@Entity(
    tableName = "minute_records",
    indices = [
        Index(value = ["server_url", "connection_id", "camera_id", "minute_start_epoch_s"], unique = true),
        Index(value = ["state", "minute_start_epoch_s"]),
    ],
)
data class MinuteRecordEntity(
    /** 记录标识，重试时保持不变，用作上游幂等键。 */
    @PrimaryKey @ColumnInfo(name = "record_id") val recordId: String,
    @ColumnInfo(name = "server_url") val serverUrl: String,
    @ColumnInfo(name = "connection_id") val connectionId: String,
    @ColumnInfo(name = "camera_id") val cameraId: String,
    /** 分钟起点，UTC 纪元秒。 */
    @ColumnInfo(name = "minute_start_epoch_s") val minuteStartEpochSecond: Long,
    /** 60 个元素的 JSON 数组，元素为整数或 null。 */
    @ColumnInfo(name = "seconds_json") val secondsJson: String,
    @ColumnInfo(name = "synthetic") val synthetic: Boolean,
    @ColumnInfo(name = "detector_backend") val detectorBackend: String,
    @ColumnInfo(name = "created_at_ms") val createdAtMs: Long,
    @ColumnInfo(name = "updated_at_ms") val updatedAtMs: Long,
    @ColumnInfo(name = "state") val state: String,
    @ColumnInfo(name = "retry_count") val retryCount: Int = 0,
    @ColumnInfo(name = "last_attempt_at_ms") val lastAttemptAtMs: Long? = null,
    @ColumnInfo(name = "last_success_at_ms") val lastSuccessAtMs: Long? = null,
    @ColumnInfo(name = "last_error") val lastError: String? = null,
)
