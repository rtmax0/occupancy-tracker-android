package cn.vvip.occupancytracker.reporting

import cn.vvip.occupancytracker.domain.ServerConfig
import cn.vvip.occupancytracker.occupancy.MinuteRecord

/** 上游调用结果。 */
sealed interface UpstreamResult<out T> {
    data class Success<T>(val value: T) : UpstreamResult<T>

    /** 连接 ID 或 Secret 被拒绝（HTTP 401/403）。 */
    data class AuthFailed(val message: String) : UpstreamResult<Nothing>

    /** 网络不可达、超时、TLS 失败等，可重试。 */
    data class Unreachable(val message: String) : UpstreamResult<Nothing>

    /** 服务端临时错误（5xx、429），可重试。 */
    data class ServerError(val httpCode: Int, val message: String) : UpstreamResult<Nothing>

    /** 请求被明确拒绝（其他 4xx）或响应无法解析，原样重试没有意义。 */
    data class Rejected(val httpCode: Int, val message: String) : UpstreamResult<Nothing>
}

/** 批量提交的逐条结果。 */
data class SubmitOutcome(
    val acceptedIds: Set<String>,
    /** recordId → 拒绝原因。 */
    val rejected: Map<String, String>,
)

/**
 * 上游服务器协议适配层：认证、连接测试与统计数据提交。
 * 正式 API 契约确定后替换实现即可，其余模块不感知协议细节。
 */
interface UpstreamClient {
    suspend fun testConnection(config: ServerConfig): UpstreamResult<Unit>

    /** 提交一批分钟记录。相同 recordId 的重复提交必须是幂等的。 */
    suspend fun submit(config: ServerConfig, records: List<MinuteRecord>): UpstreamResult<SubmitOutcome>
}
