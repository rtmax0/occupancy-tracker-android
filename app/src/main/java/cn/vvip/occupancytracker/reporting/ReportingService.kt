package cn.vvip.occupancytracker.reporting

import cn.vvip.occupancytracker.domain.ServerConfig
import cn.vvip.occupancytracker.occupancy.OccupancyRepository
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withTimeoutOrNull

/** 上游连通状态。 */
enum class UpstreamLink { UNKNOWN, NOT_CONFIGURED, ONLINE, OFFLINE }

/** 上游认证状态。 */
enum class UpstreamAuth { UNKNOWN, OK, FAILED }

/** 上报相关的运行状态（与摄像头、AI 状态相互独立）。 */
data class ReportingState(
    val link: UpstreamLink = UpstreamLink.UNKNOWN,
    val auth: UpstreamAuth = UpstreamAuth.UNKNOWN,
    val lastSuccessAtMs: Long? = null,
    val lastAttemptAtMs: Long? = null,
    /** 最近一次失败原因；成功后清空。 */
    val lastError: String? = null,
)

/**
 * 批量上报、失败重试与历史数据补报。
 *
 * - 只上报归属于当前服务器地址与连接 ID 的记录，配置切换后旧记录不会发往新服务器。
 * - 重试时使用相同的 recordId 与内容；服务端确认后才标记为已上报。
 * - 失败不影响本地采集，按指数退避重试；网络恢复或有新记录时通过 [trigger] 立即唤醒。
 */
class ReportingService(
    private val repository: OccupancyRepository,
    private val client: UpstreamClient,
    private val serverConfig: suspend () -> ServerConfig?,
    private val nowMs: () -> Long = System::currentTimeMillis,
    private val batchSize: Int = 60,
) {
    private val _state = MutableStateFlow(ReportingState())
    val state: StateFlow<ReportingState> = _state.asStateFlow()

    private val wakeUp = Channel<Unit>(Channel.CONFLATED)
    private var consecutiveFailures = 0
    /** 批量请求被整体拒绝后降为逐条提交，用于隔离出问题的那一条记录。 */
    private var isolateRecords = false
    private var stateOwner: Pair<String, String>? = null

    enum class CycleResult { NOT_CONFIGURED, IDLE, PROGRESS, FAILED }

    /** 唤醒上报循环（新分钟结束、网络恢复、配置变更时调用）。 */
    fun trigger() {
        wakeUp.trySend(Unit)
    }

    /** 长期运行的上报循环，由采集服务负责启动与取消。 */
    suspend fun runLoop() {
        while (true) {
            val result = runOnce()
            val delayMs = when (result) {
                CycleResult.PROGRESS -> 0L
                CycleResult.IDLE, CycleResult.NOT_CONFIGURED -> IDLE_POLL_MS
                CycleResult.FAILED -> retryDelayMs(consecutiveFailures)
            }
            if (delayMs > 0) withTimeoutOrNull(delayMs) { wakeUp.receive() }
        }
    }

    /** 执行一轮上报：取最早的一批待上报记录并提交。 */
    suspend fun runOnce(): CycleResult {
        val config = serverConfig()
        if (config == null || !config.isComplete) {
            stateOwner = null
            _state.value = ReportingState(link = UpstreamLink.NOT_CONFIGURED)
            return CycleResult.NOT_CONFIGURED
        }
        val owner = config.serverUrl to config.connectionId
        if (stateOwner != owner) {
            // 服务器或连接 ID 变化：状态重新开始，不沿用旧服务器的认证与成功时间。
            stateOwner = owner
            consecutiveFailures = 0
            isolateRecords = false
            _state.value = ReportingState(lastSuccessAtMs = repository.lastSuccessAt(config.serverUrl, config.connectionId))
        }

        val batch = repository.pending(config.serverUrl, config.connectionId, if (isolateRecords) 1 else batchSize)
            .filterNot { it.synthetic }
        if (batch.isEmpty()) return CycleResult.IDLE

        val attemptAt = nowMs()
        val ids = batch.map { it.recordId }
        return when (val result = client.submit(config, batch)) {
            is UpstreamResult.Success -> {
                val accepted = ids.filter { it in result.value.acceptedIds }
                if (accepted.isNotEmpty()) repository.markUploaded(accepted, attemptAt)
                result.value.rejected.forEach { (id, reason) ->
                    if (id in ids) repository.markRejected(id, reason.ifBlank { "服务器拒绝该记录" }, attemptAt)
                }
                val unanswered = ids.filter { it !in result.value.acceptedIds && it !in result.value.rejected }
                if (unanswered.isNotEmpty()) repository.markAttemptFailed(unanswered, "服务器未确认该记录", attemptAt)
                consecutiveFailures = 0
                isolateRecords = false
                _state.update {
                    it.copy(
                        link = UpstreamLink.ONLINE,
                        auth = UpstreamAuth.OK,
                        lastSuccessAtMs = if (accepted.isNotEmpty()) attemptAt else it.lastSuccessAtMs,
                        lastAttemptAtMs = attemptAt,
                        lastError = null,
                    )
                }
                if (accepted.isEmpty() && result.value.rejected.isEmpty()) {
                    consecutiveFailures++
                    CycleResult.FAILED
                } else {
                    CycleResult.PROGRESS
                }
            }
            is UpstreamResult.AuthFailed -> fail(ids, attemptAt, result.message, UpstreamLink.ONLINE, UpstreamAuth.FAILED)
            is UpstreamResult.Unreachable -> fail(ids, attemptAt, result.message, UpstreamLink.OFFLINE, null)
            is UpstreamResult.ServerError -> fail(ids, attemptAt, result.message, UpstreamLink.ONLINE, null)
            is UpstreamResult.Rejected -> {
                if (batch.size == 1) {
                    repository.markRejected(ids.first(), result.message, attemptAt)
                    _state.update { it.copy(link = UpstreamLink.ONLINE, lastAttemptAtMs = attemptAt, lastError = result.message) }
                    CycleResult.PROGRESS
                } else {
                    isolateRecords = true
                    fail(ids, attemptAt, result.message, UpstreamLink.ONLINE, null)
                }
            }
        }
    }

    private suspend fun fail(ids: List<String>, attemptAt: Long, message: String, link: UpstreamLink, auth: UpstreamAuth?): CycleResult {
        repository.markAttemptFailed(ids, message, attemptAt)
        consecutiveFailures++
        _state.update {
            it.copy(link = link, auth = auth ?: it.auth, lastAttemptAtMs = attemptAt, lastError = message)
        }
        return CycleResult.FAILED
    }

    companion object {
        const val IDLE_POLL_MS = 30_000L
        private const val RETRY_BASE_MS = 5_000L
        private const val RETRY_MAX_MS = 300_000L

        /** 失败重试间隔：5s、10s、20s … 上限 5 分钟。 */
        fun retryDelayMs(failures: Int): Long {
            val shift = (failures - 1).coerceIn(0, 10)
            return (RETRY_BASE_MS shl shift).coerceAtMost(RETRY_MAX_MS)
        }
    }
}
