package cn.vvip.occupancytracker.testutil

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import cn.vvip.occupancytracker.data.local.AppDatabase
import cn.vvip.occupancytracker.data.settings.SecretCipher
import cn.vvip.occupancytracker.domain.ServerConfig
import cn.vvip.occupancytracker.occupancy.MinuteRecord
import cn.vvip.occupancytracker.reporting.SubmitOutcome
import cn.vvip.occupancytracker.reporting.UpstreamClient
import cn.vvip.occupancytracker.reporting.UpstreamResult

fun inMemoryDatabase(): AppDatabase =
    Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), AppDatabase::class.java)
        .allowMainThreadQueries()
        .build()

/** 测试用可逆“加密”：仅用于验证敏感字段不会以明文落盘。 */
class ReversingCipher : SecretCipher {
    override fun encrypt(plain: String): String = if (plain.isEmpty()) "" else "enc:" + plain.reversed()
    override fun decrypt(encoded: String): String? = when {
        encoded.isEmpty() -> ""
        encoded.startsWith("enc:") -> encoded.removePrefix("enc:").reversed()
        else -> null
    }
}

/** 可编排响应的上游客户端，并模拟服务端按 recordId 幂等去重。 */
class ScriptedUpstreamClient : UpstreamClient {
    /** 为 null 时表示正常接收；否则每次调用返回该结果。 */
    var failure: UpstreamResult<Nothing>? = null
    /** 这些记录会被服务端逐条拒绝。 */
    val rejectIds = HashSet<String>()
    val calls = ArrayList<Pair<ServerConfig, List<MinuteRecord>>>()
    /** 服务端实际存储：recordId → 记录。 */
    val stored = LinkedHashMap<String, MinuteRecord>()
    /** 服务端已存储但响应丢失（客户端看到的是网络失败）。 */
    var dropResponseOnce = false

    override suspend fun testConnection(config: ServerConfig): UpstreamResult<Unit> =
        failure ?: UpstreamResult.Success(Unit)

    override suspend fun submit(config: ServerConfig, records: List<MinuteRecord>): UpstreamResult<SubmitOutcome> {
        calls.add(config to records)
        failure?.let { return it }
        val accepted = HashSet<String>()
        val rejected = HashMap<String, String>()
        for (record in records) {
            if (record.recordId in rejectIds) {
                rejected[record.recordId] = "invalid"
            } else {
                stored.putIfAbsent(record.recordId, record)
                accepted.add(record.recordId)
            }
        }
        if (dropResponseOnce) {
            dropResponseOnce = false
            return UpstreamResult.Unreachable("响应丢失")
        }
        return UpstreamResult.Success(SubmitOutcome(accepted, rejected))
    }
}
