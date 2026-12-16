package cn.vvip.occupancytracker.reporting

import cn.vvip.occupancytracker.domain.ServerConfig
import cn.vvip.occupancytracker.occupancy.MinuteRecord
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.concurrent.TimeUnit

/**
 * PROVISIONAL：开发阶段自行定义的临时上报协议，并非已存在的生产接口。
 * 完整契约见 docs/upstream-api.md；正式契约确定后新增实现替换本类。
 */
class ProvisionalHttpUpstreamClient(
    private val httpClient: OkHttpClient = defaultHttpClient(),
    private val zone: () -> ZoneId = { ZoneId.systemDefault() },
    private val nowEpochSecond: () -> Long = { System.currentTimeMillis() / 1000 },
) : UpstreamClient {

    @Serializable
    data class RecordDto(
        @SerialName("record_id") val recordId: String,
        @SerialName("camera_id") val cameraId: String,
        /** 分钟起点，ISO-8601，带时区偏移。 */
        val minute: String,
        /** 固定 60 个元素；null 表示该秒缺少有效识别结果。 */
        @SerialName("occupancy_seconds") val occupancySeconds: List<Int?>,
        @SerialName("generated_at") val generatedAt: String,
        @SerialName("detector_backend") val detectorBackend: String,
    )

    @Serializable
    data class SubmitRequest(
        val schema: String = SCHEMA,
        @SerialName("connection_id") val connectionId: String,
        val records: List<RecordDto>,
    )

    @Serializable
    data class RejectedDto(@SerialName("record_id") val recordId: String, val reason: String = "")

    @Serializable
    data class SubmitResponse(val accepted: List<String> = emptyList(), val rejected: List<RejectedDto> = emptyList())

    override suspend fun testConnection(config: ServerConfig): UpstreamResult<Unit> =
        when (val result = post(config, PATH_VERIFY, "{}")) {
            is UpstreamResult.Success -> UpstreamResult.Success(Unit)
            is UpstreamResult.AuthFailed -> result
            is UpstreamResult.Unreachable -> result
            is UpstreamResult.ServerError -> result
            is UpstreamResult.Rejected -> result
        }

    override suspend fun submit(config: ServerConfig, records: List<MinuteRecord>): UpstreamResult<SubmitOutcome> {
        // 防御性检查：模拟检测数据绝不允许离开设备。
        require(records.none { it.synthetic }) { "模拟检测数据禁止上报" }
        val body = json.encodeToString(
            SubmitRequest.serializer(),
            SubmitRequest(connectionId = config.connectionId, records = records.map(::toDto)),
        )
        return when (val result = post(config, PATH_MINUTES, body)) {
            is UpstreamResult.Success -> try {
                val response = json.decodeFromString(SubmitResponse.serializer(), result.value)
                UpstreamResult.Success(
                    SubmitOutcome(response.accepted.toSet(), response.rejected.associate { it.recordId to it.reason }),
                )
            } catch (e: Exception) {
                UpstreamResult.Rejected(200, "服务器响应格式无法解析")
            }
            is UpstreamResult.AuthFailed -> result
            is UpstreamResult.Unreachable -> result
            is UpstreamResult.ServerError -> result
            is UpstreamResult.Rejected -> result
        }
    }

    fun toDto(record: MinuteRecord): RecordDto {
        val zoneId = zone()
        return RecordDto(
            recordId = record.recordId,
            cameraId = record.binding.cameraId,
            minute = formatIso(record.snapshot.minuteStartEpochSecond, zoneId),
            occupancySeconds = record.snapshot.seconds,
            generatedAt = formatIso(record.createdAtMs / 1000, zoneId),
            detectorBackend = record.detectorBackend,
        )
    }

    private suspend fun post(config: ServerConfig, path: String, body: String): UpstreamResult<String> =
        withContext(Dispatchers.IO) {
            val bytes = body.toByteArray(Charsets.UTF_8)
            val timestamp = nowEpochSecond()
            val request = try {
                Request.Builder()
                    .url(config.serverUrl.trimEnd('/') + path)
                    .header(HEADER_CONNECTION_ID, config.connectionId)
                    .header(HEADER_TIMESTAMP, timestamp.toString())
                    .header(HEADER_SIGNATURE, RequestSigner.sign(config.connectionSecret, "POST", path, timestamp, bytes))
                    .post(bytes.toRequestBody(JSON_MEDIA_TYPE))
                    .build()
            } catch (e: IllegalArgumentException) {
                return@withContext UpstreamResult.Rejected(0, "服务器地址格式不正确")
            }
            try {
                httpClient.newCall(request).execute().use { response ->
                    val text = response.body.string()
                    when (response.code) {
                        in 200..299 -> UpstreamResult.Success(text)
                        401, 403 -> UpstreamResult.AuthFailed("连接 ID 或 Secret 被服务器拒绝（HTTP ${response.code}）")
                        408, 429 -> UpstreamResult.ServerError(response.code, "服务器繁忙（HTTP ${response.code}）")
                        in 500..599 -> UpstreamResult.ServerError(response.code, "服务器内部错误（HTTP ${response.code}）")
                        404 -> UpstreamResult.Rejected(404, "服务器上不存在上报接口（HTTP 404），请检查服务器地址")
                        else -> UpstreamResult.Rejected(response.code, "服务器拒绝了请求（HTTP ${response.code}）")
                    }
                }
            } catch (e: IOException) {
                // 仅输出异常类型，避免把含地址细节的底层消息带到界面与日志。
                UpstreamResult.Unreachable("无法连接服务器（${e.javaClass.simpleName}）")
            }
        }

    companion object {
        const val SCHEMA = "occupancy.provisional.v1"
        const val PATH_VERIFY = "/provisional/v1/connection/verify"
        const val PATH_MINUTES = "/provisional/v1/occupancy/minutes"
        const val HEADER_CONNECTION_ID = "X-Occupancy-Connection-Id"
        const val HEADER_TIMESTAMP = "X-Occupancy-Timestamp"
        const val HEADER_SIGNATURE = "X-Occupancy-Signature"

        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; explicitNulls = true }

        fun formatIso(epochSecond: Long, zone: ZoneId): String =
            DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(Instant.ofEpochSecond(epochSecond).atZone(zone).toOffsetDateTime())

        fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .writeTimeout(20, TimeUnit.SECONDS)
            .callTimeout(40, TimeUnit.SECONDS)
            .build()
    }
}
